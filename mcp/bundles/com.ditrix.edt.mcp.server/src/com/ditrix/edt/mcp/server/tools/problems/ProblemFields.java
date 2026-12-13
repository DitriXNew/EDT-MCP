/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Arrays;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/** Wire keys and report limits for project problems. */
public final class ProblemFields
{
    private ProblemFields()
    {
    }

    /** Closed set of severity filter values accepted by the {@code severity} parameter. */
    public static final List<String> SEVERITY_VALUES =
        Arrays.asList("ERRORS", "BLOCKER", "CRITICAL", "MAJOR", "MINOR", "TRIVIAL", "NONE"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    /** The loose, backward-compatible SUBSTRING filter over the reported location. */
    public static final String PARAM_OBJECTS = "objects"; //$NON-NLS-1$

    /** The EXACT, resolver-backed model-address filter (mutually exclusive with {@link #PARAM_OBJECTS}). */
    public static final String PARAM_OBJECT_FQNS = "objectFqns"; //$NON-NLS-1$

    /** The EXACT (normalised) module-path filter, AND-ed with every other filter. */
    public static final String PARAM_MODULE_PATHS = "modulePaths"; //$NON-NLS-1$

    /** structuredContent field: the addresses that resolved to a real model node. */
    public static final String KEY_OBJECTS_RESOLVED = "objectsResolved"; //$NON-NLS-1$

    /** structuredContent field: the addresses that resolve to nothing. */
    public static final String KEY_OBJECTS_NOT_FOUND = "objectsNotFound"; //$NON-NLS-1$

    /** structuredContent field: the addresses this filter cannot scope at all ({@code fqn} + {@code reason}). */
    public static final String KEY_OBJECTS_UNSUPPORTED = "objectsUnsupported"; //$NON-NLS-1$

    /** structuredContent field: the human Markdown report, unchanged in shape. */
    public static final String KEY_REPORT = "report"; //$NON-NLS-1$

    /** structuredContent field: how many problem rows the report carries. */
    public static final String KEY_PROBLEMS_FOUND = "problemsFound"; //$NON-NLS-1$

    /** Paging: how many matching problems to skip before the first row of this page. */
    public static final String PARAM_OFFSET = "offset"; //$NON-NLS-1$

    /** structuredContent field: how many problems match the filters in total, across every page. */
    public static final String KEY_PROBLEMS_TOTAL = "problemsTotal"; //$NON-NLS-1$

    /** structuredContent field: whether problems beyond this page remain. */
    public static final String KEY_HAS_MORE = "hasMore"; //$NON-NLS-1$

    /** structuredContent field: the {@code offset} of the next page (offset + rows on this page). */
    public static final String KEY_NEXT_OFFSET = "nextOffset"; //$NON-NLS-1$

    /**
     * Character budget of the problem TABLE of a Markdown report. The whole content text is capped
     * at {@link OutputSizeGuard#MAX_CONTENT_CHARS}, and that cap cuts wherever it lands - mid-row,
     * dropping every later row without saying which. The rows are therefore stopped at a ROW
     * boundary below it, with room left for the header and the trailing notes, and the report
     * names the offset to continue from. {@code limit} stays the count the caller asked for; this
     * only keeps the page that is sent intact.
     */
    public static final int REPORT_TABLE_BUDGET_CHARS = OutputSizeGuard.MAX_CONTENT_CHARS - 10_000;

    /**
     * The same budget for an {@code objectFqns} call, whose text channel carries the JSON payload:
     * the Markdown report AND every row again as a {@code problems} object, so a row costs about
     * three times its table line there.
     */
    public static final int ADDRESS_TABLE_BUDGET_CHARS = OutputSizeGuard.MAX_CONTENT_CHARS / 3;
}
