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
import java.util.stream.Stream;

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
        Poller.waitUntil("backend B runs the call", () -> backendB.waitingCalls() == 1);

        assertEmpty202(session.sendAsync(cancellation(7)).get(5, TimeUnit.SECONDS));

        Poller.waitUntil("backend B got the cancellation", () -> !backendB.cancellations().isEmpty());
        FakeBackend.Cancellation received = backendB.cancellations().get(0);
        assertEquals("the session the call went out on", waitSessions(backendB).get(0), received.session());
        assertEquals("the client's original request id", "7", received.requestId());
        assertTrue("the other backend hears nothing", backendA.cancellations().isEmpty());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        assertEquals("the call that ended is the one the cancellation named", List.of("7"), backendB.cancelledCallIds());
    }

    @Test
    public void aCallRepeatingTheIdOfOneStillUnderWayIsRefusedAndTheFirstStaysCancellable() throws Exception
    {
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> first = session.sendAsync(waitingCall(7, PROJECT_B));
        Poller.waitUntil("backend B runs the call", () -> backendB.waitingCalls() == 1);

        // Refused as stdio refuses it, whichever EDT it would go to: the id names the call that holds it.
        McpTestClient.assertError(McpWire.ERROR_INVALID_REQUEST, McpWire.REFUSAL_DUPLICATE_ID, "7",
            session.send(waitingCall(7, PROJECT_A)).body());
        assertEquals("the repeated call reached no EDT", 0, backendA.waitingCalls());

        assertEmpty202(session.send(cancellation(7)));
        assertEmpty202(first.get(5, TimeUnit.SECONDS));
        assertEquals("the cancellation ended the call that holds the id", List.of("7"), backendB.cancelledCallIds());
        assertEquals("the id is free once that call is done", 200,
            session.send(echoCall(7, PROJECT_A)).statusCode());
    }

    @Test
    public void aCallRepeatingTheIdOfOneStillUnderWayIsRefusedAsSuchWhenTheProxyHasNoRoomToo() throws Exception
    {
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> first = session.sendAsync(waitingCall(17, PROJECT_B));
        Poller.waitUntil("backend B runs the call", () -> backendB.waitingCalls() == 1); //$NON-NLS-1$
        proxy.handler().setWorkerPool(AdmissionControlIT.carrying(McpProxyHandler.MAX_IN_FLIGHT_REQUESTS + 1));

        HttpResponse<String> other = session.send(echoCall(18, PROJECT_A));
        McpTestClient.assertNotSent(McpTestClient.toolErrorText(other.body()), true);
        assertTrue("a call with an id of its own is refused for load: " + other.body(), //$NON-NLS-1$
            other.body().contains(McpWire.retrySameCallIn(McpProxyHandler.RETRY_AFTER_SECONDS)));
        // Under the id of the call that holds it, a tool result would tell that call that nothing ran.
        McpTestClient.assertError(McpWire.ERROR_INVALID_REQUEST, McpWire.REFUSAL_DUPLICATE_ID, "17", //$NON-NLS-1$
            session.send(waitingCall(17, PROJECT_A)).body());

        assertEmpty202(session.send(cancellation(17)));
        assertEmpty202(first.get(5, TimeUnit.SECONDS));
        assertEquals("the call that holds the id is the one that ran", List.of("17"), backendB.cancelledCallIds()); //$NON-NLS-1$
        assertEquals("neither refused call reached an EDT", 0, backendA.waitingCalls()); //$NON-NLS-1$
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
            Poller.waitUntil("the backend runs the call " + id, () -> backendA.waitingCalls() == calls + 1); //$NON-NLS-1$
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
        Poller.waitUntil("both calls run", () -> backendA.waitingCalls() == 2);

        assertEmpty202(client.send(McpTestClient.cancellationRequest("1e2")));
        assertEmpty202(hundred.get(5, TimeUnit.SECONDS));
        assertEquals("the id reaches the backend as the client wrote it", "1e2", backendA.cancellations().get(0).requestId());
        assertEquals("and ends the call it names", List.of("100"), backendA.cancelledCallIds());

        assertEmpty202(client.send(McpTestClient.cancellationRequest("9007199254740993")));
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);

        // Not a JSON-RPC 2.0 notification, or one with an id: each is refused (JsonRpcRefusalIT has the answers), and
        // cancels nothing.
        assertEquals(200, client.send(cancellation(18).replace("\"2.0\"", "\"1.0\"")).statusCode()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(200, client.send(cancellation(18).replace("\"2.0\"", "\"2.0\",\"id\":31")).statusCode()); //$NON-NLS-1$ //$NON-NLS-2$
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$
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
        // More slow closes on backend A than closes may wait at once: one of them still holding its place would
        // answer the other client's close without waiting for backend B.
        List<McpTestClient> slow = new java.util.ArrayList<>();
        for (int i = 0; i <= McpProxyHandler.CLOSE_WAITS; i++)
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
            // Their DELETEs hang at backend A; their closes do not wait for them.
            proxy.handler().closeWaitMillis = 1;
            for (McpTestClient client : slow)
            {
                assertEquals(200, client.delete().statusCode());
            }
            // The other client's goes to backend B, and its close waits for it as long as any close does.
            proxy.handler().closeWaitMillis = McpProxyHandler.CLOSE_WAIT_MILLIS;
            long started = System.nanoTime();
            assertEquals(200, other.delete().statusCode());

            assertTrue("answered once backend B had it, not when the wait ran out", //$NON-NLS-1$
                Duration.ofNanos(System.nanoTime() - started).toMillis() < McpProxyHandler.CLOSE_WAIT_MILLIS / 2);
            assertEquals("backend B has the DELETE of its closed session while backend A is still busy with others", //$NON-NLS-1$
                List.of(otherOnB), backendB.deletedSessions());
            assertTrue("backend A has not finished its DELETE", backendA.deletedSessions().isEmpty());
        }
        finally
        {
            held.close();
        }
        Poller.waitUntil("backend A gets every DELETE once it answers", () -> backendA.deletedSessions().size() == slow.size()); //$NON-NLS-1$
    }

    @Test
    public void aSessionReclaimedAsIdleHasItsBackendSessionDeletedAndALiveOneKeepsItsOwn() throws Exception
    {
        McpTestClient idle = connect();
        assertEquals(200, idle.send(echoCall(1, PROJECT_A)).statusCode());
        String idleOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        proxy.sessionClockAhead.set(Duration.ofHours(2).toNanos());
        McpTestClient live = connect();
        assertEquals(200, live.send(echoCall(1, PROJECT_A)).statusCode());
        String liveOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(1);
        fillTheSessionCap();

        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            long started = System.nanoTime();
            connect();
            assertTrue("the admission that reclaims does not wait for an EDT that holds the DELETE", //$NON-NLS-1$
                Duration.ofNanos(System.nanoTime() - started).toMillis() < Backend.DELETE_ATTEMPT_MILLIS / 2);
            assertTrue("the DELETE is under way", held.entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
        }

        Poller.waitUntil("backend A gets the DELETE of the reclaimed client's session", //$NON-NLS-1$
            () -> backendA.deletedSessions().contains(idleOnA));
        assertFalse("a live client's backend session is kept", backendA.deletedSessions().contains(liveOnA)); //$NON-NLS-1$
        assertEquals("the live client keeps its backend session", 200, live.send(echoCall(2, PROJECT_A)).statusCode()); //$NON-NLS-1$
        assertEquals(liveOnA, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(2));
    }

    @Test
    public void aSessionWithACallInFlightIsNotReclaimedAndBecomesReclaimableOnceItEnds() throws Exception
    {
        McpTestClient busy = connect();
        assertEquals(200, busy.send(echoCall(1, PROJECT_A)).statusCode());
        String busyOnA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        CompletableFuture<HttpResponse<String>> held;
        try (FakeBackend.RequestGate gate = backendA.pauseNextRequest())
        {
            held = busy.sendAsync(echoCall(2, PROJECT_A));
            assertTrue("the call is held at the EDT", gate.entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            // Idle by the clock: last touched two hours ago, but its call is still under way.
            proxy.sessionClockAhead.set(Duration.ofHours(2).toNanos());
            fillTheSessionCap();

            String refused = new McpTestClient(proxy.port()).send(McpTestClient.initializeRequest(new JsonObject())).body();
            assertTrue("nothing is reclaimable, so the cap refuses: " + refused, //$NON-NLS-1$
                refused.contains(String.format(java.util.Locale.ROOT, McpWire.REFUSAL_SESSION_LIMIT, SessionManager.MAX_SESSIONS)));
            assertTrue("the busy session's backend session is not deleted", backendA.deletedSessions().isEmpty()); //$NON-NLS-1$
        }
        HttpResponse<String> answer = held.get(5, TimeUnit.SECONDS);
        assertEquals(200, answer.statusCode());
        assertTrue("the held call completes normally: " + answer.body(), //$NON-NLS-1$
            answer.body().contains("\"result\"") && !McpTestClient.isToolError(answer.body())); //$NON-NLS-1$

        // Its idle time starts when the call ends.
        proxy.sessionClockAhead.set(Duration.ofHours(4).toNanos());
        connect();
        Poller.waitUntil("the session became reclaimable once its call ended", //$NON-NLS-1$
            () -> backendA.deletedSessions().contains(busyOnA));
    }

    /** Opens sessions until the proxy holds as many as it admits; they are not idle. */
    private void fillTheSessionCap()
    {
        while (proxy.activeSessions() < SessionManager.MAX_SESSIONS)
        {
            proxy.sessions().create();
        }
    }

    @Test
    public void closesPastTheirLaneAreAnsweredWithoutWaitingAndTheirEdtStillGetsTheDelete() throws Exception
    {
        List<McpTestClient> clients = new java.util.ArrayList<>();
        for (int i = 0; i <= McpProxyHandler.CLOSE_WAITS; i++)
        {
            McpTestClient client = connect();
            assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
            clients.add(client);
        }
        List<CompletableFuture<Integer>> waiting = new java.util.ArrayList<>();
        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            for (McpTestClient client : clients.subList(0, McpProxyHandler.CLOSE_WAITS))
            {
                waiting.add(CompletableFuture.supplyAsync(() -> {
                    try
                    {
                        return client.delete().statusCode();
                    }
                    catch (Exception e)
                    {
                        throw new java.util.concurrent.CompletionException(e);
                    }
                }));
            }
            Poller.waitUntil("as many closes as the lane takes wait for the EDT that holds their DELETEs", //$NON-NLS-1$
                () -> proxy.handler().closesWaiting.get() == McpProxyHandler.CLOSE_WAITS);
            long started = System.nanoTime();

            assertEquals(200, clients.get(McpProxyHandler.CLOSE_WAITS).delete().statusCode());

            assertTrue("one more close is answered without waiting for that EDT", //$NON-NLS-1$
                Duration.ofNanos(System.nanoTime() - started).toMillis() < McpProxyHandler.CLOSE_WAIT_MILLIS / 2);
            assertEquals("the closes in the lane still wait", McpProxyHandler.CLOSE_WAITS, //$NON-NLS-1$
                proxy.handler().closesWaiting.get());
            assertTrue("none of them was answered yet", waiting.stream().noneMatch(CompletableFuture::isDone)); //$NON-NLS-1$
        }
        for (CompletableFuture<Integer> close : waiting)
        {
            assertEquals(Integer.valueOf(200), close.get(5, TimeUnit.SECONDS));
        }
        Poller.waitUntil("the EDT gets every DELETE, the one answered without waiting too", //$NON-NLS-1$
            () -> backendA.deletedSessions().size() == McpProxyHandler.CLOSE_WAITS + 1);
    }

    @Test
    public void twoClientsWithTheSameIdCannotCancelEachOther() throws Exception
    {
        McpTestClient first = connect();
        McpTestClient second = connect();
        CompletableFuture<HttpResponse<String>> a = first.sendAsync(waitingCall(10, PROJECT_B));
        CompletableFuture<HttpResponse<String>> b = second.sendAsync(waitingCall(10, PROJECT_B));
        Poller.waitUntil("both calls run", () -> backendB.waitingCalls() == 2);
        List<String> sessions = waitSessions(backendB);
        assertEquals(2, sessions.size());
        assertNotEquals("each client has its own backend session", sessions.get(0), sessions.get(1));

        assertEmpty202(first.sendAsync(cancellation(10)).get(5, TimeUnit.SECONDS));
        assertEmpty202(a.get(5, TimeUnit.SECONDS));
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(stranger.sendAsync(cancellation(8)).get(5, TimeUnit.SECONDS));
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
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
        Poller.waitUntil("the handshake is through", () -> backendA.getInitializeCount() == handshakes + 1); //$NON-NLS-1$
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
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
        Poller.waitUntil("the call runs on a reopened session", () -> backendA.waitingCalls() == 1);
        String reopened = waitSessions(backendA).get(0);
        assertNotEquals("the stale session was replaced", first, reopened);
        assertEmpty202(session.sendAsync(cancellation(12)).get(5, TimeUnit.SECONDS));

        Poller.waitUntil("the backend got the cancellation", () -> !backendA.cancellations().isEmpty());
        assertEquals("the cancellation follows the reopened session", reopened, backendA.cancellations().get(0).session());
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void aBackendThatDropsTheCancelledCallEndsTheWaitWithoutAnError() throws Exception
    {
        backendA.setDropConnectionOnCancel(true);
        McpTestClient session = connect();
        CompletableFuture<HttpResponse<String>> call = session.sendAsync(waitingCall(13, PROJECT_A));
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);
        int scansBefore = backendA.listProjectsCount();
        assertEmpty202(session.sendAsync(cancellation(13)).get(5, TimeUnit.SECONDS));
        assertEmpty202(call.get(5, TimeUnit.SECONDS));
        // A dropped connection is still checked: the registry rescans, in case the backend really died.
        Poller.waitUntil("the registry rescanned", () -> backendA.listProjectsCount() > scansBefore);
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

        Poller.waitUntil("both backend sessions of the client closed",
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
        Poller.waitUntil("backend A hears of the closed session", //$NON-NLS-1$
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));

        assertEquals("closing again is answered alike", 200, session.delete().statusCode()); //$NON-NLS-1$

        FakeBackend.notificationsDone(proxy.registry().known());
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

        Poller.waitUntil("backend A hears of the closed session", //$NON-NLS-1$
            () -> backendA.deletedSessions().equals(List.of(clientOnA)));
    }

    @Test
    public void aCallToAnIdleEdtAndToolsListAreServedWhileAnotherEdtHoldsItsWholeBudget() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> onA = holdTheWholeBudget(session, backendA, PROJECT_A, 100);

        HttpResponse<String> onB = session.sendAsync(echoCall(999, PROJECT_B)).get(5, TimeUnit.SECONDS);
        assertEquals(onB.body(), 200, onB.statusCode());
        assertFalse("the idle EDT runs it: " + onB.body(), McpTestClient.isToolError(onB.body())); //$NON-NLS-1$
        assertEquals(1, backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size());
        HttpResponse<String> list = session.sendAsync(McpTestClient.toolsListRequest("\"l\"")).get(5, TimeUnit.SECONDS); //$NON-NLS-1$
        assertEquals("tools/list is no call to the busy EDT: " + list.body(), 200, list.statusCode()); //$NON-NLS-1$
        assertTrue(list.body(), list.body().contains(ProjectRouter.TOOL_ROUTER_STATUS));
        HttpResponse<String> projects = session.sendAsync(listProjects(998)).get(5, TimeUnit.SECONDS);
        assertEquals(projects.body(), 200, projects.statusCode());
        assertTrue("both EDTs are listed: " + projects.body(), //$NON-NLS-1$
            projects.body().contains(PROJECT_A) && projects.body().contains(PROJECT_B));

        endAll(session, onA, 100);
    }

    @Test
    public void eachEdtHoldsItsWholeBudgetAtOnce() throws Exception
    {
        McpTestClient session = connect();
        // More calls than the proxy has worker threads: none of them holds one while its EDT runs it.
        assertTrue(2 * Backend.MAX_CALLS > ProxyServer.WORKER_THREADS);
        List<CompletableFuture<HttpResponse<String>>> onA = holdTheWholeBudget(session, backendA, PROJECT_A, 100);
        List<CompletableFuture<HttpResponse<String>>> onB = holdTheWholeBudget(session, backendB, PROJECT_B, 200);

        assertEquals(200, session.sendAsync(PING).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(session.sendAsync(cancellation(100)).get(5, TimeUnit.SECONDS));
        assertEmpty202(onA.get(0).get(5, TimeUnit.SECONDS));
        assertTrue("served while the held calls still ran", //$NON-NLS-1$
            Stream.concat(onA.subList(1, onA.size()).stream(), onB.stream()).noneMatch(CompletableFuture::isDone));

        endAll(session, onA.subList(1, onA.size()), 101);
        endAll(session, onB, 200);
    }

    @Test
    public void aCallPastItsEdtsBudgetIsNotStartedNamesThatEdtAndTheWholeBudgetComesBack() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> held = holdTheWholeBudget(session, backendA, PROJECT_A, 100);

        // A tool call past the budget is refused in a tool result, which the agent reads; an HTTP 503 would reach
        // it as an opaque transport error.
        HttpResponse<String> refused = session.sendAsync(echoCall(999, PROJECT_A)).get(5, TimeUnit.SECONDS);
        assertEquals(refused.body(), 200, refused.statusCode());
        assertTrue(refused.body(), McpTestClient.isToolError(refused.body()));
        McpTestClient.assertNotSent(refused.body(), true);
        assertTrue("it names the EDT whose calls are all taken, and how many: " + refused.body(), //$NON-NLS-1$
            refused.body().contains(Backend.label(backendA.getPort()))
                && refused.body().contains(Backend.MAX_CALLS + " calls")); //$NON-NLS-1$
        assertTrue("the refused call reached no backend", //$NON-NLS-1$
            backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty() && backendB.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(200, session.sendAsync(PING).get(5, TimeUnit.SECONDS).statusCode());
        assertEmpty202(session.sendAsync(cancellation(100)).get(5, TimeUnit.SECONDS));
        assertEmpty202(held.get(0).get(5, TimeUnit.SECONDS));
        assertTrue("served while the held calls still ran", //$NON-NLS-1$
            held.subList(1, held.size()).stream().noneMatch(CompletableFuture::isDone));
        endAll(session, held.subList(1, held.size()), 101);

        // Each slot came back once: all of them can be taken again.
        Poller.waitUntil("every slot is back", () -> backendOf(backendA).callsInUse() == 0); //$NON-NLS-1$
        endAll(session, holdTheWholeBudget(session, backendA, PROJECT_A, 200), 200);
    }

    @Test
    public void aCallPastTheBudgetOfTheOnlyEdtOfAProxySpeaksOfNoOtherEdt() throws Exception
    {
        Backend onA = backendOf(backendA);
        proxy.registry().installStateForTest(List.of(onA), java.util.Map.of(PROJECT_A, List.of(onA)), java.util.Map.of(),
            java.util.Map.of());
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> held = holdTheWholeBudget(session, backendA, PROJECT_A, 100);

        String refused = session.sendAsync(echoCall(999, PROJECT_A)).get(5, TimeUnit.SECONDS).body();
        McpTestClient.assertNotSent(refused, true);
        assertTrue("it names the EDT whose calls are all taken: " + refused, //$NON-NLS-1$
            refused.contains(Backend.label(backendA.getPort())));
        assertFalse("a proxy of one EDT has no other EDTs to speak of: " + refused, refused.contains("other EDT")); //$NON-NLS-1$ //$NON-NLS-2$

        endAll(session, held, 100);
    }

    @Test
    public void aFourthRequestToEveryEdtWaitsForTheLaneAndIsNotStartedWhenNoneComesFree() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> fanOuts = new java.util.ArrayList<>();
        try (FakeBackend.RequestGate listings = backendA.holdListings())
        {
            for (int i = 0; i < McpProxyHandler.FAN_OUTS; i++)
            {
                fanOuts.add(session.sendAsync(listProjects(700 + i)));
            }
            Poller.waitUntil("the fan-outs wait on backend A", () -> listings.held() == McpProxyHandler.FAN_OUTS); //$NON-NLS-1$
            CompletableFuture<HttpResponse<String>> fourth = session.sendAsync(listProjects(710));
            Poller.waitUntil("the fourth waits for the lane", () -> proxy.handler().fanOutsWaiting() == 1); //$NON-NLS-1$
            // Backend B lists at once: its workspace check is not held.
            assertEquals("a call to one EDT is routed meanwhile", 200, //$NON-NLS-1$
                session.sendAsync(echoCall(711, PROJECT_B)).get(5, TimeUnit.SECONDS).statusCode());

            HttpResponse<String> refused = fourth.get(10, TimeUnit.SECONDS);
            assertEquals(refused.body(), 200, refused.statusCode());
            assertTrue(refused.body(), McpTestClient.isToolError(refused.body()));
            McpTestClient.assertNotSent(refused.body(), true);
            assertTrue("it says when to come back: " + refused.body(), //$NON-NLS-1$
                refused.body().contains(McpProxyHandler.RETRY_AFTER_SECONDS + " s")); //$NON-NLS-1$
            assertEquals("it never reached an EDT", McpProxyHandler.FAN_OUTS, listings.held()); //$NON-NLS-1$

            proxy.handler().fanOutWaitMillis = 0;
            HttpResponse<String> list = session.sendAsync(McpTestClient.toolsListRequest("\"l\"")).get(5, TimeUnit.SECONDS); //$NON-NLS-1$
            assertEquals("tools/list keeps the transport refusal: " + list.body(), 503, list.statusCode()); //$NON-NLS-1$
            assertEquals(Integer.toString(McpProxyHandler.RETRY_AFTER_SECONDS),
                list.headers().firstValue(McpWire.HEADER_RETRY_AFTER).orElse(null));
        }
        for (CompletableFuture<HttpResponse<String>> fanOut : fanOuts)
        {
            assertEquals(200, fanOut.get(10, TimeUnit.SECONDS).statusCode());
        }
    }

    @Test
    public void aRequestToEveryEdtGetsAPlaceInTheLaneThatComesFreeWhileItWaits() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> fanOuts = new java.util.ArrayList<>();
        CompletableFuture<HttpResponse<String>> fourth;
        // Long enough that the wait cannot end before the lane comes free.
        proxy.handler().fanOutWaitMillis = TimeUnit.SECONDS.toMillis(20);
        try (FakeBackend.RequestGate listings = backendA.holdListings())
        {
            for (int i = 0; i < McpProxyHandler.FAN_OUTS; i++)
            {
                fanOuts.add(session.sendAsync(listProjects(720 + i)));
            }
            Poller.waitUntil("the fan-outs wait on backend A", () -> listings.held() == McpProxyHandler.FAN_OUTS); //$NON-NLS-1$
            fourth = session.sendAsync(listProjects(730));
            Poller.waitUntil("the fourth waits for the lane", () -> proxy.handler().fanOutsWaiting() == 1); //$NON-NLS-1$
        }
        HttpResponse<String> served = fourth.get(10, TimeUnit.SECONDS);
        assertEquals(served.body(), 200, served.statusCode());
        assertTrue("listed, not refused: " + served.body(), //$NON-NLS-1$
            served.body().contains(PROJECT_A) && served.body().contains(PROJECT_B));
        for (CompletableFuture<HttpResponse<String>> fanOut : fanOuts)
        {
            assertEquals(200, fanOut.get(10, TimeUnit.SECONDS).statusCode());
        }
    }

    @Test
    public void everyWayACallEndsGivesItsSlotAndItsBytesBackOnce() throws Exception
    {
        McpTestClient session = connect();
        Backend onA = backendOf(backendA);
        // Answered.
        assertEquals(200, session.send(echoCall(1, PROJECT_A)).statusCode());
        assertNothingHeld(onA);
        // Cancelled while its EDT runs it.
        CompletableFuture<HttpResponse<String>> waiting = session.sendAsync(waitingCall(2, PROJECT_A));
        Poller.waitUntil("backend A runs the call", () -> backendA.waitingCalls() == 1); //$NON-NLS-1$
        assertEmpty202(session.send(cancellation(2)));
        assertEmpty202(waiting.get(5, TimeUnit.SECONDS));
        assertNothingHeld(onA);
        // Broken off by its EDT.
        McpTestClient.assertOutcomeUnknown(
            session.send(McpTestClient.toolCallRequest(3, FakeBackend.TOOL_CUT_RESPONSE, PROJECT_A)).body());
        assertNothingHeld(onA);
        // Not sent: its request is larger than the bytes left.
        java.util.concurrent.Semaphore oneByte = new java.util.concurrent.Semaphore(1);
        proxy.handler().heldBytes = oneByte;
        McpTestClient.assertNothingRan(session.send(echoCall(4, PROJECT_A)).body());
        assertEquals("no slot was taken", 0, onA.callsInUse()); //$NON-NLS-1$
        assertEquals("no byte was taken", 1, oneByte.availablePermits()); //$NON-NLS-1$
        proxy.handler().heldBytes = new java.util.concurrent.Semaphore(McpProxyHandler.HELD_BYTES);

        endAll(session, holdTheWholeBudget(session, backendA, PROJECT_A, 100), 100);
        assertNothingHeld(onA);
    }

    /** Waits until no call to that EDT holds a slot, and no call holds a byte. */
    private void assertNothingHeld(Backend backend) throws InterruptedException
    {
        Poller.waitUntil("every slot is back", () -> backend.callsInUse() == 0); //$NON-NLS-1$
        Poller.waitUntil("every byte is back", //$NON-NLS-1$
            () -> proxy.handler().heldBytes.availablePermits() == McpProxyHandler.HELD_BYTES);
    }

    @Test
    public void aCallWhoseRequestDoesNotFitTheBytesTheProxyHoldsIsNotStarted() throws Exception
    {
        McpTestClient session = connect();
        // Room for a request, not for this one.
        proxy.handler().heldBytes = new java.util.concurrent.Semaphore(16);

        HttpResponse<String> refused = session.send(echoCall(1, PROJECT_A));

        assertEquals(refused.body(), 200, refused.statusCode());
        assertTrue(refused.body(), McpTestClient.isToolError(refused.body()));
        McpTestClient.assertNotSent(refused.body(), true);
        assertTrue("it says how many bytes the calls may hold: " + refused.body(), //$NON-NLS-1$
            refused.body().contains(McpProxyHandler.HELD_BYTES + " bytes")); //$NON-NLS-1$
        assertTrue("never sent", backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void anAnswerThatDoesNotFitTheBytesTheProxyHoldsIsRelayedWholeAsItComes() throws Exception
    {
        McpTestClient session = connect();
        int padding = 50_000;
        backendA.setEchoPadding(padding);
        java.util.concurrent.Semaphore room = new java.util.concurrent.Semaphore(padding / 5);
        proxy.handler().heldBytes = room;

        HttpResponse<String> answer = session.send(echoCall(1, PROJECT_A));

        assertEquals(answer.body(), 200, answer.statusCode());
        assertFalse(answer.body(), McpTestClient.isToolError(answer.body()));
        assertTrue("whole: " + answer.body().length(), answer.body().contains("x".repeat(padding))); //$NON-NLS-1$ //$NON-NLS-2$
        Poller.waitUntil("its bytes are back", () -> room.availablePermits() == padding / 5); //$NON-NLS-1$
    }

    @Test
    public void anAnswerThatDoesNotFitTheBytesTheProxyHoldsAndMustBeRewrittenIsOutcomeUnknown() throws Exception
    {
        McpTestClient session = new McpTestClient(proxy.port());
        session.handshake(McpTestClient.structuredContentOptOut());
        int padding = 50_000;
        backendA.setEchoPadding(padding);
        proxy.handler().heldBytes = new java.util.concurrent.Semaphore(padding / 5);

        HttpResponse<String> answer = session.send(echoCall(1, PROJECT_A));

        assertEquals(answer.body(), 200, answer.statusCode());
        assertTrue(answer.body(), McpTestClient.isToolError(answer.body()));
        McpTestClient.assertOutcomeUnknown(answer.body());
        assertTrue("it names the EDT that ran it: " + answer.body(), //$NON-NLS-1$
            answer.body().contains(Backend.label(backendA.getPort())));
        assertEquals("it ran", 1, backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).size()); //$NON-NLS-1$
    }

    @Test
    public void aDeleteItsEdtLeavesUnansweredIsGivenUpOnceNoCallOfItsSessionCanStillStart() throws Exception
    {
        McpTestClient client = connect();
        assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
        Backend onA = backendOf(backendA);
        onA.deleteAttemptMillis = 100;
        // Twenty attempts' worth: the first attempt's timeout must end inside it for a second one to be sent.
        onA.deleteRetryMillis = 2000;
        proxy.handler().closeWaitMillis = 1;
        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            assertEquals(200, client.delete().statusCode());

            Poller.waitUntil("the proxy gives the DELETE up", () -> onA.notificationsUnderWay() == 0); //$NON-NLS-1$
            int attempts = held.held();
            assertTrue("sent again while a call of its session could still start: " + attempts, attempts >= 2); //$NON-NLS-1$
            assertTrue("and no longer: " + attempts, //$NON-NLS-1$
                attempts <= onA.deleteRetryMillis / onA.deleteAttemptMillis + 1);
        }
    }

    @Test
    public void aProxyThatStopsSendsNoDeleteFurther() throws Exception
    {
        McpTestClient client = connect();
        assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
        Backend onA = backendOf(backendA);
        onA.deleteAttemptMillis = 100;
        proxy.handler().closeWaitMillis = 1;
        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            assertEquals(200, client.delete().statusCode());
            Poller.waitUntil("the DELETE is sent again", () -> held.held() >= 2); //$NON-NLS-1$

            proxy.stop();
            // Every attempt the stop let through is counted by now (Backend#stopCalls), and once the DELETE ended no
            // attempt is left to send: none sent from the stop to there means none at all.
            int sentBeforeTheStop = onA.deletesSent();
            Poller.waitUntil("the stopped proxy ends its DELETE", () -> onA.notificationsUnderWay() == 0); //$NON-NLS-1$
            assertEquals("a stopped proxy sends no DELETE further", sentBeforeTheStop, onA.deletesSent()); //$NON-NLS-1$
        }
    }

    /**
     * Sends {@link Backend#MAX_CALLS} calls to that EDT, each waiting there until it is cancelled, and waits until the
     * EDT runs all of them.
     *
     * @param firstId the id of the first; the others follow it
     * @return their answers to come
     */
    private static List<CompletableFuture<HttpResponse<String>>> holdTheWholeBudget(McpTestClient session,
        FakeBackend edt, String project, int firstId) throws InterruptedException
    {
        int before = edt.waitingCalls();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < Backend.MAX_CALLS; i++)
        {
            held.add(session.sendAsync(waitingCall(firstId + i, project)));
        }
        Poller.waitUntil("the EDT runs the whole budget", () -> edt.waitingCalls() == before + Backend.MAX_CALLS); //$NON-NLS-1$
        return held;
    }

    /** Cancels the calls with ids from {@code firstId} on and waits for each to end with an empty 202. */
    private static void endAll(McpTestClient session, List<CompletableFuture<HttpResponse<String>>> calls, int firstId)
        throws Exception
    {
        for (int i = 0; i < calls.size(); i++)
        {
            assertEmpty202(session.sendAsync(cancellation(firstId + i)).get(5, TimeUnit.SECONDS));
        }
        for (CompletableFuture<HttpResponse<String>> call : calls)
        {
            assertEmpty202(call.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void slowCancellationForwardsDoNotTakeTheThreadsLeftForControlMessages() throws Exception
    {
        McpTestClient session = connect();
        List<CompletableFuture<HttpResponse<String>>> held = new java.util.ArrayList<>();
        for (int i = 0; i < McpProxyHandler.MAX_WORKER_WAITS; i++)
        {
            held.add(session.sendAsync(waitingCall(300 + i, PROJECT_A)));
        }
        Poller.waitUntil("the full budget is held", () -> backendA.waitingCalls() == McpProxyHandler.MAX_WORKER_WAITS);
        FakeBackend.RequestGate gate = backendA.holdCancellations();
        try
        {
            // More cancellations than the four threads the budget leaves free, each held at the backend.
            for (int i = 0; i < 6; i++)
            {
                assertEmpty202(session.sendAsync(cancellation(300 + i)).get(3, TimeUnit.SECONDS));
            }
            Poller.waitUntil("the forwards are held at the backend",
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
        Poller.waitUntil("the calls run", () -> backendA.waitingCalls() == calls); //$NON-NLS-1$
        // No notification may wait for backend A: once its threads are taken, the next one is dropped.
        backendOf(backendA).maxWaitingNotifications = 0;
        FakeBackend.RequestGate gate = backendA.holdCancellations();
        int last = 400 + calls - 1;
        try
        {
            for (int i = 0; i < calls - 1; i++)
            {
                assertEmpty202(session.send(cancellation(400 + i)));
            }
            Poller.waitUntil("backend A's threads are taken", //$NON-NLS-1$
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
    public void aClosedSessionsDeleteHasReachedItsEdtWhenTheCloseIsAnsweredThoughCancellationsHoldItsThreads()
        throws Exception
    {
        McpTestClient session = connect();
        int calls = Backend.NOTIFIER_THREADS_PER_BACKEND;
        List<CompletableFuture<HttpResponse<String>>> waiting = new java.util.ArrayList<>();
        for (int i = 0; i < calls; i++)
        {
            waiting.add(session.sendAsync(waitingCall(500 + i, PROJECT_A)));
        }
        Poller.waitUntil("the calls run", () -> backendA.waitingCalls() == calls); //$NON-NLS-1$
        String onA = waitSessions(backendA).get(0);
        FakeBackend.RequestGate gate = backendA.holdCancellations();
        try
        {
            for (int i = 0; i < calls; i++)
            {
                assertEmpty202(session.send(cancellation(500 + i)));
            }
            Poller.waitUntil("backend A's threads of the pool are taken", () -> gate.held() == calls); //$NON-NLS-1$

            assertEquals(200, session.delete().statusCode());

            assertEquals("the EDT has the DELETE that takes the client's calls out of its queue", List.of(onA), //$NON-NLS-1$
                backendA.deletedSessions());
        }
        finally
        {
            gate.close();
        }
        for (CompletableFuture<HttpResponse<String>> call : waiting)
        {
            call.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void aCloseAnswersItsClientWhenAnEdtIsSlowToConfirmItsDeleteAndTheEdtStillGetsIt() throws Exception
    {
        McpTestClient client = connect();
        assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
        String onA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        proxy.handler().closeWaitMillis = 1;
        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            assertEquals(200, client.delete().statusCode());

            assertTrue("answered before backend A has it", backendA.deletedSessions().isEmpty()); //$NON-NLS-1$
        }
        Poller.waitUntil("backend A gets it once it answers", () -> backendA.deletedSessions().equals(List.of(onA))); //$NON-NLS-1$
    }

    @Test
    public void aDeleteWhoseConnectionItsEdtClosesUnansweredIsSentAgain() throws Exception
    {
        McpTestClient client = connect();
        assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
        String onA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        backendOf(backendA).deleteAttemptMillis = 100;
        // What EDT does with a connection its full queue does not take: it closes it, and has not seen the DELETE.
        backendA.dropNextDeletes(1);

        assertEquals(200, client.delete().statusCode());

        Poller.waitUntil("backend A gets the DELETE it was sent again", () -> backendA.deletedSessions().equals(List.of(onA))); //$NON-NLS-1$
        assertEquals(1, backendA.droppedDeletes());
    }

    @Test
    public void theSessionOfAFailedHandshakeIsDeletedOnceSinceNoCallWaitsInIt() throws Exception
    {
        McpTestClient client = connect();
        Backend onA = backendOf(backendA);
        onA.deleteAttemptMillis = 100;
        // It mints a session and refuses the handshake in the same answer.
        backendA.setRefusesInitialize(true);
        try (FakeBackend.RequestGate held = backendA.holdDeletes())
        {
            McpTestClient.assertNothingRan(client.send(echoCall(1, PROJECT_A)).body());

            Poller.waitUntil("the DELETE of each refused session ends", () -> onA.notificationsUnderWay() == 0); //$NON-NLS-1$
            // Each refused handshake minted a session; a scan's own probes refuse theirs too, and send their DELETEs
            // without the shortened attempt - so at most one each.
            assertTrue("one DELETE per refused session at most, none sent again: " + held.held() + " for " //$NON-NLS-1$ //$NON-NLS-2$
                + backendA.getInitializeCount(), held.held() >= 1 && held.held() <= backendA.getInitializeCount());
        }
    }

    @Test
    public void aDeleteThatTimesOutIsSentAgainUntilTheEdtHasIt() throws Exception
    {
        McpTestClient client = connect();
        assertEquals(200, client.send(echoCall(1, PROJECT_A)).statusCode());
        String onA = backendA.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        // An attempt gives up long before the close stops waiting for it.
        backendOf(backendA).deleteAttemptMillis = 200;
        try (FakeBackend.RequestGate first = backendA.pauseNextDelete())
        {
            assertEquals(200, client.delete().statusCode());

            assertEquals("the first DELETE got stuck at the EDT", 0, first.entered.getCount()); //$NON-NLS-1$
            assertTrue("the one sent again reached it before the close was answered", //$NON-NLS-1$
                backendA.deletedSessions().contains(onA));
        }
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
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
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
        Poller.waitUntil("the calls run", //$NON-NLS-1$
            () -> backendA.waitingCalls() == Backend.NOTIFIER_THREADS_PER_BACKEND);
        FakeBackend.RequestGate cancellations = backendA.holdCancellations();
        Backend notified = backendOf(backendA);
        CompletableFuture<HttpResponse<String>> finishing;
        try
        {
            for (int i = 0; i < Backend.NOTIFIER_THREADS_PER_BACKEND; i++)
            {
                assertEmpty202(session.send(cancellation(500 + i)));
            }
            Poller.waitUntil("backend A's notifier threads are taken", //$NON-NLS-1$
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
            Poller.waitUntil("the proxy is done with it", () -> proxy.handler().openCallCount() == held.size()); //$NON-NLS-1$
        }
        finally
        {
            cancellations.close();
        }
        FakeBackend.notificationsDone(List.of(notified));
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
        Poller.waitUntil("the backend runs the call", () -> backendA.waitingCalls() == 1);

        assertEmpty202(session.sendAsync(cancellation(14)).get(5, TimeUnit.SECONDS));
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the handshake is through", () -> backendA.getInitializeCount() == handshakes + 1); //$NON-NLS-1$
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the call waits at the backend", () -> backendA.waitingCalls() == 1);
        assertEquals(200, session.delete().statusCode());

        // EDT's own DELETE is what takes a call out of its wait queue, so it must not wait for that call.
        Poller.waitUntil("the backend hears of the closed session while the call still waits there",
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
        Poller.waitUntil("the call waits at the backend", () -> backendA.waitingCalls() == 1);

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
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        FakeBackend.notificationsDone(proxy.registry().live());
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
        Poller.waitUntil("the session it held is deleted", () -> backendA.deletedSessions().equals(List.of(stale)));
        Poller.waitUntil("the proxy is done with the call", () -> proxy.handler().openCallCount() == 0); //$NON-NLS-1$
        FakeBackend.notificationsDone(proxy.registry().live());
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
