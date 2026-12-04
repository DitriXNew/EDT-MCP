/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.PROJECT_A;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.google.gson.JsonObject;

/**
 * A proxy that stops answers the calls it has handed to an EDT: "outcome unknown", naming that EDT - over the
 * client's real connection, which a stop must not close first. Its workers are interrupted, and the socket a worker
 * answers on is an interruptible channel, so these tests need a real HTTP connection: a recorded exchange has no
 * channel to close.
 */
public class ProxyStopIT extends ProxyRoutingIT.TwoEdts
{
    @Test
    public void aCallItsEdtRunsWhenTheProxyStopsIsAnsweredOutcomeUnknown() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        CompletableFuture<HttpResponse<String>> call =
            client.sendAsync(McpTestClient.toolCallRequest(1, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT_A));
        Poller.waitUntil("the EDT runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$

        proxy.stop();

        assertStoppedWhileWaiting(call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    @Test
    public void aCallWhoseAnswerIsArrivingWhenTheProxyStopsIsAnsweredOutcomeUnknownNotBrokenOff() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        try (FakeBackend.RequestGate stalled = backendA.holdCutResponses())
        {
            CompletableFuture<HttpResponse<String>> call =
                client.sendAsync(McpTestClient.toolCallRequest(2, FakeBackend.TOOL_CUT_RESPONSE, PROJECT_A));
            assertTrue("the EDT has begun its answer", stalled.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
            // Its headers are in: the worker reads the body - not waits for the headers, which is the case above.
            Poller.waitUntil("the proxy reads the answer", () -> aThreadRuns("relayBackendResponse")); //$NON-NLS-1$

            proxy.stop();

            HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertStoppedWhileWaiting(answer);
            assertFalse("the EDT did not break off - the proxy stopped reading: " + answer.body(), //$NON-NLS-1$
                answer.body().contains("broke off")); //$NON-NLS-1$
        }
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * As above, when the stop's interrupt never reaches the thread that reads the answer - as on a JDK whose own body
     * stream drops it: the stop closes that body, which wakes the thread, and the answer is still the stop's.
     */
    @Test
    public void aCallWhoseAnswerIsArrivingWhenTheProxyStopsIsAnsweredOutcomeUnknownWithNoInterrupt() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        backendOf(backendA).calls = threadsTheStopDoesNotInterrupt();
        try (FakeBackend.RequestGate stalled = backendA.holdCutResponses())
        {
            CompletableFuture<HttpResponse<String>> call =
                client.sendAsync(McpTestClient.toolCallRequest(2, FakeBackend.TOOL_CUT_RESPONSE, PROJECT_A));
            assertTrue("the EDT has begun its answer", stalled.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
            Poller.waitUntil("the proxy reads the answer", () -> aThreadRuns("relayBackendResponse")); //$NON-NLS-1$

            proxy.stop();

            HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertStoppedWhileWaiting(answer);
            assertFalse("the EDT did not break off - the proxy stopped reading: " + answer.body(), //$NON-NLS-1$
                answer.body().contains("broke off")); //$NON-NLS-1$
        }
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * A call its EDT has when the proxy is marked as stopping ({@link BackendRegistry#stop}) - its thread not
     * interrupted - and whose EDT then breaks the connection before its answer's headers is the stop's: "outcome
     * unknown" because the proxy stopped waiting, not a connection to that EDT that broke.
     */
    @Test
    public void aCallWhoseEdtBreaksOffAfterAMarkedStopIsAnsweredWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        backendOf(backendA).calls = threadsTheStopDoesNotInterrupt();
        CompletableFuture<HttpResponse<String>> call =
            client.sendAsync(McpTestClient.toolCallRequest(17, FakeBackend.TOOL_WAIT_FOR_CANCEL, PROJECT_A));
        Poller.waitUntil("the EDT runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$
        int port = backendA.getPort();

        proxy.registry().stop();
        backendA.stop();

        String body = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertOutcomeUnknown(body);
        assertTrue("it names the EDT that has the call: " + body, body.contains(Backend.label(port))); //$NON-NLS-1$
        assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPED_WAITING)); //$NON-NLS-1$
        assertFalse("the stop is said, not the connection: " + body, body.contains("connection broke")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * A call whose EDT is still answering the handshake before it when the proxy is marked as stopping
     * ({@link BackendRegistry#stop}) - its thread not interrupted - is not sent once that handshake is done: told why
     * and that nothing ran, and the EDT never has it.
     */
    @Test
    public void aCallWhoseHandshakeAMarkedStopCatchesIsNotSent() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        backendOf(backendA).calls = threadsTheStopDoesNotInterrupt();
        CompletableFuture<HttpResponse<String>> call;
        // This client has no session at the EDT yet: the call opens one first, and that handshake is held.
        try (FakeBackend.RequestGate handshake = backendA.pauseNextInitialize())
        {
            call = client.sendAsync(McpTestClient.toolCallRequest(16, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
            assertTrue("the EDT is asked for the session", //$NON-NLS-1$
                handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));

            proxy.registry().stop();
        }

        HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        String body = answer.body();
        assertEquals("a tool result the agent reads: " + body, 200, answer.statusCode()); //$NON-NLS-1$
        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertNotSent(body, true);
        assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertTrue("the EDT never had it", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * As above, when the EDT then breaks the connection of that handshake: the failure is the stop's, so the call is
     * told the stop - not that its EDT stopped responding, nor that the proxy refreshed its list of EDTs, which a
     * stopping proxy does not do.
     */
    @Test
    public void aCallWhoseHandshakeTheEdtBreaksOffAfterAMarkedStopIsToldTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        backendOf(backendA).calls = threadsTheStopDoesNotInterrupt();
        CompletableFuture<HttpResponse<String>> call;
        try (FakeBackend.RequestGate handshake = backendA.pauseNextInitialize())
        {
            call = client.sendAsync(McpTestClient.toolCallRequest(18, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
            assertTrue("the EDT is asked for the session", //$NON-NLS-1$
                handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));

            proxy.registry().stop();
            backendA.stop();
        }

        HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        String body = answer.body();
        assertEquals("a tool result the agent reads: " + body, 200, answer.statusCode()); //$NON-NLS-1$
        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertNotSent(body, true);
        assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertFalse("and claims no rescan: " + body, body.contains(McpProxyHandler.RESCANNED)); //$NON-NLS-1$
        assertEquals("none was made", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        assertTrue("the EDT never had it", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aCallStillWaitingForAThreadOfItsEdtWhenTheProxyStopsIsAnsweredNothingRan() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        Backend onA = backendOf(backendA);
        // Threads that never start: the call waits in the queue in front of them.
        onA.calls = DaemonThreads.pool(Backend.MAX_CALLS, new java.util.concurrent.LinkedBlockingQueue<>(Backend.MAX_CALLS),
            ProxyServer.IDLE_THREAD_SECONDS, task -> null);
        CompletableFuture<HttpResponse<String>> call =
            client.sendAsync(McpTestClient.toolCallRequest(3, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        Poller.waitUntil("the call waits for a thread", () -> onA.calls.getQueue().size() == 1); //$NON-NLS-1$

        proxy.stop();

        HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        String body = answer.body();
        assertEquals("a tool result the agent reads: " + body, 200, answer.statusCode()); //$NON-NLS-1$
        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertNotSent(body, true);
        assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertTrue("the EDT never had it", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
        assertEquals("its slot came back", 0, onA.callsInUse()); //$NON-NLS-1$
    }

    /**
     * A request of another method still waiting for a thread of its EDT when the proxy stops is told why and that
     * nothing ran, in a JSON-RPC error - nothing of a call, which it is not.
     */
    @Test
    public void aRequestOfAnotherMethodStillWaitingForAThreadWhenTheProxyStopsIsToldNothingOfACall() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        List<Backend> edts = proxy.registry().live();
        for (Backend edt : edts)
        {
            // Threads that never start, at whichever EDT the request is routed to: it waits in the queue.
            edt.calls = DaemonThreads.pool(Backend.MAX_CALLS, new LinkedBlockingQueue<>(Backend.MAX_CALLS),
                ProxyServer.IDLE_THREAD_SECONDS, task -> null);
        }
        CompletableFuture<HttpResponse<String>> request =
            client.sendAsync(McpTestClient.requestMessage("7", "resources/list", null)); //$NON-NLS-1$ //$NON-NLS-2$
        Poller.waitUntil("the request waits for a thread", //$NON-NLS-1$
            () -> edts.stream().mapToInt(edt -> edt.calls.getQueue().size()).sum() == 1);

        proxy.stop();

        assertToldNothingOfACall(request.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS), Backend.PROXY_STOPPING);
    }

    /**
     * A request of another method whose EDT is still answering the handshake before it when the proxy stops is told
     * why and that nothing ran, in a JSON-RPC error - nothing of a call, which it is not.
     */
    @Test
    public void aRequestOfAnotherMethodInItsHandshakeWhenTheProxyStopsIsToldNothingOfACall() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        // This client has no session at the EDT yet: the request opens one first, and that handshake is held.
        try (FakeBackend.RequestGate onA = backendA.pauseNextInitialize();
            FakeBackend.RequestGate onB = backendB.pauseNextInitialize())
        {
            CompletableFuture<HttpResponse<String>> request =
                client.sendAsync(McpTestClient.requestMessage("8", "resources/list", null)); //$NON-NLS-1$ //$NON-NLS-2$
            Poller.waitUntil("an EDT is asked for the session", //$NON-NLS-1$
                () -> onA.entered.getCount() + onB.entered.getCount() == 1);

            proxy.stop();

            assertToldNothingOfACall(request.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS), Backend.PROXY_STOPPING);
        }
    }

    /**
     * As above, when the EDT's answer to that handshake is arriving: its headers are in, and the proxy reads its body.
     * The stop is still the stop, not an EDT that stopped responding: told so, and no rescan.
     */
    @Test
    public void aRequestOfAnotherMethodWhoseHandshakeAnswerIsArrivingWhenTheProxyStopsIsToldNothingOfACall()
        throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        try (FakeBackend.RequestGate onA = backendA.holdInitializeBodies();
            FakeBackend.RequestGate onB = backendB.holdInitializeBodies())
        {
            CompletableFuture<HttpResponse<String>> request =
                client.sendAsync(McpTestClient.requestMessage("9", "resources/list", null)); //$NON-NLS-1$ //$NON-NLS-2$
            Poller.waitUntil("the proxy reads the body of the EDT's answer to the handshake", //$NON-NLS-1$
                () -> aThreadRuns(Backend.class, "readResponse", Backend.class, "handshake")); //$NON-NLS-1$ //$NON-NLS-2$

            proxy.stop();

            assertToldNothingOfACall(request.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS), Backend.PROXY_STOPPING);
        }
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * A request of another method its EDT has when the proxy stops is told it was sent and its outcome is unknown,
     * naming that EDT, in a JSON-RPC error - nothing of a tool that writes or of the history of calls: it runs no tool.
     */
    @Test
    public void aRequestOfAnotherMethodItsEdtHasWhenTheProxyStopsIsToldItsOutcomeIsUnknown() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        // The client's session at the EDT is opened by a first request, so the second one is held past its handshake.
        JsonObject first = client.request("resources/list", new JsonObject()); //$NON-NLS-1$
        assertFalse("the first request is answered: " + first, first.has(McpWire.KEY_ERROR)); //$NON-NLS-1$
        try (FakeBackend.RequestGate onA = backendA.pauseNextRequest(); FakeBackend.RequestGate onB = backendB.pauseNextRequest())
        {
            CompletableFuture<HttpResponse<String>> request =
                client.sendAsync(McpTestClient.requestMessage("9", "resources/list", null)); //$NON-NLS-1$ //$NON-NLS-2$
            Poller.waitUntil("an EDT has the request", () -> onA.entered.getCount() + onB.entered.getCount() == 1); //$NON-NLS-1$
            int asked = onA.entered.getCount() == 0 ? backendA.getPort() : backendB.getPort();

            proxy.stop();

            HttpResponse<String> answer = request.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            String body = answer.body();
            assertEquals(body, 200, answer.statusCode());
            JsonObject error = Json.parseObject(Backend.stripSseFraming(body));
            assertTrue("a JSON-RPC error: " + body, Json.isJsonRpcError(Json.compact(error))); //$NON-NLS-1$
            McpTestClient.assertOutcomeUnknownForNoToolCall(body);
            assertTrue("it names the EDT that has it: " + body, body.contains(Backend.label(asked))); //$NON-NLS-1$
            assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPED_WAITING)); //$NON-NLS-1$
        }
    }

    /**
     * A stop decides the answers of the calls it ends, and writes none of them itself: at most
     * {@link ProxyServer#STOP_ANSWER_THREADS} threads write them, and the stop waits for them
     * {@link ProxyServer#STOP_GRACE_SECONDS} at most. While they wait for clients that do not take them, the stop ends
     * once that grace is over - and so does a second one, a shutdown hook during an admin stop. Each EDT has as many
     * calls waiting for a thread as it takes, so the stop decides more answers than one pool writes at once. The calls
     * block in their answers the way a real answer blocks in its write - a real "nothing ran" is too small to fill a
     * socket's buffers, so it would not block there on a machine that buffers it.
     */
    @Test
    public void aStopWaitsItsGraceForTheAnswersItDecidedAndEndsWhileTheyWaitForTheirClients() throws Exception
    {
        List<Backend> edts = proxy.registry().live();
        assertEquals("both EDTs are live", 2, edts.size()); //$NON-NLS-1$
        int count = edts.size() * Backend.MAX_CALLS;
        CountDownLatch writing = new CountDownLatch(ProxyServer.STOP_ANSWER_THREADS);
        CountDownLatch taken = new CountDownLatch(1);
        AtomicInteger written = new AtomicInteger();
        Set<Thread> writers = ConcurrentHashMap.newKeySet();
        List<String> whys = new CopyOnWriteArrayList<>();
        for (Backend edt : edts)
        {
            // Threads that never start: the calls wait in the queue in front of them, and the stop answers them.
            edt.calls = DaemonThreads.pool(Backend.MAX_CALLS, new LinkedBlockingQueue<>(Backend.MAX_CALLS),
                ProxyServer.IDLE_THREAD_SECONDS, task -> null);
            for (int i = 0; i < Backend.MAX_CALLS; i++)
            {
                assertTrue(edt.hand(new Backend.HandedCall()
                {
                    @Override
                    public void run()
                    {
                        fail("its threads never start"); //$NON-NLS-1$
                    }

                    @Override
                    public void notRun(String why)
                    {
                        whys.add(why);
                        writers.add(Thread.currentThread());
                        writing.countDown();
                        Poller.quietly(taken);
                        written.incrementAndGet();
                    }
                }));
            }
        }
        Thread stopping = new Thread(proxy::stop, "test-proxy-stop"); //$NON-NLS-1$
        long start = System.nanoTime();
        stopping.start();
        try
        {
            assertTrue("a pool's worth of answers is being written", Poller.quietly(writing)); //$NON-NLS-1$
            stopping.join(Poller.PATIENCE_MS);
            long waited = System.nanoTime() - start;
            assertFalse("the stop ends while its clients have not taken the answers", stopping.isAlive()); //$NON-NLS-1$
            assertTrue("it waited for them its grace first: " + TimeUnit.NANOSECONDS.toMillis(waited) + " ms", //$NON-NLS-1$ //$NON-NLS-2$
                waited >= TimeUnit.SECONDS.toNanos(ProxyServer.STOP_GRACE_SECONDS));
            proxy.stop();
            assertEquals("no answer was taken", 0, written.get()); //$NON-NLS-1$
        }
        finally
        {
            taken.countDown();
            stopping.join(Poller.PATIENCE_MS);
        }
        Poller.waitUntil("every answer is written once its client takes it", () -> written.get() == count); //$NON-NLS-1$
        assertTrue("no more threads than " + ProxyServer.STOP_ANSWER_THREADS + " wrote them: " + writers.size(), //$NON-NLS-1$ //$NON-NLS-2$
            writers.size() <= ProxyServer.STOP_ANSWER_THREADS);
        assertEquals("each says why", java.util.Collections.nCopies(count, Backend.PROXY_STOPPING), whys); //$NON-NLS-1$
        for (Backend edt : edts)
        {
            Poller.waitUntil("the calls' slots come back once their answers are written", () -> edt.callsInUse() == 0); //$NON-NLS-1$
        }
    }

    /**
     * A second stop that comes while one runs returns only once that one has finished, so whoever it returns to finds
     * the server stopped. The first is held where it stops an EDT's calls.
     */
    @Test
    public void aSecondStopReturnsOnlyOnceTheFirstHasFinished() throws Exception
    {
        Backend onA = backendOf(backendA);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        onA.calls = new ThreadPoolExecutor(1, 1, ProxyServer.IDLE_THREAD_SECONDS, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>())
        {
            @Override
            public List<Runnable> shutdownNow()
            {
                inside.countDown();
                try
                {
                    release.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return super.shutdownNow();
            }
        };
        Thread stopping = new Thread(proxy::stop, "test-proxy-stop"); //$NON-NLS-1$
        Thread second = new Thread(proxy::stop, "test-proxy-second-stop"); //$NON-NLS-1$
        stopping.start();
        try
        {
            assertTrue("the first stop runs", inside.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
            second.start();
            // It either waits on the lock the first stop holds or has returned already: the end state of each, not a time.
            Poller.waitUntil("the second stop waits for the first or has returned", //$NON-NLS-1$
                () -> !second.isAlive() || waitsFor(second, stopping));
            assertTrue("a second stop does not return while the first still runs", second.isAlive()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            stopping.join(Poller.PATIENCE_MS);
            second.join(Poller.PATIENCE_MS);
        }
        assertFalse("the first stop ends", stopping.isAlive()); //$NON-NLS-1$
        assertFalse("and the second with it", second.isAlive()); //$NON-NLS-1$
    }

    /** @return whether {@code waiting} is blocked on a lock {@code owner} holds */
    private static boolean waitsFor(Thread waiting, Thread owner)
    {
        java.lang.management.ThreadInfo info =
            java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(waiting.getId());
        return info != null && info.getLockOwnerId() == owner.getId();
    }

    @Test
    public void aProjectListingTheProxyStopsUnderNamesEveryEdtItDidNotList() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        try (FakeBackend.RequestGate onA = backendA.holdListings(); FakeBackend.RequestGate onB = backendB.holdListings())
        {
            CompletableFuture<HttpResponse<String>> listing = client.sendAsync(McpTestClient.toolCallRequest("4",
                ProjectRouter.TOOL_LIST_PROJECTS, new com.google.gson.JsonObject())); //$NON-NLS-1$
            Poller.waitUntil("an EDT is asked", () -> onA.held() + onB.held() == 1); //$NON-NLS-1$

            proxy.stop();

            String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
            // Neither EDT answered: an answer that lists no project of theirs must say so of each, or it reads as
            // "no such project".
            assertTrue("it names the EDT at :" + backendA.getPort() + ": " + body, //$NON-NLS-1$ //$NON-NLS-2$
                body.contains(Backend.label(backendA.getPort())));
            assertTrue("it names the EDT at :" + backendB.getPort() + ": " + body, //$NON-NLS-1$ //$NON-NLS-2$
                body.contains(Backend.label(backendB.getPort())));
            assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPED_WAITING)); //$NON-NLS-1$
            // The EDT after the one the stop caught waiting is not asked: told of the stop, not of a wait given up on,
            // and sent no cancellation of a listing it never got.
            assertTrue("the EDT not asked is named with the stop: " + body, //$NON-NLS-1$
                body.contains(Backend.label(backendB.getPort()) + ": " + Backend.PROXY_STOPPING)); //$NON-NLS-1$
            FakeBackend.notificationsDone(proxy.registry().known());
            assertTrue("nor told to cancel it", backendB.cancellations().isEmpty()); //$NON-NLS-1$
        }
    }

    /**
     * As above, when the first EDT's listing is arriving: its headers are in, and the proxy reads its body. The stop
     * is still the stop, not an EDT that failed: every EDT is named with it, and nothing is rescanned.
     */
    @Test
    public void aProjectListingTheProxyStopsUnderWhileAnEdtsListingArrivesNamesEveryEdtWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        try (FakeBackend.RequestGate onA = backendA.holdListingBodies();
            FakeBackend.RequestGate onB = backendB.holdListingBodies())
        {
            CompletableFuture<HttpResponse<String>> listing = client.sendAsync(McpTestClient.toolCallRequest("10", //$NON-NLS-1$
                ProjectRouter.TOOL_LIST_PROJECTS, new com.google.gson.JsonObject()));
            Poller.waitUntil("the proxy reads the body of an EDT's listing", //$NON-NLS-1$
                () -> aThreadRuns(Backend.class, "readResponse", McpProxyHandler.class, "handleFanOut")); //$NON-NLS-1$ //$NON-NLS-2$

            proxy.stop();

            String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
            assertTrue("it names the EDT at :" + backendA.getPort() + ": " + body, //$NON-NLS-1$ //$NON-NLS-2$
                body.contains(Backend.label(backendA.getPort())));
            assertTrue("it names the EDT at :" + backendB.getPort() + ": " + body, //$NON-NLS-1$ //$NON-NLS-2$
                body.contains(Backend.label(backendB.getPort())));
            assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
            assertFalse("the EDT did not fail - the proxy stopped reading: " + body, //$NON-NLS-1$
                body.contains(InterruptedException.class.getName()));
        }
        assertEquals("a stop says nothing about the EDT: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * An EDT that is gone - its connection fails - would have the registry rescan once the listing is over. When the
     * stop then catches the proxy reading the next EDT's listing, the stop says nothing of either: nothing is
     * rescanned - a scan on the thread the stop interrupted would find no EDT - and the snapshot stays.
     */
    @Test
    public void aProjectListingTheStopCatchesAfterAnotherEdtFailedRescansNothing() throws Exception
    {
        assertAListingTheStopCatchesAfterAnotherEdtFailed(FakeBackend::holdListingBodies,
            "the proxy reads the body of the listing of the EDT after the failed one", //$NON-NLS-1$
            gate -> aThreadRuns(Backend.class, "readResponse", McpProxyHandler.class, "handleFanOut")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** As above, when the stop catches the proxy waiting for that EDT's answer, before its headers came. */
    @Test
    public void aProjectListingTheStopCatchesWaitingAfterAnotherEdtFailedRescansNothing() throws Exception
    {
        assertAListingTheStopCatchesAfterAnotherEdtFailed(FakeBackend::holdListings,
            "the EDT after the failed one is asked", gate -> gate.held() == 1); //$NON-NLS-1$
    }

    /**
     * Stops the EDT on the lower port - the fan-out asks it first and fails - holds the listing of the other with
     * {@code hold}, stops the proxy once {@code caught} holds, and asserts the answer and that nothing was rescanned.
     */
    private void assertAListingTheStopCatchesAfterAnotherEdtFailed(
        java.util.function.Function<FakeBackend, FakeBackend.RequestGate> hold, String what,
        java.util.function.Predicate<FakeBackend.RequestGate> caught) throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        List<Backend> live = proxy.registry().live();
        int scans = proxy.registry().scanCount();
        int failed = backendA.getPort();
        backendA.stop();
        try (FakeBackend.RequestGate onB = hold.apply(backendB))
        {
            CompletableFuture<HttpResponse<String>> listing = client.sendAsync(McpTestClient.toolCallRequest("11", //$NON-NLS-1$
                ProjectRouter.TOOL_LIST_PROJECTS, new com.google.gson.JsonObject()));
            Poller.waitUntil(what, () -> caught.test(onB));

            proxy.stop();

            String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
            assertTrue("it names the EDT that failed: " + body, body.contains(Backend.label(failed))); //$NON-NLS-1$
            assertTrue("and the one the stop caught: " + body, body.contains(Backend.label(backendB.getPort()))); //$NON-NLS-1$
        }
        assertEquals("a stop says nothing about the EDTs: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        assertEquals("and the snapshot stays", live, proxy.registry().live()); //$NON-NLS-1$
    }

    /**
     * As above, when the stop reaches no thread of the listing - it is only marked ({@link BackendRegistry#stop}) - and
     * the EDT after the failed one answers: the stop still says nothing of the EDT that failed before it.
     */
    @Test
    public void aProjectListingAMarkedStopCatchesAfterAnotherEdtFailedRescansNothing() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        List<Backend> live = proxy.registry().live();
        int scans = proxy.registry().scanCount();
        int failed = backendA.getPort();
        backendA.stop();
        CompletableFuture<HttpResponse<String>> listing;
        try (FakeBackend.RequestGate onB = backendB.holdListingBodies())
        {
            listing = client.sendAsync(McpTestClient.toolCallRequest("13", ProjectRouter.TOOL_LIST_PROJECTS, //$NON-NLS-1$
                new com.google.gson.JsonObject()));
            Poller.waitUntil("the proxy reads the body of the listing of the EDT after the failed one", //$NON-NLS-1$
                () -> aThreadRuns(Backend.class, "readResponse", McpProxyHandler.class, "handleFanOut")); //$NON-NLS-1$ //$NON-NLS-2$

            proxy.registry().stop();
        }

        String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
        assertTrue("it names the EDT that failed: " + body, body.contains(Backend.label(failed))); //$NON-NLS-1$
        assertTrue("and lists the one that answered: " + body, body.contains(ProxyRoutingIT.PROJECT_B)); //$NON-NLS-1$
        assertEquals("a stop says nothing about the EDTs: no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        assertEquals("and the snapshot stays", live, proxy.registry().live()); //$NON-NLS-1$
    }

    /**
     * An EDT that fails once the proxy is marked as stopping ({@link BackendRegistry#stop}) - no thread
     * interrupted - is the stop's: the EDTs after it are named as not listed and not asked, and nothing is rescanned.
     * Here the EDT fails while the proxy waits for its answer's headers.
     */
    @Test
    public void aProjectListingAnEdtFailsUnderAfterAMarkedStopAsksNoFurtherEdt() throws Exception
    {
        int failed = backendA.getPort();
        String body = assertAListingWhoseEdtFailsAfterAMarkedStop(FakeBackend::holdListings, gate -> gate.held() == 1);
        // Its listing was sent: named as an interrupted wait for it is (aProjectListingTheProxyStopsUnder...), not
        // with the connection that broke.
        assertTrue("the EDT whose listing was awaited is named with the stop: " + body, //$NON-NLS-1$
            body.contains(Backend.label(failed)) && body.contains(Backend.PROXY_STOPPED_WAITING));
        assertFalse("not with its own failure: " + body, body.contains("connection broke")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * As above, when the EDT breaks off the body of its listing: the proxy's own read of it fails after the mark, and it
     * is named with the stop too.
     */
    @Test
    public void aProjectListingWhoseEdtBreaksOffItsListingAfterAMarkedStopNamesItWithTheStop() throws Exception
    {
        int failed = backendA.getPort();
        String body = assertAListingWhoseEdtFailsAfterAMarkedStop(FakeBackend::holdListingBodies,
            gate -> aThreadRuns(Backend.class, "readResponse", McpProxyHandler.class, "handleFanOut")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the EDT whose listing broke off is named with the stop: " + body, //$NON-NLS-1$
            body.contains(Backend.label(failed) + ": " + Backend.PROXY_STOPPING)); //$NON-NLS-1$
    }

    /**
     * As above, when the EDT breaks off the handshake its listing begins with - the listing not sent yet: it is named
     * with the stop, as an interrupted handshake is ({@link
     * #aProjectListingTheProxyStopsUnderBeforeItsFirstEdtAnsweredTheHandshakeNamesEveryEdt}), not with its own failure.
     */
    @Test
    public void aProjectListingWhoseEdtBreaksOffItsHandshakeAfterAMarkedStopNamesItWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        int failed = backendA.getPort();
        int listedByB = backendB.listProjectsCount();
        // EDTs the proxy has no session of its own with yet: the listing of the first begins with that handshake.
        proxy.registry().installStateForTest(
            List.of(FakeBackend.handleAt(failed), FakeBackend.handleAt(backendB.getPort())),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        CompletableFuture<HttpResponse<String>> listing;
        try (FakeBackend.RequestGate handshake = backendA.pauseNextInitialize())
        {
            listing = client.sendAsync(McpTestClient.toolCallRequest("19", ProjectRouter.TOOL_LIST_PROJECTS, //$NON-NLS-1$
                new com.google.gson.JsonObject()));
            assertTrue("the first EDT is asked", handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$
            proxy.registry().stop();
            backendA.stop();
        }

        String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
        assertTrue("the EDT whose handshake broke off is named with the stop: " + body, //$NON-NLS-1$
            body.contains(Backend.label(failed) + ": " + Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertTrue("and the one after it: " + body, //$NON-NLS-1$
            body.contains(Backend.label(backendB.getPort()) + ": " + Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertEquals("which was not asked", listedByB, backendB.listProjectsCount()); //$NON-NLS-1$
        assertEquals("no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /**
     * Holds the listing of the EDT on the lower port - the fan-out asks it first - with {@code hold} until
     * {@code caught}, marks the proxy as stopping, stops that EDT and asserts that the EDT after it was named with the
     * stop and not asked, and that nothing was rescanned.
     *
     * @return the answer's body
     */
    private String assertAListingWhoseEdtFailsAfterAMarkedStop(
        java.util.function.Function<FakeBackend, FakeBackend.RequestGate> hold,
        java.util.function.Predicate<FakeBackend.RequestGate> caught) throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        int listedByB = backendB.listProjectsCount();
        int failed = backendA.getPort();
        CompletableFuture<HttpResponse<String>> listing;
        try (FakeBackend.RequestGate onA = hold.apply(backendA))
        {
            listing = client.sendAsync(McpTestClient.toolCallRequest("14", ProjectRouter.TOOL_LIST_PROJECTS, //$NON-NLS-1$
                new com.google.gson.JsonObject()));
            Poller.waitUntil("the proxy waits for the listing of the EDT asked first", () -> caught.test(onA)); //$NON-NLS-1$
            proxy.registry().stop();
            backendA.stop();
        }

        String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
        assertTrue("it names the EDT that failed: " + body, body.contains(Backend.label(failed))); //$NON-NLS-1$
        assertTrue("and the one after it, with the stop: " + body, body.contains(Backend.label(backendB.getPort()) //$NON-NLS-1$
            + ": " + Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertEquals("which was not asked", listedByB, backendB.listProjectsCount()); //$NON-NLS-1$
        assertEquals("no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
        return body;
    }

    /**
     * A call whose project no EDT serves, routed once the proxy is marked as stopping ({@link BackendRegistry#stop}),
     * is answered with the stop - not told to wait for an EDT - and rescans nothing.
     */
    @Test
    public void aCallNoEdtServesRoutedAfterAMarkedStopIsAnsweredWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        proxy.registry().stop();

        String body = client.sendAsync(McpTestClient.toolCallRequest(15, FakeBackend.TOOL_ECHO_PORT, "ProjectNobodyHas")) //$NON-NLS-1$
            .get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();

        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertNotSent(body, true);
        assertTrue("it says why: " + body, body.toLowerCase(java.util.Locale.ROOT).contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertFalse("not a route miss to wait out: " + body, body.contains(ProjectRouter.NO_EDT_SERVES_PROJECT)); //$NON-NLS-1$
        assertEquals("no rescan", scans, proxy.registry().scanCount()); //$NON-NLS-1$
    }

    /** Without a stop, the EDT that is gone is rescanned for once the listing is over. */
    @Test
    public void aProjectListingAnEdtFailedWithoutAStopRescans() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int scans = proxy.registry().scanCount();
        int failed = backendA.getPort();
        backendA.stop();

        String body = client.sendAsync(McpTestClient.toolCallRequest("12", ProjectRouter.TOOL_LIST_PROJECTS, //$NON-NLS-1$
            new com.google.gson.JsonObject())).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();

        assertTrue("it names the EDT that failed: " + body, body.contains(Backend.label(failed))); //$NON-NLS-1$
        assertEquals("rescanned once", scans + 1, proxy.registry().scanCount()); //$NON-NLS-1$
        assertEquals("the EDT that is gone is out of the snapshot", List.of(backendB.getPort()), //$NON-NLS-1$
            proxy.registry().live().stream().map(Backend::getPort).toList());
    }

    /**
     * A listing the stop catches after its EDT's session was in hand but before it went out is not sent: the JDK's
     * client sends nothing on an interrupted thread, so this is the stop - nothing ran - and not a wait given up on,
     * and the EDT is not told to cancel a listing it never got.
     */
    @Test
    public void aListingTheStopCatchesBeforeItWentOutIsNeitherSentNorCancelled() throws Exception
    {
        Backend edt = backendOf(backendB);
        int listed = backendB.listProjectsCount();
        Exception thrown = null;
        boolean interrupted;
        Thread.currentThread().interrupt();
        try
        {
            edt.listProjects(-1, null);
        }
        catch (InterruptedException | java.io.IOException e)
        {
            thrown = e;
        }
        finally
        {
            interrupted = Thread.interrupted();
        }

        assertTrue("the interrupt stays set for whoever owns the thread", interrupted); //$NON-NLS-1$
        assertTrue("the stop, before anything went out: " + thrown, thrown instanceof InterruptedException); //$NON-NLS-1$
        FakeBackend.notificationsDone(List.of(edt));
        assertEquals("never sent", listed, backendB.listProjectsCount()); //$NON-NLS-1$
        assertTrue("nor cancelled", backendB.cancellations().isEmpty()); //$NON-NLS-1$
    }

    /**
     * A call that names its workspace, whose handshake the proxy is marked as stopping under
     * ({@link BackendRegistry#stop}) - no thread interrupted: neither the workspace check nor the call goes out once
     * the handshake is done, and the EDT is not told to cancel a listing it never got.
     */
    @Test
    public void aWorkspaceCheckAMarkedStopCatchesBeforeItWentOutIsNeitherSentNorCancelled() throws Exception
    {
        Backend edt = backendOf(backendB);
        int listed = backendB.listProjectsCount();
        CompletableFuture<Object> forwarded;
        // A client the EDT has no session for yet: the call opens one first, and that handshake is held.
        try (FakeBackend.RequestGate handshake = backendB.pauseNextInitialize())
        {
            forwarded = CompletableFuture.supplyAsync(() -> forwardForANewClient(edt, "/the/workspace/of/b")); //$NON-NLS-1$
            assertTrue("the EDT is asked for the session", //$NON-NLS-1$
                handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS));

            proxy.registry().stop();
        }
        Object thrown = forwarded.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);

        assertTrue("the stop, before anything went out: " + thrown, thrown instanceof InterruptedException); //$NON-NLS-1$
        FakeBackend.notificationsDone(List.of(edt));
        assertEquals("no workspace check was sent", listed, backendB.listProjectsCount()); //$NON-NLS-1$
        assertTrue("nor cancelled", backendB.cancellations().isEmpty()); //$NON-NLS-1$
        assertTrue("nor the call", backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /** A call the proxy, marked as stopping, has not begun is not begun: no session is opened at its EDT for it. */
    @Test
    public void aCallAMarkedStopFindsBeforeItsHandshakeOpensNoSession() throws Exception
    {
        Backend edt = backendOf(backendB);
        int handshakes = backendB.getInitializeCount();
        proxy.registry().stop();

        Object thrown = forwardForANewClient(edt, null);

        assertTrue("the stop, before anything went out: " + thrown, thrown instanceof InterruptedException); //$NON-NLS-1$
        assertEquals("no session was opened", handshakes, backendB.getInitializeCount()); //$NON-NLS-1$
        assertTrue("nor the call sent", backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    /**
     * Forwards a call to {@code edt} for a client it has no session for yet, on this thread.
     *
     * @param workspacePath the workspace the EDT must confirm first, or {@code null}
     * @return what the forward threw, or its answer when it threw nothing
     */
    private static Object forwardForANewClient(Backend edt, String workspacePath)
    {
        try
        {
            return edt.forward(McpTestClient.toolCallRequest(17, FakeBackend.TOOL_ECHO_PORT, ProxyRoutingIT.PROJECT_B),
                null, workspacePath, null, new Backend.Client("test-client", () -> true)); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            return e;
        }
    }

    @Test
    public void aProjectListingTheProxyStopsUnderBeforeItsFirstEdtAnsweredTheHandshakeNamesEveryEdt() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        // EDTs the proxy has no session of its own with yet: the listing of the first begins with that handshake.
        proxy.registry().installStateForTest(
            java.util.List.of(FakeBackend.handleAt(backendA.getPort()),
                FakeBackend.handleAt(backendB.getPort())),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        try (FakeBackend.RequestGate handshake = backendA.pauseNextInitialize())
        {
            CompletableFuture<HttpResponse<String>> listing = client.sendAsync(McpTestClient.toolCallRequest("6", //$NON-NLS-1$
                ProjectRouter.TOOL_LIST_PROJECTS, new com.google.gson.JsonObject()));
            assertTrue("the first EDT is asked", handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$

            proxy.stop();

            String body = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS).body();
            assertTrue("it names the EDT it was asking: " + body, body.contains(Backend.label(backendA.getPort()))); //$NON-NLS-1$
            assertTrue("and the one it did not ask, or the answer reads as one without its projects: " + body, //$NON-NLS-1$
                body.contains(Backend.label(backendB.getPort())));
            assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        }
    }

    /**
     * A {@code tools/list} the proxy stops under while an EDT is asked for the tool list gets the stop's one answer for
     * it - the one a {@code tools/list} the stop finds before its place gets
     * ({@link ProxyAnswerOnceIT#aToolListWhoseWorkerIsInterruptedBeforeItsHandshakeIsAnsweredWithAJsonRpcError}) - over
     * the client's connection.
     */
    @Test
    public void aToolListTheProxyStopsUnderIsAnsweredOverTheClientsConnectionWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        try (FakeBackend.RequestGate onA = backendA.pauseNextRequest(); FakeBackend.RequestGate onB = backendB.pauseNextRequest())
        {
            CompletableFuture<HttpResponse<String>> list = client.sendAsync(McpTestClient.toolsListRequest("5")); //$NON-NLS-1$
            Poller.waitUntil("an EDT is asked", () -> onA.entered.getCount() + onB.entered.getCount() == 1); //$NON-NLS-1$

            proxy.stop();

            HttpResponse<String> answer = list.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertEquals(answer.body(), 200, answer.statusCode());
            McpTestClient.assertError(McpWire.ERROR_BACKEND_UNREACHABLE,
                McpWire.notSent(Backend.PROXY_STOPPING, true, false), "5", answer.body()); //$NON-NLS-1$
        }
    }

    /** As above, when the stop finds the {@code tools/list} in the handshake that opens the proxy's session first. */
    @Test
    public void aToolListTheProxyStopsUnderInItsHandshakeIsAnsweredWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        // An EDT the proxy has no session of its own with yet: its tools/list begins with that handshake.
        proxy.registry().installStateForTest(List.of(FakeBackend.handleAt(backendA.getPort())),
            java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        try (FakeBackend.RequestGate handshake = backendA.pauseNextInitialize())
        {
            CompletableFuture<HttpResponse<String>> list = client.sendAsync(McpTestClient.toolsListRequest("8")); //$NON-NLS-1$
            assertTrue("the EDT is asked", handshake.entered.await(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS)); //$NON-NLS-1$

            proxy.stop();

            HttpResponse<String> answer = list.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertEquals(answer.body(), 200, answer.statusCode());
            McpTestClient.assertError(McpWire.ERROR_BACKEND_UNREACHABLE,
                McpWire.notSent(Backend.PROXY_STOPPING, true, false), "8", answer.body()); //$NON-NLS-1$
        }
    }

    /**
     * As above, when the proxy is only marked as stopping ({@link BackendRegistry#stop}) - no thread interrupted - and
     * the EDT asked then breaks the connection: the same answer, and no other EDT is asked.
     */
    @Test
    public void aToolListWhoseEdtBreaksOffAfterAMarkedStopIsAnsweredWithTheStop() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        try (FakeBackend.RequestGate onA = backendA.pauseNextRequest(); FakeBackend.RequestGate onB = backendB.pauseNextRequest())
        {
            CompletableFuture<HttpResponse<String>> list = client.sendAsync(McpTestClient.toolsListRequest("7")); //$NON-NLS-1$
            Poller.waitUntil("an EDT is asked", () -> onA.entered.getCount() + onB.entered.getCount() == 1); //$NON-NLS-1$
            boolean askedA = onA.entered.getCount() == 0;

            proxy.registry().stop();
            (askedA ? backendA : backendB).stop();

            HttpResponse<String> answer = list.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
            assertEquals(answer.body(), 200, answer.statusCode());
            McpTestClient.assertError(McpWire.ERROR_BACKEND_UNREACHABLE,
                McpWire.notSent(Backend.PROXY_STOPPING, true, false), "7", answer.body()); //$NON-NLS-1$
            assertEquals("no other EDT was asked", 1, onA.held() + onB.held()); //$NON-NLS-1$
        }
    }

    /**
     * A request still waiting for a place among the requests to every EDT when the proxy stops gets the stop's answer,
     * as one waiting for a thread of its EDT does - not the refusal for load, which tells its client to come back to a
     * proxy that is going away.
     */
    @Test
    public void aRequestWaitingForAPlaceToAskEveryEdtWhenTheProxyStopsIsNotToldToRetryIn() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        // Long enough that no wait for a place ends before the stop.
        proxy.handler().fanOutWaitMillis = TimeUnit.SECONDS.toMillis(30);
        // The test holds every place, so none comes free while the proxy stops: each request leaves its wait by the
        // stop's interrupt, before it writes its answer. A place a stopped request gave back could reach a waiting one
        // before that interrupt, which would then come during its answer and close the connection (ProxyServer.stop).
        assertTrue("every place is the test's", //$NON-NLS-1$
            proxy.handler().fanOuts.tryAcquire(McpProxyHandler.FAN_OUTS));
        int listingsA = backendA.listProjectsCount();
        int listingsB = backendB.listProjectsCount();
        CompletableFuture<HttpResponse<String>> listing = client.sendAsync(McpTestClient.toolCallRequest("60", //$NON-NLS-1$
            ProjectRouter.TOOL_LIST_PROJECTS, null));
        CompletableFuture<HttpResponse<String>> list = client.sendAsync(McpTestClient.toolsListRequest("61")); //$NON-NLS-1$
        Poller.waitUntil("both wait for a place", () -> proxy.handler().fanOutsWaiting() == 2); //$NON-NLS-1$

        proxy.stop();

        HttpResponse<String> call = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertEquals("a tool result the agent reads: " + call.body(), 200, call.statusCode()); //$NON-NLS-1$
        String text = McpTestClient.toolErrorText(call.body());
        McpTestClient.assertNotSent(text, true);
        assertEquals("why, and that nothing ran - no time to come back in", //$NON-NLS-1$
            McpWire.notSent(Backend.PROXY_STOPPING, true, true), text.strip());
        HttpResponse<String> answer = list.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertToldNothingOfACall(answer, McpWire.notSent(Backend.PROXY_STOPPING, true, false));
        assertFalse("no time to come back in: " + answer.body(), answer.body().contains(McpWire.RETRY_SAME_CALL)); //$NON-NLS-1$
        assertFalse("and no header that gives one", answer.headers().firstValue(McpWire.HEADER_RETRY_AFTER).isPresent()); //$NON-NLS-1$
        assertEquals("no EDT was asked for its projects", List.of(listingsA, listingsB), //$NON-NLS-1$
            List.of(backendA.listProjectsCount(), backendB.listProjectsCount()));
    }

    /**
     * As above, when the place comes free once the proxy is marked as stopping ({@link BackendRegistry#stop}) and
     * before its thread is interrupted: the request that waited for it is the stop's all the same, and asks no EDT.
     */
    @Test
    public void aRequestWhosePlaceToAskEveryEdtComesFreeOnceTheProxyIsMarkedAsStoppingIsTheStops() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        proxy.handler().fanOutWaitMillis = TimeUnit.SECONDS.toMillis(30);
        CompletableFuture<HttpResponse<String>> listing;
        try (FakeBackend.RequestGate listings = backendA.holdListings())
        {
            for (int i = 0; i < McpProxyHandler.FAN_OUTS; i++)
            {
                client.sendAsync(McpTestClient.toolCallRequest(Integer.toString(70 + i), ProjectRouter.TOOL_LIST_PROJECTS,
                    null));
            }
            Poller.waitUntil("the requests to every EDT wait on backend A", //$NON-NLS-1$
                () -> listings.held() == McpProxyHandler.FAN_OUTS);
            listing = client.sendAsync(McpTestClient.toolCallRequest("80", ProjectRouter.TOOL_LIST_PROJECTS, null)); //$NON-NLS-1$
            Poller.waitUntil("it waits for a place", () -> proxy.handler().fanOutsWaiting() == 1); //$NON-NLS-1$

            proxy.registry().stop();
        }

        HttpResponse<String> call = listing.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertEquals("a tool result the agent reads: " + call.body(), 200, call.statusCode()); //$NON-NLS-1$
        assertEquals("why, and that nothing ran - no time to come back in", //$NON-NLS-1$
            McpWire.notSent(Backend.PROXY_STOPPING, true, true), McpTestClient.toolErrorText(call.body()).strip());
    }

    /**
     * A request to every EDT that comes once the proxy is marked as stopping ({@link BackendRegistry#stop}), while
     * places for it are free, gets the stop's answer, as one that waited for a place does, and asks no EDT.
     */
    @Test
    public void aProjectListingThatComesOnceTheProxyIsMarkedAsStoppingIsTheStops() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        int listedByA = backendA.listProjectsCount();
        int listedByB = backendB.listProjectsCount();
        proxy.registry().stop();

        HttpResponse<String> call = client.sendAsync(McpTestClient.toolCallRequest("90", ProjectRouter.TOOL_LIST_PROJECTS, //$NON-NLS-1$
            null)).get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);

        assertEquals("a tool result the agent reads: " + call.body(), 200, call.statusCode()); //$NON-NLS-1$
        assertEquals("why, and that nothing ran - no time to come back in", //$NON-NLS-1$
            McpWire.notSent(Backend.PROXY_STOPPING, true, true), McpTestClient.toolErrorText(call.body()).strip());
        assertEquals("no EDT is asked", List.of(listedByA, listedByB), //$NON-NLS-1$
            List.of(backendA.listProjectsCount(), backendB.listProjectsCount()));
    }

    /** @return an EDT's threads whose {@code shutdownNow} interrupts none: a stop's interrupt that is lost */
    private static ThreadPoolExecutor threadsTheStopDoesNotInterrupt()
    {
        return new ThreadPoolExecutor(Backend.MAX_CALLS, Backend.MAX_CALLS, ProxyServer.IDLE_THREAD_SECONDS,
            TimeUnit.SECONDS, new LinkedBlockingQueue<>(Backend.MAX_CALLS))
        {
            @Override
            public List<Runnable> shutdownNow()
            {
                shutdown();
                List<Runnable> waiting = new java.util.ArrayList<>();
                getQueue().drainTo(waiting);
                return waiting;
            }
        };
    }

    /** @return whether some thread is inside that method of the proxy's handler now */
    private static boolean aThreadRuns(String method)
    {
        return aThreadRuns(McpProxyHandler.class, method);
    }

    /**
     * @param typesAndMethods pairs of a class of the proxy and a method of it
     * @return whether some thread is inside every one of those methods now
     */
    private static boolean aThreadRuns(Object... typesAndMethods)
    {
        return Thread.getAllStackTraces().values().stream().anyMatch(stack -> {
            for (int i = 0; i < typesAndMethods.length; i += 2)
            {
                String type = ((Class<?>) typesAndMethods[i]).getName();
                Object method = typesAndMethods[i + 1];
                if (java.util.Arrays.stream(stack).noneMatch(
                    frame -> frame.getClassName().equals(type) && frame.getMethodName().equals(method)))
                {
                    return false;
                }
            }
            return true;
        });
    }

    /**
     * Asserts the answer to a request of another method the proxy did not start: a JSON-RPC error that says why and
     * that nothing ran, and that names it a request - not a call, which it is not.
     */
    private static void assertToldNothingOfACall(HttpResponse<String> answer, String why)
    {
        String body = answer.body();
        assertEquals(body, 200, answer.statusCode());
        JsonObject error = Json.parseObject(Backend.stripSseFraming(body));
        assertTrue("a JSON-RPC error: " + body, Json.isJsonRpcError(Json.compact(error))); //$NON-NLS-1$
        String text = McpTestClient.errorText(error);
        McpTestClient.assertNothingRanForNoToolCall(text);
        assertTrue("it says why: " + text, text.contains(why)); //$NON-NLS-1$
        assertFalse("it names no call: " + text, text.toLowerCase(java.util.Locale.ROOT).contains("call")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void assertStoppedWhileWaiting(HttpResponse<String> answer)
    {
        String body = answer.body();
        assertEquals("a tool result the agent reads: " + body, 200, answer.statusCode()); //$NON-NLS-1$
        assertTrue(body, McpTestClient.isToolError(body));
        McpTestClient.assertOutcomeUnknown(body);
        assertTrue("it names the EDT that has the call: " + body, body.contains(Backend.label(backendA.getPort()))); //$NON-NLS-1$
        assertTrue("it says why: " + body, body.contains(Backend.PROXY_STOPPED_WAITING)); //$NON-NLS-1$
    }

    /**
     * A stop whose closing of an EDT's answer fails - the JDK's subscription would not cancel - still answers the calls
     * that wait for a thread of that EDT, and stops the server.
     */
    @Test
    public void aStopWhoseClosingOfAnAnswerFailsStillAnswersTheCallsWaitingAndStopsTheServer() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        Backend onA = backendOf(backendA);
        onA.calls = DaemonThreads.pool(Backend.MAX_CALLS, new LinkedBlockingQueue<>(Backend.MAX_CALLS),
            ProxyServer.IDLE_THREAD_SECONDS, task -> null);
        CompletableFuture<HttpResponse<String>> call =
            client.sendAsync(McpTestClient.toolCallRequest(4, FakeBackend.TOOL_ECHO_PORT, PROJECT_A));
        Poller.waitUntil("the call waits for a thread", () -> onA.calls.getQueue().size() == 1); //$NON-NLS-1$
        java.lang.reflect.Field field = Backend.class.getDeclaredField("relayedBodies"); //$NON-NLS-1$
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<java.io.InputStream> relayed = (Set<java.io.InputStream>) field.get(onA);
        synchronized (relayed)
        {
            relayed.add(new java.io.InputStream()
            {
                @Override
                public int read()
                {
                    return -1;
                }

                @Override
                public void close()
                {
                    throw new IllegalStateException("its subscription would not cancel"); //$NON-NLS-1$
                }
            });
        }
        int port = proxy.port();

        proxy.stop();

        HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertEquals("a tool result the agent reads: " + answer.body(), 200, answer.statusCode()); //$NON-NLS-1$
        McpTestClient.assertNotSent(answer.body(), true);
        assertTrue("it says why: " + answer.body(), answer.body().contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertServerStopped(port);
    }

    /**
     * A stop whose stopping of an EDT's calls fails still answers the calls that wait for a thread of the other EDT -
     * whichever of the two it stops first - and stops the server, then throws that failure; a second stop then has
     * nothing left to do.
     */
    @Test
    public void aStopWhoseEdtsCallsWouldNotStopStillStopsTheServer() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        Backend onB = backendOf(backendB);
        onB.calls = DaemonThreads.pool(Backend.MAX_CALLS, new LinkedBlockingQueue<>(Backend.MAX_CALLS),
            ProxyServer.IDLE_THREAD_SECONDS, task -> null);
        CompletableFuture<HttpResponse<String>> call =
            client.sendAsync(McpTestClient.toolCallRequest(5, FakeBackend.TOOL_ECHO_PORT, ProxyRoutingIT.PROJECT_B));
        Poller.waitUntil("the call waits for a thread", () -> onB.calls.getQueue().size() == 1); //$NON-NLS-1$
        Backend onA = backendOf(backendA);
        IllegalStateException wouldNotStop = new IllegalStateException("the calls would not stop"); //$NON-NLS-1$
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        onA.calls = new ThreadPoolExecutor(1, 1, ProxyServer.IDLE_THREAD_SECONDS, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>())
        {
            @Override
            public List<Runnable> shutdownNow()
            {
                if (failed.compareAndSet(false, true))
                {
                    throw wouldNotStop;
                }
                return super.shutdownNow();
            }
        };
        int port = proxy.port();

        try
        {
            proxy.stop();
            fail("the failure reaches whoever stops the proxy"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertEquals(wouldNotStop, e);
        }

        HttpResponse<String> answer = call.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertEquals("a tool result the agent reads: " + answer.body(), 200, answer.statusCode()); //$NON-NLS-1$
        McpTestClient.assertNotSent(answer.body(), true);
        assertTrue("it says why: " + answer.body(), answer.body().contains(Backend.PROXY_STOPPING)); //$NON-NLS-1$
        assertServerStopped(port);
        proxy.stop();
    }

    /** Asserts that nothing accepts a connection on that port of the loopback any more. */
    private static void assertServerStopped(int port) throws java.io.IOException
    {
        try (java.net.Socket socket = new java.net.Socket(java.net.InetAddress.getLoopbackAddress(), port))
        {
            fail("the proxy still accepts connections on :" + port); //$NON-NLS-1$
        }
        catch (java.net.ConnectException expected)
        {
            // Stopped.
        }
    }
}
