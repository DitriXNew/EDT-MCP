package com.ditrix.edt.mcp.server.execution;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.sun.net.httpserver.HttpExchange;

/** Writes one selected tool response; closing an IPC response leaves its connection open. */
public interface ToolCallResponder extends AutoCloseable
{
    /** Writes the tool's response in the transport's normal framing. */
    void send(String response) throws IOException;

    /** Writes a response that must reach the client at once, as plain JSON (UI signal, deadline). */
    default void sendImmediate(String response) throws IOException { send(response); }

    /**
     * Ends a request whose response must not be sent (cancelled, or its transport going away). No
     * JSON-RPC message is written.
     */
    default void abandon() { }

    @Override default void close() { }

    /**
     * An HTTP POST exchange. The normal response is framed the way the client asked for - one SSE event
     * when its {@code Accept} lists {@code text/event-stream}, plain JSON otherwise. The immediate
     * response stays plain JSON for every client, as the UI signal always was.
     *
     * @param exchange the exchange this responder owns until {@link #close}
     * @param acceptsSse whether the client accepts an SSE response
     * @param eventIds the listener's SSE event id counter
     */
    record Http(HttpExchange exchange, boolean acceptsSse, AtomicLong eventIds) implements ToolCallResponder
    {
        // The response headers of this transport, named in this one place.
        static final String CONTENT_TYPE = "Content-Type"; //$NON-NLS-1$
        public static final String TEXT_EVENT_STREAM = "text/event-stream"; //$NON-NLS-1$
        static final String APPLICATION_JSON = "application/json"; //$NON-NLS-1$
        static final String CACHE_CONTROL = "Cache-Control"; //$NON-NLS-1$
        static final String NO_CACHE = "no-cache"; //$NON-NLS-1$
        static final String CONNECTION = "Connection"; //$NON-NLS-1$
        static final String KEEP_ALIVE = "keep-alive"; //$NON-NLS-1$

        @Override public void send(String response) throws IOException
        {
            if (acceptsSse)
            {
                byte[] bytes = sseEvent(eventIds.incrementAndGet(), response).getBytes(StandardCharsets.UTF_8);
                streamHeaders(exchange);
                write(bytes);
            }
            else
            {
                exchange.getResponseHeaders().add(CONNECTION, KEEP_ALIVE);
                sendImmediate(response);
            }
        }

        @Override public void sendImmediate(String response) throws IOException
        {
            exchange.getResponseHeaders().add(CONTENT_TYPE, APPLICATION_JSON);
            write(response.getBytes(StandardCharsets.UTF_8));
        }

        /** The headers of an SSE response: an event stream, never cached, kept open. */
        public static final String HEARTBEAT = ": keep-alive\n\n";

        /** Ends a GET stream: open it again after so many ms, which leaves the thread of this one time to come free. */
        public static final String RECONNECT = "retry: 500\n\n";

        public static void openStream(HttpExchange exchange, boolean stateless) throws IOException
        {
            streamHeaders(exchange);
            if (stateless)
            {
                exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
            }
            exchange.sendResponseHeaders(200, 0);
        }

        public static void streamHeaders(HttpExchange exchange)
        {
            exchange.getResponseHeaders().add(CONTENT_TYPE, TEXT_EVENT_STREAM);
            exchange.getResponseHeaders().add(CACHE_CONTROL, NO_CACHE);
            exchange.getResponseHeaders().add(CONNECTION, KEEP_ALIVE);
        }

        /**
         * Answers {@code 202 Accepted} with no body: a notification that was taken, or a request whose response
         * must not be sent. Only the headers go out; the caller closes the exchange. A status line rather than a
         * bare close, because the JDK's {@code ExchangeImpl.close()} on an exchange that never sent headers drops
         * the connection without ending the exchange: the server keeps counting it as open, and
         * {@code HttpServer.stop} waits its whole delay for it (measured on JDK 25: 1 s per stop).
         *
         * @param exchange the exchange to answer
         * @throws IOException if the client is gone
         */
        public static void sendEmpty202(HttpExchange exchange) throws IOException
        {
            exchange.sendResponseHeaders(202, -1);
        }

        /** An empty {@code 202}, which carries no JSON-RPC message; see {@link #sendEmpty202}. */
        @Override public void abandon()
        {
            try { sendEmpty202(exchange); }
            catch (IOException e) { /* the client is already gone; close() below drops the connection */ }
        }

        private void write(byte[] bytes) throws IOException
        {
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        }

        @Override public void close() { exchange.close(); }

        /** One SSE {@code message} event carrying a JSON-RPC message, with its event id. */
        public static String sseEvent(String response)
        {
            return "event: message\ndata: " + response + "\n\n";
        }

        public static String sseEvent(long eventId, String response)
        {
            return sseEvent(Long.toString(eventId), response);
        }

        public static String sseEvent(String eventId, String response)
        {
            return "event: message\nid: " + eventId + "\ndata: " + response + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    record Ipc(Consumer<String> sink) implements ToolCallResponder
    {
        @Override public void send(String response) throws IOException
        {
            try { sink.accept(response); }
            catch (UncheckedIOException e) { throw e.getCause(); }
        }
    }
}
