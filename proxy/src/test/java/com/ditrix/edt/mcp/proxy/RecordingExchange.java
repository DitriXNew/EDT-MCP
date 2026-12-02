/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;

/**
 * An {@link HttpExchange} that a test hands straight to {@link McpProxyHandler#handle}: it records every attempt
 * to write the response headers, the body bytes and every close, and can play a client that went away - which a
 * real socket cannot do on demand, because a small response still fits the kernel's buffers after the peer left.
 */
final class RecordingExchange extends HttpExchange
{
    private final AtomicReference<Runnable> whenSessionIsRead = new AtomicReference<>();
    private volatile int sessionReadToHook;
    private final AtomicInteger sessionHeaderReads = new AtomicInteger();
    private final List<Long> headerLengths = new CopyOnWriteArrayList<>();
    private final Headers requestHeaders = new Headers()
    {
        @Override
        public String getFirst(String key)
        {
            if (McpWire.HEADER_SESSION_ID.equals(key) && sessionHeaderReads.incrementAndGet() == sessionReadToHook)
            {
                Runnable action = whenSessionIsRead.getAndSet(null);
                if (action != null)
                {
                    action.run();
                }
            }
            return super.getFirst(key);
        }
    };
    private final Headers responseHeaders = new Headers();
    private final String method;
    private final InputStream requestBody;
    private final List<Integer> headerWrites = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private final AtomicInteger closes = new AtomicInteger();
    private final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
    private final AtomicReference<Runnable> whenAnswerBegins = new AtomicReference<>();
    private volatile boolean clientGoneAtHeaders;
    private volatile boolean clientGoneAtBody;

