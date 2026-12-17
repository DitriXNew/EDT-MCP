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
import static com.ditrix.edt.mcp.server.McpServer.EXECUTION_SLOTS;
import static com.ditrix.edt.mcp.server.McpServer.TOOL_QUEUE_LIMIT;
import static com.ditrix.edt.mcp.server.Hooked.await;
import static com.ditrix.edt.mcp.server.Poller.waitUntil;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.execution.UserSignal.SignalType;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallRecord;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.tools.impl.CancelJobTool;
import com.ditrix.edt.mcp.server.tools.impl.GetServerStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool;
import com.ditrix.edt.mcp.server.execution.CancellationSlots;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.execution.ToolLane;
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
    /** The tool every call names; the dispatcher answers it without a registered tool. */
    private static final String PROBE_TOOL = "probe";

    @Rule
    public final SavedToolsAndHistory savedToolsAndHistory = new SavedToolsAndHistory();
    private final McpCallHistory history = McpCallHistory.getInstance();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).build();
    private final List<McpServer> servers = new ArrayList<>();
    private final List<GatedDispatcher> probes = new ArrayList<>();
    private ActivatorSwap swap;

    private McpServer server;
    private GatedDispatcher probe;
    private String session;

    @Before
    public void setUp() throws Exception
    {
        history.clear();
        history.setRecordingEnabled(true);
        probe = new GatedDispatcher();
        server = start(new McpServer(), probe);
        session = initialize(server);
    }

    @Test
    public void loopbackRejectsForeignHostBeforeRouting() throws Exception
    {
        for (String path : List.of("/mcp", "/mcp/plaintext", "/health"))
        {
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.boundPort()))
            {
                socket.setSoTimeout(5000);
                String request = "GET " + path + " HTTP/1.1\r\nHost: example.org:" + server.boundPort()
                    + "\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII)))
                {
                    assertEquals(path, "403", reader.readLine().split(" ")[1]);
                }
            }
        }
    }

    @After
    public void tearDown() throws Exception
    {
        probes.forEach(GatedDispatcher::releaseAll);
        servers.forEach(server -> server.stop(ServerLifecycleReason.EDT_SHUTDOWN));
        for (GatedDispatcher p : probes)
        {
            p.awaitWorkersGone();
        }
        if (swap != null)
        {
            swap.close();
        }
    }

    // ---------------------------------------------------------------- saturation

    @Test
    public void controlRequestsAreServedWhileEightToolsRunAndFortyTwoMoreWait() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = fillSlots(server, session, "a-");

        // The burst and the control volley go out together: 42 calls fill the queue while the controls pass.
        List<CompletableFuture<HttpResponse<String>>> burst = new ArrayList<>();
        List<CompletableFuture<HttpResponse<String>>> cancels = new ArrayList<>();
        CompletableFuture<HttpResponse<String>> ping = null;
        CompletableFuture<HttpResponse<String>> list = null;
        CompletableFuture<HttpResponse<String>> realCancel = null;
        for (int i = EXECUTION_SLOTS + 1; i <= EXECUTION_SLOTS + TOOL_QUEUE_LIMIT; i++)
        {
            burst.add(post(server, toolCall("a-" + i), session, false));
            if (i % 6 == 0)
            {
                cancels.add(post(server, cancellation("nobody-" + i), session, false));
            }
            if (i == 20)
            {
                ping = post(server, TestFrames.ping(TestFrames.quoted("p-1")), session, false);
                list = post(server, TestFrames.toolsList(TestFrames.quoted("l-1")), session, false);
                realCancel = post(server, cancellation("a-1"), session, false);
            }
        }
        for (CompletableFuture<HttpResponse<String>> cancel : cancels)
        {
            assertEmpty202(cancel.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        }
        assertEmpty202(realCancel.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertRpcResult(ping.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS), "p-1");
        HttpResponse<String> tools = list.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertRpcResult(tools, "l-1");
        assertTrue(tools.body(), JsonParser.parseString(tools.body()).getAsJsonObject().getAsJsonObject("result").has("tools"));

        // All 42 wait: none got a 503, none reached the tool.
        waitUntil("the queue is full", () -> server.laneFor(PROBE_TOOL).queued() == TOOL_QUEUE_LIMIT);
        for (CompletableFuture<HttpResponse<String>> waiting : burst)
        {
            assertFalse("a queued call waits", waiting.isDone());
        }
        // The 51st finds the queue full: a tool result, at once, that says it was not started.
        String overflowId = "a-" + (EXECUTION_SLOTS + TOOL_QUEUE_LIMIT + 1);
        HttpResponse<String> overflow = post(server, toolCall(overflowId), session, false).get(Poller.PATIENCE_MS,
            TimeUnit.MILLISECONDS);
        assertNotStarted(overflow, overflowId, "already waiting");
        assertEquals("a refused or queued call never reaches the tool", EXECUTION_SLOTS, probe.entered.get());
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        for (int i = 1; i < EXECUTION_SLOTS; i++)
        {
            assertFalse("the other latched calls still run", held.get(i).isDone());
        }

        // As the operations return, the queued calls take their permits and run.
        probe.releaseAll();
        for (int i = 1; i < EXECUTION_SLOTS; i++)
        {
            assertResult(held.get(i).get(5, TimeUnit.SECONDS), "a-" + (i + 1), false);
        }
        for (int i = 0; i < burst.size(); i++)
        {
            assertResult(burst.get(i).get(10, TimeUnit.SECONDS), "a-" + (i + EXECUTION_SLOTS + 1), false);
        }
        assertEquals(EXECUTION_SLOTS + TOOL_QUEUE_LIMIT, probe.entered.get());
        assertFalse("the call refused at the full queue never ran", probe.order.contains(overflowId));
        waitUntil("permits recover", () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertEquals(0, server.laneFor(PROBE_TOOL).queued());
    }

    @Test
    public void ordinaryCallsBeyondTheirSlotsWaitInOrderAndOnePastTheirQueueIsNotStarted() throws Exception
    {
        assertALaneOfItsOwn(PROBE_TOOL, EXECUTION_SLOTS, TOOL_QUEUE_LIMIT, "already waiting");
    }

    @Test
    public void aWaitingOrdinaryCallIsEndedByCancellationDeleteAndStopAndNeverStarts() throws Exception
    {
        assertAWaitingCallOfALaneIsEndedByCancellationDeleteAndStop(PROBE_TOOL, EXECUTION_SLOTS);
    }

    @Test
    public void aCallCancelledBeforeItQueuesHoldsNoPlaceInTheQueue() throws Exception
    {
        // The cancellation lands after registration and before the call takes its place in the queue, and its
        // delivery (with the cleanup that looks for the call in the queue) completes before the call queues.
        Hooked hooked = hooked();
        McpServer racing = hooked;
        hooked.deliversInline = true;
        hooked.afterRegistration = (owner, call, registered) -> {
            if (registered == CancellationSlots.Registration.REGISTERED && afterSlots("e-").equals(String.valueOf(call.getRequestId())))
            {
                racing.cancelToolCall(owner, call.getRequestId());
            }
        };
        String racingSession = hooked.session;
        fillSlots(racing, racingSession, "e-");
        int timers = racing.scheduledTimers(); // the deadlines of the EXECUTION_SLOTS running calls

        assertEmpty202(post(racing, toolCall(afterSlots("e-")), racingSession, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        // The empty 202 went out from inside the registration; look once the request's thread is past the admission.
        awaitRequestsHandled(racing);
        assertEquals("no dead call keeps a place in the queue", 0, racing.laneFor(PROBE_TOOL).queued());
        assertEquals("nor a 30 s wait timer that would keep the call and its request body", timers,
            racing.scheduledTimers());
        assertEquals("nor does the endpoint keep tracking it: only the running calls", EXECUTION_SLOTS,
            racing.getDeferredHttpCalls().size());

        probe.releaseAll();
        waitUntil("permits recover", () -> racing.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertFalse(probe.order.contains(afterSlots("e-")));
    }

    @Test
    public void aCallEndedWhileItsWaitTimerIsInstalledLeavesNoTimer() throws Exception
    {
        // The call is cancelled - and its cleanup done - while its 30 s wait timer is being installed: the cleanup
        // finds no timer to cancel yet. The timer must not survive, holding the call and its request body.
        Hooked hooked = hooked();
        McpServer racing = hooked;
        String racingSession = hooked.session;
        hooked.deliversInline = true;
        hooked.atQueueWait = () -> racing.cancelToolCall(racingSession, afterSlots("f-"));
        fillSlots(racing, racingSession, "f-");
        int timers = racing.scheduledTimers(); // the deadlines of the EXECUTION_SLOTS running calls

        assertEmpty202(post(racing, toolCall(afterSlots("f-")), racingSession, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        awaitRequestsHandled(racing);
        assertEquals(0, racing.laneFor(PROBE_TOOL).queued());
        assertEquals("the wait timer of the ended call is gone", timers, racing.scheduledTimers());

        probe.releaseAll();
        waitUntil("permits recover", () -> racing.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertFalse(probe.order.contains(afterSlots("f-")));
    }

    @Test
    public void aCallLaunchedWhileItsWaitTimerIsInstalledLeavesNoTimer() throws Exception
    {
        // A permit frees - and the waiting call is launched - while its 30 s wait timer is being installed: the
        // launch finds no timer to cancel yet. The timer must not survive, holding the call and its request body.
        Hooked hooked = hooked();
        McpServer racing = hooked;
        String racingSession = hooked.session;
        hooked.atQueueWait = () -> {
            probe.gate("h-1").release(1);
            awaitQuietly(() -> probe.entered.get() == EXECUTION_SLOTS + 1);
        };
        probe.gate("h-1");
        List<CompletableFuture<HttpResponse<String>>> held = fillSlots(racing, racingSession, "h-");
        int timers = racing.scheduledTimers(); // the deadlines of the EXECUTION_SLOTS running calls

        CompletableFuture<HttpResponse<String>> ninth = post(racing, toolCall(afterSlots("h-")), racingSession, false);
        waitUntil("the 9th call was launched", () -> probe.entered.get() == EXECUTION_SLOTS + 1);
        assertResult(held.get(0).get(5, TimeUnit.SECONDS), "h-1", false);
        // One deadline went with the first call and one came with the 9th; its wait timer must be gone.
        waitUntil("no timer is left for the launched call", () -> racing.scheduledTimers() == timers);

        probe.releaseAll();
        assertResult(ninth.get(5, TimeUnit.SECONDS), afterSlots("h-"), false);
    }

    @Test
    public void aQueuedCallWhoseWaitTimerCannotBeInstalledIsAnsweredNotStartedAtOnce() throws Exception
    {
        Hooked hooked = hooked();
        McpServer noWaitTimer = hooked;
        String noTimerSession = hooked.session;
        hooked.refusesTimer = delay -> delay == noWaitTimer.getToolQueueWaitMs();
        fillSlots(noWaitTimer, noTimerSession, "j-");
        int timers = noWaitTimer.scheduledTimers();

        // Without its timer the call could wait for good: it is given up at once instead, not left in the queue -
        // and the answer does not claim a wait that never happened.
        HttpResponse<String> response = post(noWaitTimer, toolCall(afterSlots("j-")), noTimerSession, false).get(5, TimeUnit.SECONDS);
        assertNotStarted(response, afterSlots("j-"), "its wait for one could not be timed");
        assertFalse(response.body(), response.body().contains("waited"));
        assertEquals(0, noWaitTimer.laneFor(PROBE_TOOL).queued());
        waitUntil("its deadline went with its outcome", () -> noWaitTimer.scheduledTimers() == timers);
        assertEquals(EXECUTION_SLOTS, probe.entered.get());
    }

    @Test
    public void aFailureAfterTheOperationBeganNeverClaimsItDidNotRun() throws Exception
    {
        // The operation did its work and then failed without a message of its own.
        probe.failWith.set(new AssertionError());
        probe.release.release(1);
        HttpResponse<String> answer = post(server, toolCall("w-1"), session, false).get(5, TimeUnit.SECONDS);
        assertEquals(1, probe.entered.get());
        // A failure after the dispatch must not invite repeating a write.
        ToolAnswers.assertOutcomeUnknown(answer.body());
        assertTrue(answer.body(), answer.body().contains(McpConstants.EXECUTION_FAILED));
    }

    @Test
    public void onlyAJsonRpc2NotificationCancels() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("y-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        // Not JSON-RPC 2.0: the version "1.0", no version, and the version as a number, not the string "2.0".
        List<HttpResponse<String>> invalid = new ArrayList<>();
        for (String version : new String[] { "\"jsonrpc\":\"1.0\",", "", "\"jsonrpc\":2.0," })
        {
            for (String id : new String[] { "y-1", "y-unknown" })
            {
                invalid.add(post(server, "{" + version + "\"method\":\"notifications/cancelled\","
                    + "\"params\":{\"requestId\":\"" + id + "\"}}", session, false).get(5, TimeUnit.SECONDS));
            }
        }
        // A request, not a notification: it carries an id.
        HttpResponse<String> request = post(server, TestFrames.request("77", McpConstants.METHOD_CANCELLED,
            "{\"requestId\":\"y-1\"}"), session, false).get(5, TimeUnit.SECONDS);
        assertFalse("none of these messages is a JSON-RPC 2.0 notification: nothing is cancelled, as on IPC and stdio",
            Poller.sees(call::isDone, 300));
        assertEquals("and no cancellation is remembered for a later call", 0, server.cancellationMarkCount());
        for (HttpResponse<String> answer : invalid)
        {
            assertTrue("it is answered as the invalid request it is: " + answer.statusCode() + " " + answer.body(),
                answer.body().contains(String.valueOf(McpConstants.ERROR_INVALID_REQUEST)));
        }
        assertEquals("a notifications/* method with an id is a request for a method this server does not have",
            TestFrames.methodNotFound("77"), request.body());
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "y-1", false);
    }

    @Test
    public void aCancellationThatNamesNoRequestIsAcceptedAndLeavesNoMark() throws Exception
    {
        // A JSON-RPC id is a string or a number: none of these names a request, so none is remembered for a call
        // that has not arrived yet.
        for (String id : new String[] { "[1]", "{\"a\":1}", "true", "null" })
        {
            HttpResponse<String> answer = post(server, TestFrames.cancellation(id), session, false).get(5, TimeUnit.SECONDS);
            assertEquals(id, 202, answer.statusCode());
            assertEquals(id, "", answer.body());
            assertEquals("no mark for " + id, 0, server.cancellationMarkCount());
        }
        post(server, TestFrames.cancellation("7"), session, false).get(5, TimeUnit.SECONDS);
        assertEquals("an id that names a request not seen yet is remembered", 1, server.cancellationMarkCount());
    }

    @Test
    public void aToolCallThatIsNotJsonRpc2IsRefusedByTheDispatcherAndTakesNoSlot() throws Exception
    {
        AtomicInteger handedOver = new AtomicInteger();
        Hooked hooked = hooked();
        McpServer counting = hooked;
        String countingSession = hooked.session;
        hooked.afterRegistration = (owner, call, registered) -> handedOver.incrementAndGet();
        probe.release.release(1);
        HttpResponse<String> answer = post(counting, "{\"jsonrpc\":\"1.0\",\"id\":\"z-1\",\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"probe\",\"arguments\":{}}}", countingSession, false).get(5, TimeUnit.SECONDS);
        assertEquals("it is not handed over as a tool call: no slot, no queue, no deferred exchange", 0, handedOver.get());
        assertTrue("refused as the invalid request it is: " + answer.body(), answer.body().contains(String.valueOf(McpConstants.ERROR_INVALID_REQUEST)));
        assertEquals("the tool never ran", 0, probe.entered.get());
        assertEquals(EXECUTION_SLOTS, counting.laneFor(PROBE_TOOL).availablePermits());
    }

    @Test
    public void deleteOnOneEndpointDoesNotEndTheWaitingCallsOfAnotherEndpointsSession() throws Exception
    {
        fillSlots(server, session, "m-");
        CompletableFuture<HttpResponse<String>> waiting = post(server, toolCall(afterSlots("m-")), session, false);
        waitUntil("the next call waits", () -> server.laneFor(PROBE_TOOL).queued() == 1);

        // The plain-text endpoint keeps its own sessions: this id is not one of them, so it closes nothing.
        HttpRequest foreign = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + server.boundPort() + "/mcp/plaintext"))
            .header(McpConstants.HEADER_SESSION_ID, session).DELETE().build();
        assertEquals(200, client.send(foreign, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertFalse("a DELETE that closed no session ends no call",
            Poller.sees(() -> server.laneFor(PROBE_TOOL).queued() != 1 || waiting.isDone(), 300));

        assertEquals(200, send(server, "DELETE", null, session).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(waiting.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aFailureAfterTheHandoffIsNotAnsweredOnTheExchangeTheCallOwns() throws Exception
    {
        Hooked hooked = hookedServer(afterSlots("q-"));
        McpServer failing = hooked;
        String failingSession = hooked.session;
        probe.gate("q-1");
        fillSlots(failing, failingSession, "q-");
        CompletableFuture<HttpResponse<String>> ninth = post(failing, toolCall(afterSlots("q-")), failingSession, false);
        await(hooked.atRegistration);
        assertEquals(200, send(failing, "DELETE", null, failingSession).get(5, TimeUnit.SECONDS).statusCode());
        hooked.sweepFails.set(true);
        hooked.proceed.countDown();
        waitUntil("the call was handed over", () -> ninth.isDone() || failing.laneFor(PROBE_TOOL).queued() == 1);

        // The call owns its exchange now: what fails on the handler's thread afterwards is not answered on it.
        assertFalse("the handler wrote on an exchange it had handed over",
            Poller.sees(ninth::isDone, 500));
        // The call ends through its own delivery: the permit that frees finds its session closed, and the call is
        // ended without starting.
        probe.gate("q-1").release(1);
        assertEmpty202(ninth.get(5, TimeUnit.SECONDS));
        assertFalse("a call of a closed session does not start", probe.order.contains(afterSlots("q-")));
    }

    @Test
    public void aMessageThatIsNotValidIsRefusedBeforeItsSessionIsAskedFor() throws Exception
    {
        HttpResponse<String> answer = post(server, "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"ping\"}", null, false)
            .get(5, TimeUnit.SECONDS);
        assertEquals("the invalid-request answer of every transport: an id of that type is never echoed",
            TestFrames.error("null", McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST),
            answer.body());
        assertEquals(200, answer.statusCode());
    }

    @Test
    public void aPingAndAToolListWhoseParamsNameNothingAreAnswered() throws Exception
    {
        for (String method : new String[] { McpConstants.METHOD_PING, McpConstants.METHOD_TOOLS_LIST })
        {
            String id = "empty-" + method;
            assertRpcResult(post(server, TestFrames.request(TestFrames.quoted(id), method, "{}"), session, false)
                .get(5, TimeUnit.SECONDS), id);
        }
    }

    @Test
    public void aCallPastTheBoundOnDeferredExchangesIsAnsweredNotStartedOnceByItsOwnRequest() throws Exception
    {
        int reserved = 0;
        while (server.reserveDeferredExchange())
        {
            reserved++;
        }
        // Every request is logged as received; what a second write on the exchange would log is anything else.
        try (PluginLog logged = PluginLog.of(status -> !status.getMessage().startsWith("MCP request received")))
        {
            assertEquals(McpServer.DEFERRED_EXCHANGE_LIMIT, reserved);
            HttpResponse<String> answer = post(server, toolCall("b-1"), session, false).get(5, TimeUnit.SECONDS);
            assertNotStarted(answer, "b-1", InterruptibleToolExecutor.TOO_MANY_EARLIER_CALLS);
            awaitRequestsHandled(server);
            assertEquals("the tool never ran", 0, probe.entered.get());
            assertEquals("answered by its own request: nothing was left to be delivered later", 0,
                server.freeDeferredExchanges());
            assertEquals(0, server.registeredCallCount());
            assertEquals("the handler did not write to the exchange the call answered on", List.of(), logged.records());
        }
        finally
        {
            for (int i = 0; i < reserved; i++)
            {
                server.releaseDeferredExchange();
            }
        }
        // The connection it was answered on serves the next request.
        assertRpcResult(post(server, TestFrames.ping(TestFrames.quoted("p-1")), session, false).get(5, TimeUnit.SECONDS),
            "p-1");
    }

    @Test
    public void aCallRepeatingTheIdOfOneUnderWayIsRefusedAsSuchPastTheBoundOnDeferredExchangesToo() throws Exception
    {
        CompletableFuture<HttpResponse<String>> first = post(server, toolCall("d-1"), session, false);
        waitUntil("the first call runs", () -> probe.entered.get() == 1);
        int reserved = 0;
        while (server.reserveDeferredExchange())
        {
            reserved++;
        }
        try
        {
            HttpResponse<String> repeated = post(server, toolCall("d-1"), session, false).get(5, TimeUnit.SECONDS);
            assertEquals(repeated.body(), 200, repeated.statusCode());
            assertEquals("a request JSON-RPC does not allow, whatever room is left",
                JsonParser.parseString(TestFrames.error(TestFrames.quoted("d-1"), McpConstants.ERROR_INVALID_REQUEST,
                    McpConstants.REFUSAL_DUPLICATE_ID)), JsonParser.parseString(repeated.body()));
            assertEquals("the refused request never ran", 1, probe.entered.get());
        }
        finally
        {
            for (int i = 0; i < reserved; i++)
            {
                server.releaseDeferredExchange();
            }
        }
        probe.release.release();
        assertResult(first.get(5, TimeUnit.SECONDS), "d-1", false);
    }

    // ---------------------------------------------------------------- list_projects and the control tools have slots of their own

    @Test
    public void theToolsWithSlotsOfTheirOwnAreAnsweredWhileEveryExecutionSlotIsTaken() throws Exception
    {
        fillSlots(server, session, "n-");
        CompletableFuture<HttpResponse<String>> ordinary = post(server, toolCall(afterSlots("n-")), session, false);
        waitUntil("an ordinary call waits for a slot", () -> server.laneFor(PROBE_TOOL).queued() == 1);

        // The Multi-EDT proxy asks a busy EDT for its projects to route to it at all, and an agent needs the tools
        // that inspect or end stuck work when every slot is stuck: none of them may wait in the queue of the
        // operations they are about.
        List<String> ownSlots = new ArrayList<>(McpServer.CONTROL_TOOLS);
        ownSlots.add(ListProjectsTool.NAME);
        probe.gate("own-").release(ownSlots.size());
        for (String tool : ownSlots)
        {
            String id = "own-" + tool;
            CompletableFuture<HttpResponse<String>> answer = post(server, callOf(tool, id), session, false);
            assertTrue(tool + " must be answered while the operations still hold every execution slot", Poller.sees(answer::isDone, Poller.PATIENCE_MS));
            assertResult(answer.get(), id, false);
        }
        assertFalse("the ordinary call still waits", ordinary.isDone());
        assertEquals(1, server.laneFor(PROBE_TOOL).queued());
        assertEquals("they took none of the execution slots", EXECUTION_SLOTS + ownSlots.size(),
            probe.entered.get());
    }

    @Test
    public void listProjectsCallsBeyondTheirSlotsWaitInOrderAndOnePastTheirQueueIsNotStarted() throws Exception
    {
        assertALaneOfItsOwn(ListProjectsTool.NAME, McpServer.LIST_PROJECTS_SLOTS, McpServer.LIST_PROJECTS_QUEUE_LIMIT,
            "slots for list_projects are taken");
    }

    @Test
    public void controlCallsBeyondTheirSlotsWaitInOrderAndOnePastTheirQueueIsNotStarted() throws Exception
    {
        assertALaneOfItsOwn(GetServerStatusTool.NAME, McpServer.CONTROL_SLOTS, McpServer.CONTROL_QUEUE_LIMIT,
            "control slots are taken");
    }

    @Test
    public void aWaitingListProjectsCallIsEndedByCancellationDeleteAndStopAndNeverStarts() throws Exception
    {
        assertAWaitingCallOfALaneIsEndedByCancellationDeleteAndStop(ListProjectsTool.NAME,
            McpServer.LIST_PROJECTS_SLOTS);
    }

    @Test
    public void aWaitingControlCallIsEndedByCancellationDeleteAndStopAndNeverStarts() throws Exception
    {
        assertAWaitingCallOfALaneIsEndedByCancellationDeleteAndStop(CancelJobTool.NAME, McpServer.CONTROL_SLOTS);
    }

    /**
     * A lane of its own: its calls beyond its slots wait in arrival order, one past its queue is not started, and
     * neither its slots nor its queue touch the execution slots.
     *
     * @param tool a tool the lane admits
     * @param why what the answer to the call past the queue says
     */
    private void assertALaneOfItsOwn(String tool, int permits, int queueLimit, String why) throws Exception
    {
        var lane = server.laneFor(tool);
        Semaphore gate = probe.gate("lane-");
        List<CompletableFuture<HttpResponse<String>>> calls = fillSlots(server, session, tool, permits, "lane-run-");
        List<String> expected = new ArrayList<>();
        for (int i = 1; i <= queueLimit; i++)
        {
            int waiting = i;
            expected.add("lane-wait-" + i);
            calls.add(post(server, callOf(tool, "lane-wait-" + i), session, false));
            waitUntil("the call waits in the lane", () -> lane.queued() == waiting);
        }
        assertNotStarted(post(server, callOf(tool, "lane-past"), session, false).get(5, TimeUnit.SECONDS),
            "lane-past", why);
        if (lane != server.laneFor(PROBE_TOOL))
        {
            assertEquals("the lane's queue never touched the execution slots", EXECUTION_SLOTS,
                server.laneFor(PROBE_TOOL).availablePermits());

            // An ordinary call is not held up by a full lane.
            probe.gate("o-").release(1);
            assertResult(post(server, toolCall("o-1"), session, false).get(5, TimeUnit.SECONDS), "o-1", false);
        }

        // One at a time, so that the order in which the waiting calls start is theirs alone.
        int done = probe.finished.get();
        int started = probe.entered.get();
        for (int i = 1; i <= calls.size(); i++)
        {
            int finished = done + i;
            int entered = started + Math.min(i, queueLimit);
            gate.release(1);
            waitUntil("one call finished and the next one in the queue started",
                () -> probe.finished.get() == finished && probe.entered.get() == entered);
        }
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= permits; i++)
        {
            ids.add("lane-run-" + i);
        }
        ids.addAll(expected);
        for (int i = 0; i < calls.size(); i++)
        {
            // Each call gets its own answer: its own id, and a result.
            assertResult(calls.get(i).get(5, TimeUnit.SECONDS), ids.get(i), false);
        }
        assertEquals("the waiting calls started in the order they arrived", expected,
            probe.order.stream().filter(id -> id.startsWith("lane-wait-")).toList());
        assertFalse(probe.order.contains("lane-past"));
        waitUntil("the lane's permits are back", () -> lane.availablePermits() == permits);
        assertEquals(0, lane.queued());
    }

    /** A call waiting in a lane of its own is ended by a cancellation, a DELETE and the server's stop, and never starts. */
    private void assertAWaitingCallOfALaneIsEndedByCancellationDeleteAndStop(String tool, int permits) throws Exception
    {
        var lane = server.laneFor(tool);
        probe.gate("lane-");
        fillSlots(server, session, tool, permits, "lane-run-");

        CompletableFuture<HttpResponse<String>> cancelled = post(server, callOf(tool, "lane-cancelled"), session, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        assertEmpty202(post(server, cancellation("lane-cancelled"), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEmpty202(cancelled.get(5, TimeUnit.SECONDS));
        assertEquals("its place in the lane's queue went with its outcome", 0, lane.queued());
        assertTrue(onlyRow("lane-cancelled").isInterrupted());

        CompletableFuture<HttpResponse<String>> deleted = post(server, callOf(tool, "lane-deleted"), session, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        assertEquals(200, send(server, "DELETE", null, session).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(deleted.get(5, TimeUnit.SECONDS));
        assertEquals(0, lane.queued());

        String second = initialize(server);
        CompletableFuture<HttpResponse<String>> stopped = post(server, callOf(tool, "lane-stopped"), second, false);
        waitUntil("it waits in the lane", () -> lane.queued() == 1);
        server.stop(ServerLifecycleReason.EDT_SHUTDOWN);
        assertStoppedBeforeItStarted(stopped, "lane-stopped");
        assertEquals(0, lane.queued());

        assertEquals("none of the waiting calls started", permits, probe.entered.get());
        probe.gate("lane-").release(10);
        waitUntil("the lane's permits are back", () -> lane.availablePermits() == permits);
        assertEquals(EXECUTION_SLOTS, server.laneFor(PROBE_TOOL).availablePermits());
        assertEquals(permits, probe.entered.get());
    }

    @Test
    public void theResponseDeadlineRetiresTheUiInterruptTargetAtOnce() throws Exception
    {
        CountDownLatch deliver = new CountDownLatch(1);
        Hooked hooked = hooked(target -> target.deferredResponseDeadlineMs = 300);
        McpServer quick = hooked;
        String quickSession = hooked.session;
        hooked.deliveryHeldUntil = deliver;
        CompletableFuture<HttpResponse<String>> call = post(quick, toolCall("t-1"), quickSession, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        ActiveToolCall active = quick.getActiveToolCall();
        assertNotNull("a running call is the interrupt target", active);

        // The target is taken back at the selection, right after the outcome is recorded: wait for it to go, then
        // see that the answer has not gone out yet.
        waitUntil("the target went with the outcome", () -> quick.getActiveToolCall() == null);
        assertEquals("the deadline chose the outcome", ActiveToolCall.Outcome.TIMED_OUT, active.getOutcome());
        assertFalse("the target goes with the outcome, not with its delivery: the answer is still on its way",
            call.isDone());

        deliver.countDown();
        assertEquals(200, call.get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    public void aPostThatPassedTheSessionLookupBeforeDeleteDoesNotWaitInTheQueueAfterIt() throws Exception
    {
        Hooked hooked = hookedServer(afterSlots("k-"));
        McpServer held = hooked;
        String heldSession = hooked.session;
        probe.gate("k-1");
        fillSlots(held, heldSession, "k-");

        // The 9th passed its session lookup; the session is closed before the call reaches the queue.
        CompletableFuture<HttpResponse<String>> ninth = post(held, toolCall(afterSlots("k-")), heldSession, false);
        await(hooked.atRegistration);
        assertEquals(200, send(held, "DELETE", null, heldSession).get(5, TimeUnit.SECONDS).statusCode());
        hooked.proceed.countDown();
        waitUntil("the 9th call got past its registration",
            () -> ninth.isDone() || held.laneFor(PROBE_TOOL).queued() == 1);

        probe.gate("k-1").release(1);
        waitUntil("a permit freed", () -> probe.entered.get() == EXECUTION_SLOTS + 1 || held.laneFor(PROBE_TOOL).availablePermits() == 1);
        assertEquals("a call of a closed session that only waits must never start", EXECUTION_SLOTS, probe.entered.get());
        assertEmpty202(ninth.get(5, TimeUnit.SECONDS));
        assertEquals(0, held.laneFor(PROBE_TOOL).queued());
    }

    @Test
    public void aCallOfASessionClosedBeforeItQueuedIsNotStartedByAPermitThatFreesBeforeTheSweep() throws Exception
    {
        Hooked hooked = hookedServer(afterSlots("m-"));
        McpServer held = hooked;
        ToolLane permits = held.laneFor(PROBE_TOOL);
        probe.gate("m-1");
        fillSlots(held, hooked.session, "m-");
        // A permit frees while the 9th is in the queue and before its handler gets to sweep the closed session.
        hooked.atQueueWait = () -> {
            probe.gate("m-1").release(1);
            awaitQuietly(() -> probe.entered.get() == EXECUTION_SLOTS + 1 || permits.availablePermits() == 1);
        };

        // The 9th passed its session lookup; the session is closed before the call reaches the queue.
        CompletableFuture<HttpResponse<String>> ninth = post(held, toolCall(afterSlots("m-")), hooked.session, false);
        await(hooked.atRegistration);
        assertEquals(200, send(held, "DELETE", null, hooked.session).get(5, TimeUnit.SECONDS).statusCode());
        hooked.proceed.countDown();
        waitUntil("the 9th was answered or started", () -> ninth.isDone() || probe.entered.get() == EXECUTION_SLOTS + 1);
        assertEquals("a call of a session closed before it queued must never start", EXECUTION_SLOTS,
            probe.entered.get());
        assertEmpty202(ninth.get(5, TimeUnit.SECONDS));
        waitUntil("the permit it was handed went on", () -> permits.availablePermits() == 1);
        assertEquals(0, permits.queued());
    }

    @Test
    public void aCallThatWaitsTooLongIsAnsweredNotStartedAndNeverRuns() throws Exception
    {
        McpServer quick = new McpServer();
        quick.toolQueueWaitMs = 300;
        start(quick, probe);
        String quickSession = initialize(quick);
        fillSlots(quick, quickSession, "t-");

        HttpResponse<String> response = post(quick, toolCall(afterSlots("t-")), quickSession, true).get(5, TimeUnit.SECONDS);
        assertNotStarted(response, afterSlots("t-"), "waited");
        assertEquals("it left the queue", 0, quick.laneFor(PROBE_TOOL).queued());

        probe.releaseAll();
        waitUntil("permits recover", () -> quick.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertFalse("a call that was not started never runs", probe.order.contains(afterSlots("t-")));
        assertEquals(EXECUTION_SLOTS, probe.entered.get());
    }

    @Test
    public void deleteAndServerStopEndTheCallsWaitingInTheQueue() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        fillSlots(server, session, "d-");
        String other = initialize(server);
        CompletableFuture<HttpResponse<String>> ofOther = post(server, toolCall(afterSlots("d-")), other, false);
        CompletableFuture<HttpResponse<String>> ofThis = post(server, toolCall("d-this"), session, false);
        waitUntil("both queued", () -> server.laneFor(PROBE_TOOL).queued() == 2);

        // DELETE ends only the waiting calls of its own session.
        assertEquals(200, send(server, "DELETE", null, other).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        assertEmpty202(ofOther.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertFalse(ofThis.isDone());
        assertEquals(1, server.laneFor(PROBE_TOOL).queued());

        // Stopping the listener ends the rest.
        server.stop(ServerLifecycleReason.EDT_SHUTDOWN);
        assertStoppedBeforeItStarted(ofThis, "d-this");
        waitUntil("the queue is empty", () -> server.laneFor(PROBE_TOOL).queued() == 0);

        probe.releaseAll();
        waitUntil("permits recover", () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertFalse(probe.order.contains(afterSlots("d-")) || probe.order.contains("d-this"));
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertTrue("every lease of the queued calls came back", drained.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCancelledCallKeepsItsPermitUntilTheOperationReturns() throws Exception
    {
        List<CompletableFuture<HttpResponse<String>>> held = fillSlots(server, session, "b-");
        for (int i = 1; i <= EXECUTION_SLOTS; i++)
        {
            assertEmpty202(post(server, cancellation("b-" + i), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        }
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        assertEquals("8 counts operations, not waiters", 0, server.laneFor(PROBE_TOOL).availablePermits());
        CompletableFuture<HttpResponse<String>> ninth = post(server, toolCall(afterSlots("b-")), session, false);
        waitUntil("the 9th waits for a permit", () -> server.laneFor(PROBE_TOOL).queued() == 1);
        assertFalse("it does not start while the cancelled operations still run",
            Poller.sees(() -> probe.entered.get() != EXECUTION_SLOTS, 200));

        probe.release.release(EXECUTION_SLOTS + 1);
        assertResult(ninth.get(5, TimeUnit.SECONDS), afterSlots("b-"), false);
        waitUntil("permits return with the operations",
            () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        for (int i = 1; i <= EXECUTION_SLOTS; i++)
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
            assertEmpty202(post(server, cancellation(id), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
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
            assertEmpty202(post(server, cancellation(id), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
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
                () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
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
                () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        }
    }

    // ---------------------------------------------------------------- early cancellation, DELETE

    @Test
    public void aCallCancelledBeforeItArrivesNeverStarts() throws Exception
    {
        assertEmpty202(post(server, cancellation("d-1"), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEmpty202(post(server, toolCall("d-1"), session, false).get(5, TimeUnit.SECONDS));
        assertEquals("the operation must never start", 0, probe.entered.get());
        assertEquals(EXECUTION_SLOTS, server.laneFor(PROBE_TOOL).availablePermits());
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
        CompletableFuture<HttpResponse<String>> firstCall = post(server, TestFrames.call(first, PROBE_TOOL), session, false);
        waitUntil("the first call started", () -> probe.entered.get() == 1);
        CompletableFuture<HttpResponse<String>> secondCall = post(server, TestFrames.call(second, PROBE_TOOL), session, false);
        waitUntil("the second call started", () -> probe.entered.get() == 2);

        assertEmpty202(post(server, TestFrames.cancellation(first), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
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

        HttpResponse<String> pong = post(server, TestFrames.ping(id), session, false).get(5, TimeUnit.SECONDS);
        assertTrue("a protocol answer: " + pong.body(), pong.body().contains(echoed));

        CompletableFuture<HttpResponse<String>> signalled = post(server, TestFrames.call(id, PROBE_TOOL), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertTrue(server.interruptToolCall(server.getActiveToolCall(), new UserSignal(SignalType.CANCEL, "Stop")));
        HttpResponse<String> signal = signalled.get(5, TimeUnit.SECONDS);
        assertTrue("the signal answer: " + signal.body(), signal.body().contains(echoed));
        probe.release.release(1);
        waitUntil("the signalled operation returned", () -> probe.finished.get() == 1);
        waitUntil("its permit is back",
            () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);

        probe.failWith.set(new IllegalStateException("probe failure"));
        probe.release.release(1);
        HttpResponse<String> failure = post(server, TestFrames.call(id, PROBE_TOOL), session, false).get(5, TimeUnit.SECONDS);
        assertTrue("the error answer: " + failure.body(), failure.body().contains("\"error\""));
        assertTrue("the error answer: " + failure.body(), failure.body().contains(echoed));
    }

    @Test
    public void aCancellationNamesItsCallByTheLiteralNotByARoundedValue() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, TestFrames.call("1.25", PROBE_TOOL), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        // A fraction is keyed by its text on every transport: 1.250 is another id here as on stdio and the proxy.
        assertEmpty202(post(server, TestFrames.cancellation("1.250"), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertFalse("1.250 does not name the call 1.25", Poller.sees(call::isDone, 300));
        assertEmpty202(post(server, TestFrames.cancellation("1.25"), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCancellationWhoseIdOnlyRoundsToAnotherDoesNotSuppressThatCall() throws Exception
    {
        // Not 1: a double cannot tell, the id as written can.
        String almostOne = "1." + "0".repeat(30) + "1";
        assertEmpty202(post(server, TestFrames.cancellation(almostOne), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        // Longer than a mark keeps: it leaves nothing behind at all.
        int marks = server.cancellationMarkCount();
        String tooLong = "1." + "0".repeat(WireIds.MAX_MARK_ID_CHARS) + "1";
        assertEmpty202(post(server, TestFrames.cancellation(tooLong), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEquals("an id longer than a mark keeps leaves no mark", marks, server.cancellationMarkCount());

        probe.release.release(1);
        HttpResponse<String> answer = post(server, TestFrames.call("1", PROBE_TOOL), session, false).get(5, TimeUnit.SECONDS);
        assertEquals("the call with id 1 was never cancelled: " + answer.body(), 200, answer.statusCode());
        assertEquals(1, probe.entered.get());
    }

    @Test
    public void deleteDoesNotEndAnAdmittedCallButRefusesTheSessionAfterwards() throws Exception
    {
        CompletableFuture<HttpResponse<String>> call = post(server, toolCall("e-1"), session, false);
        waitUntil("started", () -> probe.entered.get() == 1);
        assertEquals(200, send(server, "DELETE", null, session).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        assertEquals(404, post(server, TestFrames.ping(TestFrames.quoted("e-ping")), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        assertEquals(404, post(server, cancellation("e-1"), session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "e-1", false);
    }

    @Test
    public void aPostThatPassedTheSessionLookupBeforeDeleteFinishes() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked, toolCall("e-2"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        assertEquals(200, send(hooked, "DELETE", null, hooked.session).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        hooked.proceed.countDown();
        probe.release.release(1);
        assertResult(call.get(5, TimeUnit.SECONDS), "e-2", false);
    }

    @Test
    public void aCancellationMadeBeforeDeleteStillStopsAnAdmittedCall() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked, toolCall("e-3"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        // The call passed the session lookup; its cancellation and then DELETE arrive before it registers.
        assertEmpty202(post(hooked, cancellation("e-3"), hooked.session, false).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEquals(200, send(hooked, "DELETE", null, hooked.session).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).statusCode());
        hooked.proceed.countDown();
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the cancelled write must not start", 0, probe.entered.get());
    }

    // ---------------------------------------------------------------- stop vs handoff, restart

    @Test
    public void aHandoffRacingTheStopIsRefusedAndNeverStarts() throws Exception
    {
        Hooked hooked = hookedServer();
        CompletableFuture<HttpResponse<String>> call = post(hooked, toolCall("g-stop-race"), hooked.session, false);
        assertTrue(hooked.atRegistration.await(5, TimeUnit.SECONDS));
        Thread stopper = new Thread(() -> hooked.stop(ServerLifecycleReason.EDT_SHUTDOWN));
        stopper.start();
        waitUntil("the stop closed the listener's calls", () -> !hooked.getDeferredHttpCalls().mayStart());
        hooked.proceed.countDown();
        stopper.join(5000);
        assertStoppedBeforeItStarted(call, "g-stop-race");
        assertEquals("a refused handoff never runs", 0, probe.entered.get());
        waitUntil("permit back", () -> hooked.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertTrue(hooked.getDeferredHttpCalls().isEmpty());
    }

    @Test
    public void stoppingEndsDeferredExchangesAndARestartCountsTheStillRunningOperations() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        Semaphore oldGate = probe.gate("g-3-");
        Semaphore newGate = probe.gate("g-new-");
        List<CompletableFuture<HttpResponse<String>>> old = fillSlots(server, session, PROBE_TOOL, 3, "g-3-");
        server.stop(ServerLifecycleReason.EDT_SHUTDOWN);
        for (int i = 0; i < old.size(); i++)
        {
            assertStoppedWhileItRan(old.get(i), "g-3-" + (i + 1));
        }
        // The client reads the answer before the delivery thread runs the call's cleanup.
        waitUntil("the stopped calls are no longer deferred", () -> server.getDeferredHttpCalls().isEmpty());
        assertTrue("the row of an answered stop is still interrupted", onlyRow("g-3-1").isInterrupted());
        // and holds the answer that was delivered
        ToolAnswers.assertStoppedWhileItRan(onlyRow("g-3-1").getResponseJson());

        // The three old operations stay latched across the restart: only 5 new ones fit.
        server.start(0, probe);
        String fresh = initialize(server);
        int fit = EXECUTION_SLOTS - old.size();
        List<CompletableFuture<HttpResponse<String>>> fresh5 = fillSlots(server, fresh, PROBE_TOOL, fit, "g-new-");
        CompletableFuture<HttpResponse<String>> sixth = post(server, toolCall(GatedDispatcher.afterSlots("g-new-", fit)),
            fresh, false);
        waitUntil("the restarted listener counts the old operations: the 6th waits",
            () -> server.laneFor(PROBE_TOOL).queued() == 1);
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        // The new listener's calls finish first (the 6th runs on the permit the first of them frees): only the
        // stopped listener's three operations are left.
        newGate.release(fit + 1);
        for (int i = 0; i < fit; i++)
        {
            assertEquals(200, fresh5.get(i).get(5, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(200, sixth.get(5, TimeUnit.SECONDS).statusCode());
        waitUntil("the five new permits back", () -> server.laneFor(PROBE_TOOL).availablePermits() == fit);
        assertFalse("the stopped listener's operations still hold their execution leases",
            drained.await(300, TimeUnit.MILLISECONDS));
        oldGate.release(old.size());
        waitUntil("permits back", () -> server.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertTrue("every lease of the stopped and the new listener came back", drained.await(5, TimeUnit.SECONDS));
    }

    // ---------------------------------------------------------------- recovery with a real lifetime

    @Test
    public void theDrainWaitsForTheDeferredDeliveryNotOnlyForTheOperation() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        CountDownLatch gate = new CountDownLatch(1);
        Hooked hooked = hooked();
        McpServer gated = hooked;
        String gatedSession = hooked.session;
        hooked.deliveryHeldUntil = gate;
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
            assertTrue(refused.body(), refused.body().contains(McpConstants.HOST_SHUTTING_DOWN));
            assertEquals(1, probe.entered.get());
        }
        finally
        {
            gate.countDown();
        }
        assertSignal(call.get(5, TimeUnit.SECONDS), "f-1");
        assertTrue("the drain completes once the delivery lease is back", drained.await(5, TimeUnit.SECONDS));
        assertEquals(EXECUTION_SLOTS, gated.laneFor(PROBE_TOOL).availablePermits());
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
            out.write(("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + server.boundPort() + "\r\nContent-Type: application/json\r\n"
                + "Accept: application/json, text/event-stream\r\n" + McpConstants.HEADER_SESSION_ID + ": " + session
                + "\r\nContent-Length: "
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
        String timedOut = toolErrorText(response, "g-2");
        ToolAnswers.assertOutcomeUnknown(timedOut);
        assertTrue(timedOut, timedOut.startsWith(String.format(java.util.Locale.ROOT, McpConstants.OPERATION_DID_NOT_FINISH, PROBE_TOOL,
            TimeUnit.MILLISECONDS.toSeconds(quick.deferredResponseDeadlineMs))));
        assertEquals("the operation still runs", EXECUTION_SLOTS - 1,
            quick.laneFor(PROBE_TOOL).availablePermits());
        waitUntil("the deadline response was delivered", () -> quick.getDeferredHttpCalls().isEmpty());
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertFalse("the operation still holds its execution lease", drained.await(300, TimeUnit.MILLISECONDS));
        probe.release.release(1);
        assertTrue("the drain completes when the operation returns", drained.await(5, TimeUnit.SECONDS));
        waitUntil("permit back", () -> quick.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        assertTrue(onlyRow("g-2").isInterrupted());
        waitUntil("the late result on the same row", () -> onlyRow("g-2").getBackgroundOutcome() != null);
        assertEquals("success", onlyRow("g-2").getBackgroundOutcome().getStatus());
    }

    @Test
    public void aCallWhoseDeadlineCannotBeInstalledNeverStarts() throws Exception
    {
        HeadlessLifetime lifetime = headless();
        AtomicInteger attempts = new AtomicInteger();
        Hooked hooked = hooked();
        McpServer noTimer = hooked;
        String noTimerSession = hooked.session;
        hooked.refusesTimer = delay -> attempts.incrementAndGet() > 0;
        HttpResponse<String> response = post(noTimer, toolCall("g-5"), noTimerSession, false).get(5, TimeUnit.SECONDS);
        assertEquals(1, attempts.get());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("g-5", envelope.get("id").getAsString());
        ToolAnswers.assertNotRun(response.body());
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
        Hooked hooked = hooked();
        McpServer signalled = hooked;
        String signalledSession = hooked.session;
        hooked.atPublication = call -> signalled.interruptToolCall(call, new UserSignal(SignalType.BACKGROUND, "Return"));
        HttpResponse<String> response = post(signalled, toolCall("s-published"), signalledSession, false)
            .get(5, TimeUnit.SECONDS);
        assertSignal(response, "s-published");
        waitUntil("the operation runs", () -> probe.entered.get() == 1);
        probe.release.release(1);
        waitUntil("background outcome", () -> onlyRow("s-published").getBackgroundOutcome() != null);
        assertTrue(onlyRow("s-published").isInterrupted());
        assertEquals("success", onlyRow("s-published").getBackgroundOutcome().getStatus());
        waitUntil("permit back",
            () -> signalled.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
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
        assertEquals("the answer answers its request", id, envelope.get("id").getAsString());
        ToolAnswers.assertNotRun(response.body());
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
        assertEquals(McpConstants.ERROR_INTERNAL, envelope.getAsJsonObject("error").get("code").getAsInt());
        assertRecovered(server, lifetime, id);
    }

    /** Permit, call registry and both leases are back, and the call has exactly one history row. */
    private void assertRecovered(McpServer target, HeadlessLifetime lifetime, String id) throws Exception
    {
        waitUntil("permit back", () -> target.laneFor(PROBE_TOOL).availablePermits() == EXECUTION_SLOTS);
        waitUntil("call no longer deferred", () -> target.getDeferredHttpCalls().isEmpty());
        waitUntil("call no longer registered for cancellation", () -> target.registeredCallCount() == 0);
        probe.awaitWorkersGone();
        CountDownLatch drained = new CountDownLatch(1);
        lifetime.requestShutdown(drained::countDown);
        assertTrue("every lease of the call came back", drained.await(5, TimeUnit.SECONDS));
        onlyRow(id);
    }

    /**
     * A complete empty {@code 202}. The JDK's server completes a response only as it ends the exchange - with no
     * body ({@link ToolCallResponder.Http#sendEmpty202}) at once, with a chunked one at
     * its close - so an exchange answered so is no longer counted as open, and {@code HttpServer.stop} does not
     * wait for it. An exchange closed without a response, which the JDK keeps counting, fails here instead: its
     * client gets no response at all.
     */
    private static void assertEmpty202(HttpResponse<String> response)
    {
        assertEquals("expected an empty 202, got: " + response.body(), 202, response.statusCode());
        assertTrue("no JSON-RPC message: " + response.body(), response.body().isEmpty());
    }

    /** The listener stopped before the call's operation began: a tool error that says nothing ran. */
    private static void assertStoppedBeforeItStarted(CompletableFuture<HttpResponse<String>> call, String id)
        throws Exception
    {
        ToolAnswers.assertStoppedBeforeItStarted(toolErrorText(call.get(5, TimeUnit.SECONDS), id));
    }

    /** The listener stopped while the call's operation ran: a tool error that says its outcome is unknown. */
    private static void assertStoppedWhileItRan(CompletableFuture<HttpResponse<String>> call, String id)
        throws Exception
    {
        ToolAnswers.assertStoppedWhileItRan(toolErrorText(call.get(5, TimeUnit.SECONDS), id));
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
        String text = toolErrorText(response, id);
        ToolAnswers.assertNotStarted(text);
        assertTrue(text, text.contains(why));
        assertTrue(text, text.contains("EDT is busy with"));
        // What to do depends on the lane: McpServerCallLifecycleTest pins each.
        assertTrue("it says what to do: " + text,
            text.contains(McpConstants.RETRY_SAME_CALL_LATER));
    }

    /** HTTP 200 with a tool error result that answers the call {@code id}; returns the text the agent reads. */
    private static String toolErrorText(HttpResponse<String> response, String id)
    {
        assertEquals(response.body(), 200, response.statusCode());
        JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(id, envelope.get("id").getAsString());
        JsonObject result = envelope.getAsJsonObject("result");
        assertTrue(response.body(), result.get("isError").getAsBoolean());
        return ToolAnswers.textOf(result);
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
            // One message event, framed by the one SSE writer: its id and data are read back and the frame rebuilt.
            String[] lines = body.split("\n", 4);
            long eventId = Long.parseLong(lines[1].substring(lines[1].indexOf(' ') + 1));
            String data = lines[2].substring(lines[2].indexOf(' ') + 1);
            assertEquals(ToolCallResponder.Http.sseEvent(eventId, data), body);
            body = data;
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

    /** A hooked server whose registration of every call waits for the test. */
    private Hooked hookedServer() throws Exception
    {
        Hooked hooked = hooked();
        hooked.registrationWaits = call -> true;
        return hooked;
    }

    /** @param onlyId the id of the one call whose registration waits for the test */
    private Hooked hookedServer(String onlyId) throws Exception
    {
        Hooked hooked = hooked();
        hooked.registrationWaits = call -> onlyId.equals(String.valueOf(call.getRequestId()));
        return hooked;
    }

    /** A hooked server whose hooks all run the production steps until the test sets one. */
    private Hooked hooked() throws Exception
    {
        return hooked(target -> { });
    }

    /** @param configure sets what the server reads when it starts */
    private Hooked hooked(java.util.function.Consumer<McpServer> configure) throws Exception
    {
        Hooked hooked = new Hooked();
        configure.accept(hooked);
        start(hooked, probe);
        hooked.session = initialize(hooked);
        return hooked;
    }

    private HeadlessLifetime headless() throws Exception
    {
        HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { });
        swap = ActivatorSwap.headless(lifetime);
        return lifetime;
    }

    private McpServer start(McpServer target, GatedDispatcher dispatcher) throws IOException
    {
        target.start(0, dispatcher);
        servers.add(target);
        if (!probes.contains(dispatcher))
        {
            probes.add(dispatcher);
        }
        return target;
    }

    /** Takes every execution slot with calls of the probe tool, all of them started. */
    private List<CompletableFuture<HttpResponse<String>>> fillSlots(McpServer target, String sessionId, String prefix)
        throws InterruptedException
    {
        return fillSlots(target, sessionId, PROBE_TOOL, EXECUTION_SLOTS, prefix);
    }

    /** Takes every slot of the lane of {@code tool}: see {@link GatedDispatcher#fillSlots}. */
    private List<CompletableFuture<HttpResponse<String>>> fillSlots(McpServer target, String sessionId, String tool,
        int permits, String prefix) throws InterruptedException
    {
        return probe.fillSlots(prefix, permits, id -> post(target, callOf(tool, id), sessionId, false));
    }

    /** The id of the call after those {@link #fillSlots} started under {@code prefix} on the execution slots. */
    private static String afterSlots(String prefix)
    {
        return GatedDispatcher.afterSlots(prefix, EXECUTION_SLOTS);
    }

    private String initialize(McpServer target) throws Exception
    {
        HttpResponse<String> response = post(target, TestFrames.initialize(TestFrames.quoted("init")), null, false)
            .get(5, TimeUnit.SECONDS);
        assertEquals(response.body(), 200, response.statusCode());
        return response.headers().firstValue(McpConstants.HEADER_SESSION_ID).orElseThrow();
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
            builder.header(McpConstants.HEADER_SESSION_ID, sessionId);
        }
        return client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A call of the probe tool under a string id. */
    private static String toolCall(String id)
    {
        return callOf(PROBE_TOOL, id);
    }

    /** A call of {@code tool} under a string id; the dispatcher answers it like the probe tool. */
    private static String callOf(String tool, String id)
    {
        return TestFrames.call(TestFrames.quoted(id), tool);
    }

    /** The cancellation of the call with this string id. */
    private static String cancellation(String id)
    {
        return TestFrames.cancellation(TestFrames.quoted(id));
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

    /**
     * Waits until the dispatch pool has handled every request it took. A call is admitted on its request's own
     * thread, so once that thread is done the admission and everything it would have left behind - a place in the
     * queue, a timer - can be looked for; until then their absence proves nothing.
     */
    private static void awaitRequestsHandled(McpServer target) throws InterruptedException
    {
        java.util.concurrent.ThreadPoolExecutor pool = target.getMainExecutor();
        waitUntil("every request was handled", () -> pool.getCompletedTaskCount() == pool.getTaskCount());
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
}
