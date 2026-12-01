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
import static com.ditrix.edt.mcp.server.Poller.waitUntil;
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

    /** How many operations run at once, and how many more calls may wait for a slot. */
    private static final int PERMITS = McpServer.TOOL_EXECUTION_PERMITS;

    private static final int WAITING = McpServer.TOOL_QUEUE_LIMIT;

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
                assertFalse("worker " + worker.getName() + " did not end", worker.isAlive());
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
    public void controlRequestsAreServedWhileEightToolsRunAndFortyTwoMoreWait() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= PERMITS; i++)
        {
            held.add(post(server, toolCall("a-" + i), session, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);

        // The burst and the control volley go out together: 42 calls fill the queue while the controls pass.
        List<CompletableFuture<HttpResponse<String>>> burst = new ArrayList<>();
        List<CompletableFuture<HttpResponse<String>>> cancels = new ArrayList<>();
        CompletableFuture<HttpResponse<String>> ping = null;
        CompletableFuture<HttpResponse<String>> list = null;
        CompletableFuture<HttpResponse<String>> realCancel = null;
        long started = System.nanoTime();
        for (int i = PERMITS + 1; i <= PERMITS + WAITING; i++)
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

        // All 42 wait: none got a 503, none reached the tool.
        waitUntil("the queue is full", () -> server.getToolPermits().queued() == McpServer.TOOL_QUEUE_LIMIT);
        for (CompletableFuture<HttpResponse<String>> waiting : burst)
        {
            assertFalse("a queued call waits", waiting.isDone());
        }
        // The 51st finds the queue full: a tool result, at once, that says it was not started.
        HttpResponse<String> overflow = post(server, toolCall("a-51"), session, false).get(PROMPT.toMillis(),
            TimeUnit.MILLISECONDS);
        assertNotStarted(overflow, "a-51", "already waiting");
        assertEquals("a refused or queued call never reaches the tool", PERMITS, probe.entered.get());
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        for (int i = 1; i < 8; i++)
        {
            assertFalse("the other latched calls still run", held.get(i).isDone());
        }

        // As the operations return, the queued calls take their permits and run.
        probe.release.release(200);
        for (int i = 1; i < 8; i++)
        {
            assertResult(held.get(i).get(5, TimeUnit.SECONDS), "a-" + (i + 1), false);
        }
        for (int i = 0; i < burst.size(); i++)
        {
            assertResult(burst.get(i).get(10, TimeUnit.SECONDS), "a-" + (i + 9), false);
        }
        assertEquals(PERMITS + WAITING, probe.entered.get());
        assertFalse("the call refused at the full queue never ran", probe.order.contains("a-51"));
        waitUntil("permits recover", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertEquals(0, server.getToolPermits().queued());
    }

    @Test
    public void aQueuedCallStartsWhenAPermitFreesInArrivalOrder() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= PERMITS; i++)
        {
            held.add(post(server, toolCall("q-" + i), session, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        List<CompletableFuture<HttpResponse<String>>> waiting = new ArrayList<>();
        for (int i = 9; i <= 11; i++)
        {
            waiting.add(post(server, toolCall("q-" + i), session, false));
            int queued = i - 8;
            waitUntil("q-" + i + " queued", () -> server.getToolPermits().queued() == queued);
        }
        Thread.sleep(200);
        assertEquals("nothing starts without a permit", PERMITS, probe.entered.get());

        // One operation at a time: each frees exactly one permit, which starts exactly the next waiting call.
        for (int i = 9; i <= 11; i++)
        {
            int started = i;
            probe.release.release(1);
            waitUntil("the next waiting call starts", () -> probe.entered.get() == started);
            assertEquals("first in, first started", "q-" + i, probe.order.get(started - 1));
        }

        probe.release.release(200);
        for (int i = 0; i < 3; i++)
        {
            assertResult(waiting.get(i).get(5, TimeUnit.SECONDS), "q-" + (i + 9), false);
        }
        waitUntil("permits recover", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
    }

    @Test
    public void aQueuedCallThatIsCancelledNeverStarts() throws Exception
    {
        for (int i = 1; i <= PERMITS; i++)
        {
            post(server, toolCall("c-" + i), session, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        CompletableFuture<HttpResponse<String>> queued = post(server, toolCall("c-9"), session, false);
        waitUntil("c-9 queued", () -> server.getToolPermits().queued() == 1);

        assertEmpty202(post(server, cancellation("c-9"), session, false).get(2, TimeUnit.SECONDS));
        assertEmpty202(queued.get(2, TimeUnit.SECONDS));
        waitUntil("it left the queue", () -> server.getToolPermits().queued() == 0);

        probe.release.release(200);
        waitUntil("permits recover", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertFalse("a cancelled queued call never runs", probe.order.contains("c-9"));
        assertTrue(onlyRow("c-9").isInterrupted());
        assertEquals(PERMITS, probe.entered.get());
    }

    @Test
    public void aCallCancelledBeforeItQueuesHoldsNoPlaceInTheQueue() throws Exception
    {
        // The cancellation lands after registration and before the call takes its place in the queue, and its
        // delivery (with the cleanup that looks for the call in the queue) completes before the call queues.
        McpServer racing = new McpServer() {
            @Override public void deliverLater(ActiveToolCall call)
            {
                call.deliver();
            }

            @Override public boolean registerToolCall(Object session, ActiveToolCall call)
            {
                boolean registered = super.registerToolCall(session, call);
                if (registered && "e-9".equals(String.valueOf(call.getRequestId())))
                {
                    cancelToolCall(session, call.getRequestId());
                }
                return registered;
            }
        };
        start(racing, probe);
        String racingSession = initialize(racing);
        for (int i = 1; i <= PERMITS; i++)
        {
            post(racing, toolCall("e-" + i), racingSession, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        int timers = racing.scheduledTimers(); // the 570 s deadlines of the 8 running calls

        assertEmpty202(post(racing, toolCall("e-9"), racingSession, false).get(2, TimeUnit.SECONDS));
        // The empty 202 went out from inside the registration; give the start its admission step, then look.
        Thread.sleep(300);
        assertEquals("no dead call keeps a place in the queue", 0, racing.getToolPermits().queued());
        assertEquals("nor a 30 s wait timer that would keep the call and its request body", timers,
            racing.scheduledTimers());
        assertEquals("nor does the endpoint keep tracking it: only the 8 running calls", 8,
            racing.getDeferredHttpCalls().size());

        probe.release.release(200);
        waitUntil("permits recover", () -> racing.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertFalse(probe.order.contains("e-9"));
    }

    @Test
    public void aCallEndedWhileItsWaitTimerIsInstalledLeavesNoTimer() throws Exception
    {
        // The call is cancelled - and its cleanup done - while its 30 s wait timer is being installed: the cleanup
        // finds no timer to cancel yet. The timer must not survive, holding the call and its request body.
        AtomicReference<String> sessionOfCalls = new AtomicReference<>();
        McpServer racing = new McpServer() {
            @Override public void deliverLater(ActiveToolCall call)
            {
                call.deliver();
            }

            @Override public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
            {
                ScheduledFuture<?> timer = super.scheduleDeadline(task, delayMillis);
                if (delayMillis == getToolQueueWaitMs())
                {
                    cancelToolCall(sessionOfCalls.get(), "f-9");
                }
                return timer;
            }
        };
        start(racing, probe);
        String racingSession = initialize(racing);
        sessionOfCalls.set(racingSession);
        for (int i = 1; i <= PERMITS; i++)
        {
            post(racing, toolCall("f-" + i), racingSession, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        int timers = racing.scheduledTimers(); // the 570 s deadlines of the 8 running calls

        assertEmpty202(post(racing, toolCall("f-9"), racingSession, false).get(2, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertEquals(0, racing.getToolPermits().queued());
        assertEquals("the wait timer of the ended call is gone", timers, racing.scheduledTimers());

        probe.release.release(200);
        waitUntil("permits recover", () -> racing.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertFalse(probe.order.contains("f-9"));
    }

    @Test
    public void aCallLaunchedWhileItsWaitTimerIsInstalledLeavesNoTimer() throws Exception
    {
        // A permit frees - and the waiting call is launched - while its 30 s wait timer is being installed: the
        // launch finds no timer to cancel yet. The timer must not survive, holding the call and its request body.
        McpServer racing = new McpServer() {
            @Override public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
            {
                ScheduledFuture<?> timer = super.scheduleDeadline(task, delayMillis);
                if (delayMillis == getToolQueueWaitMs())
                {
                    probe.gate("h-1").release(1);
                    awaitQuietly(() -> probe.entered.get() == PERMITS + 1);
                }
                return timer;
            }
        };
        start(racing, probe);
        String racingSession = initialize(racing);
        probe.gate("h-1");
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= PERMITS; i++)
        {
            held.add(post(racing, toolCall("h-" + i), racingSession, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        int timers = racing.scheduledTimers(); // the 570 s deadlines of the 8 running calls

        CompletableFuture<HttpResponse<String>> ninth = post(racing, toolCall("h-9"), racingSession, false);
        waitUntil("the 9th call was launched", () -> probe.entered.get() == PERMITS + 1);
        assertResult(held.get(0).get(5, TimeUnit.SECONDS), "h-1", false);
        // One deadline went with the first call and one came with the 9th; its wait timer must be gone.
        waitUntil("no timer is left for the launched call", () -> racing.scheduledTimers() == timers);

        probe.release.release(200);
        assertResult(ninth.get(5, TimeUnit.SECONDS), "h-9", false);
    }

    @Test
    public void aQueuedCallWhoseWaitTimerCannotBeInstalledIsAnsweredNotStartedAtOnce() throws Exception
    {
        McpServer noWaitTimer = new McpServer() {
            @Override public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
            {
                if (delayMillis == getToolQueueWaitMs())
                {
                    throw new java.util.concurrent.RejectedExecutionException("no timer for the test");
                }
                return super.scheduleDeadline(task, delayMillis);
            }
        };
        start(noWaitTimer, probe);
        String noTimerSession = initialize(noWaitTimer);
        for (int i = 1; i <= PERMITS; i++)
        {
            post(noWaitTimer, toolCall("j-" + i), noTimerSession, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        int timers = noWaitTimer.scheduledTimers();

        // Without its timer the call could wait for good: it is given up at once instead, not left in the queue.
        assertNotStarted(post(noWaitTimer, toolCall("j-9"), noTimerSession, false).get(5, TimeUnit.SECONDS), "j-9",
            "it waited");
        assertEquals(0, noWaitTimer.getToolPermits().queued());
        waitUntil("its deadline went with its outcome", () -> noWaitTimer.scheduledTimers() == timers);
        assertEquals(PERMITS, probe.entered.get());
    }

    @Test
    public void aCancellationThatIsNotJsonRpc2CancelsNothingAndLeavesNoMark() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("v-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        List<HttpResponse<String>> answers = new ArrayList<>();
        for (String version : new String[] { "\"jsonrpc\":\"1.0\",", "" })
        {
            for (String id : new String[] { "v-1", "v-unknown" })
            {
                answers.add(post(server, "{" + version + "\"method\":\"notifications/cancelled\","
                    + "\"params\":{\"requestId\":\"" + id + "\"}}", session, false).get(5, TimeUnit.SECONDS));
            }
        }
        Thread.sleep(300);
        assertFalse("a message that is not JSON-RPC 2.0 cancels nothing, as on IPC and stdio", call.isDone());
        assertEquals("and no cancellation is remembered for a later call", 0, server.cancellationMarkCount());
        for (HttpResponse<String> answer : answers)
        {
            assertTrue("it is answered as the invalid request it is: " + answer.statusCode() + " " + answer.body(),
                answer.body().contains("-32600"));
        }
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "v-1", false);
    }

    @Test
    public void aFailureAfterTheOperationBeganNeverClaimsItDidNotRun() throws Exception
    {
        // The operation did its work and then failed without a message of its own.
        probe.failWith.set(new AssertionError());
        probe.release.release(1);
        HttpResponse<String> answer = post(server, toolCall("w-1"), session, false).get(5, TimeUnit.SECONDS);
        assertEquals(1, probe.entered.get());
        assertFalse("a failure after the dispatch must not invite repeating a write: " + answer.body(),
            answer.body().contains("did not run"));
        assertTrue(answer.body(), answer.body().contains("outcome may be unknown"));
        assertTrue(answer.body(), answer.body().contains("Inspect EDT before retrying"));
    }

    @Test
    public void onlyAJsonRpc2NotificationCancels() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("y-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        // The version as a number, not the string "2.0".
        HttpResponse<String> numeric = post(server, "{\"jsonrpc\":2.0,\"method\":\"notifications/cancelled\","
            + "\"params\":{\"requestId\":\"y-1\"}}", session, false).get(5, TimeUnit.SECONDS);
        // A request, not a notification: it carries an id.
        HttpResponse<String> request = post(server, "{\"jsonrpc\":\"2.0\",\"id\":77,\"method\":\"notifications/cancelled\","
            + "\"params\":{\"requestId\":\"y-1\"}}", session, false).get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        assertFalse("neither message is a JSON-RPC 2.0 notification: nothing is cancelled", call.isDone());
        assertEquals("and no cancellation is remembered", 0, server.cancellationMarkCount());
        assertTrue("answered as an invalid request: " + numeric.body(), numeric.body().contains("-32600"));
        assertTrue("answered under its id, as the unknown method it is: " + request.body(),
            request.body().contains("\"id\":77") && request.body().contains("\"error\""));
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "y-1", false);
    }

    @Test
    public void aToolCallThatIsNotJsonRpc2IsRefusedByTheDispatcherAndTakesNoSlot() throws Exception
    {
        AtomicInteger handedOver = new AtomicInteger();
        McpServer counting = start(new McpServer() {
            @Override public boolean registerToolCall(Object owner, ActiveToolCall call)
            {
                handedOver.incrementAndGet();
                return super.registerToolCall(owner, call);
            }
        }, probe);
        String countingSession = initialize(counting);
        probe.release.release(1);
        HttpResponse<String> answer = post(counting, "{\"jsonrpc\":\"1.0\",\"id\":\"z-1\",\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"probe\",\"arguments\":{}}}", countingSession, false).get(5, TimeUnit.SECONDS);
        assertEquals("it is not handed over as a tool call: no slot, no queue, no deferred exchange", 0, handedOver.get());
        assertTrue("refused as the invalid request it is: " + answer.body(), answer.body().contains("-32600"));
        assertEquals("the tool never ran", 0, probe.entered.get());
        assertEquals(PERMITS, counting.getToolPermits().availablePermits());
    }

    @Test
    public void deleteOnOneEndpointDoesNotEndTheWaitingCallsOfAnotherEndpointsSession() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= PERMITS; i++)
        {
            held.add(post(server, toolCall("m-" + i), session, false));
        }
        waitUntil("all operations started", () -> probe.entered.get() == PERMITS);
        CompletableFuture<HttpResponse<String>> waiting = post(server, toolCall("m-9"), session, false);
        waitUntil("the next call waits", () -> server.getToolPermits().queued() == 1);

        // The plain-text endpoint keeps its own sessions: this id is not one of them, so it closes nothing.
        HttpRequest foreign = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + server.boundPort() + "/mcp/plaintext"))
            .header("Mcp-Session-Id", session).DELETE().build();
        assertEquals(200, client.send(foreign, HttpResponse.BodyHandlers.ofString()).statusCode());
        Thread.sleep(300);
        assertEquals("a DELETE that closed no session ends no call", 1, server.getToolPermits().queued());
        assertFalse(waiting.isDone());

        assertEquals(200, send(server, "DELETE", null, session).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(waiting.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aFailureAfterTheHandoffIsNotAnsweredOnTheExchangeTheCallOwns() throws Exception
    {
        CountDownLatch atRegistration = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean sweepFails = new java.util.concurrent.atomic.AtomicBoolean();
        McpServer failing = start(new McpServer() {
            @Override public boolean registerToolCall(Object owner, ActiveToolCall call)
            {
                if ("q-9".equals(String.valueOf(call.getRequestId())))
                {
                    atRegistration.countDown();
                    await(proceed);
                }
                return super.registerToolCall(owner, call);
            }

            @Override public void endQueuedCallsOf(Object closed)
            {
                if (sweepFails.get())
                {
                    throw new IllegalStateException("the sweep fails for the test");
                }
                super.endQueuedCallsOf(closed);
            }
        }, probe);
        String failingSession = initialize(failing);
        probe.gate("q-1");
        for (int i = 1; i <= PERMITS; i++)
        {
            post(failing, toolCall("q-" + i), failingSession, false);
        }
        waitUntil("all operations started", () -> probe.entered.get() == PERMITS);
        CompletableFuture<HttpResponse<String>> ninth = post(failing, toolCall("q-9"), failingSession, false);
        await(atRegistration);
        assertEquals(200, send(failing, "DELETE", null, failingSession).get(5, TimeUnit.SECONDS).statusCode());
        sweepFails.set(true);
        proceed.countDown();
        waitUntil("the call was handed over", () -> ninth.isDone() || failing.getToolPermits().queued() == 1);

        // The call owns its exchange now: what fails on the handler's thread afterwards is not answered on it.
        assertFalse("the handler wrote on an exchange it had handed over",
            Poller.sees(ninth::isDone, 500));
        probe.gate("q-1").release(1);
        // The other running calls share this gate with the 9th: let them all through.
        probe.release.release(PERMITS);
        assertResult(ninth.get(5, TimeUnit.SECONDS), "q-9", false);
    }

    // ---------------------------------------------------------------- list_projects has slots of its own

    @Test
    public void listProjectsIsAnsweredWhileEveryExecutionSlotIsTaken() throws Exception
    {
        for (int i = 1; i <= PERMITS; i++)
        {
            post(server, toolCall("n-" + i), session, false);
        }
        waitUntil("all operations started", () -> probe.entered.get() == PERMITS);
        CompletableFuture<HttpResponse<String>> ordinary = post(server, toolCall("n-9"), session, false);
        waitUntil("an ordinary call waits for a slot", () -> server.getToolPermits().queued() == 1);

        // The Multi-EDT proxy asks a busy EDT for its projects to route to it at all: that must not wait in
        // the queue of the operations it is busy with.
        probe.gate("lp-").release(1);
        CompletableFuture<HttpResponse<String>> listing = post(server, listProjects("lp-1"), session, false);
        assertTrue("list_projects must be answered while the 8 operations still run",
            Poller.sees(listing::isDone, 3000));
        assertResult(listing.get(), "lp-1", false);
        assertFalse("the ordinary call still waits", ordinary.isDone());
        assertEquals(1, server.getToolPermits().queued());
        assertEquals("it took none of the execution slots", PERMITS + 1, probe.entered.get());
    }

    @Test
    public void listProjectsCallsBeyondTheirSlotsWaitInOrderAndOnePastTheirQueueIsNotStarted() throws Exception
    {
        var lane = server.admissionFor(com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool.NAME);
        Semaphore gate = probe.gate("lp-");
        List<CompletableFuture<HttpResponse<String>>> listings = new ArrayList<>();
        for (int i = 1; i <= McpServer.LIST_PROJECTS_PERMITS; i++)
        {
            listings.add(post(server, listProjects("lp-run-" + i), session, false));
        }
        waitUntil("the lane's slots are taken", () -> probe.entered.get() == McpServer.LIST_PROJECTS_PERMITS);
        List<String> expected = new ArrayList<>();
        for (int i = 1; i <= McpServer.LIST_PROJECTS_QUEUE_LIMIT; i++)
        {
            int waiting = i;
            expected.add("lp-wait-" + i);
            listings.add(post(server, listProjects("lp-wait-" + i), session, false));
            waitUntil("the call waits in the lane", () -> lane.queued() == waiting);
        }
        assertNotStarted(post(server, listProjects("lp-past"), session, false).get(5, TimeUnit.SECONDS), "lp-past",
            "slots for list_projects are taken");
        assertEquals("the lane's queue never touched the execution slots", PERMITS,
            server.getToolPermits().availablePermits());

        // An ordinary call is not held up by a full lane.
        probe.gate("o-").release(1);
        assertResult(post(server, toolCall("o-1"), session, false).get(5, TimeUnit.SECONDS), "o-1", false);

        // One at a time, so that the order in which the waiting calls start is theirs alone.
        int done = probe.finished.get();
        int started = probe.entered.get();
        for (int i = 1; i <= listings.size(); i++)
        {
            int finished = done + i;
            int entered = started + Math.min(i, McpServer.LIST_PROJECTS_QUEUE_LIMIT);
            gate.release(1);
            waitUntil("one listing finished and the next one in the queue started",
                () -> probe.finished.get() == finished && probe.entered.get() == entered);
        }
        for (CompletableFuture<HttpResponse<String>> listing : listings)
        {
            assertEquals(200, listing.get(5, TimeUnit.SECONDS).statusCode());
        }
        assertEquals("the waiting calls started in the order they arrived", expected,
            probe.order.stream().filter(id -> id.startsWith("lp-wait-")).toList());
        assertFalse(probe.order.contains("lp-past"));
        waitUntil("the lane's permits are back", () -> lane.availablePermits() == McpServer.LIST_PROJECTS_PERMITS);
        assertEquals(0, lane.queued());
    }

    @Test
    public void aWaitingListProjectsCallIsEndedByCancellationDeleteAndStopAndNeverStarts() throws Exception
    {
        var lane = server.admissionFor(com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool.NAME);
        probe.gate("lp-");
        for (int i = 1; i <= McpServer.LIST_PROJECTS_PERMITS; i++)
        {
            post(server, listProjects("lp-run-" + i), session, false);
        }
        waitUntil("the lane's slots are taken", () -> probe.entered.get() == McpServer.LIST_PROJECTS_PERMITS);

        CompletableFuture<HttpResponse<String>> cancelled = post(server, listProjects("lp-cancelled"), session, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        assertEmpty202(post(server, cancellation("lp-cancelled"), session, false).get(2, TimeUnit.SECONDS));
        assertEmpty202(cancelled.get(5, TimeUnit.SECONDS));
        assertEquals("its place in the lane's queue went with its outcome", 0, lane.queued());

        CompletableFuture<HttpResponse<String>> deleted = post(server, listProjects("lp-deleted"), session, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        assertEquals(200, send(server, "DELETE", null, session).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(deleted.get(5, TimeUnit.SECONDS));
        assertEquals(0, lane.queued());

        String second = initialize(server);
        CompletableFuture<HttpResponse<String>> stopped = post(server, listProjects("lp-stopped"), second, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        server.stop();
        assertEndedWithoutResultOrDropped(stopped);
        assertEquals(0, lane.queued());

        assertEquals("none of the waiting calls started", McpServer.LIST_PROJECTS_PERMITS, probe.entered.get());
        probe.gate("lp-").release(10);
        waitUntil("the lane's permits are back", () -> lane.availablePermits() == McpServer.LIST_PROJECTS_PERMITS);
        assertEquals(PERMITS, server.getToolPermits().availablePermits());
        assertEquals(McpServer.LIST_PROJECTS_PERMITS, probe.entered.get());
    }

    @Test
    public void theResponseDeadlineRetiresTheUiInterruptTargetAtOnce() throws Exception
    {
        CountDownLatch deliver = new CountDownLatch(1);
        McpServer quick = new McpServer() {
            @Override public void deliverLater(ActiveToolCall call)
            {
                new Thread(() -> { await(deliver); super.deliverLater(call); }).start();
            }
        };
        quick.deferredResponseDeadlineMs = 300;
        start(quick, probe);
        String quickSession = initialize(quick);
        CompletableFuture<HttpResponse<String>> call = post(quick, toolCall("t-1"), quickSession, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        ActiveToolCall active = quick.getActiveToolCall();
        assertNotNull("a running call is the interrupt target", active);

        waitUntil("the deadline chose the outcome", () -> active.getOutcome() == ActiveToolCall.Outcome.TIMED_OUT);
        assertNull("the target goes with the outcome, not with its delivery: the client is no longer waiting",
            quick.getActiveToolCall());
        assertFalse("the answer is still on its way", call.isDone());

        deliver.countDown();
        assertEquals(200, call.get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    public void aPostThatPassedTheSessionLookupBeforeDeleteDoesNotWaitInTheQueueAfterIt() throws Exception
    {
        CountDownLatch atRegistration = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        McpServer held = start(new McpServer() {
            @Override public boolean registerToolCall(Object owner, ActiveToolCall call)
            {
                if ("k-9".equals(String.valueOf(call.getRequestId())))
                {
                    atRegistration.countDown();
                    await(proceed);
                }
                return super.registerToolCall(owner, call);
            }
        }, probe);
        String heldSession = initialize(held);
        probe.gate("k-1");
        for (int i = 1; i <= PERMITS; i++)
        {
            post(held, toolCall("k-" + i), heldSession, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);

        // The 9th passed its session lookup; the session is closed before the call reaches the queue.
        CompletableFuture<HttpResponse<String>> ninth = post(held, toolCall("k-9"), heldSession, false);
        await(atRegistration);
        assertEquals(200, send(held, "DELETE", null, heldSession).get(5, TimeUnit.SECONDS).statusCode());
        proceed.countDown();
        waitUntil("the 9th call got past its registration",
            () -> ninth.isDone() || held.getToolPermits().queued() == 1);

        probe.gate("k-1").release(1);
        waitUntil("a permit freed", () -> probe.entered.get() == PERMITS + 1 || held.getToolPermits().availablePermits() == 1);
        assertEquals("a call of a closed session that only waits must never start", PERMITS, probe.entered.get());
        assertEmpty202(ninth.get(5, TimeUnit.SECONDS));
        assertEquals(0, held.getToolPermits().queued());
    }

    @Test
    public void aCallThatWaitsTooLongIsAnsweredNotStartedAndNeverRuns() throws Exception
    {
        McpServer quick = new McpServer();
        quick.toolQueueWaitMs = 300;
        start(quick, probe);
        String quickSession = initialize(quick);
        for (int i = 1; i <= PERMITS; i++)
        {
            post(quick, toolCall("t-" + i), quickSession, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);

        HttpResponse<String> response = post(quick, toolCall("t-9"), quickSession, true).get(5, TimeUnit.SECONDS);
        assertNotStarted(response, "t-9", "waited");
        assertEquals("it left the queue", 0, quick.getToolPermits().queued());

        probe.release.release(200);
        waitUntil("permits recover", () -> quick.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertFalse("a call that was not started never runs", probe.order.contains("t-9"));
        assertEquals(PERMITS, probe.entered.get());
    }

    @Test
    public void deleteAndServerStopEndTheCallsWaitingInTheQueue() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        for (int i = 1; i <= PERMITS; i++)
        {
            post(server, toolCall("d-" + i), session, false);
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        String other = initialize(server);
        CompletableFuture<HttpResponse<String>> ofOther = post(server, toolCall("d-9"), other, false);
        CompletableFuture<HttpResponse<String>> ofThis = post(server, toolCall("d-10"), session, false);
        waitUntil("both queued", () -> server.getToolPermits().queued() == 2);

        // DELETE ends only the waiting calls of its own session.
        assertEquals(200, send(server, "DELETE", null, other).get(2, TimeUnit.SECONDS).statusCode());
        assertEmpty202(ofOther.get(2, TimeUnit.SECONDS));
        assertFalse(ofThis.isDone());
        assertEquals(1, server.getToolPermits().queued());

        // Stopping the listener ends the rest.
        server.stop();
        assertEndedWithoutResultOrDropped(ofThis);
        waitUntil("the queue is empty", () -> server.getToolPermits().queued() == 0);

        probe.release.release(200);
        waitUntil("permits recover", () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        assertFalse(probe.order.contains("d-9") || probe.order.contains("d-10"));
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertTrue("every lease of the queued calls came back", drained.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCancelledCallKeepsItsPermitUntilTheOperationReturns() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 1; i <= PERMITS; i++)
        {
            held.add(post(server, toolCall("b-" + i), session, false));
        }
        waitUntil("all 8 operations started", () -> probe.entered.get() == PERMITS);
        for (int i = 1; i <= PERMITS; i++)
        {
            assertEmpty202(post(server, cancellation("b-" + i), session, false).get(2, TimeUnit.SECONDS));
        }
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        assertEquals("8 counts operations, not waiters", 0, server.getToolPermits().availablePermits());
        CompletableFuture<HttpResponse<String>> ninth = post(server, toolCall("b-9"), session, false);
        waitUntil("the 9th waits for a permit", () -> server.getToolPermits().queued() == 1);
        Thread.sleep(200);
        assertEquals("it does not start while the cancelled operations still run", PERMITS, probe.entered.get());

        probe.release.release(PERMITS + 1);
        assertResult(ninth.get(5, TimeUnit.SECONDS), "b-9", false);
        waitUntil("permits return with the operations",
            () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);
        for (int i = 1; i <= PERMITS; i++)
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

    // ---------------------------------------------------------------- the id as the client wrote it

    @Test
    public void idsBeyondDoublePrecisionNameSeparateCalls() throws Exception
    {
        // 2^53 and 2^53 + 1: one and the same double, two different ids.
        String first = "9007199254740992";
        String second = "9007199254740993";
        CompletableFuture<HttpResponse<String>> firstCall = post(server, numericToolCall(first), session, false);
        waitUntil("the first call started", () -> probe.entered.get() == 1);
        CompletableFuture<HttpResponse<String>> secondCall = post(server, numericToolCall(second), session, false);
        waitUntil("the second call started", () -> probe.entered.get() == 2);

        assertEmpty202(post(server, numericCancellation(first), session, false).get(2, TimeUnit.SECONDS));
        CompletableFuture.anyOf(firstCall, secondCall).get(5, TimeUnit.SECONDS);
        assertTrue("the cancellation ends the call it names", firstCall.isDone());
        assertEmpty202(firstCall.get());
        assertFalse("the call with the neighbouring id keeps running", secondCall.isDone());

        probe.release.release(2);
        HttpResponse<String> answer = secondCall.get(5, TimeUnit.SECONDS);
        assertEquals(answer.body(), 200, answer.statusCode());
        assertEquals("the dispatcher is handed the id as written", second,
            JsonParser.parseString(answer.body()).getAsJsonObject().get("id").getAsString());
    }

    @Test
    public void everyAnswerEchoesANumericIdExactlyAsWritten() throws Exception
    {
        String id = "9007199254740993";
        String echoed = "\"id\":" + id;

        HttpResponse<String> pong = post(server, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"ping\"}",
            session, false).get(5, TimeUnit.SECONDS);
        assertTrue("a protocol answer: " + pong.body(), pong.body().contains(echoed));

        CompletableFuture<HttpResponse<String>> signalled = post(server, numericToolCall(id), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertTrue(server.interruptToolCall(server.getActiveToolCall(), new UserSignal(SignalType.CANCEL, "Stop")));
        HttpResponse<String> signal = signalled.get(5, TimeUnit.SECONDS);
        assertTrue("the signal answer: " + signal.body(), signal.body().contains(echoed));
        probe.release.release(1);
        waitUntil("the signalled operation returned", () -> probe.finished.get() == 1);
        waitUntil("its permit is back",
            () -> server.getToolPermits().availablePermits() == McpServer.TOOL_EXECUTION_PERMITS);

        probe.failWith.set(new IllegalStateException("probe failure"));
        probe.release.release(1);
        HttpResponse<String> failure = post(server, numericToolCall(id), session, false).get(5, TimeUnit.SECONDS);
        assertTrue("the error answer: " + failure.body(), failure.body().contains("\"error\""));
        assertTrue("the error answer: " + failure.body(), failure.body().contains(echoed));
    }

    @Test
    public void aCancellationNamesItsCallByTheLiteralNotByARoundedValue() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, numericToolCall("1.25"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        // A fraction is keyed by its text on every transport: 1.250 is another id here as on stdio and the proxy.
        assertEmpty202(post(server, numericCancellation("1.250"), session, false).get(2, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertFalse("1.250 does not name the call 1.25", call.isDone());
        assertEmpty202(post(server, numericCancellation("1.25"), session, false).get(2, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCancellationWhoseIdOnlyRoundsToAnotherDoesNotSuppressThatCall() throws Exception
    {
        // Not 1: a double cannot tell, the id as written can.
        String almostOne = "1." + "0".repeat(30) + "1";
        assertEmpty202(post(server, numericCancellation(almostOne), session, false).get(2, TimeUnit.SECONDS));
        // Longer than a mark keeps: it leaves nothing behind at all.
        int marks = server.cancellationMarkCount();
        String tooLong = "1." + "0".repeat(1100) + "1";
        assertEmpty202(post(server, numericCancellation(tooLong), session, false).get(2, TimeUnit.SECONDS));
        assertEquals("an id longer than a mark keeps leaves no mark", marks, server.cancellationMarkCount());

        probe.release.release(1);
        HttpResponse<String> answer = post(server, numericToolCall("1"), session, false).get(5, TimeUnit.SECONDS);
        assertEquals("the call with id 1 was never cancelled: " + answer.body(), 200, answer.statusCode());
        assertEquals(1, probe.entered.get());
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
        waitUntil("5 new started", () -> probe.entered.get() == PERMITS);
        CompletableFuture<HttpResponse<String>> sixth = post(server, toolCall("g-new-6"), fresh, false);
        waitUntil("the restarted listener counts the old operations: the 6th waits",
            () -> server.getToolPermits().queued() == 1);
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        // The new listener's calls finish first (the 6th runs on the permit the first of them frees): only the
        // stopped listener's three operations are left.
        newGate.release(6);
        for (int i = 0; i < 5; i++)
        {
            assertEquals(200, fresh5.get(i).get(5, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(200, sixth.get(5, TimeUnit.SECONDS).statusCode());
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

    /** HTTP 200 with a tool error result the agent reads: not started, safe to retry, why, what to do. */
    private static void assertNotStarted(HttpResponse<String> response, String id, String why)
    {
        assertEquals(response.body(), 200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(id, envelope.get("id").getAsString());
        JsonObject result = envelope.getAsJsonObject("result");
        assertTrue(response.body(), result.get("isError").getAsBoolean());
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(text, text.contains("did not start"));
        assertTrue(text, text.contains("Nothing ran, so retrying is safe"));
        assertTrue(text, text.contains(why));
        assertTrue(text, text.contains("EDT is busy with"));
        assertTrue(text, text.contains("get_mcp_history"));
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
        /** The ids of the operations, in the order they started. */
        final List<String> order = new java.util.concurrent.CopyOnWriteArrayList<>();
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
            // Only what the real dispatcher would run as a tool is the probe's; the rest - another method, a
            // message that is not JSON-RPC 2.0 - is answered by the real one.
            if (request == null || !"tools/call".equals(request.getMethod()) || !"2.0".equals(request.getJsonrpc()))
            {
                return super.processRequest(requestBody, request, startNanos, sessionCapabilities, completion, execution);
            }
            workers.add(Thread.currentThread());
            order.add(String.valueOf(request.getId()));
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

    /** A tool call whose id is the JSON number written exactly as {@code idLiteral}. */
    private static String numericToolCall(String idLiteral)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral
            + ",\"method\":\"tools/call\",\"params\":{\"name\":\"probe\",\"arguments\":{}}}";
    }

    private static String numericCancellation(String idLiteral)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + idLiteral
            + ",\"reason\":\"test\"}}";
    }

    private static String listProjects(String id)
    {
        return request("tools/call", id, "{\"name\":\"" + com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool.NAME
            + "\",\"arguments\":{}}");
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

    /** {@link #waitUntil} for a hook that cannot throw a checked exception. */
    private static void awaitQuietly(BooleanSupplier condition)
    {
        try
        {
            waitUntil("a hook's condition", condition);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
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
