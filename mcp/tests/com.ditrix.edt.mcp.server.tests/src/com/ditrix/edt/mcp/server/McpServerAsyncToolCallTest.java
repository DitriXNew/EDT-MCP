/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The asynchronous tool-call path on a real loopback {@code HttpServer}: the JDK dispatcher, the 8-thread
 * dispatch pool, {@code McpHttpHandler} and the sessions are the production ones. Only the tool execution
 * is replaced, by a dispatcher whose {@code tools/call} waits on a semaphore the test controls (and can be
 * told to throw). The starvation this guards against lives in the dispatcher pool, which a mocked exchange
 * bypasses.
 */
public class McpServerAsyncToolCallTest
{
    private static final Duration PROMPT = Duration.ofSeconds(2);

    private final McpCallHistory history = McpCallHistory.getInstance();
    private final McpToolRegistry registry = McpToolRegistry.getInstance();
    private Collection<IMcpTool> savedTools;
    private boolean savedRecording;
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).build();
    private final List<McpServer> servers = new ArrayList<>();
    private final List<Probe> probes = new ArrayList<>();
    private ActivatorSwap swap;

    private McpServer server;
    private Probe probe;
    private String session;

    @Before
    public void setUp() throws Exception
    {
        savedTools = registry.getAllTools();
        savedRecording = history.isRecordingEnabled();
        history.clear();
        history.setRecordingEnabled(true);
        probe = new Probe();
        server = start(new McpServer(), probe);
        session = initialize(server);
    }

    @After
    public void tearDown() throws Exception
    {
        probes.forEach(p -> {
            p.release.release(10_000);
            p.gates.values().forEach(g -> g.release(10_000));
        });
        servers.forEach(McpServer::stop);
        for (Probe p : probes)
        {
            for (Thread worker : p.workers)
            {
                worker.join(5000);
            }
        }
        if (swap != null)
        {
            swap.close();
        }
        registry.replaceAll(savedTools);
        history.clear();
        history.setRecordingEnabled(savedRecording);
    }

    // ---------------------------------------------------------------- saturation

    @Test
    public void controlRequestsAreServedWhileEightToolsRunAndABurstOfToolCallsIsStillQueued() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= 8; i++)
        {
            held.add(post(server, toolCall("a-" + i), session, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == 8);

        // The burst and the control volley go out together; nothing waits for the 503s first.
        List<CompletableFuture<HttpResponse<String>>> burst = new ArrayList<>();
        List<CompletableFuture<HttpResponse<String>>> cancels = new ArrayList<>();
        CompletableFuture<HttpResponse<String>> ping = null;
        CompletableFuture<HttpResponse<String>> list = null;
        CompletableFuture<HttpResponse<String>> realCancel = null;
        long started = System.nanoTime();
        for (int i = 9; i <= 50; i++)
        {
            burst.add(post(server, toolCall("a-" + i), session, false));
            if (i % 6 == 0)
            {
                cancels.add(post(server, cancellation("nobody-" + i), session, false));
            }
            if (i == 20)
            {
                ping = post(server, request("ping", "p-1"), session, false);
                list = post(server, request("tools/list", "l-1"), session, false);
                realCancel = post(server, cancellation("a-1"), session, false);
            }
        }
        for (CompletableFuture<HttpResponse<String>> cancel : cancels)
        {
            assertEmpty202(cancel.get(PROMPT.toMillis(), TimeUnit.MILLISECONDS));
        }
        assertEmpty202(realCancel.get(PROMPT.toMillis(), TimeUnit.MILLISECONDS));
        assertRpcResult(ping.get(PROMPT.toMillis(), TimeUnit.MILLISECONDS), "p-1");
        HttpResponse<String> tools = list.get(PROMPT.toMillis(), TimeUnit.MILLISECONDS);
        assertRpcResult(tools, "l-1");
        assertTrue(tools.body(), JsonParser.parseString(tools.body()).getAsJsonObject().getAsJsonObject("result").has("tools"));
        assertTrue("the control requests did not wait for the tools",
            Duration.ofNanos(System.nanoTime() - started).compareTo(PROMPT.multipliedBy(2)) < 0);

        for (int i = 0; i < burst.size(); i++)
        {
            HttpResponse<String> response = burst.get(i).get(10, TimeUnit.SECONDS);
            assertEquals(response.body(), 503, response.statusCode());
            assertEquals("2", response.headers().firstValue("Retry-After").orElse(null));
            JsonObject error = JsonParser.parseString(response.body()).getAsJsonObject();
            assertEquals("a-" + (i + 9), error.get("id").getAsString());
            assertTrue(error.has("error"));
        }
        assertEquals("a refused call never reaches the tool", 8, probe.entered.get());
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        for (int i = 1; i < 8; i++)
        {
            assertFalse("the other latched calls still run", held.get(i).isDone());
        }

        probe.release.release(8);
        for (int i = 1; i < 8; i++)
        {
            assertResult(held.get(i).get(5, TimeUnit.SECONDS), "a-" + (i + 1), false);
        }
        waitUntil("permits recover", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        probe.release.release(1);
        assertEquals(200, post(server, toolCall("a-after"), session, false).get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    public void aCancelledCallKeepsItsPermitUntilTheOperationReturns() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= 8; i++)
        {
            held.add(post(server, toolCall("b-" + i), session, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == 8);
        for (int i = 1; i <= 8; i++)
        {
            assertEmpty202(post(server, cancellation("b-" + i), session, false).get(2, TimeUnit.SECONDS));
        }
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        assertEquals("8 counts operations, not waiters", 0, server.getToolPermits().availablePermits());
        assertEquals(503, post(server, toolCall("b-9"), session, false).get(5, TimeUnit.SECONDS).statusCode());

        probe.release.release(8);
        waitUntil("permits return with the operations",
            () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        for (int i = 1; i <= 8; i++)
        {
            String id = "b-" + i;
            assertTrue(onlyRow(id).isInterrupted());
            waitUntil("background outcome of " + id, () -> onlyRow(id).getBackgroundOutcome() != null);
        }
    }

    // ---------------------------------------------------------------- races, each order forced

    @Test
    public void cancellationBeforeCompletionSuppressesTheResult() throws Exception
    {
        for (boolean sse : new boolean[] { false, true })
        {
            String id = "c-cancel-first-" + sse;
            int expected = probe.entered.get() + 1;
            CompletableFuture<HttpResponse<String>> call = post(server, toolCall(id), session, sse);
            waitUntil("started", () -> probe.entered.get() == expected);
            assertEmpty202(post(server, cancellation(id), session, false).get(2, TimeUnit.SECONDS));
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
            probe.release.release(1);
            waitUntil("background outcome", () -> onlyRow(id).getBackgroundOutcome() != null);
            assertTrue(onlyRow(id).isInterrupted());
            assertEquals("success", onlyRow(id).getBackgroundOutcome().getStatus());
        }
    }

    @Test
    public void cancellationAfterCompletionChangesNothing() throws Exception
    {
        for (boolean sse : new boolean[] { false, true })
        {
            String id = "c-result-first-" + sse;
            probe.release.release(1);
            assertResult(post(server, toolCall(id), session, sse).get(5, TimeUnit.SECONDS), id, sse);
            assertEmpty202(post(server, cancellation(id), session, false).get(2, TimeUnit.SECONDS));
            assertFalse(onlyRow(id).isInterrupted());
        }
    }

    @Test
    public void theUiSignalBeforeCompletionAnswersWithTheSignalInJsonForEveryClient() throws Exception
    {
        for (boolean sse : new boolean[] { false, true })
        {
            String id = "s-signal-first-" + sse;
            int expected = probe.entered.get() + 1;
            CompletableFuture<HttpResponse<String>> call = post(server, toolCall(id), session, sse);
            waitUntil("started", () -> probe.entered.get() == expected);
            assertTrue(server.interruptToolCall(server.getActiveToolCall(), new UserSignal(SignalType.CANCEL, "Stop")));
            HttpResponse<String> response = call.get(5, TimeUnit.SECONDS);
            assertSignal(response, id);
            probe.release.release(1);
            waitUntil("background outcome", () -> onlyRow(id).getBackgroundOutcome() != null);
            assertTrue(onlyRow(id).isInterrupted());
        }
    }

    @Test
    public void theUiSignalAfterCompletionIsRefused() throws Exception
    {
        for (boolean sse : new boolean[] { false, true })
        {
            String id = "s-result-first-" + sse;
            int expected = probe.entered.get() + 1;
            CompletableFuture<HttpResponse<String>> call = post(server, toolCall(id), session, sse);
            waitUntil("started", () -> probe.entered.get() == expected);
            ActiveToolCall active = server.getActiveToolCall();
            probe.release.release(1);
            assertResult(call.get(5, TimeUnit.SECONDS), id, sse);
            assertFalse(server.interruptToolCall(active, new UserSignal(SignalType.CANCEL, "Too late")));
            assertFalse(onlyRow(id).isInterrupted());
        }
    }

    /** Unforced interleavings on top of the two forced orders above: whichever wins, it wins alone. */
    @Test
    public void completionRacingCancellationEndsEachCallExactlyOnce() throws Exception
    {
        for (int k = 1; k <= 40; k++)
        {
            String id = "r-" + k;
            boolean sse = k % 2 == 0;
            int expected = probe.entered.get() + 1;
            CompletableFuture<HttpResponse<String>> call = post(server, toolCall(id), session, sse);
            waitUntil("started " + id, () -> probe.entered.get() == expected);
            CompletableFuture<HttpResponse<String>> cancel = post(server, cancellation(id), session, false);
            probe.release.release(1);
            assertEmpty202(cancel.get(5, TimeUnit.SECONDS));
            HttpResponse<String> response = call.get(5, TimeUnit.SECONDS);
            if (response.statusCode() == 202)
            {
                assertEmpty202(response);
                assertTrue(onlyRow(id).isInterrupted());
            }
            else
            {
                assertResult(response, id, sse);
                assertFalse(onlyRow(id).isInterrupted());
            }
            // The worker of this round must have taken its release and returned before the next round
            // releases again: the semaphore is not fair, and a later worker could take this one's permit.
            waitUntil("worker of " + id + " returned",
                () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        }
    }

    @Test
    public void completionRacingTheUiSignalEndsEachCallExactlyOnce() throws Exception
    {
        for (int k = 1; k <= 40; k++)
        {
            String id = "s-" + k;
            boolean sse = k % 2 == 0;
            int expected = probe.entered.get() + 1;
            CompletableFuture<HttpResponse<String>> call = post(server, toolCall(id), session, sse);
            waitUntil("started " + id, () -> probe.entered.get() == expected);
            ActiveToolCall active = server.getActiveToolCall();
            assertNotNull(active);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<Boolean> won = new AtomicReference<>();
            Thread signal = new Thread(() -> {
                try { won.set(server.interruptToolCall(active, new UserSignal(SignalType.CANCEL, "Stop"))); }
                catch (Throwable e) { failure.set(e); }
            });
            signal.start();
            probe.release.release(1);
            signal.join(5000);
            assertFalse("the signal thread returned", signal.isAlive());
            assertNull(failure.get());
            HttpResponse<String> response = call.get(5, TimeUnit.SECONDS);
            if (won.get())
            {
                assertSignal(response, id);
                assertTrue(onlyRow(id).isInterrupted());
            }
            else
            {
                assertResult(response, id, sse);
                assertFalse(onlyRow(id).isInterrupted());
            }
            waitUntil("worker of " + id + " returned",
                () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        }
    }

    // ---------------------------------------------------------------- early cancellation, DELETE

    @Test
    public void aCallCancelledBeforeItArrivesNeverStarts() throws Exception
    {
        assertEmpty202(post(server, cancellation("d-1"), session, false).get(2, TimeUnit.SECONDS));
        assertEmpty202(post(server, toolCall("d-1"), session, false).get(5, TimeUnit.SECONDS));
        assertEquals("the operation must never start", 0, probe.entered.get());
        assertEquals(McpServer.TOOL_EXECUTION_PERMITS, server.getToolPermits().availablePermits());
        McpCallRecord row = onlyRow("d-1");
        assertTrue(row.isInterrupted());
        assertNull("it never ran, so it has no background outcome", row.getBackgroundOutcome());
        waitUntil("the call is no longer deferred", () -> server.getDeferredHttpCalls().isEmpty());
    }

    @Test
    public void deleteDoesNotEndAnAdmittedCallButRefusesTheSessionAfterwards() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("e-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertEquals(200, send(server, "DELETE", null, session).get(2, TimeUnit.SECONDS).statusCode());
        assertEquals(404, post(server, request("ping", "e-ping"), session, false).get(2, TimeUnit.SECONDS).statusCode());
        assertEquals(404, post(server, cancellation("e-1"), session, false).get(2, TimeUnit.SECONDS).statusCode());
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "e-1", false);
    }

    @Test
    public void aPostThatPassedTheSessionLookupBeforeDeleteFinishes() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked.server, toolCall("e-2"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        assertEquals(200, send(hooked.server, "DELETE", null, hooked.session).get(2, TimeUnit.SECONDS).statusCode());
        hooked.proceed.countDown();
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "e-2", false);
    }

    @Test
    public void aCancellationMadeBeforeDeleteStillStopsAnAdmittedCall() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked.server, toolCall("e-3"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        // The call passed the session lookup; its cancellation and then DELETE arrive before it registers.
        assertEmpty202(post(hooked.server, cancellation("e-3"), hooked.session, false).get(2, TimeUnit.SECONDS));
        assertEquals(200, send(hooked.server, "DELETE", null, hooked.session).get(2, TimeUnit.SECONDS).statusCode());
        hooked.proceed.countDown();
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the cancelled write must not start", 0, probe.entered.get());
    }

    // ---------------------------------------------------------------- stop vs handoff, restart

    @Test
    public void aHandoffRacingTheStopIsRefusedAndNeverStarts() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked.server, toolCall("g-stop-race"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        Thread stopper = new Thread(hooked.server::stop);
        stopper.start();
        waitUntil("the stop closed the listener's calls", () -> hooked.server.getDeferredHttpCalls().isClosed());
        hooked.proceed.countDown();
        stopper.join(5000);
        assertEndedWithoutResultOrDropped(call);
        assertEquals("a refused handoff never runs", 0, probe.entered.get());
        waitUntil("permit back", () -> hooked.server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertTrue(hooked.server.getDeferredHttpCalls().isEmpty());
    }

    @Test
    public void stoppingEndsDeferredExchangesAndARestartCountsTheStillRunningOperations() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        Semaphore oldGate = probe.gate("g-3-");
        Semaphore newGate = probe.gate("g-new-");
        List<CompletableFuture<HttpResponse<String>>> old = new ArrayList<>();
        for (int i = 1; i <= 3; i++)
        {
            old.add(post(server, toolCall("g-3-" + i), session, false));
        }
        waitUntil("3 started", () -> probe.entered.get() == 3);
        server.stop();
        for (CompletableFuture<HttpResponse<String>> call : old)
        {
            assertEndedWithoutResultOrDropped(call);
        }
        assertTrue(server.getDeferredHttpCalls().isEmpty());

        // The three old operations stay latched across the restart: only 5 new ones fit.
        server.start(0, probe);
        String fresh = initialize(server);
        List<CompletableFuture<HttpResponse<String>>> fresh5 = new ArrayList<>();
        for (int i = 1; i <= 5; i++)
        {
            fresh5.add(post(server, toolCall("g-new-" + i), fresh, false));
        }
        waitUntil("5 new started", () -> probe.entered.get() == 8);
        assertEquals("the restarted listener counts the old operations", 503,
            post(server, toolCall("g-new-6"), fresh, false).get(5, TimeUnit.SECONDS).statusCode());
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        // The new listener's five finish first: only the stopped listener's three operations are left.
        newGate.release(5);
        for (int i = 0; i < 5; i++)
        {
            assertEquals(200, fresh5.get(i).get(5, TimeUnit.SECONDS).statusCode());
        }
        waitUntil("the five new permits back", () -> server.getToolPermits().availablePermits() == 5);
        assertFalse("the stopped listener's operations still hold their execution leases",
            drained.await(300, TimeUnit.MILLISECONDS));
        oldGate.release(3);
        waitUntil("permits back", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertTrue("every lease of the stopped and the new listener came back", drained.await(5, TimeUnit.SECONDS));
    }

    // ---------------------------------------------------------------- recovery with a real lifetime

    @Test
    public void theDrainWaitsForTheDeferredDeliveryNotOnlyForTheOperation() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        CountDownLatch gate = new CountDownLatch(1);
        McpServer gated = start(new McpServer() {
            @Override public void deliverLater(ActiveToolCall call)
            {
                new Thread(() -> { await(gate); super.deliverLater(call); }).start();
            }
        }, probe);
        String gatedSession = initialize(gated);
        CompletableFuture<HttpResponse<String>> call = post(gated, toolCall("f-1"), gatedSession, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertTrue(gated.interruptToolCall(gated.getActiveToolCall(), new UserSignal(SignalType.BACKGROUND, "Return")));
        probe.release.release(1);
        probe.awaitWorkersGone();

        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        try
        {
            assertFalse("the worker is gone; only the held delivery keeps the drain waiting",
                drained.await(300, TimeUnit.MILLISECONDS));
            HttpResponse<String> refused = post(gated, toolCall("f-2"), gatedSession, false).get(5, TimeUnit.SECONDS);
            assertEquals(200, refused.statusCode());
            assertTrue(refused.body(), refused.body().contains("shutting down"));
            assertEquals(1, probe.entered.get());
        }
        finally
        {
            gate.countDown();
        }
        assertSignal(call.get(5, TimeUnit.SECONDS), "f-1");
        assertTrue("the drain completes once the delivery lease is back", drained.await(5, TimeUnit.SECONDS));
        assertEquals(McpServer.TOOL_EXECUTION_PERMITS, gated.getToolPermits().availablePermits());
    }

    @Test
    public void aClientThatDisconnectsGivesBackThePermitAndBothLeases() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        String body = toolCall("g-1");
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.boundPort()))
        {
            // An abortive close (RST), not a FIN: the server's write must really fail.
            socket.setSoLinger(true, 0);
            OutputStream out = socket.getOutputStream();
            out.write(("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                + "Accept: application/json, text/event-stream\r\nMcp-Session-Id: " + session + "\r\nContent-Length: "
                + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
            out.flush();
            waitUntil("started", () -> probe.entered.get() == 1);
        }
        Thread.sleep(200);
        probe.release.release(1);
        assertRecovered(server, lifetime, "g-1");
    }

    @Test
    public void aDeadlineEndsTheWaitWithAnErrorButTheOperationKeepsItsPermitAndLease() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        McpServer quick = new McpServer();
        quick.deferredResponseDeadlineMs = 400;
        start(quick, probe);
        String quickSession = initialize(quick);
        HttpResponse<String> response = post(quick, toolCall("g-2"), quickSession, false).get(5, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("g-2", envelope.get("id").getAsString());
        assertTrue(envelope.getAsJsonObject("result").get("isError").getAsBoolean());
        assertTrue(response.body(), response.body().contains("did not finish within"));
        assertTrue(response.body(), response.body().contains("get_mcp_history"));
        assertEquals("the operation still runs", McpServer.TOOL_EXECUTION_PERMITS - 1,
            quick.getToolPermits().availablePermits());
        waitUntil("the deadline response was delivered", () -> quick.getDeferredHttpCalls().isEmpty());
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertFalse("the operation still holds its execution lease", drained.await(300, TimeUnit.MILLISECONDS));
        probe.release.release(1);
        assertTrue("the drain completes when the operation returns", drained.await(5, TimeUnit.SECONDS));
        waitUntil("permit back", () -> quick.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertTrue(onlyRow("g-2").isInterrupted());
        waitUntil("the late result on the same row", () -> onlyRow("g-2").getBackgroundOutcome() != null);
        assertEquals("success", onlyRow("g-2").getBackgroundOutcome().getStatus());
    }

    @Test
    public void aCallWhoseDeadlineCannotBeInstalledNeverStarts() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        AtomicInteger attempts = new AtomicInteger();
        McpServer noTimer = new McpServer() {
            @Override public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
            {
                attempts.incrementAndGet();
                throw new java.util.concurrent.RejectedExecutionException("no timer for the test");
            }
        };
        start(noTimer, probe);
        String noTimerSession = initialize(noTimer);
        HttpResponse<String> response = post(noTimer, toolCall("g-5"), noTimerSession, false).get(5, TimeUnit.SECONDS);
        assertEquals(1, attempts.get());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("g-5", envelope.get("id").getAsString());
        assertEquals(-32603, envelope.getAsJsonObject("error").get("code").getAsInt());
        assertEquals("without a deadline the operation must not start", 0, probe.entered.get());
        assertRecovered(noTimer, lifetime, "g-5");
    }

    @Test
    public void aFailureWhoseMessageCannotBeReadStillAnswersTheRequestAndReturnsEverything() throws Exception
    {
        // Reading the failure (its message, its log line) must not be what decides who owns the exchange.
        assertFailedHandoff(r -> {
            throw new IllegalStateException() {
                private static final long serialVersionUID = 1L;

                @Override public String getMessage()
                {
                    throw new IllegalStateException("the message cannot be read either");
                }
            };
        }, "g-4c");
    }

    @Test
    public void aUiSignalDuringPublicationStillStartsTheOperationItPromisesToContinue() throws Exception
    {
        // The signal tells the client the operation goes on in the background: it must then really run.
        McpServer signalled = new McpServer() {
            @Override public void publishActiveToolCall(ActiveToolCall call)
            {
                super.publishActiveToolCall(call);
                interruptToolCall(call, new UserSignal(SignalType.BACKGROUND, "Return"));
            }
        };
        start(signalled, probe);
        String signalledSession = initialize(signalled);
        HttpResponse<String> response = post(signalled, toolCall("s-published"), signalledSession, false)
            .get(5, TimeUnit.SECONDS);
        assertSignal(response, "s-published");
        waitUntil("the operation runs", () -> probe.entered.get() == 1);
        probe.release.release(1);
        waitUntil("background outcome", () -> onlyRow("s-published").getBackgroundOutcome() != null);
        assertTrue(onlyRow("s-published").isInterrupted());
        assertEquals("success", onlyRow("s-published").getBackgroundOutcome().getStatus());
        waitUntil("permit back",
            () -> signalled.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
    }

    @Test
    public void aWorkerThatCannotBeCreatedAnswersWithTheRequestIdAndReturnsEverything() throws Exception
    {
        assertFailedHandoff(r -> { throw new IllegalStateException("no thread for the test"); }, "g-4a");
    }

    @Test
    public void aWorkerThatCannotBeStartedAnswersWithTheRequestIdAndReturnsEverything() throws Exception
    {
        assertFailedHandoff(r -> new Thread(r) {
            @Override public synchronized void start()
            {
                throw new IllegalStateException("the thread does not start for the test");
            }
        }, "g-4b");
    }

    @Test
    public void aWorkerThatThrowsAnExceptionAnswersAndReturnsEverything() throws Exception
    {
        assertThrowingWorker(new IllegalStateException("tool failed for the test"), "g-6");
    }

    @Test
    public void aWorkerThatThrowsAnErrorStillAnswersAndReturnsEverything() throws Exception
    {
        assertThrowingWorker(new AssertionError("tool broke for the test"), "g-7");
    }

    // ---------------------------------------------------------------- the JDK close path

    @Test
    public void aCancelledExchangeDoesNotHoldUpTheListenerStop() throws Exception
    {
        // The control: an ordinary exchange on this JVM. Where even it makes stop(1) wait (JDK 17 does, always),
        // stop timing cannot tell the two close paths apart, and only the wire assertions below apply.
        long control = stopTimeAfterAnOrdinaryExchange();
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("h-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertEmpty202(post(server, cancellation("h-1"), session, false).get(2, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        long started = System.nanoTime();
        server.stop();
        long elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
        Assume.assumeTrue("stop(1) waits " + control + " ms even after an ordinary exchange on this JVM", control < 800);
        // HttpServer.stop(1) waits up to a second for exchanges it still counts as open.
        assertTrue("stop waited " + elapsed + " ms (ordinary: " + control + " ms): the cancelled exchange is still "
            + "counted as open", elapsed < 800);
    }

    private long stopTimeAfterAnOrdinaryExchange() throws Exception
    {
        Probe ordinary = new Probe();
        McpServer control = start(new McpServer(), ordinary);
        String controlSession = initialize(control);
        ordinary.release.release(1);
        assertEquals(200, post(control, toolCall("h-0"), controlSession, false).get(5, TimeUnit.SECONDS).statusCode());
        long started = System.nanoTime();
        control.stop();
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    // ---------------------------------------------------------------- shared assertions

    private void assertFailedHandoff(java.util.concurrent.ThreadFactory threads, String id) throws Exception
    {
        HeadlessLifetime lifetime = headless();
        McpServer broken = new McpServer();
        broken.toolWorkerThreads = threads;
        start(broken, probe);
        String brokenSession = initialize(broken);
        HttpResponse<String> response = post(broken, toolCall(id), brokenSession, false).get(5, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("the error answers its request", id, envelope.get("id").getAsString());
        assertEquals(-32603, envelope.getAsJsonObject("error").get("code").getAsInt());
        assertEquals(0, probe.entered.get());
        assertRecovered(broken, lifetime, id);
    }

    private void assertThrowingWorker(Throwable failure, String id) throws Exception
    {
        HeadlessLifetime lifetime = headless();
        probe.failWith.set(failure);
        probe.release.release(1);
        HttpResponse<String> response = post(server, toolCall(id), session, false).get(5, TimeUnit.SECONDS);
        assertEquals(response.body(), 200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("the error answers its request", id, envelope.get("id").getAsString());
        assertEquals(-32603, envelope.getAsJsonObject("error").get("code").getAsInt());
        assertRecovered(server, lifetime, id);
    }

    /** Permit, call registry and both leases are back, and the call has exactly one history row. */
    private void assertRecovered(McpServer target, HeadlessLifetime lifetime, String id) throws Exception
    {
        waitUntil("permit back", () -> target.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        waitUntil("call no longer deferred", () -> target.getDeferredHttpCalls().isEmpty());
        waitUntil("call no longer registered for cancellation", () -> target.registeredCallCount() == 0);
        probe.awaitWorkersGone();
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertTrue("every lease of the call came back", drained.await(5, TimeUnit.SECONDS));
        onlyRow(id);
    }

    private static void assertEmpty202(HttpResponse<String> response)
    {
        assertEquals("expected an empty 202, got: " + response.body(), 202, response.statusCode());
        assertTrue("no JSON-RPC message: " + response.body(), response.body().isEmpty());
    }

    /** The listener is going away: an empty 202 or, when the socket closed first, a dropped connection. */
    private static void assertEndedWithoutResultOrDropped(CompletableFuture<HttpResponse<String>> call) throws Exception
    {
        try
        {
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        catch (ExecutionException e)
        {
            assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof IOException);
        }
        catch (TimeoutException e)
        {
            throw new AssertionError("the exchange was neither answered nor closed", e);
        }
    }

    private static void assertRpcResult(HttpResponse<String> response, String id)
    {
        assertEquals(response.body(), 200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(id, envelope.get("id").getAsString());
        assertTrue(response.body(), envelope.has("result"));
    }

    private static void assertSignal(HttpResponse<String> response, String id)
    {
        assertEquals(200, response.statusCode());
        // The immediate signal response stays plain JSON, also for an SSE client.
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(null));
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(id, envelope.get("id").getAsString());
        assertTrue(envelope.getAsJsonObject("result").get("isError").getAsBoolean());
        assertTrue(response.body(), response.body().contains("USER SIGNAL"));
    }

    private static void assertResult(HttpResponse<String> response, String id, boolean sse)
    {
        assertEquals(response.body(), 200, response.statusCode());
        String body = response.body();
        if (sse)
        {
            assertEquals("text/event-stream", response.headers().firstValue("Content-Type").orElse(null));
            assertTrue(body, body.startsWith("event: message\nid: "));
            body = body.substring(body.indexOf("data: ") + "data: ".length()).trim();
        }
        else
        {
            assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(null));
        }
        JsonObject envelope = JsonParser.parseString(body).getAsJsonObject();
        assertEquals(id, envelope.get("id").getAsString());
        assertTrue(envelope.has("result"));
        assertFalse(body.contains("USER SIGNAL"));
    }

    // ---------------------------------------------------------------- harness

    /** A dispatcher whose tool calls wait for {@link #release}; everything else is the real one. */
    private static final class Probe extends McpProtocolHandler
    {
        final Semaphore release = new Semaphore(0);
        final AtomicInteger entered = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        final AtomicReference<Throwable> failWith = new AtomicReference<>();
        final List<Thread> workers = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final java.util.Map<String, Semaphore> gates = new java.util.concurrent.ConcurrentHashMap<>();

        /** A gate of its own for the calls whose id starts with this prefix; the others use {@link #release}. */
        Semaphore gate(String idPrefix)
        {
            return gates.computeIfAbsent(idPrefix, prefix -> new Semaphore(0));
        }

        private Semaphore gateOf(Object id)
        {
            String text = String.valueOf(id);
            return gates.entrySet().stream().filter(e -> text.startsWith(e.getKey())).map(java.util.Map.Entry::getValue)
                .findFirst().orElse(release);
        }

        @Override
        public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
            ClientCapabilities sessionCapabilities, Consumer<String> completion, HeadlessLifetime.Lease execution)
        {
            if (request == null || !"tools/call".equals(request.getMethod()))
            {
                return super.processRequest(requestBody, request, startNanos, sessionCapabilities, completion, execution);
            }
            workers.add(Thread.currentThread());
            entered.incrementAndGet();
            try
            {
                if (!gateOf(request.getId()).tryAcquire(30, TimeUnit.SECONDS))
                {
                    throw new AssertionError("the test never released the operation");
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            Throwable failure = failWith.getAndSet(null);
            if (failure instanceof RuntimeException runtime)
            {
                throw runtime;
            }
            if (failure instanceof Error error)
            {
                throw error;
            }
            JsonObject result = new JsonObject();
            JsonObject text = new JsonObject();
            text.addProperty("type", "text");
            text.addProperty("text", "done");
            com.google.gson.JsonArray content = new com.google.gson.JsonArray();
            content.add(text);
            result.add("content", content);
            JsonObject envelope = new JsonObject();
            envelope.addProperty("jsonrpc", "2.0");
            envelope.addProperty("id", String.valueOf(request.getId()));
            envelope.add("result", result);
            String response = envelope.toString();
            if (completion != null)
            {
                completion.accept(response);
            }
            finished.incrementAndGet();
            return response;
        }

        /** Waits until every worker that entered has left - its finally and its delivery included. */
        void awaitWorkersGone() throws InterruptedException
        {
            for (Thread worker : workers)
            {
                worker.join(5000);
                assertFalse("worker " + worker.getName() + " did not end", worker.isAlive());
            }
        }
    }

    /** A server whose registration step waits for the test: the window between session lookup and registry. */
    private final class Hooked
    {
        final CountDownLatch atRegistration = new CountDownLatch(1);
        final CountDownLatch proceed = new CountDownLatch(1);
        McpServer server;
        String session;
    }

    private Hooked hookedServer() throws Exception
    {
        Hooked hooked = new Hooked();
        hooked.server = start(new McpServer() {
            @Override public boolean registerToolCall(Object owner, ActiveToolCall call)
            {
                hooked.atRegistration.countDown();
                await(hooked.proceed);
                return super.registerToolCall(owner, call);
            }
        }, probe);
        hooked.session = initialize(hooked.server);
        return hooked;
    }

    /** Installs a mocked Activator that carries a headless lifetime, and restores the real one. */
    private static final class ActivatorSwap implements AutoCloseable
    {
        private final Field plugin = Activator.class.getDeclaredField("plugin");
        private final Object saved;

        ActivatorSwap(HeadlessLifetime lifetime) throws Exception
        {
            plugin.setAccessible(true);
            saved = plugin.get(null);
            Activator activator = mock(Activator.class);
            when(activator.getHeadlessLifetime()).thenReturn(lifetime);
            when(activator.getPreferenceStore()).thenReturn(new PreferenceStore());
            plugin.set(null, activator);
        }

        @Override
        public void close() throws Exception
        {
            plugin.set(null, saved);
        }
    }

    private HeadlessLifetime headless() throws Exception
    {
        HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { });
        swap = new ActivatorSwap(lifetime);
        return lifetime;
    }

    private McpServer start(McpServer target, Probe dispatcher) throws IOException
    {
        target.start(0, dispatcher);
        servers.add(target);
        if (!probes.contains(dispatcher))
        {
            probes.add(dispatcher);
        }
        return target;
    }

    private String initialize(McpServer target) throws Exception
    {
        HttpResponse<String> response = post(target, request("initialize", "init",
            "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}"),
            null, false).get(5, TimeUnit.SECONDS);
        assertEquals(response.body(), 200, response.statusCode());
        return response.headers().firstValue("Mcp-Session-Id").orElseThrow();
    }

    private CompletableFuture<HttpResponse<String>> post(McpServer target, String body, String sessionId, boolean sse)
    {
        return send(target, "POST", body, sessionId, sse);
    }

    private CompletableFuture<HttpResponse<String>> send(McpServer target, String method, String body, String sessionId)
    {
        return send(target, method, body, sessionId, false);
    }

    private CompletableFuture<HttpResponse<String>> send(McpServer target, String method, String body,
        String sessionId, boolean sse)
    {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.boundPort() + "/mcp"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .header("Accept", sse ? "application/json, text/event-stream" : "application/json")
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (sessionId != null)
        {
            builder.header("Mcp-Session-Id", sessionId);
        }
        return client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String toolCall(String id)
    {
        return request("tools/call", id, "{\"name\":\"probe\",\"arguments\":{}}");
    }

    private static String cancellation(String id)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":\"" + id
            + "\",\"reason\":\"test\"}}";
    }

    private static String request(String method, String id)
    {
        return request(method, id, "{}");
    }

    private static String request(String method, String id, String params)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"method\":\"" + method + "\",\"params\":" + params + "}";
    }

    /** The single history row of the call with this id. */
    private McpCallRecord onlyRow(String id)
    {
        String marker = "\"id\":\"" + id + "\"";
        List<McpCallRecord> rows = history.snapshot().stream()
            .filter(row -> row.getRequestJson() != null && row.getRequestJson().contains(marker)
                && row.getRequestJson().contains("tools/call"))
            .toList();
        assertEquals("history rows of " + id, 1, rows.size());
        return rows.get(0);
    }

    private static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                fail("timed out waiting: " + what);
            }
            Thread.sleep(10);
        }
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            if (!latch.await(10, TimeUnit.SECONDS))
            {
                throw new AssertionError("latch not released");
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
