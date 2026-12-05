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
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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
        fake = FakeBackend.startedWithOwnSessions(0, "P");
        backend = FakeBackend.handleAt(fake.getPort());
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
        Poller.waitUntil("client a's call runs", () -> fake.waitingCalls() == 1);
        String busySession = fake.toolCallSessions(FakeBackend.TOOL_WAIT_FOR_CANCEL).get(0);

        forward("b", call(1, FakeBackend.TOOL_ECHO_PORT)).body().close();
        String idleSession = fake.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        forward("c", call(1, FakeBackend.TOOL_ECHO_PORT)).body().close();

        Poller.waitUntil("the idle session was closed", () -> fake.deletedSessions().equals(List.of(idleSession)));
        assertFalse("the busy session is kept", fake.deletedSessions().contains(busySession));

        backend.sendNotification(McpTestClient.cancellationRequest(1), busySession);
        assertEquals("the busy call still answers on its own session", 202, busy.get(5, TimeUnit.SECONDS).statusCode());
    }

    @Test
    public void theEvictedSessionIsTheLeastRecentlyUsedIdleOne() throws Exception
    {
        backend.maxClientSessions = 2;
        forward("b", call(1, FakeBackend.TOOL_ECHO_PORT)).body().close();
        forward("c", call(1, FakeBackend.TOOL_ECHO_PORT)).body().close();
        String bSession = fake.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(0);
        String cSession = fake.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(1);
        forward("b", call(2, FakeBackend.TOOL_ECHO_PORT)).body().close(); // b used again: c is now the older one

        forward("d", call(1, FakeBackend.TOOL_ECHO_PORT)).body().close();

        Poller.waitUntil("the least recently used session was closed", () -> fake.deletedSessions().equals(List.of(cSession)));
        forward("b", call(3, FakeBackend.TOOL_ECHO_PORT)).body().close();
        assertEquals("b keeps its session", bSession, fake.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).get(4));
    }

    @Test
    public void aSessionIssuedByARefusedHandshakeIsClosed() throws Exception
    {
        // A backend that mints an id and still refuses the handshake: nobody will hold that id.
        fake.setRefusesInitialize(true);
        try
        {
            backend.forward(call(1, FakeBackend.TOOL_ECHO_PORT), null, null, null, new Backend.Client("a", () -> true));
            fail("a refused handshake must fail the request");
        }
        catch (java.io.IOException expected)
        {
            // refused
        }
        Poller.waitUntil("the issued id was closed", () -> fake.deletedSessions().size() == 1);
    }

    @Test
    public void closingASessionDoesNotWaitForItsHandshakeAndTheIdThatHandshakeObtainsIsNeverUsed() throws Exception
    {
        FakeBackend.RequestGate gate = fake.pauseNextInitialize();
        CompletableFuture<Throwable> failed = CompletableFuture.supplyAsync(() -> {
            try
            {
                backend.forward(call(1, FakeBackend.TOOL_ECHO_PORT), null, null, null, new Backend.Client("a", () -> true));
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

        // Waiting for the held handshake would take its whole timeout, the bound of a DELETE attempt.
        assertTrue("closing waited " + elapsedMillis + " ms for the backend's handshake", //$NON-NLS-1$ //$NON-NLS-2$
            elapsedMillis < Backend.DELETE_ATTEMPT_MILLIS / 2);
        assertTrue("the request is refused: " + failed.get(5, TimeUnit.SECONDS),
            failed.get(5, TimeUnit.SECONDS) instanceof Backend.ClientSessionClosedException);
        assertTrue("the call was never sent", fake.toolCallSessions(FakeBackend.TOOL_ECHO_PORT).isEmpty());
        Poller.waitUntil("the id the handshake obtained is deleted", () -> fake.deletedSessions().size() == 1);
        FakeBackend.notificationsDone(List.of(backend));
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
        return McpTestClient.toolCallRequest(Integer.toString(id), tool, null);
    }
}
