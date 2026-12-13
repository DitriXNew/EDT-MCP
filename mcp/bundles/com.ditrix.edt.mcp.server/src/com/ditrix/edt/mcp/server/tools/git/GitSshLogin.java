/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.Locale;
import java.util.Set;

/** Distinguishes a plain SSH login from embedded credentials in a remote. */
final class GitSshLogin
{
    private GitSshLogin()
    {
    }

    /**
     * The schemes for which a userinfo without a password marker is a LOGIN, not a credential -
     * git's documented SSH remote spelling. One list, asked by {@link #isPlainSshUser} on the input
     * side and by {@link #isPlainSshLogin} on the stored side.
     */
    private static final Set<String> SSH_SCHEMES =
        Set.of("ssh", "git+ssh", "ssh+git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Length of the longest {@link #SSH_SCHEMES} entry, so a scheme run can be rejected uncopied. */
    private static final int LONGEST_SSH_SCHEME_CHARS = 7;

    /**
     * Whether the userinfo of the URL at {@code separator} is git's documented SSH LOGIN rather
     * than a credential - the same question {@link #isPlainSshUser} answers for a whole token, asked
     * by index for a URL sitting inside other text.
     * <p>
     * It has to be asked here too, or the tool would judge one spelling by two rules: the input
     * guard accepts {@code ssh://git@host/repo.git} - it is the alternative the guide recommends -
     * while a refusal on every nested {@code @} would reject that very URL for standing in another
     * one's path. For http(s) any userinfo stays a credential, because that is where a token rides.
     *
     * @param text the text being walked
     * @param separator the index of this URL's {@value GitRedaction#SCHEME_SEPARATOR}
     * @param userinfoStart the first index after it
     * @param at the index of the {@code @} that closes the userinfo
     * @return {@code true} when this is a plain ssh user name
     */
    static boolean isPlainSshLogin(String text, int separator, int userinfoStart, int at)
    {
        if (at <= userinfoStart || carriesPasswordMarker(text, userinfoStart, at))
        {
            return false;
        }
        int schemeStart = separator;
        while (schemeStart > 0 && GitRedaction.isSchemeChar(text.charAt(schemeStart - 1)))
        {
            schemeStart--;
        }
        // Bounded before any copy: a scheme longer than the longest ssh spelling cannot be one, and
        // the run in front of a separator is untrusted text of any length.
        if (separator - schemeStart > LONGEST_SSH_SCHEME_CHARS)
        {
            return false;
        }
        return SSH_SCHEMES.contains(text.substring(schemeStart, separator).toLowerCase(Locale.ROOT));
    }

    /**
     * Whether a userinfo URL is the ordinary SSH remote form rather than an embedded credential.
     * <p>
     * {@code ssh://[user@]server/project.git} is how git documents an SSH remote, and an explicit
     * user (or a non-default port) needs exactly that spelling - refusing it would break the very
     * alternative this tool's guide recommends. A PASSWORD is still refused
     * ({@code ssh://user:secret@host}), and for http(s) any userinfo stays refused: that is where a
     * token rides, commonly as the user name itself.
     *
     * @param value the token being checked
     * @return {@code true} when this is a plain {@code user@} ssh URL
     */
    static boolean isPlainSshUser(String value)
    {
        int marker = value.indexOf(GitRedaction.SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return false;
        }
        if (!SSH_SCHEMES.contains(value.substring(0, marker).toLowerCase(Locale.ROOT)))
        {
            return false;
        }
        int authorityStart = marker + GitRedaction.SCHEME_SEPARATOR.length();
        // The userinfo runs to the LAST '@' before the authority ends: git accepts an email-style
        // user name, so 'ssh://user@example.com:secret@host/r.git' hides its password after the
        // first one. Taking the first '@' would let exactly that through.
        int authorityEnd = authorityStart;
        while (authorityEnd < value.length() && value.charAt(authorityEnd) != '/'
            && value.charAt(authorityEnd) != '?' && value.charAt(authorityEnd) != '#'
            && !GitRedaction.isAsciiWhitespace(value.charAt(authorityEnd)))
        {
            authorityEnd++;
        }
        int at = value.lastIndexOf('@', authorityEnd - 1);
        if (at < authorityStart)
        {
            return false;
        }
        // A ':' anywhere in the userinfo is a password - a credential wherever it rides. Percent
        // encoding counts: git decodes '%3A' back to ':', so the encoded spelling is refused too.
        // The same marker rules the stored side (schemelessCredential), and deliberately so: one
        // doctrine about what tells a login from a secret, not two that could drift apart.
        return at > authorityStart && !carriesPasswordMarker(value, authorityStart, at);
    }

    /**
     * Whether {@code text[from, to)} - a candidate userinfo - is marked as carrying a PASSWORD.
     * <p>
     * The mark is a {@code :}, encoded or not. It is what separates git's documented
     * {@code ssh://user@host} and {@code git@github.com:owner/repo.git} - a login this tool's own
     * guide recommends - from {@code user:secret@host}. A secret that is not marked as one (a bare
     * token standing in for the login) cannot be told from an ordinary name by anything.
     *
     * @param text the text the candidate sits in
     * @param from the first index of the candidate
     * @param to the index the candidate stops before
     * @return {@code true} when a password marker is present
     */
    private static boolean carriesPasswordMarker(String text, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (isPasswordMarkerAt(text, i, to))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a password marker - a {@code :}, or its percent-encoded spelling - starts at
     * {@code at}. The one place the marker is spelled out; both sides of the tool ask here.
     * <p>
     * {@code %3A} counts for two different reasons on the two sides, and only the first is about
     * git's own parsing: in a {@code scheme://} URL git DECODES it back into a {@code :}, so
     * {@code ssh://user%3Apass@host} really does carry a password ({@link #isPlainSshUser}). In the
     * schemeless scp-like form it decodes nothing - the whole {@code user%3Apass@host} goes to ssh
     * as written - and the marker is kept there for what it says about the VALUE: a {@code :} that
     * someone escaped is still a {@code :} somebody wrote, and the text is printed either way.
     *
     * @param text the text being scanned
     * @param at the index to test
     * @param to the index the scan stops before
     * @return {@code true} when a marker starts here
     */
    static boolean isPasswordMarkerAt(String text, int at, int to)
    {
        char c = text.charAt(at);
        return c == ':' || (c == '%' && at + 2 < to && text.charAt(at + 1) == '3'
            && (text.charAt(at + 2) == 'a' || text.charAt(at + 2) == 'A'));
    }
}
