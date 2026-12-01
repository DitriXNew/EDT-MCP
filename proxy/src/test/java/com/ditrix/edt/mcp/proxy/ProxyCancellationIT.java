/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.projectArgs;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.reserveFreePorts;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.stopQuietly;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonObject;


/**
 * {@code notifications/cancelled} through the Multi-EDT proxy: it reaches the backend that holds the call,
 * under the backend session of the client that sent it and with the client's original request id, and it
 * ends the wait there - the same contract a direct connection has. Each proxy client has its own backend
 * session, so two clients using the same request id cannot reach each other's calls.
 */
public class ProxyCancellationIT
{
    private static final String PROJECT_A = "ProjectA"; //$NON-NLS-1$
    private static final String PROJECT_B = "ProjectB"; //$NON-NLS-1$
    private static final String ECHO = FakeBackend.TOOL_ECHO_PORT;
    private static final String PING = McpTestClient.requestMessage("\"p\"", "ping", new JsonObject()); //$NON-NLS-1$ //$NON-NLS-2$
    private static final String TOOLS_LIST = McpTestClient.requestMessage("\"l\"", "tools/list", null); //$NON-NLS-1$ //$NON-NLS-2$

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backendA;
    private FakeBackend backendB;
    private ProxyRoutingIT.ProxyFixture proxy;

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
    }

    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(backendA);
        stopQuietly(backendB);
    }

    @Test
    public void aCancellationReachesTheOwningBackendUnderTheClientsSessionWithTheOriginalId() throws Exception
    {
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(7, PROJECT_B));
        Await.until("backend B runs the call", () -> backendB.waitingCalls() == 1);

        assertEmpty202(session.sendAsync(cancellation(7)).get(5, TimeUnit.SECONDS));

        Await.until("backend B got the cancellation", () -> !backendB.cancellations().isEmpty());
        FakeBackend.Cancellation received = backendB.cancellations().get(0);
        assertEquals("the session the call went out on", waitSessions(backendB).get(0), received.session());
        assertEquals("the client's original request id", "7", received.requestId());
        assertTrue("the other backend hears nothing", backendA.cancellations().isEmpty());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the call that ended is the one the cancellation named", List.of("7"), backendB.cancelledCallIds());
    }

    @Test
    public void aCancellationNamesItsCallByTheIdRuleNotByItsSpelling() throws Exception
    {
        McpTestClient client = connect();
        // 100 and 1e2 are one id; 2^53 and 2^53 + 1 are two, though one double.
        CompletableFuture<HttpResponse<String>> hundred =
            client.sendAsync(McpTestClient.toolCallRequest("100", FakeBackend.TOOL_WAIT_FOR_CANCEL, projectArgs(PROJECT_A)));
        CompletableFuture<HttpResponse<String>> big = client.sendAsync(
            McpTestClient.toolCallRequest("9007199254740992", FakeBackend.TOOL_WAIT_FOR_CANCEL, projectArgs(PROJECT_A)));
        Await.until("both calls run", () -> backendA.waitingCalls() == 2);

        assertEmpty202(client.send(McpTestClient.cancellationRequest("1e2")));
        assertEmpty202(hundred.get(5, TimeUnit.SECONDS));
        assertEquals("the id reaches the backend as the client wrote it", "1e2", backendA.cancellations().get(0).requestId());
        assertEquals("and ends the call it names", List.of("100"), backendA.cancelledCallIds());

        assertEmpty202(client.send(McpTestClient.cancellationRequest("9007199254740993")));
        Thread.sleep(300);
        assertEquals("another id: nothing is forwarded", 1, backendA.cancellations().size());
        assertFalse("and the call goes on", big.isDone());

        assertEmpty202(client.send(McpTestClient.cancellationRequest("9007199254740992")));
        assertEmpty202(big.get(5, TimeUnit.SECONDS));
        assertEquals("9007199254740992", backendA.cancellations().get(1).requestId());
        assertEquals(List.of("100", "9007199254740992"), backendA.cancelledCallIds());
    }

    @Test
    public void aCancellationThatIsNotAJsonRpcNotificationIsNeitherAppliedNorForwarded() throws Exception
    {
        McpTestClient client = connect();
        CompletableFuture<HttpResponse<String>> call = client.sendAsync(waitingCall(18, PROJECT_A));
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1);

        HttpResponse<String> answered = client.send(cancellation(18).replace("\"2.0\"", "\"1.0\"")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("answered as the invalid request it is: " + answered.body(), 200, answered.statusCode());
        assertTrue(answered.body(), answered.body().contains("-32600")); //$NON-NLS-1$
        Thread.sleep(300);
        assertTrue("nothing is forwarded", backendA.cancellations().isEmpty());
        assertFalse("and the call goes on", call.isDone());

        assertEmpty202(client.send(cancellation(18)));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aBackendThatIsSlowToCloseASessionDoesNotHoldUpAnotherClientsClose() throws Exception
    {
        McpTestClient slowOne = connect();
        McpTestClient slowTwo = connect();
        McpTestClient other = connect();
        assertEquals(200, slowOne.send(echoCall(1, PROJECT_A)).statusCode());
        assertEquals(200, slowTwo.send(echoCall(1, PROJECT_A)).statusCode());
        assertEquals(200, other.send(echoCall(1, PROJECT_B)).statusCode());
        String otherOnB = backendB.toolCallSessions(ECHO).get(0);
        java.util.concurrent.CountDownLatch slow = backendA.holdDeletes();
        try
        {
            // Two clients' DELETEs hang at backend A; a third client's goes to backend B.
            assertEquals(200, slowOne.delete().statusCode());
            assertEquals(200, slowTwo.delete().statusCode());
            assertEquals(200, other.delete().statusCode());

            Await.until("backend B hears of its closed session while backend A is still busy with others",
                () -> backendB.deletedSessions().equals(List.of(otherOnB)));
            assertTrue("backend A has not finished its DELETE", backendA.deletedSessions().isEmpty());
        }
        finally
        {
            slow.countDown();
        }
    }

    @Test
    public void twoClientsWithTheSameIdCannotCancelEachOther() throws Exception
    {
        McpTestClient first = connect();
        McpTestClient second = connect();
        CompletableFuture<HttpResponse<String>> a = first.sendAsync(waitingCall(10, PROJECT_B));
        CompletableFuture<HttpResponse<String>> b = second.sendAsync(waitingCall(10, PROJECT_B));
        Await.until("both calls run", () -> backendB.waitingCalls() == 2);
        List<String> sessions = waitSessions(backendB);
        assertEquals(2, sessions.size());
        assertNotEquals("each client has its own backend session", sessions.get(0), sessions.get(1));

        assertEmpty202(first.sendAsync(cancellation(10)).get(5, TimeUnit.SECONDS));
        assertEmpty202(a.get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertFalse("the second client's call with the same id keeps running", b.isDone());
        assertEquals("exactly one of the two calls ended", 1, backendB.cancelledCallIds().size());

        assertEmpty202(second.sendAsync(cancellation(10)).get(5, TimeUnit.SECONDS));
        assertEmpty202(b.get(5, TimeUnit.SECONDS));
        assertEquals(2, backendB.cancellations().size());
        assertNotEquals(backendB.cancellations().get(0).session(), backendB.cancellations().get(1).session());
    }

    @Test
    public void aCancellationFromAnotherProxySessionIsNotForwarded() throws Exception
    {
        McpTestClient owner = connect();
        McpTestClient stranger = connect();
        CompletableFuture<HttpResponse<String>> call = owner.sendAsync(waitingCall(8, PROJECT_A));
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(stranger.sendAsync(cancellation(8)).get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertTrue("a foreign session must not cancel the call", backendA.cancellations().isEmpty());
        assertFalse(call.isDone());

        assertEmpty202(owner.sendAsync(cancellation(8)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCallCancelledBeforeItReachesTheProxyIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        assertEmpty202(session.sendAsync(cancellation(9)).get(5, TimeUnit.SECONDS));
        assertEmpty202(session.sendAsync(waitingCall(9, PROJECT_A)).get(5, TimeUnit.SECONDS));
        assertEquals("the backend must never run it", 0, backendA.waitingCalls());
        assertTrue("nor hear of it", backendA.cancellations().isEmpty() && backendB.cancellations().isEmpty());
    }

    @Test
    public void aFanOutCallCancelledBeforeItReachesTheProxyIsNeverRun() throws Exception
    {
        McpTestClient session = connect();
        assertEmpty202(session.sendAsync(cancellation(16)).get(5, TimeUnit.SECONDS));
        assertEmpty202(session.sendAsync(listProjects(16)).get(5, TimeUnit.SECONDS));
        HttpResponse<String> next = session.sendAsync(listProjects(16)).get(5, TimeUnit.SECONDS);
        assertEquals("the mark was used up by the call it named", 200, next.statusCode());
        assertTrue(next.body(), next.body().contains(PROJECT_A) && next.body().contains(PROJECT_B));
    }

    @Test
    public void aCallCancelledWhileItsRouteIsBeingResolvedEndsAtOnceAndIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        // A project no cache knows: routing rescans the backends first. Hold that scan at backend A.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(21, "ProjectNotYetKnown"));
        try
        {
            assertTrue("the route lookup rescans", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(session.sendAsync(cancellation(21)).get(5, TimeUnit.SECONDS));
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            gate.close();
        }
        Thread.sleep(300);
        assertEquals("never sent to a backend", 0, backendA.waitingCalls() + backendB.waitingCalls());
    }

    @Test
    public void aFanOutCallCancelledWhileItRunsEndsWithoutItsResult() throws Exception
    {
        McpTestClient session = connect();
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(listProjects(19));
        try
        {
            assertTrue("the fan-out reached a backend", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(session.sendAsync(cancellation(19)).get(5, TimeUnit.SECONDS));
            // Ended at once, while the fan-out is still held at the backend.
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            gate.close();
        }
        HttpResponse<String> next = session.sendAsync(listProjects(20)).get(10, TimeUnit.SECONDS);
        assertEquals("no mark was left behind for a later call", 200, next.statusCode());
    }

    @Test
    public void aCallCancelledWhileItsBackendSessionIsBeingOpenedIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        // The client's first call opens its backend session: hold that handshake at the backend.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(11, PROJECT_A));
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS));

        try
        {
            assertEmpty202(session.sendAsync(cancellation(11)).get(5, TimeUnit.SECONDS));
            // Ended at once, while the backend's handshake is still held - not when it is released.
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            gate.close();
        }
        assertEquals("cancelled between the ticket and the send: never sent", 0, backendA.waitingCalls());
        assertTrue(backendA.cancellations().isEmpty());
    }

    @Test
    public void aCancellationAfterAStaleSessionWasReopenedUsesTheNewSession() throws Exception
    {
        McpTestClient session = connect();
        HttpResponse<String> warm = session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(warm.body(), 200, warm.statusCode());
        String first = backendA.toolCallSessions(ECHO).get(0);
        backendA.invalidateSessions();

        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(12, PROJECT_A));
        Await.until("the call runs on a reopened session", () -> backendA.waitingCalls() == 1);
        String reopened = waitSessions(backendA).get(0);
        assertNotEquals("the stale session was replaced", first, reopened);
        assertEmpty202(session.sendAsync(cancellation(12)).get(5, TimeUnit.SECONDS));

        Await.until("the backend got the cancellation", () -> !backendA.cancellations().isEmpty());
        assertEquals("the cancellation follows the reopened session", reopened, backendA.cancellations().get(0).session());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aBackendThatDropsTheCancelledCallEndsTheWaitWithoutAnError() throws Exception
    {
        backendA.setDropConnectionOnCancel(true);
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(13, PROJECT_A));
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1);
        int scansBefore = backendA.listProjectsCount();
        assertEmpty202(session.sendAsync(cancellation(13)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        // A dropped connection is still checked: the registry rescans, in case the backend really died.
        Await.until("the registry rescanned", () -> backendA.listProjectsCount() > scansBefore);
    }

    @Test
    public void closingTheProxySessionClosesItsBackendSessions() throws Exception
    {
        McpTestClient session = connect();
        McpTestClient other = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, session.sendAsync(echoCall(2, PROJECT_B)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, other.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String clientOnA = backendA.toolCallSessions(ECHO).get(0);
        String clientOnB = backendB.toolCallSessions(ECHO).get(0);
        String otherOnA = backendA.toolCallSessions(ECHO).get(1);

        assertEquals(200, session.delete().statusCode());

        Await.until("both backend sessions of the client closed",
            () -> backendA.deletedSessions().equals(List.of(clientOnA)) && backendB.deletedSessions().equals(List.of(clientOnB)));
        // The other client keeps its own session, without a new handshake.
        int handshakes = backendA.getInitializeCount();
        assertEquals(200, other.sendAsync(echoCall(2, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(otherOnA, backendA.toolCallSessions(ECHO).get(2));
        assertEquals(handshakes, backendA.getInitializeCount());
    }

    @Test
    public void cancellationsAndPingAreServedWhileTheProxyWaitsOnItsFullBudgetOfBackendRequests() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            held.add(session.sendAsync(waitingCall(100 + i, i % 2 == 0 ? PROJECT_A : PROJECT_B)));
        }
        Await.until("all held at the backends",
            () -> backendA.waitingCalls() + backendB.waitingCalls() == McpProxyHandler.MAX_BACKEND_REQUESTS);

        // A tool call past the budget is refused in a tool result, which the agent reads; an HTTP 503 would reach
        // it as an opaque transport error.
        HttpResponse<String> refused = session.sendAsync(echoCall(999, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(refused.body(), 200, refused.statusCode());
        assertTrue(refused.body(), refused.body().contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("it says nothing ran and a retry is safe: " + refused.body(), //$NON-NLS-1$
            refused.body().contains("did not forward") && refused.body().contains("safe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refused call reached no backend", //$NON-NLS-1$
            backendA.toolCallSessions(ECHO).isEmpty() && backendB.toolCallSessions(ECHO).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        HttpResponse<String> listRefused = session.sendAsync(TOOLS_LIST)
            .get(5, TimeUnit.SECONDS);
        assertEquals("tools/list waits on backends too: it takes from the same budget, and keeps the transport refusal",
            503, listRefused.statusCode());
        assertEquals(Integer.toString(McpProxyHandler.RETRY_AFTER_SECONDS),
            listRefused.headers().firstValue("Retry-After").orElse(null));

        long started = System.nanoTime();
        HttpResponse<String> ping = session.sendAsync(PING)
            .get(5, TimeUnit.SECONDS);
        assertEquals(200, ping.statusCode());
        assertEmpty202(session.sendAsync(cancellation(100)).get(5, TimeUnit.SECONDS));
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        assertTrue("served without waiting for the held calls",
            Duration.ofNanos(System.nanoTime() - started).toMillis() < 3000);

        for (int i = 1; i < held.size(); i++)
        {
            session.sendAsync(cancellation(100 + i)).get(5, TimeUnit.SECONDS);
        }
        for (int i = 1; i < held.size(); i++)
        {
            assertEmpty202(held.get(i).get(10, TimeUnit.SECONDS));
        }
        assertEquals("the budget is back", 200, session.sendAsync(echoCall(1000, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());

        // The whole budget, not just one slot: all of it can be taken again.
        int before = backendA.waitingCalls() + backendB.waitingCalls();
        List<CompletableFuture<HttpResponse<String>>> refill = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            refill.add(session.sendAsync(waitingCall(200 + i, i % 2 == 0 ? PROJECT_A : PROJECT_B)));
        }
        Await.until("the full budget is held again",
            () -> backendA.waitingCalls() + backendB.waitingCalls() == before + McpProxyHandler.MAX_BACKEND_REQUESTS);
        for (int i = 0; i < refill.size(); i++)
        {
            session.sendAsync(cancellation(200 + i)).get(5, TimeUnit.SECONDS);
        }
        for (CompletableFuture<HttpResponse<String>> call : refill)
        {
            assertEmpty202(call.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void slowCancellationForwardsDoNotTakeTheThreadsLeftForControlMessages() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            held.add(session.sendAsync(waitingCall(300 + i, PROJECT_A)));
        }
        Await.until("the full budget is held", () -> backendA.waitingCalls() == McpProxyHandler.MAX_BACKEND_REQUESTS);
        java.util.concurrent.CountDownLatch gate = backendA.holdCancellations();
        try
        {
            // More cancellations than the four threads the budget leaves free, each held at the backend.
            for (int i = 0; i < 6; i++)
            {
                assertEmpty202(session.sendAsync(cancellation(300 + i)).get(3, TimeUnit.SECONDS));
            }
            Await.until("the forwards are held at the backend", () -> backendA.heldCancellations() >= 4);
            HttpResponse<String> ping = session.sendAsync(PING)
                .get(3, TimeUnit.SECONDS);
            assertEquals("ping is answered while the forwards hang", 200, ping.statusCode());
            assertFalse("the held calls still run", held.get(0).isDone());
        }
        finally
        {
            gate.countDown();
        }
        for (int i = 6; i < held.size(); i++)
        {
            session.sendAsync(cancellation(300 + i)).get(5, TimeUnit.SECONDS);
        }
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(15, TimeUnit.SECONDS));
        }
    }

    @Test
    public void theBudgetLeavesFourOfThePoolsThreadsForControlMessages()
    {
        // proxy/README.md promises this number.
        assertEquals(28, McpProxyHandler.MAX_BACKEND_REQUESTS);
        assertEquals(ProxyServer.WORKER_THREADS - 4, McpProxyHandler.MAX_BACKEND_REQUESTS);
    }

    @Test
    public void aCancellationIsNotForwardedToASessionlessBackend() throws Exception
    {
        // Such a backend cannot tell its clients apart: a forwarded cancellation could end another
        // client's call that uses the same id.
        backendA.setIssuesSessions(false);
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(14, PROJECT_A));
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(session.sendAsync(cancellation(14)).get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertTrue("nothing is forwarded", backendA.cancellations().isEmpty());
        HttpResponse<String> answered = call.get(15, TimeUnit.SECONDS);
        assertEquals(answered.body(), 200, answered.statusCode());
        assertTrue(answered.body(), answered.body().contains("not cancelled"));
    }

    @Test
    public void aCallCancelledWhileTheProxyRetriesAStaleSessionIsNotSentAgain() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        backendA.invalidateSessions();
        int handshakes = backendA.getInitializeCount();

        // The first attempt goes out on the stale session; hold it at the backend, cancel, then let it get its 404.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(15, PROJECT_A));
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
        assertEmpty202(session.sendAsync(cancellation(15)).get(5, TimeUnit.SECONDS));
        gate.close();

        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the retry was refused before its handshake", handshakes, backendA.getInitializeCount());
        assertEquals("the backend never ran the call", 0, backendA.waitingCalls());
    }

    @Test
    public void aCallCancelledWhileItsStaleSessionIsBeingReopenedEndsAtOnceAndIsNotSentAgain() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        backendA.invalidateSessions();

        // The first attempt meets the stale session; the retry opens a new one - hold that handshake at the backend.
        FakeBackend.RequestGate gate = backendA.pauseNextInitialize();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(17, PROJECT_A));
        try
        {
            assertTrue("the retry reopens the session", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(session.sendAsync(cancellation(17)).get(5, TimeUnit.SECONDS));
            try
            {
                // Ended at once, while the retry's handshake is still held - not when it is released.
                assertEmpty202(call.get(5, TimeUnit.SECONDS));
            }
            catch (java.util.concurrent.TimeoutException e)
            {
                fail("the call stayed open until the retry's handshake ended"); //$NON-NLS-1$
            }
        }
        finally
        {
            gate.close();
        }
        Thread.sleep(300);
        assertEquals("the backend never ran the call", 0, backendA.waitingCalls());
        assertTrue("and no cancellation was sent after it", backendA.cancellations().isEmpty());
    }

    @Test
    public void aSessionClosedWhileItsCallWaitsAtTheBackendIsDeletedThereAtOnce() throws Exception
    {
        McpTestClient session = connect();
        McpTestClient other = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, other.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String clientOnA = backendA.toolCallSessions(ECHO).get(0);
        int handshakes = backendA.getInitializeCount();

        CompletableFuture<HttpResponse<String>> waiting = session.sendAsync(waitingCall(2, PROJECT_A));
        Await.until("the call waits at the backend", () -> backendA.waitingCalls() == 1);
        assertEquals(200, session.delete().statusCode());

        // EDT's own DELETE is what takes a call out of its wait queue, so it must not wait for that call.
        Await.until("the backend hears of the closed session while the call still waits there",
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));
        assertFalse("the call is the backend's to end", waiting.isDone());
        assertEquals("the other client's session stays", 200,
            other.sendAsync(echoCall(2, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals("deleted exactly once", List.of(clientOnA), backendA.deletedSessions());
        assertEquals("and nothing was reopened", handshakes, backendA.getInitializeCount());
    }

    @Test
    public void aCallWhoseSessionIsClosedBeforeItGetsABackendSessionIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        // The project appears only now, so the call's route lookup rescans the backends: hold that scan, and the
        // call with it, before the client's backend session exists.
        backendA.setProjects(PROJECT_A, "ProjectHotPlugged"); //$NON-NLS-1$
        int handshakes = backendA.getInitializeCount();
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(echoCall(41, "ProjectHotPlugged")); //$NON-NLS-1$
        try
        {
            assertTrue("the route lookup rescans", gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals(200, session.delete().statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertEquals("no backend session is opened for a closed client", handshakes, backendA.getInitializeCount());
        assertTrue("the call never reached the backend", backendA.toolCallSessions(ECHO).isEmpty());
        Thread.sleep(300);
        assertTrue("and there is nothing to delete", backendA.deletedSessions().isEmpty());
    }

    @Test
    public void aSessionClosedWhileItsBackendSessionIsBeingOpenedNeverUsesTheIdThatHandshakeObtains() throws Exception
    {
        McpTestClient session = connect();
        int handshakes = backendA.getInitializeCount();
        FakeBackend.RequestGate gate = backendA.pauseNextInitialize();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(echoCall(42, PROJECT_A));
        try
        {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals("DELETE does not wait for the backend's handshake", 200,
                session.delete().statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertTrue("the call never reached the backend", backendA.toolCallSessions(ECHO).isEmpty());
        Await.until("the id that handshake obtained is deleted", () -> backendA.deletedSessions().size() == 1);
        Thread.sleep(300);
        assertEquals("exactly once", 1, backendA.deletedSessions().size());
        assertEquals("the one handshake that was under way", handshakes + 1, backendA.getInitializeCount());
    }

    @Test
    public void aSessionClosedBetweenAStaleBackendSessionAndItsRetryIsNotReopened() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String stale = backendA.toolCallSessions(ECHO).get(0);
        backendA.invalidateSessions();
        int handshakes = backendA.getInitializeCount();

        // The attempt on the stale session, held at the backend before it is refused with 404.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(echoCall(43, PROJECT_A));
        try
        {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals(200, session.delete().statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertEquals("no backend session is reopened for a closed client", handshakes, backendA.getInitializeCount());
        assertEquals("only the warm-up call ever ran", 1, backendA.toolCallSessions(ECHO).size());
        Await.until("the session it held is deleted", () -> backendA.deletedSessions().equals(List.of(stale)));
        Thread.sleep(300);
        assertEquals("exactly once", List.of(stale), backendA.deletedSessions());
    }

    /** The sessions the waiting calls of this backend arrived on, in order. */
    private static List<String> waitSessions(FakeBackend backend)
    {
        return backend.toolCallSessions(FakeBackend.TOOL_WAIT_FOR_CANCEL);
    }

    // ---------------------------------------------------------------- harness

    private static void assertEmpty202(HttpResponse<String> response)
    {
        assertEquals("an empty 202, got: " + response.body(), 202, response.statusCode()); //$NON-NLS-1$
        assertTrue("no JSON-RPC message: " + response.body(), response.body().isEmpty()); //$NON-NLS-1$
    }

    /** A client that has completed the MCP handshake with the proxy. */
    private McpTestClient connect() throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port());
        client.handshake();
        return client;
    }

    private static String waitingCall(int id, String project)
    {
        return McpTestClient.toolCallRequest(id, FakeBackend.TOOL_WAIT_FOR_CANCEL, project);
    }

    private static String echoCall(int id, String project)
    {
        return McpTestClient.toolCallRequest(id, ECHO, project);
    }

    /** The {@code list_projects} call the proxy answers itself, merged across the backends. */
    private static String listProjects(int id)
    {
        return McpTestClient.toolCallRequest(Integer.toString(id), "list_projects", null); //$NON-NLS-1$
    }

    private static String cancellation(int id)
    {
        return McpTestClient.cancellationRequest(id);
    }
}
