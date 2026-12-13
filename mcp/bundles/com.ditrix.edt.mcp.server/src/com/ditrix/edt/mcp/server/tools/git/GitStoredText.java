/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

/** Checks for credentials that would survive redaction of stored remote text. */
final class GitStoredText
{
    private GitStoredText()
    {
    }

    /**
     * Walks stored text the way {@link GitRedaction#redactCredentialUrls} walks git's output, and asks of each
     * region whether a credential there could be masked.
     * <p>
     * The redaction recognises a URL only at a {@code ://} with a scheme in front of it
     * ({@link GitRedaction#hasSchemeBefore}); everything else is plain text it never touches. So the walk splits
     * the text the same way and judges the two kinds differently:
     * <ul>
     * <li>a URL's AUTHORITY - {@link GitUrls#unmaskableAuthority}, the reach the redaction's own userinfo
     * scan has;</li>
     * <li>plain text - {@link #unmaskedRegionCarriesCredential}, where nothing is masked at all.</li>
     * </ul>
     * The ONLY thing skipped is what the redaction really does cover: a URL's query or fragment,
     * which it masks whole ({@code ...r.git?***}). Everything else - the URL's PATH, and whatever
     * follows the URL before the next one - goes back to the plain-text rule, because the redaction
     * does nothing there either. Skipping to a URL's {@link GitRedaction#urlLimit} instead would blind the walk
     * to a credential parked behind it: that bound deliberately runs past whitespace, so
     * {@code https://clean/r.git user:s3cr3t@host:path} would be swallowed whole by the first URL.
     * <p>
     * Judged by index throughout, never on a substring: the name of a subsection is untrusted text of
     * unbounded length, and copying its tail before deciding would let it charge the check for its
     * whole size. The walk is linear - the spans it judges are disjoint and the cursor only moves
     * forward, by at least one URL per turn.
     *
     * @param text the stored text
     * @return {@code true} when some credential in it would reach the caller unmasked
     */
    static boolean carriesUnmaskableCredential(String text)
    {
        int plainFrom = 0;
        int cursor = 0;
        while (true)
        {
            int marker = nextUrlMarker(text, cursor);
            if (marker < 0)
            {
                return unmaskedRegionCarriesCredential(text, plainFrom, text.length());
            }
            if (unmaskedRegionCarriesCredential(text, plainFrom, marker))
            {
                return true;
            }
            int authorityStart = marker + GitRedaction.SCHEME_SEPARATOR.length();
            // The same bound the redaction computes once per URL, and for the same reason: without
            // it a scan would run on into the NEXT URL.
            int limit = GitRedaction.urlLimit(text, authorityStart);
            int authorityEnd = GitUrls.gitAuthorityEnd(text, authorityStart, limit);
            if (GitUrls.unmaskableAuthority(text, authorityStart, authorityEnd, true))
            {
                return true;
            }
            plainFrom = nextUnmaskedOffset(text, authorityStart, authorityEnd, limit);
            if (plainFrom < 0)
            {
                return true;
            }
            cursor = limit;
        }
    }

    /** Returns the first offset after the masked region, or -1 if a credential would leak. */
    private static int nextUnmaskedOffset(String text, int authorityStart, int authorityEnd, int limit)
    {
        // Where the redaction looks for the query, computed the way IT computes it: from just
        // past a userinfo it managed to mask, else from the start of the authority. Starting
        // anywhere else - at the end of the authority, say - would find a '?' the redaction's
        // own scan never reaches, because that scan stops at the first whitespace: in
        // 'https://host name/r.git?user:pass@evil' it gives up at the space and masks NOTHING,
        // while a scan begun at the path would take the tail for a masked query and skip it.
        int userinfo = GitRedaction.userinfoEnd(text, authorityStart, limit);
        int scanFrom = userinfo < 0 ? authorityStart : userinfo + 1;
        int query = GitRedaction.delimiterStart(text, scanFrom, limit);
        if (query < 0)
        {
            return unreachableDelimiter(text, scanFrom, limit) ? -1 : authorityEnd;
        }
        // The redaction copies the delimiter itself and replaces what follows it.
        int maskedFrom = query + 1;
        if (authorityEnd < maskedFrom
            && unmaskedRegionCarriesCredential(text, authorityEnd, maskedFrom))
        {
            return -1;
        }
        // Masked whole by the redaction, so nothing in it can reach the caller unmasked.
        return Math.max(authorityEnd, GitRedaction.queryEnd(text, maskedFrom, limit));
    }

