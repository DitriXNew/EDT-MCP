/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.nio.charset.StandardCharsets;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.sun.net.httpserver.HttpExchange;

/** Bearer token validation and listener authorization policy. */
public final class HttpAuthorization
{
    private HttpAuthorization()
    {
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
     * {@code ServerRuntime} so the two cannot disagree. Surrounding whitespace is dropped because it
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

    static String configuredAuthToken()
    {
        PluginContext activator = PluginState.current();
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
}
