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
import com.ditrix.edt.mcp.server.protocol.Utf16Boundaries;

/**
 * Shares one character budget between the parts of an answer, so that a large part never pushes the
 * ones after it out: the small parts are kept whole and only the large ones are cut.
 */
public final class AnswerBudget
{
    /** A Markdown heading that starts a section of its own; a deeper one belongs to its section. */
    private static final Pattern HEADING = Pattern.compile("#{1,3} .*", Pattern.DOTALL); //$NON-NLS-1$

    private static final Pattern FENCE = Pattern.compile("\\s*(`{3,})(.*)", Pattern.DOTALL); //$NON-NLS-1$

    /** How much of a heading a cut section always keeps. */
    private static final int HEADING_CHARS = 200;

    /** Room for the note about the sections left out. */
    private static final int LEFT_OUT_CHARS = 200;

    private AnswerBudget()
    {
        // Utility class - no instantiation
    }

    /**
     * Shares {@code budget} between parts of the given sizes: a part no larger than an equal share of
     * what is left gets its whole size, the larger ones divide the rest equally, rounded down.
     *
     * @param sizes the size of each part
     * @param budget the characters to share
     * @return the share of each part, in the order given; never more than its size, nor than the budget in sum
     */
    public static int[] shares(int[] sizes, int budget)
    {
        int[] ordered = sizes.clone();
        Arrays.sort(ordered);
        int left = Math.max(0, budget);
        int whole = 0;
        while (whole < ordered.length && ordered[whole] <= left / (ordered.length - whole))
        {
            left -= ordered[whole];
            whole++;
        }
        int largest = whole == ordered.length ? Integer.MAX_VALUE : left / (ordered.length - whole);
        int[] shares = new int[sizes.length];
        for (int i = 0; i < sizes.length; i++)
        {
            shares[i] = Math.min(sizes[i], largest);
        }
        return shares;
    }

    /**
     * Fits a Markdown document into {@code budget} by cutting its large sections, each at a line end and
     * with a note of how much of it is shown. The short sections stay whole, wherever they stand. When there
     * is no room even for the headings, the last sections are left out and counted.
     *
     * @param text the document
     * @param budget the characters it may take
     * @return the same text when it fits, otherwise a text no longer than {@code budget}
     */
    public static String fitSections(String text, int budget)
    {
        if (text.length() <= budget)
        {
            return text;
        }
        List<String> sections = sections(text);
        int[] least = sections.stream().mapToInt(AnswerBudget::leastSize).toArray();
        long needed = Arrays.stream(least).asLongStream().sum();
        int kept = least.length;
        while (kept > 0 && needed + (kept < least.length ? LEFT_OUT_CHARS : 0) > budget)
        {
            kept--;
            needed -= least[kept];
        }
        String leftOut = kept == least.length ? "" : leftOutNote(sections, kept); //$NON-NLS-1$
        if (leftOut.length() > budget)
        {
            return ""; //$NON-NLS-1$
        }
        int[] rest = new int[kept];
        for (int i = 0; i < kept; i++)
        {
            rest[i] = sections.get(i).length() - least[i];
        }
        int[] shares = shares(rest, (int)(budget - needed - leftOut.length()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept; i++)
        {
            String section = sections.get(i);
            sb.append(shares[i] == rest[i] ? section : cutSection(section, least[i] + shares[i]));
        }
        return sb.append(leftOut).toString();
    }

    private static String leftOutNote(List<String> sections, int from)
    {
        String first = sections.get(from);
        first = first.substring(0, Math.max(0, first.indexOf('\n'))).strip();
        first = first.substring(0, Utf16Boundaries.safeEndAtOrBefore(first, 0, Math.min(first.length(), 80)));
        return "_(" + (sections.size() - from) + " of " + sections.size() + " sections left out, from \"" + first //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\" on)_\n\n"; //$NON-NLS-1$
    }

    /** What a section takes at least: all of a short one, the heading and the note of a longer one. */
    private static int leastSize(String section)
    {
        int heading = Math.min(HEADING_CHARS, Math.max(0, section.indexOf('\n')));
        return Math.min(section.length(), heading + cutOverhead(section));
    }

    private static String cutNote(String section)
    {
        return "\n\n_(section cut: the first %d of its " + section.length() + " characters are shown)_\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The note and the closing of a cut code block; 10 digits at most replace the 2 characters of the format. */
    private static int cutOverhead(String section)
    {
        return cutNote(section).length() + 8 + longestFence(section).length() + 1;
    }

    private static String cutSection(String section, int share)
    {
        String kept = OutputSizeGuard.keptPart(section, share - cutOverhead(section));
        String open = openFence(kept);
        return kept + (open == null ? "" : '\n' + open) + String.format(cutNote(section), Integer.valueOf(kept.length())); //$NON-NLS-1$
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
