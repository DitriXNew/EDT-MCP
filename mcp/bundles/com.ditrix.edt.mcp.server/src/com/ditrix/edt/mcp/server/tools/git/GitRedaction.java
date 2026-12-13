/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

/** Masks userinfo and queries in Git output and defines the URL boundaries used by the preflight. */
final class GitRedaction
{
    private GitRedaction()
    {
    }

    /** The {@code ://} that separates a URL scheme from its authority. */
    static final String SCHEME_SEPARATOR = "://"; //$NON-NLS-1$

    /**
     * Replaces the {@code userinfo@} of every URL in git's own output with {@code ***@}.
     * <p>
     * A repository can already hold a credential-bearing remote - {@code https://<token>@host/repo},
     * or {@code https://host/repo.git?access_token=<token>}, which carries no {@code @} at all -
     * and {@code remote -v} / {@code push} print it verbatim - handing an agent a token that was
     * merely stored on disk. The whole userinfo is redacted, not just a password - and the whole
     * query with it, harmless parameters included, since telling a secret one from the rest would
     * mean keeping a list of every service's parameter names: a bare
     * {@code https://ghp_xxx@host} carries the secret AS the user name. A plain ssh user name
     * ({@code ssh://git@host}) is redacted too - over-redacting a public name is the safe side of
     * that trade, and the host and path stay readable.
     * <p>
     * Best-effort, and knowingly incomplete in one direction: every scan below that LOOKS for a
     * credential ends at ASCII whitespace ({@link #userinfoEnd}, {@link #queryEnd} and the
     * {@link #delimiterStart} all stop at
     * {@link #isAsciiWhitespace}; {@link #urlLimit} does NOT - it only bounds where one URL ends and
     * scans on past whitespace), so a credential hidden BEHIND a space, tab or newline inside the
     * authority cannot be masked here at all. A {@code ?} or {@code #} in front of the {@code @} ends
     * {@link #userinfoEnd} the same way; the query branch below then masks from that delimiter on,
     * which leaves what precedes it - the credential - verbatim. Neither case is patched into this
     * walk: both are refused upstream by {@link GitRemoteCheck#storedRemoteRefusal} (stored remotes) and by the
     * input guard in {@link GitCommand#parseCommand}, because no free-text predicate can fail closed on git's
     * output without also refusing ordinary text. A control character that is not whitespace ends none of these
     * scans and IS masked here; it is refused upstream for a different reason - it cannot occur in a
     * legitimate authority. It does not reach the caller raw in any case: {@link GitOutput#escapeControlBytes}
     * spells every such byte {@code \xNN} AFTER this walk has run.
     *
     * Scanned by hand rather than with {@link GitRemoteArgument#CREDENTIAL_URL}: a regex is restarted at every
     * position, so output that merely LOOKS like a scheme ("aaa...a:@") costs O(n^2) - measured at
     * 85 s for 100k characters. This walk visits each character a bounded number of times.
     *
     * @param text git's captured output (may be {@code null})
     * @return the output with every URL userinfo replaced
     */
    static String redactCredentialUrls(String text)
    {
        if (text == null || !hasCredentialMarker(text))
        {
            return text;
        }
        StringBuilder redacted = null;
        int copiedUpTo = 0;
        int marker = text.indexOf(SCHEME_SEPARATOR);
        while (marker >= 0)
        {
            if (!hasSchemeBefore(text, marker))
            {
                marker = text.indexOf(SCHEME_SEPARATOR, marker + SCHEME_SEPARATOR.length());
                continue;
            }
            int authorityStart = marker + SCHEME_SEPARATOR.length();
            // Computed ONCE per URL and handed to every scanner below: recomputing it inside each of
            // them would rescan the rest of the output for every URL, which is quadratic on a long
            // one. The loop then jumps straight to this boundary, so each character is visited a
            // bounded number of times.
            int limit = urlLimit(text, authorityStart);
            int userinfoEnd = userinfoEnd(text, authorityStart, limit);
            if (userinfoEnd >= 0)
            {
                redacted = appendRange(redacted, text, copiedUpTo, authorityStart).append("***@"); //$NON-NLS-1$
                copiedUpTo = userinfoEnd + 1;
            }
            // A credential can also ride in the QUERY ('...repo.git?access_token=<secret>'), where
            // there is no '@' at all. The whole query is replaced: telling a secret parameter from a
            // harmless one would mean keeping a list of every service's parameter names.
            // From the EARLIEST of '?' and '#': a fragment hides a credential just as well
            // ('...repo.git#access_token=<secret>'), and a '?' INSIDE that fragment must not make the
            // redaction start after the secret.
            int scanFrom = Math.max(copiedUpTo, authorityStart);
            int queryStart = delimiterStart(text, scanFrom, limit);
            if (queryStart >= 0)
            {
                redacted = appendRange(redacted, text, copiedUpTo, queryStart + 1).append("***"); //$NON-NLS-1$
                copiedUpTo = queryEnd(text, queryStart + 1, limit);
            }
            marker = text.indexOf(SCHEME_SEPARATOR, Math.max(copiedUpTo, limit));
        }
        if (redacted == null)
        {
            return text;
        }
        return redacted.append(text, copiedUpTo, text.length()).toString();
    }

    /** Allocates the output buffer only once a replacement is needed. */
    private static StringBuilder appendRange(StringBuilder output, String text, int start, int end)
    {
        StringBuilder result = output == null ? new StringBuilder(text.length()) : output;
        return result.append(text, start, end);
    }