    private RecordingExchange(String method, String session, String body)
    {
        this.method = method;
        this.requestBody = new ByteArrayInputStream(body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8));
        requestHeaders.add("Content-Type", "application/json"); //$NON-NLS-1$ //$NON-NLS-2$
        requestHeaders.add("Accept", McpTestClient.ACCEPT_JSON); //$NON-NLS-1$
        if (session != null)
        {
            requestHeaders.add(McpWire.HEADER_SESSION_ID, session); //$NON-NLS-1$
        }
    }

    /**
     * @param session the proxy session, or {@code null} for {@code initialize}
     * @param body the JSON-RPC message
     * @return a {@code POST /mcp} with that body
     */
    static RecordingExchange post(String session, String body)
    {
        return new RecordingExchange("POST", session, body); //$NON-NLS-1$
    }

    /**
     * @param session the proxy session to close
     * @return a {@code DELETE /mcp}
     */
    static RecordingExchange delete(String session)
    {
        return new RecordingExchange(McpWire.HTTP_METHOD_DELETE, session, null);
    }

    /**
     * Opens a proxy session through the handler.
     *
     * @return the issued {@code Mcp-Session-Id}
     */
    static String openSession(McpProxyHandler handler)
    {
        return openSession(handler, new JsonObject());
    }

    /**
     * As {@link #openSession(McpProxyHandler)}, for a client that declares the given capabilities.
     *
     * @return the issued {@code Mcp-Session-Id}
     */
    static String openSession(McpProxyHandler handler, JsonObject capabilities)
    {
        RecordingExchange initialize = post(null, McpTestClient.initializeRequest(capabilities)).handledBy(handler);
        String session = initialize.getResponseHeaders().getFirst(McpWire.HEADER_SESSION_ID); //$NON-NLS-1$
        if (session == null || session.isBlank())
        {
            throw new AssertionError("no session was issued: " + initialize.body()); //$NON-NLS-1$
        }
        return session;
    }

    /** Longer than any exchange a test lets the handler serve. */
    private static final long MAX_SERVE_MILLIS = 30_000;

    /**
     * Hands this exchange to the handler, which lets no exception escape, and returns once it is closed. A call routed
     * to an EDT is served on that EDT's threads after {@link McpProxyHandler#handle} has returned: what a test
     * asserts next is that call's answer, so it waits for the close that ends it.
     */
    RecordingExchange handledBy(McpProxyHandler handler)
    {
        try
        {
            handler.handle(this);
        }
        catch (IOException e)
        {
            throw new AssertionError("the handler lets no exception escape", e); //$NON-NLS-1$
        }
        // Not interruptible: a test may hand over an exchange on a thread it interrupted, as a stop does.
        boolean interrupted = Thread.interrupted();
        try
        {
            if (closes.get() == 0 && !Poller.quietly(closed, MAX_SERVE_MILLIS))
            {
                throw new AssertionError("the exchange was not closed: " + headerWrites); //$NON-NLS-1$
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
        return this;
    }

    /** The client is gone when the response headers are written: that write fails. */
    RecordingExchange clientGoneAtHeaders()
    {
        clientGoneAtHeaders = true;
        return this;
    }

    /** The client is gone when the response body is written: the headers go out, the body fails. */
    RecordingExchange clientGoneAtBody()
    {
        clientGoneAtBody = true;
        return this;
    }

    /**
     * Runs {@code action} once, on the thread that answers this exchange, at the moment it starts to build its
     * answer - after it decided to answer and before it writes anything: when it first touches the response
     * headers, or writes them for an answer that has none of its own (an empty 202).
     */
    RecordingExchange whenAnswerBegins(Runnable action)
    {
        whenAnswerBegins.set(action);
        return this;
    }

    /**
     * Runs {@code action} once, on the handler's thread, when the handler reads the session header a second time:
     * after it looked the session up and found it open, and before it acts on the request - where a
     * {@code DELETE} of that session can slip in.
     */
    RecordingExchange whenSessionIsCheckedAgain(Runnable action)
    {
        return whenSessionIsRead(2, action);
    }

    /**
     * Runs {@code action} once, on the handler's thread, when the handler reads the session header the
     * {@code nth} time. A tool call reads it a third time as its route is resolved, and a fourth time once its
     * backend is chosen, right before it is forwarded.
     */
    RecordingExchange whenSessionIsRead(int nth, Runnable action)
    {
        sessionReadToHook = nth;
        whenSessionIsRead.set(action);
        return this;
    }

    /**
     * @return the response length passed with each attempt to write response headers: {@code -1} for no body,
     *         {@code 0} for a chunked one
     */
    List<Long> headerLengths()
    {
        return List.copyOf(headerLengths);
    }

    /** @return the status of every attempt to write response headers, in order - one per writer */
    List<Integer> headerWrites()
    {
        return List.copyOf(headerWrites);
    }

    /** @return the response body written so far */
    String body()
    {
        synchronized (written)
        {
            return written.toString(StandardCharsets.UTF_8);
        }
    }

    /** @return how many times the exchange was closed */
    int closes()
    {
        return closes.get();
    }

    @Override
    public Headers getRequestHeaders()
    {
        return requestHeaders;
    }

    @Override
    public Headers getResponseHeaders()
    {
        answerBegins();
        return responseHeaders;
    }

    private void answerBegins()
    {
        Runnable action = whenAnswerBegins.getAndSet(null);
        if (action != null)
        {
            action.run();
        }
    }

    @Override
    public URI getRequestURI()
    {
        return URI.create("/mcp"); //$NON-NLS-1$
    }

    @Override
    public String getRequestMethod()
    {
        return method;
    }

    @Override
    public HttpContext getHttpContext()
    {
        return null;
    }

    @Override
    public void close()
    {
        closes.incrementAndGet();
        closed.countDown();
    }

    @Override
    public InputStream getRequestBody()
    {
        return requestBody;
    }

    @Override
    public OutputStream getResponseBody()
    {
        return new OutputStream()
        {
            @Override
            public void write(int b) throws IOException
            {
                write(new byte[] { (byte)b }, 0, 1);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException
            {
                if (clientGoneAtBody)
                {
                    throw new IOException("Broken pipe"); //$NON-NLS-1$
                }
                synchronized (written)
                {
                    written.write(bytes, offset, length);
                }
            }
        };
    }

    @Override
    public void sendResponseHeaders(int code, long responseLength) throws IOException
    {
        answerBegins();
        headerWrites.add(code);
        headerLengths.add(responseLength);
        if (clientGoneAtHeaders)
        {
            throw new IOException("Broken pipe"); //$NON-NLS-1$
        }
    }

    @Override
    public InetSocketAddress getRemoteAddress()
    {
        return new InetSocketAddress("127.0.0.1", 1); //$NON-NLS-1$
    }

    @Override
    public int getResponseCode()
    {
        return headerWrites.isEmpty() ? -1 : headerWrites.get(headerWrites.size() - 1);
    }

    @Override
    public InetSocketAddress getLocalAddress()
    {
        return new InetSocketAddress("127.0.0.1", 2); //$NON-NLS-1$
    }

    @Override
    public String getProtocol()
    {
        return "HTTP/1.1"; //$NON-NLS-1$
    }

    @Override
    public Object getAttribute(String name)
    {
        return null;
    }

    @Override
    public void setAttribute(String name, Object value)
    {
        // no attributes are used
    }

    @Override
    public void setStreams(InputStream in, OutputStream out)
    {
        // the streams are fixed
    }

    @Override
    public HttpPrincipal getPrincipal()
    {
        return null;
    }
}
