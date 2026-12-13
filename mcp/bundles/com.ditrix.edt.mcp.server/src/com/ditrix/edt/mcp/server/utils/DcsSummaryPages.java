/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadPages.ITEM_BOUNDARIES;
import static com.ditrix.edt.mcp.server.utils.DcsReadPages.PageStop;

import java.util.ArrayList;
import java.util.List;

/** Renders summary pages and continues sections across item offsets. */
final class DcsSummaryPages
{
    private DcsSummaryPages() {}

    static String renderSummaryPage(String fixed, List<SummarySection> sections,
        String footer, int limit, int offset, int maxPageChars)
    {
        List<SummaryRow> rows = new ArrayList<>();
        for (SummarySection section : sections)
        {
            for (String row : section.rows)
            {
                rows.add(new SummaryRow(section, row));
            }
        }
        int total = rows.size();
        int from = Math.min(offset, total);
        int requestedEnd = Math.min(from + limit, total);
        return DcsReadPages.fitBoundedPage(from, requestedEnd, total, maxPageChars, ITEM_BOUNDARIES,
            (end, stoppedBy) -> renderSummaryCandidate(fixed, rows, footer, from, end,
                stoppedBy));
    }

    private static String renderSummaryCandidate(String fixed, List<SummaryRow> rows,
        String footer, int from, int to, PageStop stoppedBy)
    {
        StringBuilder result = new StringBuilder(fixed)
            .append("## Aggregate tables page\n\n") //$NON-NLS-1$
            .append("**Aggregate items:** ").append(rows.size()).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Page items:** ").append(to - from).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Offset:** ").append(from).append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Next offset:** ") //$NON-NLS-1$
            .append(to < rows.size() ? Integer.toString(to) : "none").append("\n\n") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Stopped by:** ").append(stoppedBy.label).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        SummarySection current = null;
        for (int i = from; i < to; i++)
        {
            SummaryRow row = rows.get(i);
            if (row.section != current)
            {
                current = row.section;
                result.append("## ").append(current.title).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                if (i > 0 && rows.get(i - 1).section == current)
                {
                    result.append("_(continued from an earlier page)_\n\n"); //$NON-NLS-1$
                }
                result.append(current.header);
            }
            result.append(row.markdown);
            appendSectionBreak(result, rows, current, i + 1, to);
        }
        if (from == to)
        {
            result.append("_(no aggregate rows on this page)_\n\n"); //$NON-NLS-1$
        }
        return result.append(footer).toString();
    }

    private static void appendSectionBreak(StringBuilder result, List<SummaryRow> rows,
        SummarySection current, int next, int to)
    {
        boolean continues = next < rows.size() && rows.get(next).section == current;
        if (next < to && continues) return;
        result.append('\n');
        if (continues)
        {
            result.append("_(section continues at offset ").append(next) //$NON-NLS-1$
                .append(")_\n\n"); //$NON-NLS-1$
        }
    }

    static final class SummarySection
    {
        final String title;
        final String header;
        final List<String> rows;

        SummarySection(String title, String header, List<String> rows)
        {
            this.title = title;
            this.header = header;
            this.rows = rows;
        }
    }

    private static final class SummaryRow
    {
        final SummarySection section;
        final String markdown;

        SummaryRow(SummarySection section, String markdown)
        {
            this.section = section;
            this.markdown = markdown;
        }
    }
}
