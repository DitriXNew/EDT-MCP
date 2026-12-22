/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.toolCallRequest;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;

/**
 * What the proxy tells an agent when a forwarded call fails. Before the call is handed to its EDT nothing ran and
 * repeating it is safe; after that its outcome is unknown, and a text that invites a retry would have the agent
 * repeat a write that may have happened. A test whose EDT is meant not to answer in time restarts the proxy with a
 * one-second timeout for forwarded calls ({@link #timeOutForwardedCallsAfterOneSecond}); the others keep the fixture's,
 * which no answer of theirs comes near.
 */
public class ProxyOutcomeUnknownIT
{
    private static final String PROJECT = ProxyRoutingIT.PROJECT_A;
    private static final String WORKSPACE = "/work/edt-a"; //$NON-NLS-1$

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backend;
    private ProxyRoutingIT.ProxyFixture proxy;
    private McpProxyHandler handler;

    @Before
    public void setUp() throws Exception
    {
        backend = FakeBackend.startedWithOwnSessions(0, PROJECT);
        startProxy(new ProxyRoutingIT.ProxyFixture(backend.getPort(), backend.getPort()));
    }

    /** Stops the proxy the test has, if any, and starts this one in its place. */
    private void startProxy(ProxyRoutingIT.ProxyFixture fixture)
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        proxy = fixture;
        proxy.start();
        handler = proxy.handler();
    }

    /** Restarts the proxy with a one-second timeout for forwarded calls, for a test whose EDT does not answer in time. */
    private void timeOutForwardedCallsAfterOneSecond()
    {
        int port = backend.getPort();
        startProxy(new ProxyRoutingIT.ProxyFixture(ProxyConfig.parse(new String[] {
            "--port", "0", "--scan", port + "-" + port, "--refresh", "3600", "--timeout", "1" }, Map.of()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
    }

    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(backend);
    }

    @Test
    public void aCallItsEdtDoesNotAnswerInTimeIsReportedAsOutcomeUnknownAndTheEdtIsNotRescanned()
    {
        timeOutForwardedCallsAfterOneSecond();
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();
        // The backend takes the call and stays silent far longer than the proxy waits.
        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(51, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT)).handledBy(handler);

        assertEquals(List.of(200), call.headerWrites());
        String answer = call.body();
        assertEquals("the EDT ran the call", 1, backend.waitingCalls()); //$NON-NLS-1$
        assertTrue(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        McpTestClient.assertOutcomeUnknown(answer);
        assertTrue("it names the EDT that has the call: " + answer, answer.contains(":" + backend.getPort())); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("this EDT reported no workspace, so the agent is sent where it can find one: " + answer, //$NON-NLS-1$
            answer.contains(ProjectRouter.TOOL_ROUTER_STATUS) && answer.contains(McpWire.TOOL_GET_MCP_HISTORY));
        assertEquals("a busy EDT is not a dead one: no rescan", scans, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void anAnswerTooLargeToBufferBeforeTheCallIsNoEdtThatStoppedResponding()
    {
        String session = RecordingExchange.openSession(handler);
        int scans = proxy.registry().scanCount();
        // The handshake of this client's backend session meets an answer larger than the proxy can hold.
        backend.setAnswerPadding(McpProxyHandler.MAX_BODY_BYTES);

        String answer = McpTestClient.errorText(Json.parseObject(RecordingExchange
            .post(session, toolCallRequest(61, FakeBackend.TOOL_ECHO_PORT, PROJECT)).handledBy(handler).body()));

        McpTestClient.assertNotSent(answer, false);
        assertTrue("it says what happened: " + answer, answer.contains(String.format(java.util.Locale.ROOT, McpWire.RESPONSE_TOO_LARGE, //$NON-NLS-1$
            McpWire.METHOD_INITIALIZE, Backend.label(backend.getPort()), McpProxyHandler.MAX_BODY_BYTES)));
        assertTrue("why, that it was not sent, then what to do: " + answer, //$NON-NLS-1$
            answer.strip().endsWith(McpWire.NOT_SENT + " " + McpWire.NOTHING_RAN + " " //$NON-NLS-1$ //$NON-NLS-2$
                + McpWire.sentence(McpWire.CALL_EDT_DIRECTLY)));
        assertFalse("the EDT answered: " + answer, answer.contains(McpProxyHandler.STOPPED_RESPONDING)); //$NON-NLS-1$
        assertFalse("the same answer comes again: " + answer, answer.contains("retry")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("an EDT that answered is not rescanned", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        assertTrue("the call was not sent", backend.toolCallIds(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void anOutcomeUnknownTextNamesTheWorkspaceWhoseHistoryHoldsTheCall()
    {
        timeOutForwardedCallsAfterOneSecond();
        // Through the proxy get_mcp_history goes to whichever EDT its workspace selects, so the text must name it.
        backend.setWorkspace(WORKSPACE);
        proxy.registry().refresh();
        String session = RecordingExchange.openSession(handler);

        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(60, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT)).handledBy(handler);

        String answer = McpTestClient.errorText(Json.parseObject(call.body()));
        McpTestClient.assertOutcomeUnknown(answer);
        assertTrue("it says how to reach that EDT's history: " + answer, //$NON-NLS-1$
            answer.contains("Pass workspace '" + WORKSPACE + "' to " + McpWire.TOOL_GET_MCP_HISTORY)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aCallItsEdtEndsWithoutAResultThoughItsClientDidNotCancelItIsAnsweredOutcomeUnknown()
    {
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();

        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(59, FakeBackend.TOOL_END_WITHOUT_RESULT, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals("a JSON-RPC answer, not the empty 202 of a cancelled call", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        McpTestClient.assertOutcomeUnknown(answer);
        assertTrue("the EDT had the call: " + answer, answer.contains("the EDT ended the call without a result")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the EDT answered: no rescan", scans, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aProjectListingItsEdtDoesNotAnswerInTimeNamesThatEdtAndRescansNothing()
    {
        timeOutForwardedCallsAfterOneSecond();
        String session = RecordingExchange.openSession(handler);
        int scans = proxy.registry().scanCount();
        // A busy EDT: it answers its health probe, and lists its projects only once the test is over.
        try (FakeBackend.RequestGate busy = backend.holdListings())
        {
            RecordingExchange listing = RecordingExchange.post(session,
                McpTestClient.toolCallRequest("61", ProjectRouter.TOOL_LIST_PROJECTS, null)).handledBy(handler); //$NON-NLS-1$

            String answer = McpTestClient.errorText(Json.parseObject(listing.body()));
            assertTrue(answer, answer.contains(Backend.label(backend.getPort()) + " " + McpWire.UNANSWERED_PROJECT_LISTING)); //$NON-NLS-1$
            assertEquals("a busy EDT is not a dead one: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        }
    }

    @Test
    public void aToolListItsEdtDoesNotAnswerInTimeRescansNothing()
    {
        timeOutForwardedCallsAfterOneSecond();
        String session = RecordingExchange.openSession(handler);
        int scans = proxy.registry().scanCount();
        try (FakeBackend.RequestGate held = backend.pauseNextRequest())
        {
            RecordingExchange list =
                RecordingExchange.post(session, McpTestClient.toolsListRequest("62")).handledBy(handler); //$NON-NLS-1$

            assertEquals("the EDT got the request", 0, held.entered.getCount()); //$NON-NLS-1$
            assertEquals("a busy EDT is not a dead one: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
            assertFalse("so it does not say it rescanned: " + list.body(), list.body().contains(McpProxyHandler.RESCANNED));
        }
    }

    @Test
    public void aConnectionThatBreaksAfterTheCallWasSentIsOutcomeUnknownAndTheBackendsAreRescanned()
    {
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();
        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(52, FakeBackend.TOOL_DROP_CONNECTION, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        McpTestClient.assertOutcomeUnknown(answer);
        assertEquals("a broken connection may be a dead EDT: rescanned", scans + 1, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aResponseThatBreaksOffMidRelayIsOutcomeUnknownForEveryClient() throws Exception
    {
        // A client that takes structuredContent, and one that opted out of it and has its answers rewritten: the
        // proxy holds the answer for both before it writes anything, so a break-off is still its to answer for.
        for (JsonObject capabilities : List.of(new JsonObject(), McpTestClient.structuredContentOptOut()))
        {
            McpTestClient client = new McpTestClient(proxy.port());
            client.handshake(capabilities);
            int scans = backend.listProjectsCount();
            try (ProblemLog problems = ProblemLog.of(McpProxyHandler.class))
            {
                HttpResponse<String> call = client.send(toolCallRequest(54, FakeBackend.TOOL_CUT_RESPONSE, PROJECT));

                String answer = call.body();
                assertEquals(capabilities + ": " + answer, 200, call.statusCode());
                assertTrue(capabilities + ": " + answer, McpTestClient.isToolError(answer));
                McpTestClient.assertOutcomeUnknown(answer);
                assertTrue("the EDT had taken the call: " + answer, answer.contains("its response broke off")); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue("it names that EDT: " + answer, answer.contains(Backend.label(backend.getPort()))); //$NON-NLS-1$
                assertEquals("a response that breaks off may be a dead EDT: rescanned", scans + 1, //$NON-NLS-1$
                    backend.listProjectsCount());
                problems.assertNone("an answer the client is told about"); //$NON-NLS-1$
            }
        }
    }

    /** A request that is no tool call runs no tool: told that it was sent and its outcome is unknown, no more. */
    @Test
    public void aResponseToAnotherMethodThatBreaksOffIsAJsonRpcErrorSayingOutcomeUnknown() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();

        HttpResponse<String> call =
            client.send(McpTestClient.requestMessage("63", FakeBackend.METHOD_CUT_RESPONSE, null)); //$NON-NLS-1$

        String answer = call.body();
        assertEquals(answer, 200, call.statusCode());
        assertTrue("a JSON-RPC error: " + answer, Json.isJsonRpcError(Backend.stripSseFraming(answer))); //$NON-NLS-1$
        McpTestClient.assertOutcomeUnknownForNoToolCall(answer);
        assertTrue("it names that EDT: " + answer, answer.contains(Backend.label(backend.getPort()))); //$NON-NLS-1$
    }

    /**
     * A request that is no tool call, whose EDT's answer to the handshake before it is larger than the proxy can
     * buffer, is told why and that nothing ran - not that the proxy did not send a call, nor that retrying is safe.
     */
    @Test
    public void anAnswerTooLargeToBufferBeforeARequestOfAnotherMethodIsToldWhyAndThatNothingRan()
    {
        String session = RecordingExchange.openSession(handler);
        backend.setAnswerPadding(McpProxyHandler.MAX_BODY_BYTES);

        String answer = Json.parseObject(RecordingExchange
            .post(session, McpTestClient.requestMessage("65", "resources/list", null)).handledBy(handler).body()) //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject(McpWire.KEY_ERROR).get(McpWire.KEY_MESSAGE).getAsString();

        McpTestClient.assertNothingRanForNoToolCall(answer);
        assertTrue("why, that nothing ran, then what to do: " + answer, //$NON-NLS-1$
            answer.strip().endsWith(String.format(java.util.Locale.ROOT, McpWire.RESPONSE_TOO_LARGE,
                McpWire.METHOD_INITIALIZE, Backend.label(backend.getPort()), McpProxyHandler.MAX_BODY_BYTES) + ". "
                + McpWire.NOTHING_RAN + " " + McpWire.sentence(McpWire.CALL_EDT_DIRECTLY))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anAnswerLargerThanTheProxyHoldsIsRelayedWholeUnderItsLength() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();

        HttpResponse<String> call =
            client.send(toolCallRequest(64, FakeBackend.TOOL_LARGE_ANSWER, PROJECT), McpTestClient.ACCEPT_JSON);

        assertEquals(200, call.statusCode());
        JsonObject answer = Json.parseObject(call.body());
        assertEquals("the whole answer, as the EDT sent it", McpProxyHandler.MAX_BODY_BYTES, //$NON-NLS-1$
            McpTestClient.structuredContent(answer).get("padding").getAsString().length()); //$NON-NLS-1$
        assertEquals("under its length", call.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length, //$NON-NLS-1$
            call.headers().firstValueAsLong(McpWire.HEADER_CONTENT_LENGTH).orElse(-1));
    }

    @Test
    public void aLargeAnswerThatBreaksOffPastWhatTheProxyHoldsReachesTheClientAsATransportError() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();

        try (ProblemLog problems = ProblemLog.of(McpProxyHandler.class))
        {
            try
            {
                HttpResponse<String> call = client.send(toolCallRequest(65, FakeBackend.TOOL_LARGE_ANSWER_CUT, PROJECT));
                fail("a short answer reached the client as a complete one: " + call.statusCode() + ", " //$NON-NLS-1$ //$NON-NLS-2$
                    + call.body()); //$NON-NLS-1$
            }
            catch (java.io.IOException expected)
            {
                // Short of its length: the proxy closed the connection, as the EDT closed its own.
            }
            Poller.waitUntil("the break-off the client cannot be told about is logged, naming the EDT", //$NON-NLS-1$
                () -> problems.records().stream()
                    .anyMatch(record -> record.getMessage().contains(Backend.label(backend.getPort()))));
        }
    }

    @Test
    public void anAnswerLargerThanTheProxyHoldsAndWithoutALengthIsOutcomeUnknown() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();

        HttpResponse<String> call =
            client.send(toolCallRequest(66, FakeBackend.TOOL_LARGE_ANSWER_WITHOUT_LENGTH, PROJECT));

        assertLargeAnswerOutcomeUnknown(call);
    }

    @Test
    public void anAnswerTooLargeToRewriteForAnOptedOutClientIsOutcomeUnknown() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake(McpTestClient.structuredContentOptOut());

        HttpResponse<String> call = client.send(toolCallRequest(67, FakeBackend.TOOL_LARGE_ANSWER, PROJECT));

        assertLargeAnswerOutcomeUnknown(call);
        assertFalse("without the field this client opted out of", //$NON-NLS-1$
            call.body().contains('"' + McpWire.KEY_STRUCTURED_CONTENT + "\":")); //$NON-NLS-1$
    }

    @Test
    public void anAnswerTooDeepToRewriteForAnOptedOutClientIsOutcomeUnknown() throws Exception
    {
        for (String accept : new String[] { McpTestClient.ACCEPT_JSON, McpWire.TEXT_EVENT_STREAM })
        {
            McpTestClient client = new McpTestClient(proxy.port());
            client.handshake(McpTestClient.structuredContentOptOut());

            String answer = client.send(toolCallRequest(68, FakeBackend.TOOL_DEEP_ANSWER, PROJECT), accept).body();

            McpTestClient.assertOutcomeUnknown(answer);
            assertTrue("it says why: " + answer, answer.contains("nests deeper than " + Json.MAX_DEPTH)); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(accept, answer.contains('"' + McpWire.KEY_STRUCTURED_CONTENT + "\":{\"deep")); //$NON-NLS-1$
        }
    }

    /** The answer to a call whose EDT answered more than the proxy can pass on. */
    private void assertLargeAnswerOutcomeUnknown(HttpResponse<String> call)
    {
        String answer = call.body();
        assertEquals(answer, 200, call.statusCode());
        assertTrue(answer, McpTestClient.isToolError(answer));
        McpTestClient.assertOutcomeUnknown(answer);
        assertTrue("it names that EDT: " + answer, answer.contains(Backend.label(backend.getPort()))); //$NON-NLS-1$
        assertTrue("it says why: " + answer, answer.contains(String.valueOf(McpProxyHandler.MAX_BODY_BYTES))); //$NON-NLS-1$
        assertFalse("nothing invites a retry of a call that ran: " + answer, //$NON-NLS-1$
            answer.contains("Narrow") || answer.contains("connect without")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aWorkerInterruptedAfterItsCallWasSentAnswersOutcomeUnknown() throws Exception
    {
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(57, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT));
        boolean[] interruptKept = new boolean[1];
        call.whenAnswerBegins(() -> interruptKept[0] = Thread.currentThread().isInterrupted());
        Thread client = new Thread(() -> call.handledBy(handler));
        client.start();
        Poller.waitUntil("the EDT runs the call", () -> backend.waitingCalls() == 1); //$NON-NLS-1$

        // The thread that waits on the EDT is one of that EDT's, not the one that took the request.
        Thread worker = Thread.getAllStackTraces().keySet().stream()
            .filter(thread -> thread.getName().startsWith("edt-mcp-proxy-calls-:" + backend.getPort() + "-")) //$NON-NLS-1$ //$NON-NLS-2$
            .findFirst().orElseThrow();
        worker.interrupt();
        client.join(Poller.PATIENCE_MS);

        String answer = call.body();
        assertEquals("a tool result the agent reads, not a bare 500: " + answer, List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        McpTestClient.assertOutcomeUnknown(answer);
        assertTrue("the EDT had taken the call: " + answer, answer.contains(Backend.label(backend.getPort()))); //$NON-NLS-1$
        assertTrue("the interrupt is kept while the answer is written", interruptKept[0]); //$NON-NLS-1$
        assertEquals("an interrupted worker tells nothing about the EDT: no rescan", scans, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aCallThatCannotConnectToItsEdtSaysNothingRan()
    {
        // A connection the proxy keeps open to the EDT would let the call go out before the proxy sees it closed.
        backend.closeConnectionsAfterEachAnswer();
        startProxy(new ProxyRoutingIT.ProxyFixture(backend.getPort(), backend.getPort()));
        String session = RecordingExchange.openSession(handler);
        RecordingExchange warmUp = RecordingExchange.post(session, toolCallRequest(55, FakeBackend.TOOL_ECHO_PORT, PROJECT)).handledBy(handler);
        assertFalse(warmUp.body(), McpTestClient.isToolError(warmUp.body())); //$NON-NLS-1$
        // The EDT is gone, and the proxy has not rescanned yet: the client's backend session is still cached, so
        // the call fails only when it is handed over - on a connection that cannot be made.
        int port = backend.getPort();
        stopQuietly(backend);

        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(56, FakeBackend.TOOL_ECHO_PORT, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        McpTestClient.assertNotSent(answer, true);
        String text = McpTestClient.errorText(Json.parseObject(answer));
        assertFalse("it says what happened, even when the failure carries no message: " + text, //$NON-NLS-1$
            text.contains("null")); //$NON-NLS-1$
        assertTrue("it names the EDT as every other text does: " + text, //$NON-NLS-1$
            text.contains(Backend.label(port) + McpProxyHandler.STOPPED_RESPONDING)); //$NON-NLS-1$
    }

    @Test
    public void aMethodThatIsNoToolCallFailsWithAJsonRpcErrorNotAToolResult()
    {
        String session = RecordingExchange.openSession(handler);
        backend.setRefusesInitialize(true);
        RecordingExchange request = RecordingExchange
            .post(session, McpTestClient.requestMessage("58", "resources/list", null)).handledBy(handler); //$NON-NLS-1$ //$NON-NLS-2$

        String answer = request.body();
        assertEquals(List.of(200), request.headerWrites());
        assertTrue("a JSON-RPC error: " + answer, answer.contains("\"error\"") && answer.contains("-32000")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("not a tool result: " + answer, answer.contains("isError")); //$NON-NLS-1$ //$NON-NLS-2$
        McpTestClient.assertNothingRanForNoToolCall(answer);
        assertRefusedSessionIsOnlyTheReason(answer, McpWire.NOTHING_RAN);
    }

    @Test
    public void aCallThatFailsBeforeItIsSentSaysNothingRan()
    {
        String session = RecordingExchange.openSession(handler);
        // The client's first call opens its backend session, and the backend refuses that handshake.
        backend.setRefusesInitialize(true);
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(53, FakeBackend.TOOL_ECHO_PORT, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue(answer, McpTestClient.isToolError(answer)); //$NON-NLS-1$
        McpTestClient.assertNotSent(answer, true);
        assertRefusedSessionIsOnlyTheReason(answer, McpWire.NOT_SENT);
        assertTrue("the call never reached the backend", backend.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * The EDT refused the proxy's session at its session limit: its words are why, and the advice that came with them
     * - for the client of that session, the proxy - does not reach the agent, which gets the proxy's own.
     *
     * @param then what the answer says right after why
     */
    private void assertRefusedSessionIsOnlyTheReason(String answer, String then)
    {
        assertTrue("the EDT's words, as why: " + answer, answer.contains(Backend.label(backend.getPort()) + " " //$NON-NLS-1$ //$NON-NLS-2$
            + McpWire.REFUSED_SESSION + ": " + FakeBackend.SESSION_LIMIT_REASON + ". " + then)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("not its advice to its own client: " + answer, answer.contains("DELETE /mcp")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("it did not stop responding: " + answer, answer.contains(McpProxyHandler.STOPPED_RESPONDING)); //$NON-NLS-1$
    }
}
