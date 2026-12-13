/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import com.ditrix.edt.mcp.server.host.Log;

/** Bounded process output, safe truncation and rendering of control bytes. */
final class GitOutput
{
    private GitOutput()
    {
    }

    /** Upper bound on the returned combined stdout+stderr, so a huge log/diff cannot flood the wire. */
    static final int MAX_OUTPUT_CHARS = 100_000;

    /** What {@link #escapeControlBytes} writes in front of the two hex digits. */
    private static final String ESCAPE_PREFIX = "\\x"; //$NON-NLS-1$

    /** Spare capacity for the first escapes, so the common case does not reallocate immediately. */
    private static final int ESCAPE_HEADROOM_CHARS = 16;

    /** @return a thread-safe snapshot of the drained output so far. */
    static String snapshot(OutputBuffer out)
    {
        return capture(out, false).text;
    }

    /**
     * The captured output AND the truncation flag that produced it, read under ONE lock.
     * <p>
     * Reading the flag separately after the snapshot has no happens-before edge to the drain thread
     * that sets it, so a late flip could report {@code truncated} for text the snapshot did not treat
     * as truncated.
     * <p>
     * This is also the ONE place where git's output is made safe to hand on, in this order: the
     * dangling-URL cut, the credential redaction, then {@link #escapeControlBytes}, then the budget.
     * <p>
     * <b>The escaping runs AFTER the redaction because that order is LOAD-BEARING</b>, not because it
     * is tidier. Escaping replaces a control byte with a backslash and three more characters, and
     * {@link GitRedaction#urlLimit} decides where one URL ends by finding the next {@code ://}, walking BACK over
     * its scheme characters and asking whether what stands in front of them separates two URLs. The
     * byte being replaced - VT, say - does separate them ({@link GitRedaction#isUrlSeparator}); the backslash put
     * in its place does not, and {@code x} plus the two hex digits are all scheme characters, so the
     * walk back runs into that backslash and the boundary is LOST. Escape first and
     * {@code https://public/path<VT>https://secret@host/repo} comes back with {@code secret} intact:
     * the second URL is swallowed into the first one's span, the first one's own scan stops at its
     * {@code /} having found no {@code @}, and the second URL is never examined at all. Pinned by
     * {@code GitCommandTest.testEscapingRunsAfterRedactionSoASecondUrlsCredentialIsStillMasked}.
     * <p>
     * The budget is re-checked AFTER escaping because {@link #MAX_OUTPUT_CHARS} is enforced by the
     * drain on what git PRINTED, and one byte becomes four characters. The cap exists to bound the
     * caller's context, so it bounds what is SENT: text that crosses it only once escaped is cut
     * back by {@link #cutToEscapeBoundary} and reported as truncated.
     *
     * @param out the shared output buffer
     * @param complete whether the drain finished, i.e. the buffer cannot be mid-write
     * @return both values, consistent with each other
     */
    static Capture capture(OutputBuffer out, boolean complete)
    {
        synchronized (out.monitor)
        {
            // The flag is read under the SAME lock the drain thread appends (and sets it) with: a
            // plain read could still see 'false' for a drain that is alive past join(), and the
            // half-written URL that flag guards would then be returned unredacted.
            String text = out.text.toString();
            boolean cut = out.truncated;
            // The dangling tail is dropped for an INCOMPLETE drain too, not only for cap-truncated
            // output: a background child can be mid-write when we capture, and a half-written
            // 'https://<secret' carries no '@' for the redaction to recognise.
            String safe = escapeControlBytes(
                GitRedaction.redactCredentialUrls(cut || !complete ? dropTruncatedUrlTail(text) : text));
            if (safe.length() > MAX_OUTPUT_CHARS)
            {
                // The escaping turned bytes into four characters each and pushed the text past the
                // cap the drain enforced on git's own output; the cap bounds what is SENT.
                safe = cutToEscapeBoundary(safe, MAX_OUTPUT_CHARS);
                cut = true;
            }
            return new Capture(safe, cut);
        }
    }

    /** Owns the output text, truncation flag and their shared monitor. */
    static final class OutputBuffer
    {
        private final Object monitor = new Object();
        final StringBuilder text = new StringBuilder();
        boolean truncated;
    }

    /** An output snapshot together with the truncation flag it was taken with. */
    static final class Capture
    {
        final String text;
        final boolean truncated;

        Capture(String text, boolean truncated)
        {
            this.text = text;
            this.truncated = truncated;
        }
    }

