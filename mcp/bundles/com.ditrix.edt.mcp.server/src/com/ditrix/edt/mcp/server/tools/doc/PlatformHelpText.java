// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Turns a syntax helper fragment into Markdown that keeps each list item and table row on its own line. */
final class PlatformHelpText
{
    /** The tags that start or end a line; every other tag is left to {@link PlatformHelpService#toPlainText}. */
    private static final Pattern STRUCTURE =
        Pattern.compile("(?i)<(/?)(ul|ol|li|table|tr|td|th|br|p)(?:\\s[^>]*)?/?>"); //$NON-NLS-1$

    /** A list typed by hand: a line break, then a dash, a bullet or a number. */
    private static final Pattern TYPED_ITEM =
        Pattern.compile("^(?:\\s|&nbsp;)*+(?:([-\u2013\u2014\u2022])(?=\\s|&nbsp;|\\p{L}|<a)|\\d{1,2}[.)](?=\\s|&nbsp;))"); //$NON-NLS-1$

    /** What Markdown would read as a heading, a list, a rule or a fence at the start of a line. */
    private static final Pattern BLOCK_START = Pattern.compile("^(?=#{1,6}(?:\\s|$)|[-+](?:\\s|$)|[-=~]{3,})"); //$NON-NLS-1$

    /** What a cut may leave at the end: spaces, a bullet without its text, half of an escape. */
    private static final Pattern DANGLING_BULLET = Pattern.compile("(?:\\s+-)?(?:\\s|\\\\)*+$"); //$NON-NLS-1$

    private static final String INDENT = "  "; //$NON-NLS-1$

    private final StringBuilder out = new StringBuilder();

    /** The HTML collected for the current line. */
    private final StringBuilder line = new StringBuilder();

    /** How many lists are open. */
    private int depth;

    /** Whether the current line starts an item, and whether that item was typed by hand. */
    private boolean item;
    private boolean typed;

    /** Cells of the open table row; a code sample is a one-cell row and stays plain text. */
    private int cells;

    /** Whether the last written line belongs to a list. */
    private boolean afterItem;

    private PlatformHelpText()
    {
    }

    /**
     * @param html the raw section, may be {@code null}
     * @return Markdown without a trailing line end, or {@code null} when the section has no text
     */
    static String toMarkdown(String html)
    {
        if (html == null)
        {
            return null;
        }
        PlatformHelpText text = new PlatformHelpText();
        text.read(html);
        return text.out.length() == 0 ? null : text.out.toString();
    }

    /**
     * Cuts a long text at a line end or a space and says how to get the rest.
     *
     * @param markdown the text from {@link #toMarkdown}
     * @param max the characters to keep
     * @param fullTextCall what to pass to get the whole text; {@code null} keeps the text whole
     * @return the text, or its beginning followed by the note
     */
    static String bounded(String markdown, int max, String fullTextCall)
    {
        if (fullTextCall == null || markdown.length() <= max)
        {
            return markdown;
        }
        int cut = markdown.lastIndexOf('\n', max);
        if (cut < max / 2)
        {
            cut = markdown.lastIndexOf(' ', max);
        }
        String kept = DANGLING_BULLET.matcher(markdown.substring(0, cut > 0 ? cut : max)).replaceFirst(""); //$NON-NLS-1$
        return kept + "\n\n*Cut: " + kept.length() + " of " + markdown.length() //$NON-NLS-1$ //$NON-NLS-2$
            + " characters. For the full text pass " + fullTextCall + ".*"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void read(String html)
    {
        Matcher tag = STRUCTURE.matcher(html);
        int from = 0;
        while (tag.find())
        {
            line.append(html, from, tag.start());
            from = tag.end();
            structure(tag.group(2).toLowerCase(Locale.ROOT), !tag.group(1).isEmpty(), html, from);
        }
        line.append(html, from, html.length());
        flush();
    }

    private void structure(String tag, boolean closing, String html, int next)
    {
        switch (tag)
        {
        case "ul": //$NON-NLS-1$
        case "ol": //$NON-NLS-1$
            flush();
            depth = Math.max(0, depth + (closing ? -1 : 1));
            break;
        case "li": //$NON-NLS-1$
            flush();
            item = !closing;
            break;
        case "tr": //$NON-NLS-1$
            item |= closing && cells > 1;
            flush();
            cells = 0;
            break;
        case "td": //$NON-NLS-1$
        case "th": //$NON-NLS-1$
            if (!closing && cells++ > 0)
            {
                line.append(" - "); //$NON-NLS-1$
            }
            break;
        case "table": //$NON-NLS-1$
            flush();
            break;
        default:
            lineBreak(html, next);
            break;
        }
    }

    /** A plain line break stays a space; one before a hand-typed item, or after it, starts a new line. */
    private void lineBreak(String html, int next)
    {
        Matcher marker = TYPED_ITEM.matcher(html).region(next, html.length());
        boolean starts = marker.find();
        if (starts || typed)
        {
            flush();
            item = starts;
            typed = starts;
            return;
        }
        line.append(' ');
    }

    private void flush()
    {
        String raw = line.toString();
        line.setLength(0);
        String text = PlatformHelpService.toPlainText(raw);
        if (text == null)
        {
            return;
        }
        boolean numbered = false;
        if (typed)
        {
            Matcher marker = TYPED_ITEM.matcher(text);
            numbered = marker.find() && marker.group(1) == null;
            text = numbered ? text : marker.replaceFirst("").strip(); //$NON-NLS-1$
        }
        // Text after a list needs a blank line, or Markdown would add it to the last item.
        if (out.length() > 0)
        {
            out.append(!item && afterItem ? "\n\n" : "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        out.append(INDENT.repeat(item ? Math.max(0, depth - 1) : depth));
        if (item && !numbered)
        {
            out.append("- "); //$NON-NLS-1$
        }
        out.append(BLOCK_START.matcher(MarkdownUtils.escapeMarkdown(text)).replaceFirst("\\\\")); //$NON-NLS-1$
        afterItem = item;
        item = false;
        typed = false;
    }
}
