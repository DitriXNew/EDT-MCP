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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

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

    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).build();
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
        String session = handshake();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(7, PROJECT_B));
        waitUntil("backend B runs the call", () -> backendB.waitingCalls() == 1);

        assertEmpty202(post(session, cancellation(7)).get(5, TimeUnit.SECONDS));

        waitUntil("backend B got the cancellation", () -> !backendB.cancellations().isEmpty());
        FakeBackend.Cancellation received = backendB.cancellations().get(0);
        assertEquals("the session the call went out on", waitSessions(backendB).get(0), received.session());
        assertEquals("the client's original request id", "7", received.requestId());
        assertTrue("the other backend hears nothing", backendA.cancellations().isEmpty());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void twoClientsWithTheSameIdCannotCancelEachOther() throws Exception
    {
        String first = handshake();
        String second = handshake();
        CompletableFuture<HttpResponse<String>> a = post(first, waitingCall(10, PROJECT_B));
        CompletableFuture<HttpResponse<String>> b = post(second, waitingCall(10, PROJECT_B));
        waitUntil("both calls run", () -> backendB.waitingCalls() == 2);
        List<String> sessions = waitSessions(backendB);
        assertEquals(2, sessions.size());
        assertNotEquals("each client has its own backend session", sessions.get(0), sessions.get(1));

        assertEmpty202(post(first, cancellation(10)).get(5, TimeUnit.SECONDS));
        assertEmpty202(a.get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertFalse("the second client's call with the same id keeps running", b.isDone());

        assertEmpty202(post(second, cancellation(10)).get(5, TimeUnit.SECONDS));
        assertEmpty202(b.get(5, TimeUnit.SECONDS));
        assertEquals(2, backendB.cancellations().size());
        assertNotEquals(backendB.cancellations().get(0).session(), backendB.cancellations().get(1).session());
    }

    @Test
    public void aCancellationFromAnotherProxySessionIsNotForwarded() throws Exception
    {
        String owner = handshake();
        String stranger = handshake();
        CompletableFuture<HttpResponse<String>> call = post(owner, waitingCall(8, PROJECT_A));
        waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(post(stranger, cancellation(8)).get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertTrue("a foreign session must not cancel the call", backendA.cancellations().isEmpty());
        assertFalse(call.isDone());

        assertEmpty202(post(owner, cancellation(8)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aCallCancelledBeforeItReachesTheProxyIsNeverSent() throws Exception
    {
        String session = handshake();
        assertEmpty202(post(session, cancellation(9)).get(5, TimeUnit.SECONDS));
        assertEmpty202(post(session, waitingCall(9, PROJECT_A)).get(5, TimeUnit.SECONDS));
        assertEquals("the backend must never run it", 0, backendA.waitingCalls());
        assertTrue("nor hear of it", backendA.cancellations().isEmpty() && backendB.cancellations().isEmpty());
    }

    @Test
    public void aFanOutCallCancelledBeforeItReachesTheProxyIsNeverRun() throws Exception
    {
        String session = handshake();
        assertEmpty202(post(session, cancellation(16)).get(5, TimeUnit.SECONDS));
        assertEmpty202(post(session, listProjects(16)).get(5, TimeUnit.SECONDS));
        HttpResponse<String> next = post(session, listProjects(16)).get(5, TimeUnit.SECONDS);
        assertEquals("the mark was used up by the call it named", 200, next.statusCode());
        assertTrue(next.body(), next.body().contains(PROJECT_A) && next.body().contains(PROJECT_B));
    }

    @Test
    public void aCallCancelledWhileItsRouteIsBeingResolvedEndsAtOnceAndIsNeverSent() throws Exception
    {
        String session = handshake();
        // A project no cache knows: routing rescans the backends first. Hold that scan at backend A.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(21, "ProjectNotYetKnown"));
        try
        {
            assertTrue("the route lookup rescans", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(post(session, cancellation(21)).get(5, TimeUnit.SECONDS));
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
        String session = handshake();
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, listProjects(19));
        try
        {
            assertTrue("the fan-out reached a backend", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(post(session, cancellation(19)).get(5, TimeUnit.SECONDS));
            // Ended at once, while the fan-out is still held at the backend.
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            gate.close();
        }
        HttpResponse<String> next = post(session, listProjects(20)).get(10, TimeUnit.SECONDS);
        assertEquals("no mark was left behind for a later call", 200, next.statusCode());
    }

    @Test
    public void aCallCancelledWhileItsBackendSessionIsBeingOpenedIsNeverSent() throws Exception
    {
        String session = handshake();
        // The client's first call opens its backend session: hold that handshake at the backend.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(11, PROJECT_A));
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS));

        try
        {
            assertEmpty202(post(session, cancellation(11)).get(5, TimeUnit.SECONDS));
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
        String session = handshake();
        HttpResponse<String> warm = post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(warm.body(), 200, warm.statusCode());
        String first = backendA.toolCallSessions("echo_port").get(0);
        backendA.invalidateSessions();

        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(12, PROJECT_A));
        waitUntil("the call runs on a reopened session", () -> backendA.waitingCalls() == 1);
        String reopened = waitSessions(backendA).get(0);
        assertNotEquals("the stale session was replaced", first, reopened);
        assertEmpty202(post(session, cancellation(12)).get(5, TimeUnit.SECONDS));

        waitUntil("the backend got the cancellation", () -> !backendA.cancellations().isEmpty());
        assertEquals("the cancellation follows the reopened session", reopened, backendA.cancellations().get(0).session());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aBackendThatDropsTheCancelledCallEndsTheWaitWithoutAnError() throws Exception
    {
        backendA.setDropConnectionOnCancel(true);
        String session = handshake();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(13, PROJECT_A));
        waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);
        int scansBefore = backendA.listProjectsCount();
        assertEmpty202(post(session, cancellation(13)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        // A dropped connection is still checked: the registry rescans, in case the backend really died.
        waitUntil("the registry rescanned", () -> backendA.listProjectsCount() > scansBefore);
    }

    @Test
    public void closingTheProxySessionClosesItsBackendSessions() throws Exception
    {
        String session = handshake();
        String other = handshake();
        assertEquals(200, post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, post(session, echoCall(2, PROJECT_B)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, post(other, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String clientOnA = backendA.toolCallSessions("echo_port").get(0);
        String clientOnB = backendB.toolCallSessions("echo_port").get(0);
        String otherOnA = backendA.toolCallSessions("echo_port").get(1);

        assertEquals(200, send("DELETE", session, null).get(5, TimeUnit.SECONDS).statusCode());

        waitUntil("both backend sessions of the client closed",
            () -> backendA.deletedSessions().equals(List.of(clientOnA)) && backendB.deletedSessions().equals(List.of(clientOnB)));
        // The other client keeps its own session, without a new handshake.
        int handshakes = backendA.getInitializeCount();
        assertEquals(200, post(other, echoCall(2, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(otherOnA, backendA.toolCallSessions("echo_port").get(2));
        assertEquals(handshakes, backendA.getInitializeCount());
    }

    @Test
    public void cancellationsAndPingAreServedWhileTheProxyWaitsOnItsFullBudgetOfBackendRequests() throws Exception
    {
        String session = handshake();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            held.add(post(session, waitingCall(100 + i, i % 2 == 0 ? PROJECT_A : PROJECT_B)));
        }
        waitUntil("all held at the backends",
            () -> backendA.waitingCalls() + backendB.waitingCalls() == McpProxyHandler.MAX_BACKEND_REQUESTS);

        // A tool call past the budget is refused in a tool result, which the agent reads; an HTTP 503 would reach
        // it as an opaque transport error.
        HttpResponse<String> refused = post(session, echoCall(999, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(refused.body(), 200, refused.statusCode());
        assertTrue(refused.body(), refused.body().contains("\"isError\":true")); //$NON-NLS-1$
        assertTrue("it says nothing ran and a retry is safe: " + refused.body(), //$NON-NLS-1$
            refused.body().contains("did not forward") && refused.body().contains("safe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refused call reached no backend", //$NON-NLS-1$
            backendA.toolCallSessions("echo_port").isEmpty() && backendB.toolCallSessions("echo_port").isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        HttpResponse<String> listRefused = post(session, "{\"jsonrpc\":\"2.0\",\"id\":\"l\",\"method\":\"tools/list\"}") //$NON-NLS-1$
            .get(5, TimeUnit.SECONDS);
        assertEquals("tools/list waits on backends too: it takes from the same budget, and keeps the transport refusal",
            503, listRefused.statusCode());
        assertEquals("2", listRefused.headers().firstValue("Retry-After").orElse(null));

        long started = System.nanoTime();
        HttpResponse<String> ping = post(session, "{\"jsonrpc\":\"2.0\",\"id\":\"p\",\"method\":\"ping\",\"params\":{}}") //$NON-NLS-1$
            .get(5, TimeUnit.SECONDS);
        assertEquals(200, ping.statusCode());
        assertEmpty202(post(session, cancellation(100)).get(5, TimeUnit.SECONDS));
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        assertTrue("served without waiting for the held calls",
            Duration.ofNanos(System.nanoTime() - started).toMillis() < 3000);

        for (int i = 1; i < held.size(); i++)
        {
            post(session, cancellation(100 + i)).get(5, TimeUnit.SECONDS);
        }
        for (int i = 1; i < held.size(); i++)
        {
            assertEmpty202(held.get(i).get(10, TimeUnit.SECONDS));
        }
        assertEquals("the budget is back", 200, post(session, echoCall(1000, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());

        // The whole budget, not just one slot: all of it can be taken again.
        int before = backendA.waitingCalls() + backendB.waitingCalls();
        List<CompletableFuture<HttpResponse<String>>> refill = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            refill.add(post(session, waitingCall(200 + i, i % 2 == 0 ? PROJECT_A : PROJECT_B)));
        }
        waitUntil("the full budget is held again",
            () -> backendA.waitingCalls() + backendB.waitingCalls() == before + McpProxyHandler.MAX_BACKEND_REQUESTS);
        for (int i = 0; i < refill.size(); i++)
        {
            post(session, cancellation(200 + i)).get(5, TimeUnit.SECONDS);
        }
        for (CompletableFuture<HttpResponse<String>> call : refill)
        {
            assertEmpty202(call.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void slowCancellationForwardsDoNotTakeTheThreadsLeftForControlMessages() throws Exception
    {
        String session = handshake();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_BACKEND_REQUESTS; i++)
        {
            held.add(post(session, waitingCall(300 + i, PROJECT_A)));
        }
        waitUntil("the full budget is held", () -> backendA.waitingCalls() == McpProxyHandler.MAX_BACKEND_REQUESTS);
        java.util.concurrent.CountDownLatch gate = backendA.holdCancellations();
        try
        {
            // More cancellations than the four threads the budget leaves free, each held at the backend.
            for (int i = 0; i < 6; i++)
            {
                assertEmpty202(post(session, cancellation(300 + i)).get(3, TimeUnit.SECONDS));
            }
            waitUntil("the forwards are held at the backend", () -> backendA.heldCancellations() >= 4);
            HttpResponse<String> ping = post(session, "{\"jsonrpc\":\"2.0\",\"id\":\"p\",\"method\":\"ping\",\"params\":{}}") //$NON-NLS-1$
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
            post(session, cancellation(300 + i)).get(5, TimeUnit.SECONDS);
        }
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(15, TimeUnit.SECONDS));
        }
    }

    @Test
    public void theBudgetLeavesFourOfThePoolsThreadsForControlMessages()
    {
        assertEquals(28, McpProxyHandler.MAX_BACKEND_REQUESTS);
        assertEquals(ProxyServer.WORKER_THREADS - 4, McpProxyHandler.MAX_BACKEND_REQUESTS);
    }

    @Test
    public void aCancellationIsNotForwardedToASessionlessBackend() throws Exception
    {
        // Such a backend cannot tell its clients apart: a forwarded cancellation could end another
        // client's call that uses the same id.
        backendA.setIssuesSessions(false);
        String session = handshake();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(14, PROJECT_A));
        waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(post(session, cancellation(14)).get(5, TimeUnit.SECONDS));
        Thread.sleep(300);
        assertTrue("nothing is forwarded", backendA.cancellations().isEmpty());
        HttpResponse<String> answered = call.get(15, TimeUnit.SECONDS);
        assertEquals(answered.body(), 200, answered.statusCode());
        assertTrue(answered.body(), answered.body().contains("not cancelled"));
    }

    @Test
    public void aCallCancelledWhileTheProxyRetriesAStaleSessionIsNotSentAgain() throws Exception
    {
        String session = handshake();
        assertEquals(200, post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        backendA.invalidateSessions();
        int handshakes = backendA.getInitializeCount();

        // The first attempt goes out on the stale session; hold it at the backend, cancel, then let it get its 404.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(15, PROJECT_A));
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
        assertEmpty202(post(session, cancellation(15)).get(5, TimeUnit.SECONDS));
        gate.close();

        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the retry was refused before its handshake", handshakes, backendA.getInitializeCount());
        assertEquals("the backend never ran the call", 0, backendA.waitingCalls());
    }

    @Test
    public void aCallCancelledWhileItsStaleSessionIsBeingReopenedEndsAtOnceAndIsNotSentAgain() throws Exception
    {
        String session = handshake();
        assertEquals(200, post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        backendA.invalidateSessions();

        // The first attempt meets the stale session; the retry opens a new one - hold that handshake at the backend.
        FakeBackend.RequestGate gate = backendA.pauseNextInitialize();
        CompletableFuture<HttpResponse<String>> call = post(session, waitingCall(17, PROJECT_A));
        try
        {
            assertTrue("the retry reopens the session", gate.entered.await(5, TimeUnit.SECONDS));
            assertEmpty202(post(session, cancellation(17)).get(5, TimeUnit.SECONDS));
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
        String session = handshake();
        String other = handshake();
        assertEquals(200, post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(200, post(other, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String clientOnA = backendA.toolCallSessions("echo_port").get(0);
        int handshakes = backendA.getInitializeCount();

        CompletableFuture<HttpResponse<String>> waiting = post(session, waitingCall(2, PROJECT_A));
        waitUntil("the call waits at the backend", () -> backendA.waitingCalls() == 1);
        assertEquals(200, send("DELETE", session, null).get(5, TimeUnit.SECONDS).statusCode());

        // EDT's own DELETE is what takes a call out of its wait queue, so it must not wait for that call.
        waitUntil("the backend hears of the closed session while the call still waits there",
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));
        assertFalse("the call is the backend's to end", waiting.isDone());
        assertEquals("the other client's session stays", 200,
            post(other, echoCall(2, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals("deleted exactly once", List.of(clientOnA), backendA.deletedSessions());
        assertEquals("and nothing was reopened", handshakes, backendA.getInitializeCount());
    }

    @Test
    public void aCallWhoseSessionIsClosedBeforeItGetsABackendSessionIsNeverSent() throws Exception
    {
        String session = handshake();
        // The project appears only now, so the call's route lookup rescans the backends: hold that scan, and the
        // call with it, before the client's backend session exists.
        backendA.setProjects(PROJECT_A, "ProjectHotPlugged"); //$NON-NLS-1$
        int handshakes = backendA.getInitializeCount();
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, echoCall(41, "ProjectHotPlugged")); //$NON-NLS-1$
        try
        {
            assertTrue("the route lookup rescans", gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals(200, send("DELETE", session, null).get(5, TimeUnit.SECONDS).statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertEquals("no backend session is opened for a closed client", handshakes, backendA.getInitializeCount());
        assertTrue("the call never reached the backend", backendA.toolCallSessions("echo_port").isEmpty());
        Thread.sleep(300);
        assertTrue("and there is nothing to delete", backendA.deletedSessions().isEmpty());
    }

    @Test
    public void aSessionClosedWhileItsBackendSessionIsBeingOpenedNeverUsesTheIdThatHandshakeObtains() throws Exception
    {
        String session = handshake();
        int handshakes = backendA.getInitializeCount();
        FakeBackend.RequestGate gate = backendA.pauseNextInitialize();
        CompletableFuture<HttpResponse<String>> call = post(session, echoCall(42, PROJECT_A));
        try
        {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals("DELETE does not wait for the backend's handshake", 200,
                send("DELETE", session, null).get(5, TimeUnit.SECONDS).statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertTrue("the call never reached the backend", backendA.toolCallSessions("echo_port").isEmpty());
        waitUntil("the id that handshake obtained is deleted", () -> backendA.deletedSessions().size() == 1);
        Thread.sleep(300);
        assertEquals("exactly once", 1, backendA.deletedSessions().size());
        assertEquals("the one handshake that was under way", handshakes + 1, backendA.getInitializeCount());
    }

    @Test
    public void aSessionClosedBetweenAStaleBackendSessionAndItsRetryIsNotReopened() throws Exception
    {
        String session = handshake();
        assertEquals(200, post(session, echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String stale = backendA.toolCallSessions("echo_port").get(0);
        backendA.invalidateSessions();
        int handshakes = backendA.getInitializeCount();

        // The attempt on the stale session, held at the backend before it is refused with 404.
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = post(session, echoCall(43, PROJECT_A));
        try
        {
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            assertEquals(200, send("DELETE", session, null).get(5, TimeUnit.SECONDS).statusCode());
        }
        finally
        {
            gate.close();
        }

        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode());
        assertEquals("no backend session is reopened for a closed client", handshakes, backendA.getInitializeCount());
        assertEquals("only the warm-up call ever ran", 1, backendA.toolCallSessions("echo_port").size());
        waitUntil("the session it held is deleted", () -> backendA.deletedSessions().equals(List.of(stale)));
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

    private String handshake() throws Exception
    {
        HttpResponse<String> response = post(null, "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":" //$NON-NLS-1$
            + "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"it\",\"version\":\"1\"}}}") //$NON-NLS-1$
            .get(5, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode());
        String session = response.headers().firstValue("Mcp-Session-Id").orElseThrow(); //$NON-NLS-1$
        assertEquals(202, post(session, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}") //$NON-NLS-1$
            .get(5, TimeUnit.SECONDS).statusCode());
        return session;
    }

    private static String waitingCall(int id, String project)
    {
        return toolCall(id, FakeBackend.TOOL_WAIT_FOR_CANCEL, project);
    }

    private static String echoCall(int id, String project)
    {
        return toolCall(id, "echo_port", project); //$NON-NLS-1$
    }

    static String toolCall(int id, String tool, String project)
    {
        JsonObject params = new JsonObject();
        params.addProperty("name", tool); //$NON-NLS-1$
        params.add("arguments", projectArgs(project)); //$NON-NLS-1$
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":" + params + "}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The {@code list_projects} call the proxy answers itself, merged across the backends. */
    private static String listProjects(int id)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id //$NON-NLS-1$
            + ",\"method\":\"tools/call\",\"params\":{\"name\":\"list_projects\",\"arguments\":{}}}"; //$NON-NLS-1$
    }

    static String cancellation(int id)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + id //$NON-NLS-1$
            + ",\"reason\":\"test\"}}"; //$NON-NLS-1$
    }

    private CompletableFuture<HttpResponse<String>> post(String session, String body)
    {
        return send("POST", session, body); //$NON-NLS-1$
    }

    private CompletableFuture<HttpResponse<String>> send(String method, String session, String body)
    {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + proxy.port() + "/mcp")) //$NON-NLS-1$ //$NON-NLS-2$
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
            .header("Accept", "application/json, text/event-stream") //$NON-NLS-1$ //$NON-NLS-2$
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (session != null)
        {
            builder.header("Mcp-Session-Id", session); //$NON-NLS-1$
        }
        return http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                fail("timed out waiting: " + what); //$NON-NLS-1$
            }
            Thread.sleep(10);
        }
    }
}
