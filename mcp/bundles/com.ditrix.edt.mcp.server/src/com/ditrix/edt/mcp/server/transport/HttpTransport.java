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

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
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
            // shared token, nor carry the session id this transport assigns it.
            exchange.getResponseHeaders().add("Access-Control-Allow-Headers", //$NON-NLS-1$
                "Content-Type, Accept, Authorization, Mcp-Session-Id"); //$NON-NLS-1$
            // And may not READ one that is not exposed - the session id is returned, not just sent.
            exchange.getResponseHeaders().add("Access-Control-Expose-Headers", "Mcp-Session-Id"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // A missing Origin means a non-browser client (CLI / MCP client) — browsers
        // always send Origin, so the browser-CSRF allow-list does not apply here.
        // Real access control is the loopback bind + the optional auth token.
        return true;
    }

    /**
     * Whether a request of this method must carry the shared token.
     * <p>
     * Everything must, except the CORS preflight: a browser sends {@code OPTIONS} with no
     * credentials by design - it is asking what it is allowed to send - so authenticating the
     * preflight would answer 401 to every browser client before it could ever present the token.
     * The preflight carries no payload and runs no tool; the request it precedes is authenticated
     * like any other. Origin validation still applies to it.
     *
     * @param method the HTTP request method
     * @return true when the request must be authorized
     */
    public static boolean requiresAuthorization(String method)
    {
        return !"OPTIONS".equals(method); //$NON-NLS-1$
    }

    /**
     * Checks the optional shared-token authorization. When no token is configured
     * ({@code PREF_AUTH_TOKEN} empty) authentication is disabled and every request
     * is authorized — the default, backward-compatible behavior. When a token IS
     * configured, the request must carry it in the {@code Authorization} header,
     * either as {@code "Bearer <token>"} or the raw token value.
     *
     * @param exchange the HTTP exchange
     * @return true if authorized (or auth disabled), false otherwise
     */
    public static boolean isAuthorized(HttpExchange exchange, boolean boundRemotely)
    {
        return isAuthorized(configuredAuthToken(), exchange.getRequestHeaders().getFirst("Authorization"), //$NON-NLS-1$
            boundRemotely);
    }

    /**
     * The same decision as a pure function of its inputs, so it is unit-testable without a
     * preference store or an {@link HttpExchange}.
     * <p>
     * Public so the preferences page can ask the REAL authorizer what would happen to a client
     * it is about to hand a configuration to, rather than restating this rule in a second place
     * that could then drift from it.
     * </p>
     *
     * @param configuredToken the configured {@code PREF_AUTH_TOKEN} (may be {@code null})
     * @param authorizationHeader the request's {@code Authorization} header (may be {@code null})
     * @param boundRemotely whether the OPEN listener accepts connections from other hosts
     * @return true if authorized (or auth disabled), false otherwise
     */
    public static boolean isAuthorized(String configuredToken, String authorizationHeader,
        boolean boundRemotely)
    {
        String token = normalizeToken(configuredToken);
        if (token.isEmpty())
        {
            // A listener on every interface exists only BECAUSE a token was set when it was
            // bound - and the preference page saves a changed token without restarting the
            // server, so by now the token may be gone. Refuse everything rather than serve the
            // network unauthenticated; the operator restores service by setting a token again
            // (or by restarting, which the bind refusal then answers for).
            return !boundRemotely;
        }
        if (authorizationHeader == null)
        {
            return false;
        }
        // Accept "Bearer <token>" (scheme case-insensitive per RFC 6750) or the raw token.
        String trimmed = authorizationHeader.trim();
        String presented = trimmed.regionMatches(true, 0, "Bearer ", 0, 7) //$NON-NLS-1$
            ? trimmed.substring(7).trim()
            : trimmed;
        return constantTimeEquals(token, presented);
    }

    /**
     * Whether a listener would refuse the very client this configuration describes - an endpoint
     * that is up and advertised, and unusable.
     * <p>
     * It reaches that state without anything failing: a remote listener may only be bound while a
     * token is set, but clearing the token afterwards only stores a preference, and the running
     * listener is never rebound. {@link #isAuthorized} then fails CLOSED on the empty token rather
     * than serve the network unauthenticated - correct, and invisible from the outside. So the
     * question is asked of the authorizer itself, with the exact credential the copied
     * configuration would present (none, when no token is set), and the answer cannot drift from
     * the rule it reports on.
     * </p>
     *
     * @param configuredToken the stored {@code PREF_AUTH_TOKEN} (may be {@code null})
     * @param boundRemotely whether the LIVE listener accepts connections from other hosts
     * @return true when a client built from this configuration would be refused
     */
    public static boolean refusesItsOwnConfiguration(String configuredToken, boolean boundRemotely)
    {
        String token = normalizeToken(configuredToken);
        if (!isTransportSafeToken(token))
        {
            // The credential never reaches isAuthorized to be compared - there is no header a
            // client could build to carry it - so the endpoint refuses every request from the
            // configuration it describes.
            return true;
        }
        return !isAuthorized(configuredToken, token.isEmpty() ? null : "Bearer " + token, //$NON-NLS-1$
            boundRemotely);
    }

    /**
     * Whether a token can be put into an {@code Authorization} header AT ALL - by any client, not
     * merely by a well-behaved one.
     * <p>
     * Two things, and only two things, make that impossible, so only those two are here:
     * </p>
     * <ul>
     * <li>A code point above {@code U+00FF}. A header field value is bytes and this has none, so
     * there is no request to send: WHATWG {@code fetch} throws on a header value that is not a
     * byte string, the JDK's own {@code HttpClient} refuses it, and Python's {@code http.client}
     * fails to encode it. A Cyrillic token is therefore not a credential anybody can present,
     * however configured it looks, and the endpoint stays locked with nothing on screen to say
     * why. That is the case this check exists for.</li>
     * <li>A bare CR or LF, which every HTTP client blocks outright because it splits the request
     * - header injection, not a credential.</li>
     * </ul>
     * <p>
     * Everything else stays in, INCLUDING things no careful client would send. Latin-1
     * round-trips with the clients this page hands a config to ({@code fetch} and Python
     * {@code requests} serialise a header value as ISO-8859-1, which is how the JDK's server
     * decodes it back), and a control byte is passed through by Python's {@code http.client},
     * which blocks only CR and LF - the listener then compares the very same character. Both
     * would be refused by SOME clients and accepted by others, and "some clients cannot use
     * this" is a different claim from "no client can". Only the second belongs in a warning
     * whose advice is to replace the credential; the first belongs in docs/security.md, where it is.
     * </p>
     *
     * @param token the token as it is compared, i.e. already {@link #normalizeToken normalized}
     *            (may be {@code null})
     * @return true unless no client could carry this token in the header
     */
    public static boolean isTransportSafeToken(String token)
    {
        if (token == null || token.isEmpty())
        {
            return true;
        }
        for (int i = 0; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (c > 0x00FF || c == '\r' || c == '\n')
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The one definition of what the configured token IS, shared with the remote-bind refusal in
     * {@code McpServer} so the two cannot disagree. Surrounding whitespace is dropped because it
     * cannot survive the trip: the presented credential is trimmed out of the header, so an
     * untrimmed comparison would lock out every request while the server looked configured. By
     * the same rule a whitespace-only preference is NOT a token — it leaves auth disabled here,
     * and a remote bind with it is refused there.
     *
     * @param raw the stored preference value (may be {@code null})
     * @return the token as it is compared; empty when no token is configured
     */
    public static String normalizeToken(String raw)
    {
        return raw == null ? "" : raw.trim(); //$NON-NLS-1$
    }

    private static String configuredAuthToken()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return null; // no preference store (e.g. headless tests) -> auth disabled
        }
        return activator.getPreferenceStore().getString(PreferenceConstants.PREF_AUTH_TOKEN);
    }

    /** Constant-time comparison to avoid leaking the token via response timing. */
    private static boolean constantTimeEquals(String expected, String presented)
    {
        if (expected == null || presented == null)
        {
            return false;
        }
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = presented.getBytes(StandardCharsets.UTF_8);
        int diff = a.length ^ b.length;
        for (int i = 0; i < a.length && i < b.length; i++)
        {
            diff |= a[i] ^ b[i];
        }
        return diff == 0;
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
            Activator.logInfo("Connection lost while sending response: " + e.getMessage()); //$NON-NLS-1$
            throw e;
        }
    }
}
