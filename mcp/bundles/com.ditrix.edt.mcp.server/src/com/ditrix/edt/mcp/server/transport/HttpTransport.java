/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpOriginValidator;
import com.sun.net.httpserver.HttpExchange;

/**
 * Shared HTTP transport helpers: CORS/Origin admission and raw response writing.
 * Used by both {@link McpHttpHandler} and {@link HealthHandler}. Pure transport
 * plumbing with no MCP-protocol knowledge.
 */
public final class HttpTransport
{
    /**
     * The largest request body this transport will buffer. The same cap the proxy applies
     * ({@code McpProxyHandler.MAX_BODY_BYTES}), so the two components answer the question the same
     * way; the plugin needs it at least as badly, because it buffers inside the developer's IDE
     * JVM and a body with no end would grow there while holding a worker.
     */
    public static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private HttpTransport()
    {
        // utility
    }

    /**
     * Reads the request body, never buffering more than {@link #MAX_BODY_BYTES} plus one byte. A
     * declared {@code Content-Length} over the cap is refused without reading the stream at all
     * (the container drains it on {@link HttpExchange#close()}); an absent or understated
     * {@code Content-Length} (chunked transfer) is caught by the bounded read itself.
     *
     * @param exchange the HTTP exchange
     * @return the decoded UTF-8 body, or {@code null} when it exceeds {@link #MAX_BODY_BYTES} -
     *         the caller must answer {@code 413} and MUST NOT read the exchange further; what the client
     *         was still sending has been read off within bounds, so that the answer reaches it
     * @throws IOException if the client connection is lost while reading
     */
    public static String readBody(HttpExchange exchange) throws IOException
    {
        return readBody(exchange, DRAIN_MAX_BYTES, DRAIN_MAX_MILLIS);
    }

    /**
     * How much of a refused body is read off before the connection is given up instead, and for how long.
     * A body is refused at {@link #MAX_BODY_BYTES}, but the client goes on sending it: closing the exchange
     * then resets the connection (the JDK reads off at most 64 KB on close), and the reset can reach the
     * client before the {@code 413} does. The same two values as {@code McpProxyHandler.DRAIN_MAX_BYTES} /
     * {@code DRAIN_MAX_MILLIS} of the Multi-EDT proxy, a separate build that cannot share this class.
     */
    static final long DRAIN_MAX_BYTES = 4L * MAX_BODY_BYTES;

    static final long DRAIN_MAX_MILLIS = 5_000L;

