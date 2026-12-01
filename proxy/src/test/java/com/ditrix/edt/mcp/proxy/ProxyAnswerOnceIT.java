/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.cancellationRequest;
import static com.ditrix.edt.mcp.proxy.McpTestClient.toolCallRequest;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.PROJECT_A;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * One exchange gets one answer from one writer, and a client that went away is not answered a second time. The
 * handler is driven directly with {@link RecordingExchange}, which counts the writers and can leave at a chosen
 * point; the backends are real loopback {@link FakeBackend}s.
 */
public class ProxyAnswerOnceIT extends ProxyRoutingIT.TwoEdts
{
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

    private McpProxyHandler handler;

    @Before
    public void setUp()
    {
        handler = proxy.handler();
        handlerLog.addHandler(problemRecorder);
    }

    @After
    public void tearDown()
    {
        handlerLog.removeHandler(problemRecorder);
    }

    @Test
    public void aCancellationThatLandsWhileABackendFailureIsBeingAnsweredAddsNoSecondWriter()
    {
        String session = openSession();
        // The client's first call opens its backend session, and the backend refuses that handshake: the call
        // fails before it is sent, while a cancellation would still end it locally.
        backendA.setRefusesInitialize(true);
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(31, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        call.whenAnswerBegins(() -> handle(RecordingExchange.post(session, cancellationRequest(31))));

        handle(call);

        assertEquals("one writer: the failure had claimed the exchange before the cancellation arrived", //$NON-NLS-1$
            List.of(200), call.headerWrites());
        assertTrue(call.body(), McpTestClient.isToolError(call.body())); //$NON-NLS-1$
        assertEquals(1, call.closes());
    }

    @Test
    public void aClientThatLeavesDuringTheRelayGetsNoSecondAnswerAndCausesNoRescan()
    {
        String session = openSession();
        int scans = backendA.listProjectsCount();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(32, FakeBackend.TOOL_ECHO_PORT, PROJECT_A)).clientGoneAtBody();

        handle(call);

        assertEquals("the relay is the only answer", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertEquals("the backend answered: a client that left is no reason to rescan the backends", //$NON-NLS-1$
            scans, backendA.listProjectsCount());
        assertNoProblemLogged();
    }

    @Test
    public void aBackendResponseThatBreaksOffMidRelayIsTheBackendsFailureNotAClientThatLeft()
    {
        String session = openSession();
        int scans = backendA.listProjectsCount();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(35, FakeBackend.TOOL_CUT_RESPONSE, PROJECT_A));

        handle(call);

        assertEquals("the relay had begun, so nothing replaces it", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue("logged as that backend's failure: " + problems.stream().map(LogRecord::getMessage).toList(), //$NON-NLS-1$
            problems.stream().anyMatch(record -> record.getLevel() == Level.WARNING
                && record.getMessage().contains(":" + backendA.getPort()))); //$NON-NLS-1$
        assertEquals("a backend that breaks off may be gone: the backends are rescanned", //$NON-NLS-1$
            scans + 1, backendA.listProjectsCount());
    }

    @Test
    public void anUnexpectedFailureWhileRoutingIsAnsweredOnceAndLoggedAsAnError()
    {
        String session = openSession();
        // The project is unknown, so its route lookup rescans - and that scan fails in a way nothing foresees.
        proxy.registry().setRefreshForTest(() -> {
            throw new IllegalStateException("scan failed"); //$NON-NLS-1$
        });
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(37, FakeBackend.TOOL_ECHO_PORT, "ProjectNobodyHas")); //$NON-NLS-1$
        // A cancellation that lands while that answer is written: it could end the call too, and must not.
        call.whenAnswerBegins(() -> handle(RecordingExchange.post(session, cancellationRequest(37))));

        handle(call);

        assertEquals("one internal-error answer", List.of(500), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), call.body().contains("scan failed")); //$NON-NLS-1$
        assertTrue("an error of the proxy's own is logged as one", //$NON-NLS-1$
            problems.stream().anyMatch(record -> record.getLevel() == Level.SEVERE));
    }

    @Test
    public void aCallWhoseWorkerIsInterruptedWhileItForwardsIsAnsweredOnce()
    {
        String session = openSession();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(38, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        // A cancellation that lands while that answer is written: it could end the call too, and must not.
        call.whenAnswerBegins(() -> handle(RecordingExchange.post(session, cancellationRequest(38))));
        Thread.currentThread().interrupt();
        try
        {
            handle(call);
        }
        finally
        {
            assertTrue("the interrupt is kept for the worker's owner", Thread.interrupted()); //$NON-NLS-1$
        }

        assertEquals(List.of(500), call.headerWrites());
        assertTrue(call.body(), call.body().contains("Interrupted while forwarding")); //$NON-NLS-1$
        assertTrue("a tool call's failure is a tool result, here as for every other failure: " + call.body(), //$NON-NLS-1$
            McpTestClient.isToolError(call.body())); //$NON-NLS-1$
        assertTrue("the call never reached the backend", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aCancellationThatLandsWhileARoutingErrorIsAnsweredAddsNoSecondWriter()
    {
        String session = openSession();
        proxy.registry().setRefreshForTest(() -> { });
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(42, FakeBackend.TOOL_ECHO_PORT, "ProjectNobodyHas")); //$NON-NLS-1$
        call.whenAnswerBegins(() -> handle(RecordingExchange.post(session, cancellationRequest(42))));

        handle(call);

        assertEquals("one writer: the routing error had claimed the exchange", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        assertEquals(1, call.closes());
    }

    @Test
    public void aCallCancelledAndThenClosedOnItsWayToTheBackendGetsTheCancellationsAnswerOnly()
    {
        String session = openSession();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(43, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        // Its backend is chosen, nothing is sent yet: the client cancels it, then closes its session.
        // The 4th read of the session header is forwardToolCall's, after the lookup, the session check and the route;
        // McpProxyHandler offers no named hook at that point.
        call.whenSessionIsRead(4, () -> {
            handle(RecordingExchange.post(session, cancellationRequest(43)));
            handle(RecordingExchange.delete(session));
        });

        handle(call);

        assertEquals("the cancellation answered; the closed session's 404 is not written over it", //$NON-NLS-1$
            List.of(202), call.headerWrites());
        assertEquals(1, call.closes());
        assertTrue("never sent", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void theHandlerThatLostTheAnswerDoesNotCloseTheExchangeUnderTheCancellationsWrite() throws Exception
    {
        String session = openSession();
        // The call's route lookup rescans, and the rescan is held: the call is open and sent nowhere.
        java.util.concurrent.CountDownLatch scanning = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch scanReleased = new java.util.concurrent.CountDownLatch(1);
        proxy.registry().setRefreshForTest(() -> {
            scanning.countDown();
            Await.quietly(scanReleased, 10_000);
        });
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(44, FakeBackend.TOOL_ECHO_PORT, "ProjectNobodyHas")); //$NON-NLS-1$
        // The cancellation ends the call, and its write is held.
        java.util.concurrent.CountDownLatch writing = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch writeReleased = new java.util.concurrent.CountDownLatch(1);
        call.whenAnswerBegins(() -> {
            writing.countDown();
            Await.quietly(writeReleased, 10_000);
        });
        Thread handlerThread = new Thread(() -> handle(call));
        handlerThread.start();
        Thread cancelling = null;
        try
        {
            assertTrue(scanning.await(5, java.util.concurrent.TimeUnit.SECONDS));
            cancelling = new Thread(() -> handle(RecordingExchange.post(session, cancellationRequest(44))));
            cancelling.start();
            assertTrue("the cancellation writes", writing.await(5, java.util.concurrent.TimeUnit.SECONDS)); //$NON-NLS-1$

            // The route resolves, and the handler has its own answer - but the cancellation claimed the exchange.
            scanReleased.countDown();
            // McpProxyHandler.awaitAnswer is where the handler that lost the answer waits; with no named hook there, its
            // frame is looked for by name.
            Await.until("the handler waits for the cancellation's write", () -> java.util.Arrays //$NON-NLS-1$
                .stream(handlerThread.getStackTrace()).anyMatch(frame -> frame.getMethodName().equals("awaitAnswer"))); //$NON-NLS-1$
            assertEquals("not closed under the write", 0, call.closes()); //$NON-NLS-1$
        }
        finally
        {
            scanReleased.countDown();
            writeReleased.countDown();
        }
        handlerThread.join(10_000);
        cancelling.join(10_000);
        assertEquals("the cancellation's answer only", List.of(202), call.headerWrites()); //$NON-NLS-1$
        assertEquals(1, call.closes());
    }

    @Test
    public void theProxysOwnAnswerEchoesTheIdAsTheClientWroteIt()
    {
        String session = openSession();
        // 2^53 + 1: a double would answer with another id.
        RecordingExchange status = RecordingExchange
            .post(session, toolCallRequest("9007199254740993", ProjectRouter.TOOL_ROUTER_STATUS, null)); //$NON-NLS-1$

        handle(status);

        assertTrue(status.body(), status.body().contains("\"id\":9007199254740993")); //$NON-NLS-1$
    }

    @Test
    public void aCancellationThatIsNotAJsonRpcNotificationCancelsNothing()
    {
        String session = openSession();
        String valid = cancellationRequest(39);
        String[] invalid = {
            valid.replace("\"jsonrpc\":\"2.0\"", "\"jsonrpc\":\"1.0\""), //$NON-NLS-1$ //$NON-NLS-2$
            valid.replace("\"jsonrpc\":\"2.0\",", ""), //$NON-NLS-1$ //$NON-NLS-2$
            valid.replace("\"jsonrpc\":\"2.0\"", "\"jsonrpc\":2.0"), //$NON-NLS-1$ //$NON-NLS-2$
        };
        for (String message : invalid)
        {
            RecordingExchange answer = RecordingExchange.post(session, message);
            handle(answer);

            assertEquals(message + " leaves no mark", 0, handler.cancellationMarkCount()); //$NON-NLS-1$
            assertEquals(message, List.of(200), answer.headerWrites());
        }
        // With an id it is a request. JsonRpcRefusalIT has the answers to each of these.
        RecordingExchange request =
            RecordingExchange.post(session, valid.replace("\"jsonrpc\":\"2.0\"", "\"jsonrpc\":\"2.0\",\"id\":5")); //$NON-NLS-1$ //$NON-NLS-2$
        handle(request);
        assertEquals("a request leaves no mark", 0, handler.cancellationMarkCount()); //$NON-NLS-1$
        assertEquals(List.of(200), request.headerWrites());
        // The call it named was never cancelled.
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(39, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        handle(call);
        assertEquals(List.of(200), call.headerWrites());
        assertEquals(1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());

        RecordingExchange acknowledged = RecordingExchange.post(session, valid);
        handle(acknowledged);
        assertEquals("a notification gets its empty 202", List.of(202), acknowledged.headerWrites()); //$NON-NLS-1$
        assertEquals(1, handler.cancellationMarkCount());
    }

    @Test
    public void aCancellationThatRacesTheClosingOfItsSessionLeavesNoMark()
    {
        String session = openSession();
        // The session is found open, and closed before the cancellation is applied.
        // The 2nd read of the session header is requireValidSession's, right after the lookup that found it open;
        // McpProxyHandler offers no named hook at that point.
        RecordingExchange cancellation = RecordingExchange.post(session, cancellationRequest(40))
            .whenSessionIsCheckedAgain(() -> handle(RecordingExchange.delete(session)));

        handle(cancellation);

        assertEquals("the ids of a closed session can no longer arrive", 0, handler.cancellationMarkCount()); //$NON-NLS-1$
    }

    @Test
    public void aCallItsBackendEndedWithAnEmpty202IsRelayedAsOneWithoutABody() throws Exception
    {
        String session = openSession();
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(41, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT_A));
        Thread worker = new Thread(() -> handle(call));
        worker.start();
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$

        handle(RecordingExchange.post(session, cancellationRequest(41)));
        worker.join(10_000);

        assertEquals(List.of(202), call.headerWrites());
        assertEquals("no body, as the proxy's own empty 202 - not a chunked one", List.of(-1L), call.headerLengths()); //$NON-NLS-1$
    }

    @Test
    public void closingASessionDropsTheCancellationsThatWaitedForItsCalls()
    {
        String closing = openSession();
        String other = openSession();
        handle(RecordingExchange.post(closing, cancellationRequest(36)));
        handle(RecordingExchange.post(other, cancellationRequest(36)));
        assertEquals("each cancellation waits for its call", 2, handler.cancellationMarkCount()); //$NON-NLS-1$

        handle(RecordingExchange.delete(closing));

        assertEquals("the closed session's ids can no longer arrive; the other session's mark stays", //$NON-NLS-1$
            1, handler.cancellationMarkCount());
    }

    @Test
    public void toolsListIsNotFetchedFromAnotherBackendAfterTheClientLeft()
    {
        String session = openSession();
        int fetched = backendA.toolsListCount() + backendB.toolsListCount();
        int scans = backendA.listProjectsCount();
        RecordingExchange list = RecordingExchange
            .post(session, McpTestClient.toolsListRequest("33")).clientGoneAtBody(); //$NON-NLS-1$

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
        RecordingExchange acknowledgement = RecordingExchange.post(session, cancellationRequest(34)).clientGoneAtHeaders();

        handle(acknowledgement);

        assertEquals("no second response is attempted", List.of(202), acknowledgement.headerWrites()); //$NON-NLS-1$
        assertNoProblemLogged();
    }

    private String openSession()
    {
        return RecordingExchange.openSession(handler);
    }

    private void handle(RecordingExchange exchange)
    {
        exchange.handledBy(handler);
    }

    private void assertNoProblemLogged()
    {
        assertTrue("a client that left is expected behaviour, logged at INFO at most: " //$NON-NLS-1$
            + problems.stream().map(record -> record.getLevel() + " " + record.getMessage()).toList(), //$NON-NLS-1$
            problems.isEmpty());
    }
}
