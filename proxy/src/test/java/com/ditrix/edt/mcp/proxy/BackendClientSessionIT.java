/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/** The backend sessions a {@link Backend} keeps for the proxy's clients: their cap, eviction and close. */
public class BackendClientSessionIT
{
    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend fake;
    private Backend backend;

    @Before
    public void setUp() throws Exception
    {
        fake = new FakeBackend(0, List.of("P"));
        fake.setDistinctSessions(true);
        fake.start();
        backend = new Backend(fake.getPort(), HttpClient.newHttpClient(), 30);
    }

    @After
    public void tearDown()
    {
        ProxyRoutingIT.stopQuietly(fake);
    }

    @Test
    public void pastTheCapTheLeastRecentlyUsedIdleSessionIsClosedAndABusyOneIsKept() throws Exception
    {
        backend.maxClientSessions = 2;
        CompletableFuture<HttpResponse<InputStream>> busy = CompletableFuture.supplyAsync(() -> forward("a",
            call(1, FakeBackend.TOOL_WAIT_FOR_CANCEL)));
        waitUntil("client a's call runs", () -> fake.waitingCalls() == 1);
        String busySession = fake.toolCallSessions(FakeBackend.TOOL_WAIT_FOR_CANCEL).get(0);

        forward("b", call(1, "echo_port")).body().close();
        String idleSession = fake.toolCallSessions("echo_port").get(0);
        forward("c", call(1, "echo_port")).body().close();

        waitUntil("the idle session was closed", () -> fake.deletedSessions().equals(List.of(idleSession)));
        assertFalse("the busy session is kept", fake.deletedSessions().contains(busySession));

        backend.sendNotification("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}}",
            busySession);
        assertEquals("the busy call still answers on its own session", 202, busy.get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    public void theEvictedSessionIsTheLeastRecentlyUsedIdleOne() throws Exception
    {
        backend.maxClientSessions = 2;
        forward("b", call(1, "echo_port")).body().close();
        forward("c", call(1, "echo_port")).body().close();
        String bSession = fake.toolCallSessions("echo_port").get(0);
        String cSession = fake.toolCallSessions("echo_port").get(1);
        forward("b", call(2, "echo_port")).body().close(); // b used again: c is now the older one

        forward("d", call(1, "echo_port")).body().close();

        waitUntil("the least recently used session was closed", () -> fake.deletedSessions().equals(List.of(cSession)));
        forward("b", call(3, "echo_port")).body().close();
        assertEquals("b keeps its session", bSession, fake.toolCallSessions("echo_port").get(4));
    }

    @Test
    public void aSessionIssuedByARefusedHandshakeIsClosed() throws Exception
    {
        // A backend that mints an id and still refuses the handshake: nobody will hold that id.
        fake.setRefusesInitialize(true);
        try
        {
            backend.forward(call(1, "echo_port"), null, null, null, new Backend.Client("a", () -> true));
            fail("a refused handshake must fail the request");
        }
        catch (java.io.IOException expected)
        {
            // refused
        }
        waitUntil("the issued id was closed", () -> fake.deletedSessions().size() == 1);
    }

    @Test
    public void aSessionClosedWhileARequestWaitsOnItIsDeletedOnTheBackendAtOnce() throws Exception
    {
        CompletableFuture<HttpResponse<InputStream>> running = CompletableFuture.supplyAsync(() -> forward("a",
            call(1, FakeBackend.TOOL_WAIT_FOR_CANCEL)));
        waitUntil("the call runs", () -> fake.waitingCalls() == 1);
        String session = fake.toolCallSessions(FakeBackend.TOOL_WAIT_FOR_CANCEL).get(0);

        backend.closeClientSession("a");

        // The backend's own DELETE is what ends a call waiting in its queue, so it is not held back for that call.
        waitUntil("deleted while the request still waits there", () -> fake.deletedSessions().equals(List.of(session)));
        assertFalse("the request itself is the backend's to end", running.isDone());
        backend.closeClientSession("a");
        Thread.sleep(200);
        assertEquals("exactly once", List.of(session), fake.deletedSessions());
    }

    @Test
    public void aClientWhoseProxySessionIsClosedGetsNoBackendSession() throws Exception
    {
        try
        {
            backend.forward(call(1, "echo_port"), null, null, null, new Backend.Client("a", () -> false));
            fail("nothing is sent for a closed client");
        }
        catch (Backend.ClientSessionClosedException expected)
        {
            // refused before any handshake
        }
        assertEquals("no handshake", 0, fake.getInitializeCount());
        assertTrue("no call", fake.toolCallSessions("echo_port").isEmpty());
        Thread.sleep(200);
        assertTrue("and nothing to delete", fake.deletedSessions().isEmpty());
    }

    @Test
    public void closingASessionDoesNotWaitForItsHandshakeAndTheIdThatHandshakeObtainsIsNeverUsed() throws Exception
    {
        FakeBackend.RequestGate gate = fake.pauseNextInitialize();
        CompletableFuture<Throwable> failed = CompletableFuture.supplyAsync(() -> {
            try
            {
                backend.forward(call(1, "echo_port"), null, null, null, new Backend.Client("a", () -> true));
                return null;
            }
            catch (Exception e)
            {
                return e;
            }
        });
        long elapsedMillis;
        try
        {
            assertTrue("the handshake is under way", gate.entered.await(5, TimeUnit.SECONDS));
            long started = System.nanoTime();
            backend.closeClientSession("a");
            elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        }
        finally
        {
            gate.close();
        }

        assertTrue("closing waited " + elapsedMillis + " ms for the backend's handshake", elapsedMillis < 2000);
        assertTrue("the request is refused: " + failed.get(5, TimeUnit.SECONDS),
            failed.get(5, TimeUnit.SECONDS) instanceof Backend.ClientSessionClosedException);
        assertTrue("the call was never sent", fake.toolCallSessions("echo_port").isEmpty());
        waitUntil("the id the handshake obtained is deleted", () -> fake.deletedSessions().size() == 1);
        Thread.sleep(200);
        assertEquals("exactly once", 1, fake.deletedSessions().size());
        assertEquals(1, fake.getInitializeCount());
    }

    private HttpResponse<InputStream> forward(String client, String body)
    {
        try
        {
            return backend.forward(body, null, null, null, new Backend.Client(client, () -> true));
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }

    private static String call(int id, String tool)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
            + "\",\"arguments\":{}}}";
    }

    private static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                fail("timed out waiting: " + what);
            }
            Thread.sleep(10);
        }
    }
}
