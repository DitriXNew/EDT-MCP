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

    /** A credential switch and its value, plain or quoted with doubled inner quotes. */
    private static final Pattern SWITCH_VALUE = Pattern.compile(
        "(?i)(/(?:ConfigurationRepository[FNP]|[NP])[ \\t]+)(\"(?:[^\"]|\"\")*\"|\\S+)"); //$NON-NLS-1$

    private final List<Pattern> patterns = new ArrayList<>();
    private final List<String> singleCharacters = new ArrayList<>();

    /**
     * @param secrets the values to remove; {@code null} and empty ones are ignored
     */
    public SecretScrubber(Collection<String> secrets)
    {
        Set<String> variants = new LinkedHashSet<>();
        for (String secret : secrets)
        {
            if (secret == null || secret.isEmpty())
            {
                continue;
            }
            if (secret.length() == 1)
            {
                singleCharacters.add(secret);
                continue;
            }
            variants.add(secret);
            variants.add(secret.replace("\"", "\"\"")); //$NON-NLS-1$ //$NON-NLS-2$
            variants.add(secret.replace('\\', '/'));
            variants.add(secret.replace('/', '\\'));
        }
        // The longest first: a secret that contains another is replaced whole.
        variants.stream().sorted(Comparator.comparingInt(String::length).reversed())
            .forEach(variant -> patterns.add(Pattern.compile(Pattern.quote(variant),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)));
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
        return SWITCH_VALUE.matcher(result).replaceAll("$1" + Matcher.quoteReplacement(MARKER)); //$NON-NLS-1$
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
