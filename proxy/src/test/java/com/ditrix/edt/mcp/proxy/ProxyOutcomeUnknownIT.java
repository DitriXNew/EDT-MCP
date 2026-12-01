/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.toolCallRequest;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/**
 * What the proxy tells an agent when a forwarded call fails. Before the call is handed to its EDT nothing ran and
 * repeating it is safe; after that its outcome is unknown, and a text that invites a retry would have the agent
 * repeat a write that may have happened. The proxy runs with a one-second timeout for forwarded calls.
 */
public class ProxyOutcomeUnknownIT
{
    private static final String PROJECT = ProxyRoutingIT.PROJECT_A;
    private static final String ECHO = FakeBackend.TOOL_ECHO_PORT;

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backend;
    private ProxyRoutingIT.ProxyFixture proxy;
    private McpProxyHandler handler;

    @Before
    public void setUp() throws Exception
    {
        int port = reserveFreePorts(1)[0];
        backend = FakeBackend.startedWithOwnSessions(port, PROJECT);
        proxy = new ProxyRoutingIT.ProxyFixture(ProxyConfig.parse(new String[] {
            "--port", "0", "--scan", port + "-" + port, "--refresh", "3600", "--timeout", "1" }, Map.of())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        proxy.start();
        handler = proxy.handler();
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
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();
        // The backend takes the call and stays silent far longer than the proxy waits.
        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(51, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT)).handledBy(handler);

        assertEquals(List.of(200), call.headerWrites());
        String answer = call.body();
        assertEquals("the EDT ran the call", 1, backend.waitingCalls()); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("it says the outcome is unknown: " + answer, answer.contains("outcome is unknown")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("it names the EDT that has the call: " + answer, answer.contains(":" + backend.getPort())); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("it says to check before repeating a write: " + answer, //$NON-NLS-1$
            answer.contains("before repeating")); //$NON-NLS-1$
        assertFalse("it does not invite a retry: " + answer, answer.contains("retry")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a busy EDT is not a dead one: no rescan", scans, backend.listProjectsCount()); //$NON-NLS-1$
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
        assertTrue("it says the outcome is unknown: " + answer, answer.contains("outcome is unknown")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("it does not invite a retry: " + answer, answer.contains("retry")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a broken connection may be a dead EDT: rescanned", scans + 1, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aResponseThatBreaksOffWhileItIsRewrittenForAnOptedOutClientIsOutcomeUnknown()
    {
        // This client declared it cannot take structuredContent, so the proxy buffers the response to rewrite it -
        // and the backend's response breaks off inside that buffering, before anything was written.
        String session = RecordingExchange.openSession(handler, McpTestClient.structuredContentOptOut());
        int scans = backend.listProjectsCount();
        RecordingExchange call = RecordingExchange
            .post(session, toolCallRequest(54, FakeBackend.TOOL_CUT_RESPONSE, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals("one answer, in place of the one that broke off", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("the EDT had taken the call: " + answer, //$NON-NLS-1$
            answer.contains("outcome is unknown") && answer.contains("its response broke off")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("still without the field this client opted out of: " + answer, //$NON-NLS-1$
            answer.contains("structuredContent")); //$NON-NLS-1$
        assertEquals("a response that breaks off may be a dead EDT: rescanned", scans + 1, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aWorkerInterruptedAfterItsCallWasSentAnswersOutcomeUnknown() throws Exception
    {
        String session = RecordingExchange.openSession(handler);
        int scans = backend.listProjectsCount();
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(57, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT));
        boolean[] interruptKept = new boolean[1];
        Thread worker = new Thread(() -> {
            call.handledBy(handler);
            interruptKept[0] = Thread.currentThread().isInterrupted();
        });
        worker.start();
        Await.until("the EDT runs the call", () -> backend.waitingCalls() == 1); //$NON-NLS-1$

        worker.interrupt();
        worker.join(10_000);

        String answer = call.body();
        assertEquals("a tool result the agent reads, not a bare 500: " + answer, List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("the EDT had taken the call: " + answer, answer.contains("outcome is unknown") //$NON-NLS-1$ //$NON-NLS-2$
            && answer.contains(":" + backend.getPort()) && answer.contains("before repeating")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the interrupt is kept for the worker's owner", interruptKept[0]); //$NON-NLS-1$
        assertEquals("an interrupted worker tells nothing about the EDT: no rescan", scans, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aCallThatCannotConnectToItsEdtSaysNothingRan()
    {
        String session = RecordingExchange.openSession(handler);
        RecordingExchange warmUp = RecordingExchange.post(session, toolCallRequest(55, ECHO, PROJECT)).handledBy(handler);
        assertFalse(warmUp.body(), warmUp.body().contains("\"isError\":true")); //$NON-NLS-1$
        // The EDT is gone, and the proxy has not rescanned yet: the client's backend session is still cached, so
        // the call fails only when it is handed over - on a connection that cannot be made.
        stopQuietly(backend);

        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(56, ECHO, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("never connected, so never sent: " + answer, //$NON-NLS-1$
            answer.contains("was not sent") && answer.contains("nothing ran")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer, answer.contains("outcome is unknown")); //$NON-NLS-1$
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
        assertTrue(answer, answer.contains("was not sent")); //$NON-NLS-1$
    }

    @Test
    public void aCallThatFailsBeforeItIsSentSaysNothingRan()
    {
        String session = RecordingExchange.openSession(handler);
        // The client's first call opens its backend session, and the backend refuses that handshake.
        backend.setRefusesInitialize(true);
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(53, ECHO, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("it says the call was not sent and nothing ran: " + answer, //$NON-NLS-1$
            answer.contains("was not sent") && answer.contains("nothing ran")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer, answer.contains("outcome is unknown")); //$NON-NLS-1$
        assertTrue("the call never reached the backend", backend.toolCallSessions(ECHO).isEmpty()); //$NON-NLS-1$
    }
}
