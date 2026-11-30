/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyCancellationIT.toolCall;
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
    private static final String PROJECT = "ProjectA"; //$NON-NLS-1$

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backend;
    private ProxyRoutingIT.ProxyFixture proxy;
    private McpProxyHandler handler;

    @Before
    public void setUp() throws Exception
    {
        int port = reserveFreePorts(1)[0];
        backend = new FakeBackend(port, List.of(PROJECT));
        backend.setDistinctSessions(true);
        backend.start();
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
            .post(session, toolCall(51, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT)).handledBy(handler);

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
            .post(session, toolCall(52, FakeBackend.TOOL_DROP_CONNECTION, PROJECT)).handledBy(handler);

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue("it says the outcome is unknown: " + answer, answer.contains("outcome is unknown")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("it does not invite a retry: " + answer, answer.contains("retry")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a broken connection may be a dead EDT: rescanned", scans + 1, backend.listProjectsCount()); //$NON-NLS-1$
    }

    @Test
    public void aCallThatFailsBeforeItIsSentSaysNothingRan()
    {
        String session = RecordingExchange.openSession(handler);
        // The client's first call opens its backend session, and the backend refuses that handshake.
        backend.setRefusesInitialize(true);
        RecordingExchange call =
            RecordingExchange.post(session, toolCall(53, "echo_port", PROJECT)).handledBy(handler); //$NON-NLS-1$

        String answer = call.body();
        assertEquals(List.of(200), call.headerWrites());
        assertTrue(answer, answer.contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("it says the call was not sent and nothing ran: " + answer, //$NON-NLS-1$
            answer.contains("was not sent") && answer.contains("nothing ran")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer, answer.contains("outcome is unknown")); //$NON-NLS-1$
        assertTrue("the call never reached the backend", backend.toolCallSessions("echo_port").isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
