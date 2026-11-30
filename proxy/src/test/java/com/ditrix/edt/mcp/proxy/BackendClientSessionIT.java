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
            backend.forward(call(1, "echo_port"), null, null, null, "a");
            fail("a refused handshake must fail the request");
        }
        catch (java.io.IOException expected)
        {
            // refused
        }
        waitUntil("the issued id was closed", () -> fake.deletedSessions().size() == 1);
    }

    @Test
    public void aSessionClosedWhileARequestUsesItIsDeletedWhenTheRequestEnds() throws Exception
    {
        CompletableFuture<HttpResponse<InputStream>> running = CompletableFuture.supplyAsync(() -> forward("a",
            call(1, FakeBackend.TOOL_WAIT_FOR_CANCEL)));
        waitUntil("the call runs", () -> fake.waitingCalls() == 1);
        String session = fake.toolCallSessions(FakeBackend.TOOL_WAIT_FOR_CANCEL).get(0);

        backend.closeClientSession("a");
        assertTrue("not deleted while the request still uses it", fake.deletedSessions().isEmpty());

        backend.sendNotification("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":1}}",
            session);
        running.get(5, TimeUnit.SECONDS).body().close();
        waitUntil("deleted once the request ended", () -> fake.deletedSessions().equals(List.of(session)));
    }

    private HttpResponse<InputStream> forward(String client, String body)
    {
        try
        {
            return backend.forward(body, null, null, null, client);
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
