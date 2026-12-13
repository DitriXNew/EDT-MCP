/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

/** URL authority and credential checks shared by input validation and stored remote checks. */
final class GitUrls
{
    private GitUrls()
    {
    }

    /**
     * Whether the text carries a C0 control character or DEL.
     *
     * @param value the text to inspect
     * @return {@code true} when a control character is present
     */
    static boolean hasControlCharacter(String value)
    {
        for (int i = 0; i < value.length(); i++)
        {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F)
            {
                return true;
            }
        }
        return false;
    }

    // ==================== un-maskable credential URLs ====================

    /**
     * The AUTHORITY of a URL: everything from just after the first {@code ://} up to the first
     * {@code /}, {@code ?}, {@code #} or the end of the string.
     * <p>
     * Deliberately does NOT stop at whitespace, unlike every scanner the redaction uses to FIND a
     * credential ({@link GitRedaction#urlLimit} does not stop there either, but it only bounds where one URL
     * ends, it never locates a secret): finding the whitespace INSIDE the authority is the whole
     * point here. A string without a {@code ://} has no authority to inspect (the scp-like
     * {@code user@host:path} form included), so it yields {@code null}.
     * <p>
     * This is the RFC-shaped reading, used by the INPUT guard - where a URL carrying a {@code ?} or a
     * {@code #} is refused by the query/fragment rule anyway. The stored-remote refusal needs git's
     * wider reading instead: see {@link #unmaskableCredentialUrl}.
     *
     * @param url the candidate URL (may be {@code null})
     * @return the authority, or {@code null} when the string carries no {@code ://}
     */
    static String authorityOf(String url)
    {
        if (url == null)
        {
            return null;
        }
        int marker = url.indexOf(GitRedaction.SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return null;
        }
        int start = marker + GitRedaction.SCHEME_SEPARATOR.length();
        int end = start;
        while (end < url.length())
        {
            char c = url.charAt(end);
            if (c == '/' || c == '?' || c == '#')
            {
                break;
            }
            end++;
        }
        return url.substring(start, end);
    }

    /**
     * Whether a URL's authority carries ASCII whitespace or a C0/DEL control character.
     * <p>
     * The two halves of that class are refused for DIFFERENT reasons, and merging them into one
     * sentence would invite narrowing - or widening - the check on a wrong premise. ASCII whitespace
     * really does end every scan {@link GitRedaction#redactCredentialUrls} makes FOR a credential:
     * {@link GitRedaction#userinfoEnd}, {@link GitRedaction#queryEnd} and the {@link GitRedaction#delimiterStart}
     * all stop at {@link GitRedaction#isAsciiWhitespace}, so a
     * credential sitting behind one cannot be masked at all - that is the leak this guard exists for.
     * A C0 control that is not whitespace, and DEL, end NONE of those scans (such a URL is masked
     * correctly today); they are refused because they can never occur in a legitimate authority,
     * because what git resolves out of one is not something this tool models, and because a raw
     * control character must not travel into the response, the EDT log and the request history.
     * <p>
     * ASCII-only on purpose ({@link GitRedaction#isAsciiWhitespace}): a Unicode space such as U+2003 ends no scan
     * either, but unlike a control character it can legitimately sit inside a password, so a
     * credential carrying one is still REDACTED and must not be refused here.
     *
     * @param url the candidate URL (may be {@code null})
     * @return {@code true} when the authority carries ASCII whitespace or a control character
     */
    static boolean authorityHasWhitespaceOrControl(String url)
    {
        String segment = authorityOf(url);
        return segment != null && hasWhitespaceOrControl(segment, 0, segment.length());
    }

    /**
     * Whether {@code text[from, to)} carries ASCII whitespace or a C0/DEL control character.
     * <p>
     * Judged by index rather than on a substring: the stored-remote walk runs on configuration text
     * of unbounded length, and copying a slice out of it before deciding would let a hostile name
     * charge the check for its whole size.
     *
     * @param text the text to inspect
     * @param from the first index to look at
     * @param to the index to stop before
     * @return {@code true} when one of those characters is present
     */
    private static boolean hasWhitespaceOrControl(String text, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            char c = text.charAt(i);
            if (GitRedaction.isAsciiWhitespace(c) || c < 0x20 || c == 0x7F)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a URL carries a credential this tool cannot be trusted to mask - the single-URL
     * spelling of {@link #unmaskableAuthority}, which is where the rule itself lives.
     * <p>
     * The authority is taken as GIT delimits it: everything from just after the first {@code ://} up
     * to the first {@code /}, or to the end of the string. Wider than {@link #authorityOf} on
     * purpose. RFC 3986 ends an authority at {@code ?} and {@code #} as well; this scan runs on to
     * the first {@code /}. NOT because git would read such a URL as a credential - it does not: git
     * ends the host portion at the first of {@code /}, {@code ?} and {@code #} too, so for
     * {@code https://user:s3cr3t?x@example.com/r.git} it sends no credential at all and takes
     * {@code user:s3cr3t} for the HOST. The reason is the REDACTION: its userinfo scan
     * ({@link GitRedaction#userinfoEnd}) bails at that same {@code ?} and so finds no {@code @} at all, leaving
     * {@link GitRedaction#redactCredentialUrls} to mask what it takes for a query and emit
     * {@code https://user:s3cr3t?***} - the whole secret verbatim. Judging a stored URL by the RFC
     * shape would not even SEE the {@code @} of that one, and would let it past the refusal.
     * <p>
     * Production judges stored text through {@link GitStoredText#carriesUnmaskableCredential}, which walks it by
     * index and never copies a slice; this named form states the rule for one URL and is what the
     * tests use as a positive control.
     *
     * @param url the candidate URL (may be {@code null})
     * @return {@code true} when the URL carries a credential this tool cannot mask
     */
    static boolean unmaskableCredentialUrl(String url)
    {
        if (url == null)
        {
            return false;
        }
        int marker = url.indexOf(GitRedaction.SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return false;
        }
        int start = marker + GitRedaction.SCHEME_SEPARATOR.length();
        return unmaskableAuthority(url, start, gitAuthorityEnd(url, start, url.length()), true);
    }

    /**
     * Whether an authority holds a userinfo the redaction cannot be trusted to mask. THE rule -
     * there is no second one anywhere in this check.
     * <p>
     * Every authority is judged here, wherever it sits, and by the same boundary
     * ({@link #gitAuthorityEnd}). A URL standing in another URL's path used to get its own,
     * slightly different, parallel version of this logic, and four review rounds in a row found the
     * next place where the two spellings disagreed. What position may change is one FACT, passed in
     * as {@code redactionScans}: whether {@link GitRedaction#redactCredentialUrls} looks at this URL at all. It
     * changes no rule.
     * <p>
     * In order, and each step is the same for every caller:
     * <ol>
     * <li>NO userinfo - no {@code @} before the authority ends - and there is nothing to protect,
     * whoever reads it. An authority with whitespace but no {@code @} is an odd host, not a
     * secret, and refusing it would be an outage for no gain. The {@code @} taken is the LAST one,
     * git's own reading: an email-style user name means
     * {@code user@corp.com:secret@host} closes its userinfo at the second.</li>
     * <li>ASCII whitespace or a control character in the authority - refused wherever it sits and
     * whoever is reading. Every scan {@link GitRedaction#redactCredentialUrls} makes FOR a credential stops
     * there, so {@code https://user@ho st:s3cr3t@example.com/r.git} is masked only to the FIRST
     * {@code @} and hands {@code :s3cr3t@} out verbatim; and no legitimate authority carries
     * either character.</li>
     * <li>git's documented SSH LOGIN ({@link GitSshLogin#isPlainSshLogin}) - {@code ssh://git@host/r.git}, a
     * user name with no password marker. Not a secret, so nothing to mask and nothing to refuse.
     * The input guard accepts exactly this spelling; refusing it here would judge one form by two
     * rules.</li>
     * <li>What is left IS a credential, and it survives only if the redaction really will mask it.
     * That needs BOTH: that the redaction scans this URL ({@code redactionScans}), and that its own
     * walk reaches the {@code @} ({@link #redactionFindsUserinfo}) - a {@code ?} or {@code #} in
     * front of it stops {@link GitRedaction#userinfoEnd}, which then reports "no userinfo" while the query
     * branch masks only what FOLLOWS, so {@code https://user:s3cr3t?x@example.com/r.git} comes out
     * as {@code https://user:s3cr3t?***}. When the {@code @} comes first nothing is hidden and
     * {@code https://user:s3cr3t@host?to=a@b} is not refused.</li>
     * </ol>
     * Step 4 is about the REDACTION's reach, not about who owns the secret, so it also refuses a
     * credential-free {@code https://example.com?to=a@b}, whose verbatim prefix is a mere host.
     * Telling that prefix from {@code user:s3cr3t} would mean guessing; and the input guard in
     * {@link GitCommand#parseCommand} rejects every remote URL carrying a {@code ?} or {@code #} anyway.
     * <p>
     * So the whole matrix reduces to one row per position, differing only where the FACT differs:
     * <table border="1">
     * <caption>authority x position</caption>
     * <tr><th>authority</th><th>top level (scanned)</th><th>nested (not scanned)</th></tr>
     * <tr><td>whitespace in it</td><td>REFUSE</td><td>REFUSE</td></tr>
     * <tr><td>{@code ssh://git@host} login</td><td>allow</td><td>allow</td></tr>
     * <tr><td>bare {@code <token>@host}</td><td>allow - masked</td><td>REFUSE - nothing masks it</td></tr>
     * <tr><td>{@code user:pass@host}</td><td>allow - masked</td><td>REFUSE - nothing masks it</td></tr>
     * <tr><td>whitespace in it, then a {@code ?} / {@code #}</td><td colspan="2">REFUSE - the
     * redaction's query scan cannot get past the whitespace, so the query it would have masked
     * whole is printed instead ({@link GitStoredText#unreachableDelimiter}). A query it CAN reach stays its
     * business.</td></tr>
     * </table>
     * A control character is refused by step 2 here and, when no userinfo makes this predicate fire
     * at all, by {@link #storedTextFlaw} one level up - see {@link #authorityHasWhitespaceOrControl}.
     *
     * @param text the text the authority sits in
     * @param start the first index of the authority
     * @param end the index the authority stops before
     * @param redactionScans whether {@link GitRedaction#redactCredentialUrls} scans the URL this authority
     *            belongs to - a fact about where it sits, never a different rule
     * @return {@code true} when the authority carries a credential this tool cannot mask
     */
    static boolean unmaskableAuthority(String text, int start, int end, boolean redactionScans)
    {
        // The LAST '@' before the authority ends, the separator git itself reads: an email-style
        // user name means 'user@corp.com:secret@host' closes its userinfo at the second one.
        int lastAt = -1;
        for (int i = start; i < end; i++)
        {
            if (text.charAt(i) == '@')
            {
                lastAt = i;
            }
        }
        if (lastAt < 0)
        {
            // No userinfo: nothing here is a secret, whoever reads it.
            return false;
        }
        if (hasWhitespaceOrControl(text, start, end))
        {
            // No legitimate authority carries either, and every scan the redaction makes FOR a
            // credential stops at whitespace - so this is un-maskable wherever it sits.
            return true;
        }
        if (GitSshLogin.isPlainSshLogin(text, start - GitRedaction.SCHEME_SEPARATOR.length(), start, lastAt))
        {
            // git's documented ssh remote. Not a secret, so there is nothing to mask or refuse.
            return false;
        }
        // What is left IS a credential. It survives only if the redaction will mask it, which takes
        // both: that the redaction scans this URL at all, and that its own walk reaches the '@'.
        return !redactionScans || !redactionFindsUserinfo(text, start, end);
    }

    /**
     * Where a URL's authority ends, as GIT delimits it - at the first {@code /}, or at
     * {@code limit}. The single boundary: every caller that judges an authority uses this one, so a
     * nested URL cannot end up measured differently from a top-level one.
     *
     * @param text the text being walked
     * @param authorityStart the first index after {@value GitRedaction#SCHEME_SEPARATOR}
     * @param limit the index this URL may not be scanned past
     * @return the index the authority stops before
     */
    static int gitAuthorityEnd(String text, int authorityStart, int limit)
    {
        int slash = text.indexOf('/', authorityStart);
        return slash < 0 || slash > limit ? limit : slash;
    }

    /**
     * Whether {@link GitRedaction#redactCredentialUrls} would locate this authority's userinfo separator at all.
     * <p>
     * Mirrors {@link GitRedaction#userinfoEnd}'s stop set: that walk takes the LAST {@code @} it passes and gives
     * up at the first {@code /}, {@code ?}, {@code #} or whitespace, so an {@code @} behind one of
     * those is invisible to it. The {@code /} is absent here because the authority has already been
     * cut there.
     *
     * @param text the text the authority sits in
     * @param start the first index of the authority
     * @param end the index the authority stops before
     * @return {@code true} when an {@code @} is reachable before the walk would stop
     */
    private static boolean redactionFindsUserinfo(String text, int start, int end)
    {
        for (int i = start; i < end; i++)
        {
            char c = text.charAt(i);
            if (c == '@')
            {
                return true;
            }
            if (c == '?' || c == '#' || GitRedaction.isAsciiWhitespace(c))
            {
                return false;
            }
        }
        return false;
    }

    /**
     * Why a stored remote may not be printed. Both reasons are derived from the same question - what
     * {@link GitRedaction#redactCredentialUrls} is able to do to the text before it reaches the caller - and they
     * are kept apart only so the refusal can say which one fired.
     */
    enum StoredRemoteFlaw
    {
        /** A credential the redaction would not mask (see {@link #unmaskableAuthority}). */
        UNMASKABLE_CREDENTIAL,

        /** A C0/DEL byte: the redaction masks credentials, it never removes a control character. */
        CONTROL_CHARACTER
    }

    /**
     * What, if anything, makes a piece of STORED configuration text unsafe to let git print - the one
     * predicate behind the stored-remote refusal, applied alike to a remote's name and to every URL
     * value stored for it, because {@code remote -v} puts them in the same output stream.
     * <p>
     * Derived from the output redaction's CAPABILITIES rather than from a list of URL shapes, which
     * is what keeps it from having to grow a case per spelling:
     * <ul>
     * <li>{@link GitRedaction#redactCredentialUrls} masks a userinfo only inside a {@code scheme://} URL whose
     * authority its own scan can walk, so a credential ANYWHERE else - or behind whitespace, or
     * behind a {@code ?} / {@code #} - is one it cannot mask, and is refused;</li>
     * <li>it never removes a control character, so a C0/DEL byte would reach the response verbatim
     * whatever else happens to the text - refused too, and for that different reason.</li>
     * </ul>
     * The credential half wins when both are present: it is the more specific diagnosis, and every
     * ASCII whitespace character except the plain space is itself a C0 byte, so testing controls
     * first would relabel the whitespace-split credentials this check was written for.
     *
     * @param text the stored text (may be {@code null})
     * @return the flaw, or {@code null} when the text may be printed
     */
    static StoredRemoteFlaw storedTextFlaw(String text)
    {
        if (text == null)
        {
            return null;
        }
        if (GitStoredText.carriesUnmaskableCredential(text))
        {
            return StoredRemoteFlaw.UNMASKABLE_CREDENTIAL;
        }
        if (hasControlCharacter(text))
        {
            return StoredRemoteFlaw.CONTROL_CHARACTER;
        }
        return null;
    }

}
