/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.List;
import java.util.Objects;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;

import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.ErrorInfo;

/** Renders bounded pages of marker details. */
final class ProblemTable
{
    private ProblemTable()
    {
    }

    /**
     * Appends the "No Errors Found" Markdown section, echoing whichever filters were applied
     * (project, severity, object addresses), to {@code md}.
     *
     * @param md the Markdown builder to append to
     * @param projectName the project filter, may be {@code null}/empty
     * @param severity the severity filter, may be {@code null}/empty
     * @param objects the object filters, may be {@code null}/empty
     * @param objectsParam the name of the parameter {@code objects} came from ({@link
     *     ProblemFields#PARAM_OBJECTS} or {@link ProblemFields#PARAM_OBJECT_FQNS}), so the echoed banner names the filter the
     *     caller actually used
     */
    static void appendNoErrorsSection(StringBuilder md, String projectName, String severity,
        List<String> objects, String objectsParam)
    {
        appendNoErrorsSection(md, projectName, severity, objects, objectsParam, null);
    }

    /**
     * As {@link #appendNoErrorsSection(StringBuilder, String, String, List, String)}, also echoing the
     * {@code modules} filter when one was applied.
     *
     * @param moduleLabels the named modules as {@code <fqn> <moduleType>}, may be {@code null}/empty
     */
    static void appendNoErrorsSection(StringBuilder md, String projectName, String severity,
        List<String> objects, String objectsParam, List<String> moduleLabels)
    {
        md.append("# No Errors Found\n\n"); //$NON-NLS-1$
        if (hasText(projectName))
        {
            md.append("Project: **").append(projectName).append("**\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasText(severity))
        {
            md.append("Severity filter: ").append(severity).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (objects != null && !objects.isEmpty())
        {
            // Historical wording for `objects` (an e2e assertion and a golden depend on it); the
            // exact filter names itself so the two reports are not confusable.
            String label = ProblemFields.PARAM_OBJECT_FQNS.equals(objectsParam) ? "objectFqns filter" : "Objects filter"; //$NON-NLS-1$ //$NON-NLS-2$
            md.append(label).append(": ").append(String.join(", ", objects)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (moduleLabels != null && !moduleLabels.isEmpty())
        {
            md.append("modules filter: ").append(String.join(", ", moduleLabels)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        md.append("\nNo configuration problems match the specified criteria."); //$NON-NLS-1$
    }

    /**
     * Appends the "Configuration Problems" Markdown section for ONE page of a result: the found line with
     * the total and the page window, the table, and - when problems remain beyond the page - how to get
     * them.
     *
     * <p>The rows stop at a ROW boundary once the table would pass {@code budgetChars}, so the output cap
     * ({@link com.ditrix.edt.mcp.server.protocol.OutputSizeGuard}) never cuts the table mid-list; the rows that did not fit start the next
     * page, and the report says so and names its offset. At least one row is always rendered; that is safe
     * because every free-text cell is bounded ({@link #boundedCell}), so one row is always far below the budget.</p>
     *
     * <p>Never reads like a clean scope when problems exist: an {@code offset} past the last problem is
     * reported as such, with the total.</p>
     *
     * @param md the Markdown builder to append to
     * @param errors the rows of this page, in order
     * @param offset how many matching problems precede this page
     * @param total how many problems match, over every page (at least 1)
     * @param detailed when {@code true} include saved ranges and {@code Has docs}
     * @param budgetChars the character budget of the table rows
     * @return how many of {@code errors} were rendered
     */
    static int appendProblemsPage(StringBuilder md, List<ErrorInfo> errors, int offset, int total,
        boolean detailed, int budgetChars)
    {
        return appendProblemsPage(md, errors, offset, total, detailed, budgetChars, null);
    }

    /**
     * As {@link #appendProblemsPage(StringBuilder, List, int, int, boolean, int)}, also setting
     * {@code unresolvedShown[0]} to the number of RENDERED rows that carry the unresolved-location
     * placeholder - not the rows the size budget moved to the next page, which are not shown here.
     *
     * @param unresolvedShown out-counter for the "shown with a placeholder location" warning, may be {@code null}
     */
    static int appendProblemsPage(StringBuilder md, List<ErrorInfo> errors, int offset, int total,
        boolean detailed, int budgetChars, int[] unresolvedShown)
    {
        int shown = renderProblemsPage(md, errors, offset, total, detailed, budgetChars);
        if (unresolvedShown != null)
        {
            int placeholders = 0;
            for (ErrorInfo row : errors.subList(0, shown))
            {
                if (row.presentationUnresolved)
                {
                    placeholders++;
                }
            }
            unresolvedShown[0] = placeholders;
        }
        return shown;
    }

    private static int renderProblemsPage(StringBuilder md, List<ErrorInfo> errors, int offset, int total,
        boolean detailed, int budgetChars)
    {
        md.append("# Configuration Problems\n\n"); //$NON-NLS-1$
        if (errors.isEmpty())
        {
            md.append("**Found:** ").append(total).append(" (offset ").append(offset) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" is past the last problem; pass an offset below ").append(total).append(")\n"); //$NON-NLS-1$ //$NON-NLS-2$
            return 0;
        }

        StringBuilder rows = new StringBuilder();
        appendProblemsTableHeader(rows, detailed);
        int shown = 0;
        for (ErrorInfo error : errors)
        {
            int before = rows.length();
            appendProblemRow(rows, error, detailed);
            if (shown > 0 && rows.length() > budgetChars)
            {
                rows.setLength(before);
                break;
            }
            shown++;
        }

        md.append("**Found:** ").append(total).append(Pagination.pageNotice(offset, shown, total)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        md.append(rows);
        if (shown < errors.size())
        {
            md.append("\n> ⚠️ Only ").append(shown).append(" of the ").append(errors.size()) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" rows of this page fit the response size limit; the rest start the next page") //$NON-NLS-1$
                .append(" (offset=").append(offset + shown).append(").\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (offset + shown < total)
        {
            md.append("\n> More problems match than this page shows: call again with offset=") //$NON-NLS-1$
                .append(offset + shown)
                .append(", or narrow the call. For the overview first - which checks fire and in which modules,") //$NON-NLS-1$
                .append(" with counts - call get_problem_summary with groupBy check or module and the same") //$NON-NLS-1$
                .append(" projectName / severity / checkId / modules.\n"); //$NON-NLS-1$
        }
        return shown;
    }

    /**
     * Appends the Configuration Problems table header to {@code md}. Built via the shared
     * {@link MarkdownUtils} table builder so every cell is escaped. concise (default) drops the
     * range and 'Has docs' columns to save tokens; detailed includes saved Offset/Length.
     * Every essential / actionable column (Description, Location, fqn, moduleType, Line,
     * Check code) is present in BOTH modes.
     *
     * @param md the Markdown builder to append to
     * @param detailed when {@code true} include saved ranges and {@code Has docs}
     */
    private static void appendProblemsTableHeader(StringBuilder md, boolean detailed)
    {
        if (detailed)
        {
            md.append(MarkdownUtils.tableHeader("Description", "Location", McpKeys.FQN, McpKeys.MODULE_TYPE, //$NON-NLS-1$ //$NON-NLS-2$
                "Line", "Offset", "Length", "Check code", "Fix registered", "Has docs")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        }
        else
        {
            md.append(MarkdownUtils.tableHeader("Description", "Location", McpKeys.FQN, McpKeys.MODULE_TYPE, //$NON-NLS-1$ //$NON-NLS-2$
                "Line", "Check code", "Fix registered")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * Appends a single Configuration Problems table row for {@code error} to {@code md},
     * matching the column set selected by {@code detailed}.
     *
     * @param md the Markdown builder to append to
     * @param error the error to render
     * @param detailed when {@code true} include saved range cells and {@code Has docs}
     */
    private static void appendProblemRow(StringBuilder md, ErrorInfo error, boolean detailed)
    {
        // Show symbolic check ID if available, otherwise show check code
        String displayCheckId = error.checkId != null && !error.checkId.isEmpty()
            ? error.checkId
            : error.checkCode;
        // Wrap the check code in backticks; tableRow escapes the cell, so do NOT
        // pre-escape here (double-escaping would mangle a pipe in the id).
        String checkCell = "`" + (Objects.toString(displayCheckId, "")) + "`"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String[] address = error.addressCells();
        String lineCell = Objects.toString(error.line, ""); //$NON-NLS-1$
        // "Fix registered" flag: "yes" when this CHECK TYPE has a fix registered with
        // IFixRepository - NOT a promise that THIS specific marker will actually produce an
        // applicable fix. apply_quick_fix's own context-specific filtering (prepareFix ->
        // getApplicableFixVariants) can still yield zero variants for an individual marker even
        // when its check type is registered here; try apply_quick_fix and read its error if a
        // registered check turns out not to be applicable to this particular occurrence. Plain
        // ASCII so the Tycho build stays encoding-safe.
        String fixCell = error.hasQuickFix ? "yes" : ""; //$NON-NLS-1$ //$NON-NLS-2$

        if (detailed)
        {
            md.append(MarkdownUtils.tableRow(boundedCell(error.message), boundedCell(error.objectPresentation),
                address[0], address[1], lineCell,
                Objects.toString(error.offset, ""), //$NON-NLS-1$
                Objects.toString(error.length, ""), //$NON-NLS-1$
                checkCell, fixCell,
                error.hasDocumentation ? "true" : "false")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            md.append(MarkdownUtils.tableRow(boundedCell(error.message), boundedCell(error.objectPresentation),
                address[0], address[1], lineCell, checkCell, fixCell));
        }
    }

    /**
     * How many characters of one free-text cell (message, location) a problem row shows. A validation
     * message can be arbitrarily long, and the page always renders its first row whole, so without a
     * bound one huge message would pass the output cap and be cut mid-row - and stay the first row of
     * every continuation page. The machine payload of an {@code objectFqns} call keeps the full text.
     */
    static final int MAX_CELL_CHARS = 2_000;

    /**
     * {@code text} bounded at {@link #MAX_CELL_CHARS}, with a visible note of how much was left out;
     * {@code null} stays {@code null}. A surrogate pair is never split.
     */
    static String boundedCell(String text)
    {
        if (text == null || text.length() <= MAX_CELL_CHARS)
        {
            return text;
        }
        int keep = MAX_CELL_CHARS;
        if (Character.isHighSurrogate(text.charAt(keep - 1)))
        {
            keep--;
        }
        return text.substring(0, keep) + " ... [cut: " + keep + " of " + text.length() + " characters shown]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static boolean hasText(String value)
    {
        return value != null && !value.isEmpty();
    }
}
