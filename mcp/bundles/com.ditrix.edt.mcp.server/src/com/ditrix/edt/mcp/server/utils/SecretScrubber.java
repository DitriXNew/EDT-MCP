/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes known secret values - passwords, logins, addresses - from any text before it reaches a log, an error or a
 * result. The configuration repository launcher passes every Designer text through it: the {@code /Out} log, stdout,
 * stderr and the messages of exceptions.
 * <p>
 * Each secret is replaced case-insensitively, also in the spellings a 1C parameter file and the platform produce: with
 * doubled quotes, and with the other path separator. A one-character secret cannot be replaced without mangling the
 * text, so a text that holds one is withheld whole. Independently of the known values, the value after any 1C
 * credential switch ({@code /ConfigurationRepositoryF|N|P}, {@code /N}, {@code /P}) is replaced, should the platform
 * echo its parameters.
 * <p>
 * {@code InfobaseAccessSupport.scrubCredentialText} predates this class and still has its own logic; moving it onto
 * this one is a separate change.
 */
public final class SecretScrubber
{
    /** What a secret is replaced with. */
    public static final String MARKER = "[REDACTED]"; //$NON-NLS-1$

    /** What a text that holds a one-character secret is replaced with. */
    public static final String WITHHELD = "(Text withheld: it holds a credential.)"; //$NON-NLS-1$

    private static final int MAX_CAUSE_DEPTH = 8;

    /** A credential switch and the blanks after it; the value is read by {@link #replaceSwitchValues}. */
    private static final Pattern SWITCH = Pattern.compile(
        "(?i)/(?:ConfigurationRepository[FNP]|[NP])[ \\t]+"); //$NON-NLS-1$

    private final List<Pattern> patterns = new ArrayList<>();
    private final List<String> singleCharacters = new ArrayList<>();
    private final List<String> variantTexts = new ArrayList<>();

    /**
     * @param secrets the values to remove; {@code null} and empty ones are ignored
     */
    public SecretScrubber(Collection<String> secrets)
    {
        Set<String> variants = new LinkedHashSet<>();
        Set<String> candidates = new LinkedHashSet<>();
        for (String secret : secrets)
        {
            if (secret != null)
            {
                candidates.add(secret);
                // A text is often read with its blanks trimmed: the trimmed form is a secret of its own.
                candidates.add(secret.strip());
            }
        }
        for (String secret : candidates)
        {
            if (secret.length() == 1)
            {
                singleCharacters.add(secret);
            }
            else if (!secret.isEmpty())
            {
                variants.add(secret);
                variants.add(secret.replace("\"", "\"\"")); //$NON-NLS-1$ //$NON-NLS-2$
                variants.add(secret.replace('\\', '/'));
                variants.add(secret.replace('/', '\\'));
            }
        }
        // The longest first: a secret that contains another is replaced whole.
        variants.stream().sorted(Comparator.comparingInt(String::length).reversed())
            .forEach(variantTexts::add);
        variantTexts.forEach(variant -> patterns.add(Pattern.compile(Pattern.quote(variant),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)));
    }

    /** The shortest cut-off secret prefix that {@link #scrubCutTail} still redacts. */
    private static final int MIN_TAIL_PREFIX = 8;

    /**
     * Scrubs the last line of a text that was cut at an arbitrary byte, where a secret may be cut in two: after the
     * normal scrub, a line-final prefix of a secret of at least {@code min(8, secretLength)} characters is replaced
     * too. Use it only for the tail of a cut text: on a complete line it would redact a line that merely ends with
     * the first characters of a secret.
     *
     * @param line the last, possibly incomplete line without its line break
     * @return the line without secrets and secret prefixes
     */
    public String scrubCutTail(String line)
    {
        String result = scrub(line);
        if (result == null || result.isEmpty() || WITHHELD.equals(result))
        {
            return result;
        }
        String lower = result.toLowerCase(Locale.ROOT);
        int cutAt = result.length();
        for (String variant : variantTexts)
        {
            String variantLower = variant.toLowerCase(Locale.ROOT);
            int shortest = Math.min(MIN_TAIL_PREFIX, variant.length());
            int longest = Math.min(variant.length() - 1, lower.length());
            for (int length = longest; length >= shortest; length--)
            {
                if (lower.startsWith(variantLower.substring(0, length), lower.length() - length))
                {
                    cutAt = Math.min(cutAt, lower.length() - length);
                    break;
                }
            }
        }
        return cutAt == result.length() ? result : result.substring(0, cutAt) + MARKER;
    }