    private static boolean hasCredentialMarker(String text)
    {
        return text.indexOf('@') >= 0 || text.indexOf('?') >= 0 || text.indexOf('#') >= 0;
    }

    /**
     * ASCII whitespace, exactly what a regex {@code \s} matches without {@code UNICODE_CHARACTER_CLASS}.
     * Deliberately NOT {@link Character#isWhitespace}: a Unicode space inside a URL's userinfo must not
     * end the scan, or {@code https://secret<U+2003>name@host} would keep its secret.
     *
     * @param c the character to test
     * @return {@code true} for space, tab, newline, vertical tab, form feed and carriage return
     */
    static boolean isAsciiWhitespace(char c)
    {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    /**
     * Whether the characters immediately before {@code marker} form a URL scheme.
     *
     * @param text the output being scanned
     * @param marker the index of {@value #SCHEME_SEPARATOR}
     * @return {@code true} when a scheme run ending at {@code marker} contains a letter
     */
    static boolean hasSchemeBefore(String text, int marker)
    {
        boolean sawLetter = false;
        for (int i = marker - 1; i >= 0; i--)
        {
            char c = text.charAt(i);
            if (!isSchemeChar(c))
            {
                break;
            }
            sawLetter = sawLetter || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        }
        return sawLetter;
    }

    /** Finds the first query or fragment delimiter before whitespace or the next URL. */
    static int delimiterStart(String text, int from, int limit)
    {
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == '?' || c == '#')
            {
                return i;
            }
            if (isAsciiWhitespace(c))
            {
                return -1;
            }
        }
        return -1;
    }

    /**
     * Where the URL that starts at {@code from} must stop being scanned: at the scheme of the NEXT
     * URL, if one follows without whitespace between them ({@code https://a/x,https://b/y}), else at
     * the end of the text. Without this bound a query search would run into the next URL and swallow
     * it - along with the credential it may carry.
     *
     * @param text the output being scanned
     * @param from the index inside the current URL
     * @return the exclusive upper bound for this URL
     */
    static int urlLimit(String text, int from)
    {
        // Whether the scan is already inside this URL's query/fragment: there '=' and '&' join the
        // value ('?token=secret://tail' is ONE url), while in the plain part of the text they
        // separate things ('a=https://tok@host' is TWO). Tracking that is what keeps the redaction
        // from either stopping before a secret or swallowing the next URL whole.
        boolean inQueryOrFragment = false;
        for (int i = from; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (isAsciiWhitespace(c))
            {
                // The URL ended: what follows is plain text again, where '=' separates rather than
                // joins. Without this reset, one '?' anywhere would hide every later URL.
                inQueryOrFragment = false;
                continue;
            }
            if (c == '?' || c == '#')
            {
                inQueryOrFragment = true;
                continue;
            }
            if (!text.startsWith(SCHEME_SEPARATOR, i))
            {
                continue;
            }
            int next = nextSchemeStart(text, from, i, inQueryOrFragment);
            if (next >= 0)
            {
                return next;
            }
        }
        return text.length();
    }

    private static int nextSchemeStart(String text, int from, int marker, boolean inQueryOrFragment)
    {
        int start = marker;
        while (start > 0 && isSchemeChar(text.charAt(start - 1)))
        {
            start--;
        }
        if (start <= from)
        {
            return -1;
        }
        char before = text.charAt(start - 1);
        if (isUrlSeparator(before) || (!inQueryOrFragment && (before == '=' || before == '&')))
        {
            return start;
        }
        return -1;
    }

    /** Whether a character can separate two URLs in git's output. */
    private static boolean isUrlSeparator(char c)
    {
        return isAsciiWhitespace(c) || c == ',' || c == ';' || c == '(' || c == ')' || c == '<'
            || c == '>' || c == '"' || c == '\'' || c == '[' || c == ']' || c == '|';
    }

    /** Whether a character may appear in a URL scheme. */
    static boolean isSchemeChar(char c)
    {
        return (Character.isLetterOrDigit(c) && c < 128) || c == '+' || c == '.' || c == '-';
    }

    /**
     * Finds where a URL's query ends - at whitespace, at the start of the NEXT URL, or at the end of
     * the text.
     *
     * @param text the output being scanned
     * @param from the index just after the {@code ?}
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the first character that is no longer part of the query
     */
    static int queryEnd(String text, int from, int limit)
    {
        for (int i = from; i < limit; i++)
        {
            if (isAsciiWhitespace(text.charAt(i)))
            {
                return i;
            }
        }
        return limit;
    }

    /**
     * Finds the {@code @} that closes a URL's userinfo.
     *
     * @param text the output being scanned
     * @param from the index just after {@value #SCHEME_SEPARATOR}
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the LAST {@code @} before the authority ends, or {@code -1} when this URL
     *         carries no userinfo
     */
    static int userinfoEnd(String text, int from, int limit)
    {
        int lastAt = -1;
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == '@')
            {
                // Keep going: git accepts an email-style user name, so
                // 'https://user@example.com:token@host/r.git' has its REAL separator at the last '@'.
                // Stopping at the first would leave ':token' in the output.
                lastAt = i;
                continue;
            }
            if (c == '/' || c == '?' || c == '#' || isAsciiWhitespace(c))
            {
                return lastAt;
            }
        }
        return lastAt;
    }
}
