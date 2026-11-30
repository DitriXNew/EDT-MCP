package com.ditrix.edt.mcp.server.transport;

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

    /** Ends a request that has no response (it carried no id). */
    default void acknowledge() throws IOException { }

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
     * @param eventIds the listener's SSE event id counter, or {@code null} to start at 1
     */
    record Http(HttpExchange exchange, boolean acceptsSse, AtomicLong eventIds) implements ToolCallResponder
    {
        public Http(HttpExchange exchange)
        {
            this(exchange, false, null);
        }

        @Override public void send(String response) throws IOException
        {
            if (acceptsSse)
            {
                long eventId = eventIds != null ? eventIds.incrementAndGet() : 1;
                byte[] bytes = sseEvent(eventId, response).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream"); //$NON-NLS-1$ //$NON-NLS-2$
                exchange.getResponseHeaders().add("Cache-Control", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
                exchange.getResponseHeaders().add("Connection", "keep-alive"); //$NON-NLS-1$ //$NON-NLS-2$
                write(bytes);
            }
            else
            {
                exchange.getResponseHeaders().add("Connection", "keep-alive"); //$NON-NLS-1$ //$NON-NLS-2$
                sendImmediate(response);
            }
        }

        @Override public void sendImmediate(String response) throws IOException
        {
            exchange.getResponseHeaders().add("Content-Type", "application/json"); //$NON-NLS-1$ //$NON-NLS-2$
            write(response.getBytes(StandardCharsets.UTF_8));
        }

        @Override public void acknowledge() throws IOException
        {
            exchange.sendResponseHeaders(202, -1);
        }

        /**
         * An empty {@code 202}, not a bare close: the JDK's {@code ExchangeImpl.close()} on an exchange
         * that never sent headers drops the connection without ending the exchange, so the server keeps
         * counting it as open and {@code HttpServer.stop} waits its whole delay for it (measured on JDK
         * 25: 1 s per stop). A status line with no body ends it properly and carries no JSON-RPC message.
         */
        @Override public void abandon()
        {
            try { exchange.sendResponseHeaders(202, -1); }
            catch (IOException e) { /* the client is already gone; close() below drops the connection */ }
        }

        private void write(byte[] bytes) throws IOException
        {
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        }

        @Override public void close() { exchange.close(); }

        /** One SSE {@code message} event carrying a JSON-RPC message, with its event id. */
        static String sseEvent(long eventId, String response)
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
