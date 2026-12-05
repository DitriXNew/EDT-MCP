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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
    private McpProxyHandler handler;
    private ProblemLog problems;

    @Before
    public void setUp()
    {
        handler = proxy.handler();
        problems = ProblemLog.of(McpProxyHandler.class);
    }

    @After
    public void tearDown()
    {
        problems.close();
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
    public void anUnexpectedFailureWhileRoutingAToolCallIsAToolResultSayingNothingRan()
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

        assertEquals("one answer, a tool result the agent reads - not a bare 500", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        assertTrue(call.body(), call.body().contains("scan failed")); //$NON-NLS-1$
        McpTestClient.assertNotSent(call.body(), false);
        assertTrue("an error of the proxy's own is logged as one", //$NON-NLS-1$
            problems.records().stream().anyMatch(record -> record.getLevel() == Level.SEVERE));
    }

    @Test
    public void anUnexpectedFailureBeforeAToolCallIsRoutedIsAToolResultSayingNothingRan()
    {
        String session = openSession();
        // The load check asks the worker pool, and that pool fails in a way nothing foresees.
        ThreadPoolExecutor failing = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())
        {
            @Override
            public int getActiveCount()
            {
                throw new IllegalStateException("pool failed"); //$NON-NLS-1$
            }
        };
        try
        {
            handler.setWorkerPool(failing);
            RecordingExchange call = RecordingExchange.post(session, toolCallRequest(38, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));

            handle(call);

            assertEquals("one answer, a tool result the agent reads - not a bare 500", List.of(200), call.headerWrites()); //$NON-NLS-1$
            assertTrue(call.body(), McpTestClient.isToolError(call.body()));
            assertTrue(call.body(), call.body().contains("pool failed")); //$NON-NLS-1$
            McpTestClient.assertNotSent(call.body(), false);
            assertTrue("no EDT had it", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
        }
        finally
        {
            handler.setWorkerPool(null);
            failing.shutdownNow();
        }
    }

    @Test
    public void anUnexpectedFailureAfterTheCallWasSentIsAToolResultSayingOutcomeUnknownAndNamingTheEdt()
    {
        String session = openSession();
        // The connection breaks after the call was sent, so the proxy rescans - and that scan fails in a way nothing
        // foresees.
        proxy.registry().setRefreshForTest(() -> {
            throw new IllegalStateException("scan failed"); //$NON-NLS-1$
        });
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(39, FakeBackend.TOOL_DROP_CONNECTION, PROJECT_A));

        handle(call);

        assertEquals("one answer, a tool result the agent reads - not a bare 500", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        McpTestClient.assertOutcomeUnknown(call.body());
        assertTrue("it names the EDT that has the call: " + call.body(), //$NON-NLS-1$
            call.body().contains(Backend.label(backendA.getPort())));
        assertTrue("the EDT had it", !backendA.toolCallSessions(FakeBackend.TOOL_DROP_CONNECTION).isEmpty()); //$NON-NLS-1$
        assertTrue("an error of the proxy's own is logged as one", //$NON-NLS-1$
            problems.records().stream().anyMatch(record -> record.getLevel() == Level.SEVERE));
    }

    @Test
    public void anUnexpectedFailureWhileTheAnswerIsWrittenIsStillAnsweredByItsWriter()
    {
        String session = openSession();
        // The EDT's answer breaks off after its headers, inside the write that claimed the exchange, so the proxy
        // rescans there - and that scan fails in a way nothing foresees.
        proxy.registry().setRefreshForTest(() -> {
            throw new IllegalStateException("scan failed"); //$NON-NLS-1$
        });
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(40, FakeBackend.TOOL_CUT_RESPONSE, PROJECT_A));

        handle(call);

        assertEquals("one answer, a tool result the agent reads", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        McpTestClient.assertOutcomeUnknown(call.body());
        assertTrue("it names the EDT that has the call: " + call.body(), //$NON-NLS-1$
            call.body().contains(Backend.label(backendA.getPort())));
        assertTrue(call.body(), call.body().contains("scan failed")); //$NON-NLS-1$
        assertEquals(1, call.closes());
    }

    @Test
    public void aCallNoThreadCanBeStartedForIsAnsweredAndGivesItsSlotAndBytesBack()
    {
        String session = openSession();
        Backend onA = backendOf(backendA);
        // What Thread.start throws when the system has no thread left to give.
        Error noThread = new OutOfMemoryError("unable to create native thread"); //$NON-NLS-1$
        onA.calls = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())
        {
            @Override
            public void execute(Runnable command)
            {
                throw noThread;
            }
        };
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(46, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));

        handle(call);

        assertEquals("answered, not dropped", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        McpTestClient.assertNotSent(call.body(), true);
        assertEquals("its slot is back", 0, onA.callsInUse()); //$NON-NLS-1$
        assertEquals("its bytes are back", McpProxyHandler.HELD_BYTES, handler.heldBytes.availablePermits()); //$NON-NLS-1$
        assertTrue("never sent", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * The line that says no thread could be started fails as well - a heap with no room for the record, a handler
     * that throws: the call is answered as not run and gives its slot and bytes back all the same.
     */
    @Test
    public void aCallNoThreadCanBeStartedForGivesItsSlotAndBytesBackWhenThatCannotBeLogged()
    {
        String session = openSession();
        Backend onA = backendOf(backendA);
        Error noThread = new OutOfMemoryError("Java heap space"); //$NON-NLS-1$
        onA.calls = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())
        {
            @Override
            public void execute(Runnable command)
            {
                throw noThread;
            }
        };
        Logger log = Logger.getLogger(Backend.class.getName());
        Handler failing = new Handler()
        {
            @Override
            public void publish(LogRecord record)
            {
                if (record.getThrown() == noThread)
                {
                    throw new IllegalStateException("the log failed"); //$NON-NLS-1$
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
                // nothing is held
            }
        };
        log.addHandler(failing);
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(51, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        try
        {
            handle(call);
        }
        finally
        {
            log.removeHandler(failing);
        }

        assertEquals("its slot is back", 0, onA.callsInUse()); //$NON-NLS-1$
        assertEquals("its bytes are back", McpProxyHandler.HELD_BYTES, handler.heldBytes.availablePermits()); //$NON-NLS-1$
        assertEquals("answered once", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        McpTestClient.assertNotSent(call.body(), true);
        assertTrue("never sent", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * A pool that queues the call and still fails to start a thread for it: the call runs or is answered as not run,
     * not both - its slot and bytes come back once.
     */
    @Test
    public void aCallQueuedThoughNoThreadCouldBeStartedEndsOnce() throws InterruptedException
    {
        String session = openSession();
        Backend onA = backendOf(backendA);
        ThreadPoolExecutor queuedAndFailing = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())
        {
            @Override
            public void execute(Runnable command)
            {
                super.execute(command);
                throw new OutOfMemoryError("unable to create native thread"); //$NON-NLS-1$
            }
        };
        onA.calls = queuedAndFailing;
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(47, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));

        handle(call);
        queuedAndFailing.shutdown();
        assertTrue(queuedAndFailing.awaitTermination(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));

        assertEquals("one answer", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertEquals("its slot came back once", 0, onA.callsInUse()); //$NON-NLS-1$
        assertEquals("its bytes came back once", McpProxyHandler.HELD_BYTES, handler.heldBytes.availablePermits()); //$NON-NLS-1$
    }

    @Test
    public void aCallWhoseWorkerIsInterruptedWhileItForwardsIsAnsweredOnce()
    {
        String session = openSession();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(38, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        // The 4th read of the session header is forwardToolCall's, on the EDT's thread that runs the call, right
        // before its handshake: what a stop does to a call that thread has not sent yet.
        boolean[] interruptKept = new boolean[1];
        call.whenSessionIsRead(4, () -> Thread.currentThread().interrupt());
        // A cancellation that lands while that answer is written: it could end the call too, and must not.
        call.whenAnswerBegins(() -> {
            interruptKept[0] = Thread.currentThread().isInterrupted();
            handle(RecordingExchange.post(session, cancellationRequest(38)));
        });

        handle(call);

        assertTrue("the interrupt is kept while the answer is written", interruptKept[0]); //$NON-NLS-1$

        assertEquals("a tool result the agent reads, not a bare 500", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue("a tool call's failure is a tool result, here as for every other failure: " + call.body(), //$NON-NLS-1$
            McpTestClient.isToolError(call.body())); //$NON-NLS-1$
        // Interrupted in its handshake, before it was handed over: what a stop does to a call it had not sent yet.
        McpTestClient.assertNotSent(call.body(), true);
        assertTrue("it names the EDT: " + call.body(), call.body().contains(Backend.label(backendA.getPort()))); //$NON-NLS-1$
        assertTrue("the call never reached the backend", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * A tools/list whose worker is interrupted - the proxy stops - before it took a place among the requests to every
     * EDT, its handshake included, gets the stop's answer in a JSON-RPC error: why and that nothing ran, naming no EDT.
     */
    @Test
    public void aToolListWhoseWorkerIsInterruptedBeforeItsHandshakeIsAnsweredWithAJsonRpcError()
    {
        String session = openSession();
        // A backend the proxy has no session of its own with yet: its tools/list begins with that handshake.
        proxy.registry().installStateForTest(
            List.of(FakeBackend.handleAt(backendA.getPort())),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        RecordingExchange list = RecordingExchange.post(session, McpTestClient.toolsListRequest("45")); //$NON-NLS-1$
        int handshakes = backendA.getInitializeCount();
        // tools/list is served on the thread that took the request.
        Thread.currentThread().interrupt();
        try
        {
            handle(list);
        }
        finally
        {
            assertTrue("the interrupt is kept for the worker's owner", Thread.interrupted()); //$NON-NLS-1$
        }

        assertEquals("a JSON-RPC answer, not a bare 500", List.of(200), list.headerWrites()); //$NON-NLS-1$
        McpTestClient.assertError(McpWire.ERROR_BACKEND_UNREACHABLE,
            McpWire.notSent(Backend.PROXY_STOPPING, true, false), "45", list.body()); //$NON-NLS-1$
        assertEquals("no EDT was asked", handshakes, backendA.getInitializeCount()); //$NON-NLS-1$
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
            Poller.quietly(scanReleased);
        });
        RecordingExchange call =
            RecordingExchange.post(session, toolCallRequest(44, FakeBackend.TOOL_ECHO_PORT, "ProjectNobodyHas")); //$NON-NLS-1$
        // The cancellation ends the call, and its write is held.
        java.util.concurrent.CountDownLatch writing = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch writeReleased = new java.util.concurrent.CountDownLatch(1);
        call.whenAnswerBegins(() -> {
            writing.countDown();
            Poller.quietly(writeReleased);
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
            Poller.waitUntil("the handler waits for the cancellation's write", () -> java.util.Arrays //$NON-NLS-1$
                .stream(handlerThread.getStackTrace()).anyMatch(frame -> frame.getMethodName().equals("awaitAnswer"))); //$NON-NLS-1$
            assertEquals("not closed under the write", 0, call.closes()); //$NON-NLS-1$
        }
        finally
        {
            scanReleased.countDown();
            writeReleased.countDown();
        }
        handlerThread.join(Poller.PATIENCE_MS);
        cancelling.join(Poller.PATIENCE_MS);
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
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$

        handle(RecordingExchange.post(session, cancellationRequest(41)));
        worker.join(Poller.PATIENCE_MS);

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

    @Test
    public void aCloseIsAnsweredWithAnEmptyBodyOfLengthZeroNotAChunkedOne()
    {
        RecordingExchange close = RecordingExchange.delete(openSession());

        handle(close);

        assertEquals(List.of(200), close.headerWrites());
        assertEquals("-1 is the JDK's Content-Length: 0; 0 would be a chunked body", List.of(-1L), close.headerLengths()); //$NON-NLS-1$
    }

    /**
     * A request the proxy has no room for once it is marked as stopping ({@link BackendRegistry#stop}) is the stop's,
     * as one it finds anywhere before it was sent: why and that nothing ran, and no time to retry in.
     */
    @Test
    public void aRequestWithNoRoomOnceTheProxyIsMarkedAsStoppingIsNotToldToRetryIn()
    {
        String session = openSession();
        for (Backend edt : proxy.registry().live())
        {
            takeEveryCall(edt);
        }
        proxy.registry().stop();
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(48, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        RecordingExchange request =
            RecordingExchange.post(session, McpTestClient.requestMessage("49", "resources/list", null)); //$NON-NLS-1$ //$NON-NLS-2$

        handle(call);
        handle(request);

        assertEquals("a tool result the agent reads", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertEquals("why, and that nothing ran - no time to come back in", //$NON-NLS-1$
            McpWire.notSent(Backend.PROXY_STOPPING, true, true), McpTestClient.toolErrorText(call.body()).strip());
        assertEquals("no 503 to come back after: this proxy is going away", List.of(200), request.headerWrites()); //$NON-NLS-1$
        assertFalse(request.getResponseHeaders().containsKey(McpWire.HEADER_RETRY_AFTER));
        assertEquals(McpWire.notSent(Backend.PROXY_STOPPING, true, false), Json.parseObject(Backend.stripSseFraming(
            request.body())).getAsJsonObject(McpWire.KEY_ERROR).get(McpWire.KEY_MESSAGE).getAsString());
        assertTrue("the EDT never had it", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * A thread factory that fails is passed on by the pool as it is, not as a refusal: the call is answered all the
     * same, and gives its slot and bytes back.
     */
    @Test
    public void aCallWhoseThreadFactoryFailsIsAnsweredAndGivesItsSlotAndBytesBack()
    {
        String session = openSession();
        Backend onA = backendOf(backendA);
        onA.calls = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
            throw new IllegalStateException("no thread for this task"); //$NON-NLS-1$
        });
        RecordingExchange call = RecordingExchange.post(session, toolCallRequest(50, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));

        handle(call);

        assertEquals("its slot is back", 0, onA.callsInUse()); //$NON-NLS-1$
        assertEquals("its bytes are back", McpProxyHandler.HELD_BYTES, handler.heldBytes.availablePermits()); //$NON-NLS-1$
        assertEquals("answered, not dropped", List.of(200), call.headerWrites()); //$NON-NLS-1$
        assertTrue(call.body(), McpTestClient.isToolError(call.body()));
        McpTestClient.assertNotSent(call.body(), true);
        assertTrue("never sent", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /** Takes every call slot of an EDT, with calls its threads take and never run. */
    private static void takeEveryCall(Backend edt)
    {
        edt.calls = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>())
        {
            @Override
            public void execute(Runnable command)
            {
                // Taken, never run.
            }
        };
        for (int i = 0; i < Backend.MAX_CALLS; i++)
        {
            assertTrue(edt.hand(new Backend.HandedCall()
            {
                @Override
                public void run()
                {
                    // Never runs.
                }

                @Override
                public void notRun(String why)
                {
                    // Never answered.
                }
            }));
        }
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
        problems.assertNone("a client that left is expected behaviour"); //$NON-NLS-1$
    }
}
