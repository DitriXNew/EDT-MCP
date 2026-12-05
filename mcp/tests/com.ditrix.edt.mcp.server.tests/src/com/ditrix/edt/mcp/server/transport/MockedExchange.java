/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

/**
 * A mocked HTTP exchange on the MCP route, handled on a request thread of its own as the JDK server does: a POST
 * with a body, or a DELETE, on a session of the route. The exchange ends when the route closes it - a tool call
 * closes it from its delivery thread once its outcome is written - and {@link #awaitAnswer} waits for that.
 */
final class MockedExchange
{
    /** How long a request thread, and the close that ends its exchange, may take. */
    static final long WAIT_S = 5;

    /** The mocked exchange; a test may stub it further before {@link #start}. */
    final HttpExchange exchange = mock(HttpExchange.class);

    /** The response body the route wrote. */
    final ByteArrayOutputStream output = new ByteArrayOutputStream();

    /** The session the exchange names. */
    final String sessionId;

    /** The response body as it was when the exchange was closed; {@code null} while it is open. */
    final AtomicReference<String> bodyAtClose = new AtomicReference<>();

    /** Counted down when the route closes the exchange - the end of the HTTP request. */
    final CountDownLatch closed = new CountDownLatch(1);

    /** The thread that runs {@link McpHttpHandler#handle}. */
    final Thread requestThread;

    private final AtomicInteger status = new AtomicInteger();

    /** What the request thread threw; {@code null} while it threw nothing. */
    final AtomicReference<Throwable> failure = new AtomicReference<>();

    private MockedExchange(McpHttpHandler route, String method, String path, String sessionId, String body)
    {
        this.sessionId = sessionId;
        Headers headers = new Headers();
        headers.add(McpConstants.HEADER_SESSION_ID, sessionId);
        when(exchange.getRequestMethod()).thenReturn(method);
        when(exchange.getRequestURI()).thenReturn(URI.create(path));
        when(exchange.getRequestHeaders()).thenReturn(headers);
        when(exchange.getResponseHeaders()).thenReturn(new Headers());
        when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        when(exchange.getResponseBody()).thenReturn(output);
        try
        {
            doAnswer(invocation -> {
                status.set(invocation.getArgument(0));
                return null;
            }).when(exchange).sendResponseHeaders(anyInt(), anyLong());
            doAnswer(invocation -> {
                bodyAtClose.set(body());
                closed.countDown();
                return null;
            }).when(exchange).close();
        }
        catch (java.io.IOException e)
        {
            throw new AssertionError(e);
        }
        requestThread = new Thread(() -> {
            try
            {
                route.handle(exchange);
            }
            catch (Throwable e)
            {
                failure.set(e);
            }
        }, "test-http-request");
        requestThread.setDaemon(true);
    }

    /**
     * The route every HTTP test talks to: a plain {@link McpHttpHandler} with its own tool executor.
     *
     * @param server the server
     * @param protocol the protocol handler
     * @return the route
     */
    static McpHttpHandler route(McpServer server, McpProtocolHandler protocol)
    {
        return new McpHttpHandler(server, protocol, new InterruptibleToolExecutor(server, protocol), false);
    }

    /**
     * A POST of {@code body} to {@code /mcp} on a new session of the route.
     *
     * @param route the route
     * @param body the request body
     * @return the exchange, not started
     */
    static MockedExchange post(McpHttpHandler route, String body)
    {
        return post(route, "/mcp", route.getSessions().create(ClientCapabilities.ABSENT), body); //$NON-NLS-1$
    }

    /**
     * A POST of {@code body} to {@code path} on {@code sessionId}.
     *
     * @param route the route
     * @param path the request path
     * @param sessionId the session the request names
     * @param body the request body
     * @return the exchange, not started
     */
    static MockedExchange post(McpHttpHandler route, String path, String sessionId, String body)
    {
        return new MockedExchange(route, "POST", path, sessionId, body); //$NON-NLS-1$
    }

    /**
     * A DELETE of {@code sessionId}.
     *
     * @param route the route
     * @param sessionId the session to close
     * @return the exchange, not started
     */
    static MockedExchange delete(McpHttpHandler route, String sessionId)
    {
        return new MockedExchange(route, "DELETE", "/mcp", sessionId, ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * A GET of {@code /mcp} on {@code sessionId}: the client opening its SSE stream.
     *
     * @param route the route
     * @param sessionId the session the stream is for
     * @return the exchange, not started
     */
    static MockedExchange get(McpHttpHandler route, String sessionId)
    {
        return new MockedExchange(route, "GET", "/mcp", sessionId, ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Starts the request thread. */
    MockedExchange start()
    {
        requestThread.start();
        return this;
    }

    /**
     * Waits until the request thread returned without a failure and the exchange was closed.
     *
     * @return this exchange
     */
    MockedExchange awaitAnswer() throws InterruptedException
    {
        requestThread.join(TimeUnit.SECONDS.toMillis(WAIT_S));
        assertFalse("the request thread did not return", requestThread.isAlive());
        assertNull("the request thread failed", failure.get());
        assertTrue("the exchange was not closed", closed.await(WAIT_S, TimeUnit.SECONDS));
        return this;
    }

    /**
     * Starts the request and waits for its answer.
     *
     * @return this exchange
     */
    MockedExchange answer() throws InterruptedException
    {
        return start().awaitAnswer();
    }

    /** Waits for the request thread to end, if it was started; for a fixture's clean-up. */
    void join() throws InterruptedException
    {
        if (requestThread.getState() != Thread.State.NEW)
        {
            requestThread.join(TimeUnit.SECONDS.toMillis(WAIT_S));
        }
    }

    /** @return the status of the last response headers sent; 0 for none */
    int status()
    {
        return status.get();
    }

    /** @return the response body written so far; empty for none */
    String body()
    {
        return output.toString(StandardCharsets.UTF_8);
    }

    /** @return the response body as a JSON object */
    JsonObject json()
    {
        return JsonParser.parseString(body()).getAsJsonObject();
    }
}