    // <mirrored region: request body read>
    /**
     * Reads a body of at most {@link #MAX_BODY_BYTES}, never holding more than that plus one byte. It is the bounded
     * read of {@link #readBody(HttpExchange, long, long)}; which other bodies its module reads with it,
     * {@link #MAX_BODY_BYTES} says. Being inside this region, it is the same text in the plugin and in the proxy.
     *
     * @param in the body
     * @return the whole body as UTF-8 text, or {@code null} when it is larger than the cap
     */
    static String readBounded(InputStream in) throws IOException
    {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        return bytes.length > MAX_BODY_BYTES ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Reads a request body of at most {@link #MAX_BODY_BYTES}, never holding more than that plus one byte. A declared
     * {@code Content-Length} over the cap is refused without reading the body; an absent or understated one (chunked
     * transfer) is caught by the bounded read itself. Either way the rest of a refused body is read off and dropped
     * within the two bounds given ({@link #discardRefusedBody}) before this returns. A body read whole is closed; a
     * refused one is not - closing the container's stream reads on for the rest of it, and the refusal has to be
     * written first: closing the exchange closes it.
     * <p>
     * This region is kept identical in the plugin's {@code HttpTransport} and the proxy's
     * {@code McpProxyHandler}, two builds that share no code; the proxy's {@code MirroredSourcesTest} compares
     * them.
     *
     * @param exchange the exchange whose request body is read
     * @param drainMaxBytes how much of a refused body is read off at most
     * @param drainMaxMillis for how long at most
     * @return the decoded UTF-8 body, or {@code null} when it exceeds {@link #MAX_BODY_BYTES}: the caller must answer
     *         {@code 413} and must not read the exchange further
     * @throws java.io.IOException if the client connection is lost while reading
     */
    static String readBody(com.sun.net.httpserver.HttpExchange exchange, long drainMaxBytes, long drainMaxMillis)
        throws java.io.IOException
    {
        java.io.InputStream in = exchange.getRequestBody();
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length"); //$NON-NLS-1$
        if (contentLength != null)
        {
            try
            {
                if (Long.parseLong(contentLength.trim()) > MAX_BODY_BYTES)
                {
                    discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
                    return null;
                }
            }
            catch (NumberFormatException malformed)
            {
                // Fall through to the bounded read, which enforces the cap regardless.
            }
        }
        String body = readBounded(in);
        if (body == null)
        {
            discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
            return null;
        }
        in.close();
        return body;
    }

    /**
     * Reads off and drops what is left of a request body that is being refused, within two bounds. A body is
     * refused at the cap while its client goes on sending it: closing the exchange then resets the connection
     * (the JDK reads off at most 64 KB on close), and the reset can reach the client before the refusal does.
     * When a bound is passed, or the client's stream breaks, the rest stays unread and the response is marked
     * {@code Connection: close}: the server closes such a connection, and the client must not send its next
     * request on it.
     * <p>
     * The time bound is checked between reads, so it ends a body that keeps arriving slowly; a sender that
     * stops altogether holds this thread inside the read, exactly as a stalled body under the cap does.
     *
     * @param exchange the exchange whose request is refused
     * @param in its request body
     * @param drainMaxBytes how much of the body is read off at most
     * @param drainMaxMillis for how long at most
     */
    static void discardRefusedBody(com.sun.net.httpserver.HttpExchange exchange, java.io.InputStream in,
        long drainMaxBytes, long drainMaxMillis)
    {
        long left = drainMaxBytes;
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(drainMaxMillis);
        byte[] scratch = new byte[64 * 1024];
        try
        {
            while (left > 0 && System.nanoTime() - deadline < 0)
            {
                int read = in.read(scratch, 0, (int)Math.min(scratch.length, left));
                if (read < 0)
                {
                    return;
                }
                left -= read;
            }
        }
        catch (java.io.IOException e)
        {
            // The client stopped mid-body: nothing more comes on this connection.
        }
        exchange.getResponseHeaders().set("Connection", "close"); //$NON-NLS-1$ //$NON-NLS-2$
    }
    // </mirrored region>

    /**
     * Adds CORS headers to the HTTP exchange if an Origin is present.
     * Validates the origin (via {@link McpOriginValidator}) and returns false
     * if it's not allowed.
     *
     * @param exchange the HTTP exchange
     * @return true if origin is allowed (or absent), false if origin is invalid
     */
    public static boolean addCorsHeaders(HttpExchange exchange)
    {
        String origin = exchange.getRequestHeaders().getFirst("Origin"); //$NON-NLS-1$
        if (origin != null)
        {
            if (!McpOriginValidator.isValidOrigin(origin))
            {
                return false;
            }
            exchange.getResponseHeaders().add("Access-Control-Allow-Origin", origin); //$NON-NLS-1$
            exchange.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS"); //$NON-NLS-1$ //$NON-NLS-2$
            // Authorization and Mcp-Session-Id are named because a browser may not send a header
            // the preflight did not allow: without them a browser client could never present the
            // shared token, nor carry the session id this transport assigns it. Last-Event-ID is the
            // header a browser sends to resume an SSE stream.
            exchange.getResponseHeaders().add("Access-Control-Allow-Headers", //$NON-NLS-1$
                "Content-Type, Accept, Authorization, Mcp-Session-Id, Last-Event-ID, " //$NON-NLS-1$
                    + HttpRevision.MIRRORED_HEADERS);
            // And may not READ one that is not exposed - the session id is returned, not just sent.
            exchange.getResponseHeaders().add("Access-Control-Expose-Headers", "Mcp-Session-Id"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // A missing Origin means a non-browser client (CLI / MCP client) — browsers
        // always send Origin, so the browser-CSRF allow-list does not apply here.
        // Real access control is the loopback bind + the optional auth token.
        return true;
    }

    /**
     * Writes a complete HTTP response (status + body) and flushes.
     *
     * @param exchange the HTTP exchange
     * @param statusCode the HTTP status code
     * @param response the response body
     * @throws IOException if the client connection is lost while writing
     */
    public static void sendResponse(HttpExchange exchange, int statusCode, String response) throws IOException
    {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes);
            os.flush();
        }
        catch (IOException e)
        {
            Log.info("Connection lost while sending response: " + e.getMessage()); //$NON-NLS-1$
            throw e;
        }
    }
}