    /**
     * @param text any text, or {@code null}
     * @return the text without secrets, or {@code null} for {@code null}
     */
    public String scrub(String text)
    {
        if (text == null || text.isEmpty())
        {
            return text;
        }
        for (String character : singleCharacters)
        {
            if (text.toLowerCase(Locale.ROOT).contains(character.toLowerCase(Locale.ROOT)))
            {
                return WITHHELD;
            }
        }
        String result = text;
        for (Pattern pattern : patterns)
        {
            result = pattern.matcher(result).replaceAll(Matcher.quoteReplacement(MARKER));
        }
        return replaceSwitchValues(result);
    }

    /**
     * Replaces the value after each credential switch: quoted with doubled inner quotes, or up to the next blank. It
     * is a plain scan, not a regular expression: a repeating group of one would recurse once per character of an
     * unclosed quote and overflow the stack on a multi-megabyte log.
     */
    private static String replaceSwitchValues(String text)
    {
        Matcher matcher = SWITCH.matcher(text);
        StringBuilder out = null;
        int copied = 0;
        int from = 0;
        while (from < text.length() && matcher.find(from))
        {
            int start = matcher.end();
            if (start >= text.length())
            {
                break;
            }
            int end = text.charAt(start) == '"' ? quotedValueEnd(text, start) : plainValueEnd(text, start);
            if (out == null)
            {
                out = new StringBuilder(text.length());
            }
            out.append(text, copied, start).append(MARKER);
            copied = end;
            from = Math.max(end, matcher.end());
        }
        if (out == null)
        {
            return text;
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** The end of a quoted switch value that opens at {@code start}: just past its closing quote, or the text end. */
    private static int quotedValueEnd(String text, int start)
    {
        int end = start + 1;
        while (end < text.length())
        {
            if (text.charAt(end) != '"')
            {
                end++;
            }
            else if (end + 1 < text.length() && text.charAt(end + 1) == '"')
            {
                end += 2;
            }
            else
            {
                return end + 1;
            }
        }
        return end;
    }

    /** The end of an unquoted switch value that starts at {@code start}: the next blank, or the text end. */
    private static int plainValueEnd(String text, int start)
    {
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end)))
        {
            end++;
        }
        return end;
    }

    /**
     * A failure for the log when its text may hold a credential nobody named: the types and stacks of the failure and
     * its causes, no message.
     *
     * @param failure the failure
     * @return the copy
     */
    public static Throwable withoutMessages(Throwable failure)
    {
        return withoutMessages(failure, MAX_CAUSE_DEPTH);
    }

    private static Throwable withoutMessages(Throwable failure, int depth)
    {
        if (failure == null || depth == 0)
        {
            return null;
        }
        Throwable copy = new Exception(failure.getClass().getName(), withoutMessages(failure.getCause(), depth - 1));
        copy.setStackTrace(failure.getStackTrace());
        return copy;
    }

    /**
     * The scrubbed description of a failure and its causes: type names and scrubbed messages, never the raw ones.
     *
     * @param failure the failure, or {@code null}
     * @return the description, empty for {@code null}
     */
    public String describe(Throwable failure)
    {
        StringBuilder text = new StringBuilder();
        Map<Throwable, Boolean> seen = new IdentityHashMap<>();
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH && seen.put(current, Boolean.TRUE) == null;
            depth++)
        {
            if (depth > 0)
            {
                text.append("; caused by "); //$NON-NLS-1$
            }
            text.append(current.getClass().getSimpleName());
            String message = scrub(current.getMessage());
            if (message != null && !message.isEmpty())
            {
                text.append(": ").append(message); //$NON-NLS-1$
            }
            current = current.getCause();
        }
        return text.toString();
    }
}