    /**
     * Whether this URL carries a {@code ?} or {@code #} that {@link GitRedaction#redactCredentialUrls}'s own
     * query scan cannot get to.
     * <p>
     * That scan stops at the first ASCII whitespace ({@link GitRedaction#delimiterStart}), so whitespace in the
     * AUTHORITY blinds it to everything behind - including a query it would otherwise have masked
     * whole. {@code https://exa mple.com/repo.git?access_token=<secret>} is the shape: no
     * {@code @} anywhere, so the userinfo rule never fires, and the token is printed as it stands.
     * <p>
     * Asked only when the reachable scan found nothing, and answered by looking for the same two
     * delimiters WITHOUT stopping at whitespace. So the rule is not "a query is suspicious" - it is
     * the reach of the redaction again: a query it reaches stays its business (the declared
     * query/fragment boundary is untouched, {@code https://example.com/r.git?access_token=sec ret}
     * is still not refused here), and a query it cannot reach becomes ours.
     * <p>
     * No guess about the CONTENT is made, deliberately. The redaction masks a query wholesale
     * because telling {@code access_token} from {@code depth} would mean keeping a list of every
     * service's parameter names; a check that refused only the "token-looking" ones would be that
     * list by another name. So {@code https://exa mple.com/repo.git?depth=1} is refused too - and
     * that costs nothing real: whitespace before the first {@code /} is whitespace in the HOST, and
     * such a remote cannot fetch at all ({@code fatal: unable to access '...': URL using
     * bad/illegal format} - measured on git 2.35.1). There is no healthy value of this shape.
     *
     * @param text the text being walked
     * @param from where the redaction's own scan began
     * @param limit where this URL stops
     * @return {@code true} when a delimiter sits behind the point that scan gave up at
     */
    private static boolean unreachableDelimiter(String text, int from, int limit)
    {
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == '?' || c == '#')
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The next {@code ://} the redaction would treat as a URL - one with a scheme in front of it.
     *
     * @param text the text being walked
     * @param from the index to start looking at
     * @return the index of the separator, or {@code -1} when no URL follows
     */
    private static int nextUrlMarker(String text, int from)
    {
        for (int marker = text.indexOf(GitRedaction.SCHEME_SEPARATOR, from); marker >= 0;
            marker = text.indexOf(GitRedaction.SCHEME_SEPARATOR, marker + GitRedaction.SCHEME_SEPARATOR.length()))
        {
            if (GitRedaction.hasSchemeBefore(text, marker))
            {
                return marker;
            }
        }
        return -1;
    }

    /**
     * Whether {@code text[from, to)} - a run the redaction leaves untouched - carries a credential.
     * <p>
     * Two shapes count, and they are judged by DIFFERENT rules because they mark a credential
     * differently:
     * <ul>
     * <li>a {@code scheme://} URL sitting inside this run ({@link #urlUserinfoHere}): the redaction
     * skipped it - its per-URL bound had already run past it - so ANY {@code @} in that URL's
     * authority reaches the caller verbatim. That is the same rule
     * {@link GitUrls#unmaskableAuthority} applies at the top level minus the "can the redaction reach it"
     * question, which here is already answered NO. Requiring a password marker here would judge the
     * very same text more leniently than the top level does, purely because of where it sits:
     * {@code https://clean/r/https://<token>@host/x.git} is printed whole, and a bare token is
     * exactly what a URL userinfo carries;</li>
     * <li>everything else - scp-like or plain text ({@link #schemelessCredential}), where a
     * {@code :} is what tells a login from a secret.</li>
     * </ul>
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when the run carries a credential nothing would mask
     */
    private static boolean unmaskedRegionCarriesCredential(String text, int from, int to)
    {
        return urlUserinfoHere(text, from, to) || schemelessCredential(text, from, to);
    }

    /**
     * Whether some {@code scheme://} URL inside {@code text[from, to)} carries a userinfo.
     * <p>
     * Only reached for a region the redaction does not scan, so there is nothing to weigh: an
     * {@code @} before the authority ends is a credential that will be printed as it stands. The
     * authority ends where a URL's authority always ends - at {@code /}, {@code ?}, {@code #},
     * whitespace or the end of the run - and a {@code ://} with no scheme in front of it is not a
     * URL to the redaction, so it is not one here either.
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when such a URL carries a userinfo
     */
    private static boolean urlUserinfoHere(String text, int from, int to)
    {
        // Two characters BACK, because a region can begin inside a separator: the URL before it
        // ends its authority at the first '/', and that slash can be the first one of a nested
        // '://'. Starting at 'from' would step over the marker in
        // 'https://https://<token>@host/x.git' and see nothing. Nothing earlier can be re-judged
        // this way - a region begins at least one character past its own URL's separator.
        int search = Math.max(0, from - (GitRedaction.SCHEME_SEPARATOR.length() - 1));
        for (int marker = text.indexOf(GitRedaction.SCHEME_SEPARATOR, search); marker >= 0 && marker < to;
            marker = text.indexOf(GitRedaction.SCHEME_SEPARATOR, marker + GitRedaction.SCHEME_SEPARATOR.length()))
        {
            if (!GitRedaction.hasSchemeBefore(text, marker))
            {
                continue;
            }
            int authorityStart = marker + GitRedaction.SCHEME_SEPARATOR.length();
            // The SAME judge and the SAME boundary the top level uses. The one thing this position
            // changes is a FACT, not a rule: the redaction never scans this URL, so the "would its
            // walk reach the '@'" half cannot save anything here.
            if (GitUrls.unmaskableAuthority(text, authorityStart, GitUrls.gitAuthorityEnd(text, authorityStart, to),
                false))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code text[from, to)} - a run the redaction treats as plain text, not as a URL -
     * carries a credential. There it masks NOTHING, so the only question left is whether something
     * in it IS one.
     * <p>
     * The marker is the same one {@link GitSshLogin#isPlainSshUser} already rules by on the input side: a
     * {@code :} (percent-encoded or not) between the {@code @} and the path separator in front of it.
     * That is what tells git's documented scp-like remote {@code git@github.com:owner/repo.git} - a
     * login, not a secret, and one the tool's own guide recommends - from
     * {@code user:s3 cr@example.com:path}, which git accepts just as readily and {@code remote -v}
     * prints verbatim because there is no {@code scheme://} for the redaction to find.
     * <p>
     * Whitespace deliberately does NOT end the candidate, where {@code /} and {@code \} do. A path
     * separator cannot occur inside a userinfo, so it really does start a new one - that is what
     * keeps a local remote such as {@code C:\repos\my@project} out of the refusal - while whitespace
     * INSIDE the candidate is the very thing that hides the rest of it from every scan the redaction
     * makes. Ending the run there would read {@code user:s3 cr@host} as the harmless {@code cr@host}.
     * <p>
     * A {@code :} with no {@code @} behind it is not judged at all: an scp-like remote and a Windows
     * path are both full of them, and it is the {@code @} that turns what precedes it into a
     * userinfo. What this cannot catch is the same thing nothing can - a secret that is not marked as
     * one, a bare token standing in for a login.
     * <p>
     * That last limit is also why the marker is not worth hardening against evasion. This asks what
     * a stored value IS, for the operator who parked a credential in it by accident; whoever can
     * WRITE the configuration can store the same secret unmarked ({@code ghp_token@host}), which no
     * predicate can tell from a login - so a spelling that dodges the {@code :} buys nothing the
     * unmarked one does not already give.
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when the run carries a credential nothing would mask
     */
    private static boolean schemelessCredential(String text, int from, int to)
    {
        boolean password = false;
        for (int i = from; i < to; i++)
        {
            char c = text.charAt(i);
            if (c == '/' || c == '\\')
            {
                password = false;
            }
            else if (c == '@' && password)
            {
                return true;
            }
            else if (GitSshLogin.isPasswordMarkerAt(text, i, to))
            {
                password = true;
            }
        }
        return false;
    }
}
