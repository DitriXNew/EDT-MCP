/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/**
 * Every answer a {@link Backend} buffers is read under the proxy's body cap - the two small control answers,
 * {@code /health} and {@code initialize}, included: whatever answers on a scanned port decides how big they are.
 */
public class BackendBodyCapIT
{
    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend fake;
    private Backend backend;

    @Before
    public void setUp() throws Exception
    {
        fake = new FakeBackend(0, List.of("P")); //$NON-NLS-1$
        fake.start();
        backend = FakeBackend.handleAt(fake.getPort());
    }

    @Test
    public void healthBodyCannotHoldDiscoveryAfterHeaders() throws Exception
    {
        var listener = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        listener.createContext("/health", exchange -> {
            try (exchange)
            {
                exchange.sendResponseHeaders(200, 10);
                exchange.getResponseBody().flush();
                started.countDown();
                release.await();
            }
            catch (InterruptedException stopped)
            {
                Thread.currentThread().interrupt();
            }
        });
        listener.start();
        try
        {
            Backend stalled = FakeBackend.handleAt(listener.getAddress().getPort());
            var result = java.util.concurrent.CompletableFuture.supplyAsync(stalled::probeHealth);
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(Backend.Health.TIMED_OUT, result.get(6, java.util.concurrent.TimeUnit.SECONDS));
        }
        finally
        {
            release.countDown();
            listener.stop(0);
        }
    }

    @After
    public void tearDown()
    {
        ProxyRoutingIT.stopQuietly(fake);
    }

    @Test
    public void aHealthAnswerOverTheCapIsNotALiveBackend()
    {
        assertEquals("an ordinary answer", Backend.Health.OK, backend.probeHealth()); //$NON-NLS-1$

        fake.setAnswerPadding(McpProxyHandler.MAX_BODY_BYTES);

        assertNotEquals("not buffered past the cap, so not read as healthy", Backend.Health.OK, backend.probeHealth()); //$NON-NLS-1$
    }

    @Test
    public void anInitializeAnswerOverTheCapFailsTheHandshake() throws Exception
    {
        fake.setAnswerPadding(McpProxyHandler.MAX_BODY_BYTES);
        try
        {
            backend.listProjects(-1, null);
            fail("an answer the proxy will not buffer is no handshake"); //$NON-NLS-1$
        }
        catch (IOException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains(String.valueOf(McpProxyHandler.MAX_BODY_BYTES)));
        }
    }
}
