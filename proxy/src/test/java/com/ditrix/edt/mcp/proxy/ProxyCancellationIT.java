/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.projectArgs;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.PROJECT_A;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.PROJECT_B;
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

import org.junit.Test;

import com.google.gson.JsonObject;


/**
 * {@code notifications/cancelled} through the Multi-EDT proxy: it reaches the backend that holds the call,
 * under the backend session of the client that sent it and with the client's original request id, and it
 * ends the wait there - the same contract a direct connection has. Each proxy client has its own backend
 * session, so two clients using the same request id cannot reach each other's calls.
 */
public class ProxyCancellationIT extends ProxyRoutingIT.TwoEdts
{
    private static final String PING = McpTestClient.requestMessage("\"p\"", McpWire.METHOD_PING, null); //$NON-NLS-1$

    private static final String WORKSPACE_A = "/work/a"; //$NON-NLS-1$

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
    public void aCancellationIsRelayedAsTheMinimalNotificationWithItsIdAsWritten() throws Exception
    {
        McpTestClient client = connect();
        for (String id : new String[] { "9007199254740993", "1.250" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            int calls = backendA.waitingCalls();
            CompletableFuture<HttpResponse<String>> call =
                client.sendAsync(McpTestClient.toolCallRequest(id, FakeBackend.TOOL_WAIT_FOR_CANCEL, projectArgs(PROJECT_A)));
            Await.until("the backend runs the call " + id, () -> backendA.waitingCalls() == calls + 1); //$NON-NLS-1$
            int before = backendA.cancellations().size();

            // Whatever else the client's message carries is not held in the relay's queue nor sent on.
            JsonObject padded = McpTestClient.cancellation(id);
            JsonObject params = padded.getAsJsonObject(McpWire.KEY_PARAMS);
            params.addProperty("reason", "r"); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject meta = new JsonObject();
            meta.addProperty("padding", "x".repeat(64 * 1024)); //$NON-NLS-1$ //$NON-NLS-2$
            params.add("_meta", meta); //$NON-NLS-1$
            padded.addProperty("extra", 1); //$NON-NLS-1$
            assertEmpty202(client.send(padded.toString()));
            assertEmpty202(call.get(5, TimeUnit.SECONDS));

            assertEquals("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + id //$NON-NLS-1$
                + ",\"reason\":\"r\"}}", backendA.cancellations().get(before).body()); //$NON-NLS-1$
        }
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
        Await.notificationsDone(proxy.registry().live());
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

        // Not a JSON-RPC 2.0 notification, or one with an id: each is refused (JsonRpcRefusalIT has the answers), and
        // cancels nothing.
        assertEquals(200, client.send(cancellation(18).replace("\"2.0\"", "\"1.0\"")).statusCode()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(200, client.send(cancellation(18).replace("\"2.0\"", "\"2.0\",\"id\":31")).statusCode()); //$NON-NLS-1$ //$NON-NLS-2$
        Await.notificationsDone(proxy.registry().live());
        assertTrue("nothing is forwarded", backendA.cancellations().isEmpty());
        assertFalse("and the call goes on", call.isDone());

        assertEmpty202(client.send(cancellation(18)));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the backend received the valid cancellation only", 1, backendA.cancellations().size()); //$NON-NLS-1$
    }

    @Test
    public void aCancellationWhoseIdIsNullIsANotification() throws Exception
    {
        McpTestClient client = connect();
        CompletableFuture<HttpResponse<String>> call = client.sendAsync(waitingCall(22, PROJECT_A));
        Await.until("the backend runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$
        JsonObject params = new JsonObject();
        params.addProperty("requestId", 22); //$NON-NLS-1$

        // An id that is null names no request: the message is a notification, as on the EDT side.
        assertEmpty202(client.send(McpTestClient.requestMessage("null", McpWire.METHOD_CANCELLED, params))); //$NON-NLS-1$

        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the call it names ended", List.of("22"), backendA.cancelledCallIds()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aBackendThatIsSlowToCloseASessionDoesNotHoldUpAnotherClientsClose() throws Exception
    {
        // As many clients on backend A as the pool that tells backends of closed sessions has threads.
        List<McpTestClient> slow = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++)
        {
            McpTestClient client = connect();
            assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
            slow.add(client);
        }
        McpTestClient other = connect();
        assertEquals(200, other.send(echoCall(1, PROJECT_B)).statusCode());
        String otherOnB = backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        FakeBackend.RequestGate held = backendA.holdDeletes();
        try
        {
            // Four clients' DELETEs hang at backend A; a fifth client's goes to backend B.
            for (McpTestClient client : slow)
            {
                assertEquals(200, client.delete().statusCode());
            }
            assertEquals(200, other.delete().statusCode());

            // Well within the 10 s a hung DELETE waits for its backend before it gives its thread back.
            Await.until("backend B hears of its closed session while backend A is still busy with others", 5_000,
                () -> backendB.deletedSessions().equals(List.of(otherOnB)));
            assertTrue("backend A has not finished its DELETE", backendA.deletedSessions().isEmpty());
        }
        finally
        {
            held.close();
        }
        Await.until("backend A gets every DELETE once it answers", () -> backendA.deletedSessions().size() == 4); //$NON-NLS-1$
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
        Await.notificationsDone(proxy.registry().live());
        assertEquals("only the first client's cancellation was forwarded", 1, backendB.cancellations().size()); //$NON-NLS-1$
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
        Await.notificationsDone(proxy.registry().live());
        assertTrue("a foreign session must not cancel the call", backendA.cancellations().isEmpty());
        assertFalse(call.isDone());

        assertEmpty202(owner.sendAsync(cancellation(8)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the backend received the owner's cancellation only", 1, backendA.cancellations().size()); //$NON-NLS-1$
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
        int listedA = backendA.listProjectsCount();
        int listedB = backendB.listProjectsCount();
        assertEmpty202(session.sendAsync(cancellation(16)).get(5, TimeUnit.SECONDS));
        assertEmpty202(session.sendAsync(listProjects(16)).get(5, TimeUnit.SECONDS));
        assertEquals("no backend listed its projects for it", List.of(listedA, listedB), //$NON-NLS-1$
            List.of(backendA.listProjectsCount(), backendB.listProjectsCount()));
        HttpResponse<String> next = session.sendAsync(listProjects(16)).get(5, TimeUnit.SECONDS);
        assertEquals("the mark was used up by the call it named", 200, next.statusCode());
        assertTrue(next.body(), next.body().contains(PROJECT_A) && next.body().contains(PROJECT_B));
    }

    @Test
    public void aCallCancelledWhileItsRouteIsBeingResolvedEndsAtOnceAndIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        // A project no snapshot knows yet, which the rescan its route lookup makes will find on backend A: hold
        // that scan there. Uncancelled, the call would go to A.
        backendA.setProjects(PROJECT_A, "ProjectHotPlugged"); //$NON-NLS-1$
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(21, "ProjectHotPlugged")); //$NON-NLS-1$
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
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        assertTrue("the rescan found the project", BackendRegistryTest.knownProjects(proxy.registry()).contains("ProjectHotPlugged")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("never sent to a backend", backendA.toolCallIds(FakeBackend.TOOL_WAIT_FOR_CANCEL).isEmpty() //$NON-NLS-1$
            && backendB.toolCallIds(FakeBackend.TOOL_WAIT_FOR_CANCEL).isEmpty());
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
        int handshakes = backendA.getInitializeCount();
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
        // Judged once the handshake is through and the proxy has finished with the call: only then could it send.
        Await.until("the handshake is through", () -> backendA.getInitializeCount() == handshakes + 1); //$NON-NLS-1$
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        assertTrue("cancelled between the ticket and the send: never sent", //$NON-NLS-1$
            backendA.toolCallIds(FakeBackend.TOOL_WAIT_FOR_CANCEL).isEmpty());
        assertTrue(backendA.cancellations().isEmpty());
    }

    @Test
    public void aCancellationAfterAStaleSessionWasReopenedUsesTheNewSession() throws Exception
    {
        McpTestClient session = connect();
        HttpResponse<String> warm = session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(warm.body(), 200, warm.statusCode());
        String first = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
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
        String clientOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        String clientOnB = backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        String otherOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(1);

        assertEquals(200, session.delete().statusCode());

        Await.until("both backend sessions of the client closed",
            () -> backendA.deletedSessions().equals(List.of(clientOnA)) && backendB.deletedSessions().equals(List.of(clientOnB)));
        // The other client keeps its own session, without a new handshake.
        int handshakes = backendA.getInitializeCount();
        assertEquals(200, other.sendAsync(echoCall(2, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(otherOnA, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(2));
        assertEquals(handshakes, backendA.getInitializeCount());
    }

    @Test
    public void aSecondDeleteOfTheSameSessionSendsNoSecondDeleteToTheBackend() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.send(echoCall(1, PROJECT_A)).statusCode());
        String clientOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        assertEquals(200, session.delete().statusCode());
        Await.until("backend A hears of the closed session", //$NON-NLS-1$
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));

        assertEquals("closing again is answered alike", 200, session.delete().statusCode()); //$NON-NLS-1$

        Await.notificationsDone(proxy.registry().known());
        assertEquals("deleted exactly once", List.of(clientOnA), backendA.deletedSessions()); //$NON-NLS-1$
    }

    @Test
    public void closingTheProxySessionReachesABackendThatDroppedOutOfTheSnapshot() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.send(echoCall(1, PROJECT_A)).statusCode());
        String clientOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        // A scan misses backend A: its /health answers as another program would, while its /mcp still serves.
        backendA.answerHealthAsAnotherProgram(404, "Not Found"); //$NON-NLS-1$
        proxy.registry().refresh();
        assertTrue("backend A is out of the snapshot", //$NON-NLS-1$
            proxy.registry().live().stream().noneMatch(backend -> backend.getPort() == backendA.getPort()));

        assertEquals(200, session.delete().statusCode());

        Await.until("backend A hears of the closed session", //$NON-NLS-1$
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));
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
        assertTrue(refused.body(), McpTestClient.isToolError(refused.body())); //$NON-NLS-1$
        assertTrue("it says nothing ran and a retry is safe: " + refused.body(), //$NON-NLS-1$
            refused.body().contains(McpProxyHandler.CALL_NOT_SENT) && refused.body().contains("safe")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refused call reached no backend", //$NON-NLS-1$
            backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty() && backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        HttpResponse<String> listRefused = session.sendAsync(McpTestClient.toolsListRequest("\"l\"")) //$NON-NLS-1$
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
        FakeBackend.RequestGate gate = backendA.holdCancellations();
        try
        {
            // More cancellations than the four threads the budget leaves free, each held at the backend.
            for (int i = 0; i < 6; i++)
            {
                assertEmpty202(session.sendAsync(cancellation(300 + i)).get(3, TimeUnit.SECONDS));
            }
            Await.until("the forwards are held at the backend",
                () -> gate.held() == Backend.NOTIFIER_THREADS_PER_BACKEND);
            HttpResponse<String> ping = session.sendAsync(PING)
                .get(3, TimeUnit.SECONDS);
            assertEquals("ping is answered while the forwards hang", 200, ping.statusCode());
            assertFalse("the held calls still run", held.get(0).isDone());
        }
        finally
        {
            gate.close();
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
    public void aCancellationThatCouldNotBeForwardedCanBeSentAgain() throws Exception
    {
        McpTestClient session = connect();
        int calls = Backend.NOTIFIER_THREADS_PER_BACKEND + 1;
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < calls; i++)
        {
            held.add(session.sendAsync(waitingCall(400 + i, PROJECT_A)));
        }
        Await.until("the calls run", () -> backendA.waitingCalls() == calls); //$NON-NLS-1$
        // No notification may wait for backend A: once its threads are taken, the next one is dropped.
        proxy.registry().live().stream().filter(backend -> backend.getPort() == backendA.getPort()).findFirst()
            .orElseThrow().maxWaitingNotifications = 0;
        FakeBackend.RequestGate gate = backendA.holdCancellations();
        int last = 400 + calls - 1;
        try
        {
            for (int i = 0; i < calls - 1; i++)
            {
                assertEmpty202(session.send(cancellation(400 + i)));
            }
            Await.until("backend A's threads are taken", //$NON-NLS-1$
                () -> gate.held() == Backend.NOTIFIER_THREADS_PER_BACKEND);
            assertEmpty202(session.send(cancellation(last)));
        }
        finally
        {
            gate.close();
        }
        for (int i = 0; i < calls - 1; i++)
        {
            assertEmpty202(held.get(i).get(5, TimeUnit.SECONDS));
        }
        assertFalse("the dropped cancellation ended nothing", held.get(calls - 1).isDone()); //$NON-NLS-1$

        // The client repeats it, and now it goes through.
        assertEmpty202(session.send(cancellation(last)));
        assertEmpty202(held.get(calls - 1).get(5, TimeUnit.SECONDS));
        assertTrue(backendA.cancelledCallIds().contains(Integer.toString(last)));
    }

    @Test
    public void theReadmeStatesTheBudgetAndThePoolItLeavesThreadsOf() throws Exception
    {
        String readme = java.nio.file.Files.readString(java.nio.file.Path.of("README.md")).replaceAll("\\s+", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("README.md states the budget", //$NON-NLS-1$
            readme.contains("at most " + McpProxyHandler.MAX_BACKEND_REQUESTS + " requests wait on backends at once")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("README.md states the pool", //$NON-NLS-1$
            readme.contains("the worker pool is " + ProxyServer.WORKER_THREADS + ",")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("README.md states the notifier pool and each EDT's share of it", //$NON-NLS-1$
            readme.contains("through one pool of " + Backend.NOTIFIER_THREADS + " threads, of which one EDT takes at most " //$NON-NLS-1$ //$NON-NLS-2$
                + Backend.NOTIFIER_THREADS_PER_BACKEND + ", with at most " + Backend.NOTIFIER_QUEUE + " waiting per EDT")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aCallCancelledWhileItsWorkspaceIsCheckedEndsAtOnceAndIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        selectWorkspaceOfBackendA();
        // The client's backend session exists, so the next request at backend A is this call's workspace check.
        assertEquals(200, session.send(echoCall(1, PROJECT_A)).statusCode());
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(McpTestClient.toolCallRequest("23", //$NON-NLS-1$
            FakeBackend.TOOL_WAIT_FOR_CANCEL, workspaceArgs()));
        try
        {
            assertTrue("the workspace check is under way", gate.entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            assertEmpty202(session.sendAsync(cancellation(23)).get(5, TimeUnit.SECONDS));
            // Ended at once, while the check is still held - not when it is released.
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        finally
        {
            gate.close();
        }
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        assertTrue("never sent", backendA.toolCallIds(FakeBackend.TOOL_WAIT_FOR_CANCEL).isEmpty()); //$NON-NLS-1$
        assertTrue("and nothing to cancel there", backendA.cancellations().isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aCallWhoseSessionIsClosedWhileItsWorkspaceIsCheckedIsNeverSent() throws Exception
    {
        McpTestClient session = connect();
        selectWorkspaceOfBackendA();
        assertEquals(200, session.send(echoCall(1, PROJECT_A)).statusCode());
        FakeBackend.RequestGate gate = backendA.pauseNextRequest();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(McpTestClient.toolCallRequest("24", //$NON-NLS-1$
            FakeBackend.TOOL_WAIT_FOR_CANCEL, workspaceArgs()));
        try
        {
            assertTrue("the workspace check is under way", gate.entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            assertEquals("DELETE does not wait for the workspace check", 200, session.delete().statusCode()); //$NON-NLS-1$
        }
        finally
        {
            gate.close();
        }
        HttpResponse<String> answer = call.get(5, TimeUnit.SECONDS);
        assertEquals("its session is gone: " + answer.body(), 404, answer.statusCode()); //$NON-NLS-1$
        assertTrue("never sent", backendA.toolCallIds(FakeBackend.TOOL_WAIT_FOR_CANCEL).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aCancellationThatWaitedForItsCallToFinishIsNotSent() throws Exception
    {
        McpTestClient session = connect();
        // Two calls whose cancellations hang at backend A take the threads the notifier gives that backend.
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < Backend.NOTIFIER_THREADS_PER_BACKEND; i++)
        {
            held.add(session.sendAsync(waitingCall(500 + i, PROJECT_A)));
        }
        Await.until("the calls run", //$NON-NLS-1$
            () -> backendA.waitingCalls() == Backend.NOTIFIER_THREADS_PER_BACKEND);
        FakeBackend.RequestGate cancellations = backendA.holdCancellations();
        Backend notified = proxy.registry().live().stream().filter(b -> b.getPort() == backendA.getPort())
            .findFirst().orElseThrow();
        CompletableFuture<HttpResponse<String>> finishing;
        try
        {
            for (int i = 0; i < Backend.NOTIFIER_THREADS_PER_BACKEND; i++)
            {
                assertEmpty202(session.send(cancellation(500 + i)));
            }
            Await.until("backend A's notifier threads are taken", //$NON-NLS-1$
                () -> cancellations.held() == Backend.NOTIFIER_THREADS_PER_BACKEND);
            // A third call, held at the backend once it is sent; its cancellation has to wait for a thread.
            try (FakeBackend.RequestGate gate = backendA.pauseNextRequest())
            {
                finishing = session.sendAsync(echoCall(510, PROJECT_A));
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                assertEmpty202(session.send(cancellation(510)));
                assertEquals("the cancellation waits", Backend.NOTIFIER_THREADS_PER_BACKEND + 1, //$NON-NLS-1$
                    notified.notificationsUnderWay());
            }
            // The call finishes before its cancellation could be sent.
            assertEquals(200, finishing.get(5, TimeUnit.SECONDS).statusCode());
            Await.until("the proxy is done with it", () -> proxy.handler().openCallCount() == held.size()); //$NON-NLS-1$
        }
        finally
        {
            cancellations.close();
        }
        Await.notificationsDone(List.of(notified));
        for (CompletableFuture<HttpResponse<String>> call : held)
        {
            assertEmpty202(call.get(5, TimeUnit.SECONDS));
        }
        assertFalse("a cancellation for a call that had finished is dropped: " + backendA.cancellations(), //$NON-NLS-1$
            backendA.cancellations().stream().anyMatch(received -> received.requestId().equals("510"))); //$NON-NLS-1$
    }

    private void selectWorkspaceOfBackendA()
    {
        backendA.setWorkspacePath(WORKSPACE_A);
        proxy.registry().refresh();
    }

    private static JsonObject workspaceArgs()
    {
        JsonObject arguments = projectArgs(PROJECT_A);
        arguments.addProperty(WorkspaceRouting.WORKSPACE_PATH, WORKSPACE_A);
        return arguments;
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
        Await.notificationsDone(proxy.registry().live());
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
        int handshakes = backendA.getInitializeCount();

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
        // Judged once the handshake is through and the proxy has finished with the call: only then could it send.
        Await.until("the handshake is through", () -> backendA.getInitializeCount() == handshakes + 1); //$NON-NLS-1$
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        Await.notificationsDone(proxy.registry().live());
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
        String clientOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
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
    public void aCallTheBackendEndsBecauseItsClientClosedTheSessionEndsAsACancelledOneDoes() throws Exception
    {
        backendA.endCallsOfDeletedSessions();
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> waiting = session.sendAsync(waitingCall(2, PROJECT_A));
        Await.until("the call waits at the backend", () -> backendA.waitingCalls() == 1);

        assertEquals(200, session.delete().statusCode());

        // The backend ends the call with an empty 202 because its session was closed - by this client. That is no
        // call the EDT abandoned on its own: nobody is told "outcome unknown" for what they ended themselves.
        HttpResponse<String> ended = waiting.get(5, TimeUnit.SECONDS);
        assertEquals("no JSON-RPC answer for a call of a session its client closed: " + ended.body(), 202,
            ended.statusCode());
        assertEquals("", ended.body());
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
        assertTrue("the call never reached the backend", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty());
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        Await.notificationsDone(proxy.registry().live());
        assertTrue("and there is nothing to delete", backendA.deletedSessions().isEmpty());
    }

    @Test
    public void aSessionClosedBetweenAStaleBackendSessionAndItsRetryIsNotReopened() throws Exception
    {
        McpTestClient session = connect();
        assertEquals(200, session.sendAsync(echoCall(1, PROJECT_A)).get(5, TimeUnit.SECONDS).statusCode());
        String stale = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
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
        assertEquals("only the warm-up call ever ran", 1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
        Await.until("the session it held is deleted", () -> backendA.deletedSessions().equals(List.of(stale)));
        Await.until("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        Await.notificationsDone(proxy.registry().live());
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
        return McpTestClient.toolCallRequest(id, FakeBackend.TOOL_ECHO_PORT, project);
    }

    /** The {@code list_projects} call the proxy answers itself, merged across the backends. */
    private static String listProjects(int id)
    {
        return McpTestClient.toolCallRequest(Integer.toString(id), ProjectRouter.TOOL_LIST_PROJECTS, null);
    }

    private static String cancellation(int id)
    {
        return McpTestClient.cancellationRequest(id);
    }
}
