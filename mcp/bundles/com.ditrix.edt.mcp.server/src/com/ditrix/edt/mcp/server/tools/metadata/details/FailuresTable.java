/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.Utf16Boundaries;
import com.ditrix.edt.mcp.server.utils.AnswerBudget;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** The Errors table in a bounded size: the reasons give way, the failed addresses stay. */
final class FailuresTable
{
    /** Room for the note under the table. */
    private static final int NOTE_CHARS = 200;

    private FailuresTable()
    {
    }

    /**
     * Renders the Errors table.
     *
     * @param failures the failed addresses with their reasons
     * @param preferred the characters the table may take with its reasons
     * @param most the characters it may take when the addresses alone need more than {@code preferred}
     * @return the table, empty without failures and no longer than {@code most}; where not even one address
     *         fits, a line that counts them
     */
    static String fit(List<String[]> failures, int preferred, int most)
    {
        if (failures.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        String whole = MetadataResolution.formatFailures(failures);
        if (whole.length() <= preferred)
        {
            return whole;
        }
        int bare = MetadataResolution.formatFailures(List.of()).length() + NOTE_CHARS;
        int named = 0;
        while (named < failures.size() && bare + bareRow(failures.get(named)) <= most)
        {
            bare += bareRow(failures.get(named));
            named++;
        }
        if (named == 0)
        {
            return "_(" + failures.size() + " addresses failed: ask for fewer at a time)_\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<String[]> shown = failures.subList(0, named);
        int[] shares = AnswerBudget.shares(shown.stream().mapToInt(failure -> cell(failure[1]).length()).toArray(),
            preferred - bare);
        List<String[]> rows = new ArrayList<>();
        for (int i = 0; i < named; i++)
        {
            rows.add(new String[] {shown.get(i)[0], cut(shown.get(i)[1], shares[i])});
        }
        String note = named == failures.size() ? "\n_(reasons cut: ask for fewer addresses to read them whole)_\n" //$NON-NLS-1$
            : "\n_(" + (failures.size() - named) + " more addresses failed, requested after these; their names alone do " //$NON-NLS-1$ //$NON-NLS-2$
                + "not fit: ask for fewer addresses)_\n"; //$NON-NLS-1$
        return MetadataResolution.formatFailures(rows) + note;
    }

    private static int bareRow(String[] failure)
    {
        return MarkdownUtils.tableRow(failure[0], "ERROR", "").length(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String cell(String reason)
    {
        return MarkdownUtils.escapeForTable(reason);
    }

    /** The start of a reason whose table cell takes no more than {@code chars}. */
    private static String cut(String reason, int chars)
    {
        if (reason == null || cell(reason).length() <= chars)
        {
            return reason;
        }
        String text = ""; //$NON-NLS-1$
        for (int keep = chars - 3; keep > 0; keep -= Math.max(1, cell(text).length() - chars))
        {
            text = reason.substring(0, Utf16Boundaries.safeEndAtOrBefore(reason, 0, keep)) + "..."; //$NON-NLS-1$
            if (cell(text).length() <= chars)
            {
                return text;
            }
        }
        return ""; //$NON-NLS-1$
    }
}
