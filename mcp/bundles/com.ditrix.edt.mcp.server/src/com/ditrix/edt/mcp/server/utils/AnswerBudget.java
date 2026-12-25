/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * Shares one character budget between the parts of an answer, so that a large part never pushes the
 * ones after it out: the small parts are kept whole and only the large ones are cut.
 */
public final class AnswerBudget
{
    /** A Markdown heading that starts a section of its own; a deeper one belongs to its section. */
    private static final Pattern HEADING = Pattern.compile("#{1,3} .*", Pattern.DOTALL); //$NON-NLS-1$

    private static final Pattern FENCE = Pattern.compile("\\s*(`{3,})(.*)", Pattern.DOTALL); //$NON-NLS-1$

    private AnswerBudget()
    {
        // Utility class - no instantiation
    }

    /**
     * Shares {@code budget} between parts of the given sizes: a part no larger than an equal share of
     * what is left gets its whole size, the larger ones divide the rest equally.
     *
     * @param sizes the size of each part
     * @param budget the characters to share
     * @return the share of each part, in the order given; never more than its size
     */
    public static int[] shares(int[] sizes, int budget)
    {
        int[] ordered = sizes.clone();
        Arrays.sort(ordered);
        int left = Math.max(0, budget);
        int largest = 0;
        for (int i = 0; i < ordered.length; i++)
        {
            largest = Math.min(ordered[i], left / (ordered.length - i));
            left -= largest;
        }
        int[] shares = new int[sizes.length];
        for (int i = 0; i < sizes.length; i++)
        {
            shares[i] = Math.min(sizes[i], largest);
        }
        return shares;
    }

    /**
     * Fits a Markdown document into {@code budget} by cutting its large sections, each at a line end and
     * with a note of how much of it is shown. The short sections stay whole, wherever they stand.
     *
     * @param text the document
     * @param budget the characters it may take
     * @return the same text when it fits
     */
    public static String fitSections(String text, int budget)
    {
        if (text.length() <= budget)
        {
            return text;
        }
        List<String> sections = sections(text);
        int[] shares = shares(sections.stream().mapToInt(String::length).toArray(), budget);
        StringBuilder sb = new StringBuilder(budget);
        for (int i = 0; i < sections.size(); i++)
        {
            String section = sections.get(i);
            sb.append(section.length() <= shares[i] ? section : cutSection(section, shares[i]));
        }
        return sb.toString();
    }

    private static String cutSection(String section, int share)
    {
        String note = "\n\n_(section cut: the first %d of its " + section.length() + " characters are shown)_\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
        String fence = longestFence(section);
        int headingEnd = Math.max(0, section.indexOf('\n'));
        // 10 digits at most replace the two characters of the format, and a cut code block is closed.
        int keep = Math.max(headingEnd, share - note.length() - 8 - fence.length() - 1);
        String kept = OutputSizeGuard.keptPart(section, Math.min(keep, section.length()));
        String open = openFence(kept);
        return kept + (open == null ? "" : '\n' + open) + String.format(note, Integer.valueOf(kept.length())); //$NON-NLS-1$
    }

    /** Splits a document before every heading of the first three levels that is not inside a code block. */
    private static List<String> sections(String text)
    {
        List<String> sections = new ArrayList<>();
        String fence = null;
        int start = 0;
        int at = 0;
        while (at < text.length())
        {
            int next = nextLine(text, at);
            String line = text.substring(at, next);
            if (fence == null && at > start && HEADING.matcher(line).matches())
            {
                sections.add(text.substring(start, at));
                start = at;
            }
            fence = fenceAfter(fence, line);
            at = next;
        }
        sections.add(text.substring(start));
        return sections;
    }

    private static int nextLine(String text, int from)
    {
        int end = text.indexOf('\n', from);
        return end < 0 ? text.length() : end + 1;
    }

    /** The fence of the code block that is open after {@code line}, or {@code null} outside one. */
    private static String fenceAfter(String open, String line)
    {
        Matcher matcher = FENCE.matcher(line);
        if (!matcher.matches())
        {
            return open;
        }
        if (open == null)
        {
            return matcher.group(1);
        }
        return matcher.group(1).length() >= open.length() && matcher.group(2).isBlank() ? null : open;
    }

    private static String openFence(String text)
    {
        String fence = null;
        for (int at = 0; at < text.length(); at = nextLine(text, at))
        {
            fence = fenceAfter(fence, text.substring(at, nextLine(text, at)));
        }
        return fence;
    }

    private static String longestFence(String text)
    {
        String longest = ""; //$NON-NLS-1$
        for (int at = 0; at < text.length(); at = nextLine(text, at))
        {
            Matcher matcher = FENCE.matcher(text.substring(at, nextLine(text, at)));
            if (matcher.matches() && matcher.group(1).length() > longest.length())
            {
                longest = matcher.group(1);
            }
        }
        return longest;
    }
}
