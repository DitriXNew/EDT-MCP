/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.AgentTextWordings of the EDT plugin's tests, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What an agent is told about whether its call ran - nothing ran, the outcome is unknown, its session is refused,
 * EDT is connecting, an answer is over the frame limit - is written once per module, in its owner of those texts
 * (the EDT plugin's {@code McpConstants}, the multi-EDT proxy's {@code McpWire}), and every other production source
 * takes it from there: a second wording of the same thought tells the agent something different per transport.
 * Each module's guard finds the string literals of its production sources outside the owner that hold such a
 * wording. The proxy's MirroredSourcesTest keeps the two copies of this file identical, so both modules look for
 * the same wordings the same way.
 */
public final class AgentTextWordings
{
    /** The wordings only an owner may hold, case aside. */
    public static final List<String> WORDINGS = List.of(("no tool ran|has not executed|nothing ran|not sent" //$NON-NLS-1$
        + "|outcome is unknown|unknown error|expired session|header - call initialize|edt is connecting" //$NON-NLS-1$
        + "|frame exceeds|frame limit|retrying is safe|retry the same call|session limit|too many outstanding" //$NON-NLS-1$
        + "|edt is not attached|edt's mcp server stopped|did not send|did not start|could not start|disconnected" //$NON-NLS-1$
        + "|not replayed|then retry|and retry|retry the tool call|ask the user|did not finish|stopped before" //$NON-NLS-1$
        + "|ends the wait|refused the project listing|refused the proxy's session" //$NON-NLS-1$
        + "|did not answer the project listing|did not answer its health probe|reports through its health check" //$NON-NLS-1$
        + "|nothing was run|not started|outcome unknown" //$NON-NLS-1$
        + "|nothing was changed; retry|nothing was changed. retry" //$NON-NLS-1$
        + "|not run|never ran|never run|never started|before it started|before it began|did not begin|never began" //$NON-NLS-1$
        + "|not begun|not attempted|not executed|never executed|n't run|n't start|n't begin|n't execute") //$NON-NLS-1$
        .split("\\|")); //$NON-NLS-1$

    /**
     * A comment, a character literal (its text in group 1), a string literal (its text in group 2), a '+' or a
     * parenthesis (group 3), or another token.
     */
    private static final Pattern TOKEN = Pattern.compile(
        "//[^\\n]*|/\\*.*?\\*/|'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\"|([+()])|\\S", Pattern.DOTALL); //$NON-NLS-1$

    private AgentTextWordings()
    {
        // Helpers only
    }

    /**
     * Whether a text holds one of the {@link #WORDINGS} other than the allowed ones, case aside. Each wording is looked
     * for on its own, so an allowed one does not hide another that overlaps it: "then retry" in "then retry the same
     * call" leaves "retry the same call" found.
     *
     * @param text the text
     * @param allowed the wordings it may hold
     * @return whether it holds another
     */
    public static boolean holdsAWording(String text, Set<String> allowed)
    {
        String lower = text.toLowerCase(Locale.ROOT);
        return WORDINGS.stream().anyMatch(wording -> !allowed.contains(wording) && lower.contains(wording));
    }

    /**
     * Whether a text invites the call again: the word in any form and case - "Retry" opens a sentence as often as
     * "retry" ends one. An answer whose outcome is unknown must not: the call may have run.
     *
     * @param text the text of an answer
     * @return whether it holds the word
     */
    public static boolean invitesARetry(String text)
    {
        return text.toLowerCase(Locale.ROOT).contains("retry"); //$NON-NLS-1$
    }

    /**
     * The production sources under a directory, other than the owner and those skipped, that hold one of the
     * {@link #WORDINGS} in their string literals, with the literals.
     *
     * @param sources the directory of the production sources
     * @param owner the owner's path under it, with '/'
     * @param skipped the paths under it, with '/', not looked at
     * @param allowed per path, the wordings a domain text of that source may hold
     * @return each finding as "path: literal"
     */
    public static List<String> outsideTheOwner(Path sources, String owner, Set<String> skipped,
        Map<String, Set<String>> allowed) throws IOException
    {
        if (!Files.isRegularFile(sources.resolve(owner)))
        {
            throw new IllegalStateException("the owner is not where the guard looks: " + sources.resolve(owner)); //$NON-NLS-1$
        }
        List<String> found = new ArrayList<>();
        try (var files = Files.walk(sources))
        {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) //$NON-NLS-1$
            {
                String name = sources.relativize(file).toString().replace('\\', '/');
                if (!name.equals(owner) && !skipped.contains(name))
                {
                    found.addAll(wordings(name, Files.readString(file, StandardCharsets.UTF_8),
                        allowed.getOrDefault(name, Set.of())));
                }
            }
        }
        return found;
    }

    /**
     * The runs of string literals of a source - literals joined by {@code +} make one run, and so do parentheses
     * around some of them - that hold one of the {@link #WORDINGS} other than the allowed ones. A character literal is
     * part of a run as Java joins it ({@code "Nothing" + ' ' + "ran."}); comments are not. A {@code +} or a parenthesis
     * goes on with a run that has begun.
     *
     * @param name the source's name, for the findings
     * @param source its text
     * @param allowed the wordings it may hold
     * @return each finding as "name: literal"
     */
    public static List<String> wordings(String name, String source, Set<String> allowed)
    {
        Matcher token = TOKEN.matcher(source);
        List<String> found = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        boolean more;
        do
        {
            more = token.find();
            if (more && (token.group(1) != null || token.group(2) != null))
            {
                run.append(token.group(1) != null ? token.group(1) : token.group(2));
                continue;
            }
            if (more && (token.group(3) != null && !run.isEmpty() || token.group().startsWith("//") //$NON-NLS-1$
                || token.group().startsWith("/*"))) //$NON-NLS-1$
            {
                continue;
            }
            if (holdsAWording(run.toString(), allowed))
            {
                found.add(name + ": \"" + run + "\""); //$NON-NLS-1$ //$NON-NLS-2$
            }
            run.setLength(0);
        }
        while (more);
        return found;
    }
}
