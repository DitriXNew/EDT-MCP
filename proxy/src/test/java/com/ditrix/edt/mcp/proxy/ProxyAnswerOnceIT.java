/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyCancellationIT.cancellation;
import static com.ditrix.edt.mcp.proxy.ProxyCancellationIT.toolCall;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/**
 * One exchange gets one answer from one writer, and a client that went away is not answered a second time. The
 * handler is driven directly with {@link RecordingExchange}, which counts the writers and can leave at a chosen
 * point; the backends are real loopback {@link FakeBackend}s.
 */
public class ProxyAnswerOnceIT
{
    private static final String PROJECT_A = "ProjectA"; //$NON-NLS-1$
    private static final String PROJECT_B = "ProjectB"; //$NON-NLS-1$
    private static final String ECHO = "echo_port"; //$NON-NLS-1$

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private final Logger handlerLog = Logger.getLogger(McpProxyHandler.class.getName());
    private final List<LogRecord> problems = new CopyOnWriteArrayList<>();
    private final Handler problemRecorder = new Handler()
    {
        @Override
        public void publish(LogRecord record)
        {
            if (record.getLevel().intValue() >= Level.WARNING.intValue())
            {
                problems.add(record);
            }
        }

        @Override
        public void flush()
        {
            // nothing is buffered
        }

        @Override
        public void close()
        {
            // nothing to release
        }
    };

    private FakeBackend backendA;
    private FakeBackend backendB;
    private ProxyRoutingIT.ProxyFixture proxy;
    private McpProxyHandler handler;

    @Before
    public void setUp() throws Exception
    {
        int[] ports = reserveFreePorts(2);
        backendA = new FakeBackend(ports[0], List.of(PROJECT_A));
        backendB = new FakeBackend(ports[1], List.of(PROJECT_B));
        backendA.setDistinctSessions(true);
        backendB.setDistinctSessions(true);
        backendA.start();
        backendB.start();
        proxy = new ProxyRoutingIT.ProxyFixture(ports[0], ports[1]);
        proxy.start();
        handler = proxy.handler();
        handlerLog.addHandler(problemRecorder);
    }

    @After
    public void tearDown()
    {
        handlerLog.removeHandler(problemRecorder);
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(backendA);
        stopQuietly(backendB);
    }

    @Test
    public void aCancellationThatLandsWhileABackendFailureIsBeingAnsweredAddsNoSecondWriter()
    {
        String session = openSession();
        // The client's first call opens its backend session, and the backend refuses that handshake: the call
        // fails before it is sent, while a cancellation would still end it locally.
        backendA.setRefusesInitialize(true);
        RecordingExchange call = RecordingExchange.post(session, toolCall(31, ECHO, PROJECT_A));
        call.whenAnswerBegins(() -> handle(RecordingExchange.post(session, cancellation(31))));

        handle(call);

        assertEquals("one writer: the failure had claimed the exchange before the cancellation arrived", //$NON-NLS-1$
            List.of(200), call.headerWrites());
        assertTrue(call.body(), call.body().contains("\"isError\":true")); //$NON-NLS-1$
        assertEquals(1, call.closes());
    }

    @Test
    public void aClientThatLeavesDuringTheRelayGetsNoSecondAnswerAndCausesNoRescan()
    {
        String session = openSession();
        int scans = backendA.listProjectsCount();
        RecordingExchange call = RecordingExchange.post(session, toolCall(32, ECHO, PROJECT_A)).clientGoneAtBody();

        handle(call);

        assertEquals("the relay is the only answer", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertEquals("the backend answered: a client that left is no reason to rescan the backends", //$NON-NLS-1$
            scans, backendA.listProjectsCount());
        assertNoProblemLogged();
    }

    @Test
    public void toolsListIsNotFetchedFromAnotherBackendAfterTheClientLeft()
    {
        String session = openSession();
        int fetched = backendA.toolsListCount() + backendB.toolsListCount();
        int scans = backendA.listProjectsCount();
        RecordingExchange list = RecordingExchange
            .post(session, "{\"jsonrpc\":\"2.0\",\"id\":33,\"method\":\"tools/list\"}").clientGoneAtBody(); //$NON-NLS-1$

        handle(list);

        assertEquals("one answer was attempted", List.of(200), list.headerWrites()); //$NON-NLS-1$
        assertEquals("one backend was asked", fetched + 1, backendA.toolsListCount() + backendB.toolsListCount()); //$NON-NLS-1$
        assertEquals("and none was rescanned", scans, backendA.listProjectsCount()); //$NON-NLS-1$
        assertNoProblemLogged();
    }

    @Test
    public void aClientThatLeavesBeforeItsCancellationIsAcknowledgedIsNotAnError()
    {
        String session = openSession();
        RecordingExchange acknowledgement = RecordingExchange.post(session, cancellation(34)).clientGoneAtHeaders();

        handle(acknowledgement);

        assertEquals("no second response is attempted", List.of(202), acknowledgement.headerWrites()); //$NON-NLS-1$
        assertNoProblemLogged();
    }

    private String openSession()
    {
        RecordingExchange initialize =
            RecordingExchange.post(null, "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":{}}"); //$NON-NLS-1$
        handle(initialize);
        String session = initialize.getResponseHeaders().getFirst("Mcp-Session-Id"); //$NON-NLS-1$
        assertTrue("a session was issued: " + initialize.body(), session != null && !session.isBlank()); //$NON-NLS-1$
        return session;
    }

    private void handle(RecordingExchange exchange)
    {
        try
        {
            handler.handle(exchange);
        }
        catch (IOException e)
        {
            throw new AssertionError("the handler lets no exception escape", e); //$NON-NLS-1$
        }
    }

    private void assertNoProblemLogged()
    {
        assertTrue("a client that left is expected behaviour, logged at INFO at most: " //$NON-NLS-1$
            + problems.stream().map(record -> record.getLevel() + " " + record.getMessage()).toList(), //$NON-NLS-1$
            problems.isEmpty());
    }
}