    /**
     * Escapes the control bytes git prints verbatim, as {@code \xNN} with two lowercase hex digits.
     * <p>
     * Git hands a commit message, an annotated-tag body, a diff hunk or a log line back BYTE FOR
     * BYTE - measured on git 2.35.1 - so an {@code ESC[31m} somebody committed is an ANSI command to
     * any client that renders this output in a terminal, and a {@code 0x01} is invisible to whatever
     * reads it. Every C0 character (0x00-0x1F) and DEL (0x7F) is escaped here EXCEPT tab, LF and CR:
     * those three ARE the structure of {@code status --short}, {@code diff} and {@code log}, and
     * escaping them would destroy the output instead of protecting it. Everything from 0x20 up
     * passes through untouched EXCEPT DEL: non-ASCII letters, emoji and surrogate pairs all survive
     * as they stand, and so do the C1 controls (0x80-0x9F), which this deliberately does not touch.
     * <p>
     * <b>The boundary</b>, stated the way {@code MarkdownUtils.inlineCode} states its own: the
     * backslash is NOT escaped. Output that literally spells the four characters {@code \x01} is
     * therefore indistinguishable from output that carried the byte, and no reader can tell them
     * apart. That ambiguity is accepted deliberately - escaping the backslash would rewrite every
     * Windows path and every literal {@code \n} in every commit message, which is far more invasive
     * than the ambiguity it would remove. This is a safeguard on how the output RENDERS, not a
     * reversible encoding: nothing here can be decoded back to the exact bytes git printed.
     *
     * @param text git's captured output, never {@code null}
     * @return the text with its control bytes escaped, or the SAME instance when none needed it
     */
    static String escapeControlBytes(String text)
    {
        int first = -1;
        for (int i = 0; i < text.length(); i++)
        {
            if (mustEscape(text.charAt(i)))
            {
                first = i;
                break;
            }
        }
        if (first < 0)
        {
            return text; // the ordinary case: no copy at all
        }
        StringBuilder escaped = new StringBuilder(text.length() + ESCAPE_HEADROOM_CHARS);
        escaped.append(text, 0, first);
        for (int i = first; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (mustEscape(c))
            {
                escaped.append(ESCAPE_PREFIX)
                    .append(Character.forDigit((c >> 4) & 0x0F, 16))
                    .append(Character.forDigit(c & 0x0F, 16));
            }
            else
            {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    /**
     * @param c a character of git's output
     * @return whether it is a control byte that must not travel to the caller as it stands
     */
    private static boolean mustEscape(char c)
    {
        // Tab, LF and CR are git's own structure and are deliberately exempt - see
        // escapeControlBytes.
        return (c < 0x20 || c == 0x7F) && c != '\t' && c != '\n' && c != '\r';
    }

    /**
     * Cuts escaped output back to {@code budget} characters without ever splitting a {@code \xNN}
     * escape.
     * <p>
     * The walk back skips anything that could be HALF an escape - a trailing backslash, a trailing
     * {@code \x}, a trailing {@code \x} plus one hex digit - so a reader never has to guess whether
     * the tail is data or a cut-off escape. A run of trailing backslashes is walked off entirely: at
     * a cut boundary a backslash cannot be told from the start of an escape this class produced, and
     * the invariant is worth more than those few characters of an output that was being truncated
     * anyway. A trailing high surrogate goes the same way, for the reason
     * {@link #dropTruncatedUrlTail} gives: a lone one serializes as a replacement character.
     *
     * @param text the already-escaped output
     * @param budget the maximum number of characters that may be returned
     * @return {@code text} cut to at most {@code budget} characters at a safe boundary, or the SAME
     *         instance when it already fits
     */
    static String cutToEscapeBoundary(String text, int budget)
    {
        if (text.length() <= budget)
        {
            return text;
        }
        int cut = budget;
        while (cut > 0
            && (endsInHalfAnEscape(text, cut) || Character.isHighSurrogate(text.charAt(cut - 1))))
        {
            cut--;
        }
        return text.substring(0, cut);
    }

    /**
     * @param text the already-escaped output
     * @param end the exclusive end of the candidate cut, at least 1
     * @return whether {@code text[0, end)} ends in a prefix of a {@code \xNN} escape
     */
    private static boolean endsInHalfAnEscape(String text, int end)
    {
        char last = text.charAt(end - 1);
        if (last == '\\')
        {
            return true;
        }
        if (end >= 2 && last == 'x' && text.charAt(end - 2) == '\\')
        {
            return true;
        }
        // A hex digit of EITHER case ends the candidate: this class writes lowercase, so answering
        // conservatively here can only ever cost one character of a text that was being cut anyway.
        return end >= 3 && Character.digit(last, 16) >= 0 && text.charAt(end - 2) == 'x'
            && text.charAt(end - 3) == '\\';
    }

    /**
     * Cuts a URL that the output cap split in half.
     * <p>
     * The cap can fall between a credential and the {@code @} that ends it, leaving
     * {@code https://ghp_secret} with no separator behind - which the redaction scan cannot recognise
     * as userinfo, so the secret would be returned verbatim. When the output WAS truncated, any
     * trailing {@code scheme://...} whose authority never ended is therefore dropped before redaction
     * runs. An {@code @} does NOT count as an end here: a split
     * {@code https://user@example.com:ghp_secret} carries one and still hides a secret behind it.
     *
     * @param text the captured output
     * @return the output without a dangling, possibly half-written URL
     */
    private static String dropTruncatedUrlTail(String text)
    {
        // A cut that lands between the halves of a surrogate pair would leave a lone high surrogate,
        // which serializes as a replacement character - drop it before anything else looks at the
        // text.
        if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1)))
        {
            text = text.substring(0, text.length() - 1);
        }
        int marker = text.lastIndexOf(GitRedaction.SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return text;
        }
        for (int i = marker + GitRedaction.SCHEME_SEPARATOR.length(); i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (c == '/' || c == '?' || c == '#' || GitRedaction.isAsciiWhitespace(c))
            {
                // The authority ended, so the URL is complete whatever follows.
                return text;
            }
        }
        return text.substring(0, marker) + "[... url truncated]"; //$NON-NLS-1$
    }

    /** Drains the process' combined output into {@code out}, stopping appends at {@link #MAX_OUTPUT_CHARS}. */
    static void drainBounded(Process process, OutputBuffer out)
    {
        try (BufferedReader reader =
            new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
        {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1)
            {
                synchronized (out.monitor)
                {
                    int room = MAX_OUTPUT_CHARS - out.text.length();
                    if (room <= 0)
                    {
                        out.truncated = true;
                        continue; // keep draining (so the process does not block on a full pipe), but stop storing
                    }
                    out.text.append(buffer, 0, Math.min(read, room));
                    if (read > room)
                    {
                        out.truncated = true;
                    }
                }
            }
        }
        catch (IOException e)
        {
            // The process was killed or the stream closed; whatever was captured is returned as-is.
            Log.error("git: reading process output failed", e); //$NON-NLS-1$
        }
    }
}
