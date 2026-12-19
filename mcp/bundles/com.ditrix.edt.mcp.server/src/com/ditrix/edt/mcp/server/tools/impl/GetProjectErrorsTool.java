/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.tools.problems.ProblemFields;
import com.ditrix.edt.mcp.server.tools.problems.ProjectProblems;
import com.ditrix.edt.mcp.server.tools.problems.AddressProblemReport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MarkerRows;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;

/**
 * Tool to get detailed project errors with optional filters.
 * Uses EDT IMarkerManager for accessing configuration problems.
 *
 * <p>Marker presentation ({@link com._1c.g5.v8.dt.validation.marker.Marker#getObjectPresentation()}) is resolved lazily
 * against the BM model and therefore must be read inside a BM read transaction.
 * Markers restored from the persisted marker index (e.g. right after EDT startup) have
 * a {@code null} {@code resolvedDataCache}; reading their presentation outside a
 * transaction throws a {@link NullPointerException} that aborts the whole stream.
 * To avoid this, markers are collected per project inside
 * {@link com._1c.g5.v8.bm.integration.IBmModel#executeReadonlyTask(AbstractBmTask)}.</p>
 */
public class GetProjectErrorsTool implements IMcpTool
{
    public static final String NAME = McpConstants.TOOL_GET_PROJECT_ERRORS;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Find detailed validation errors and warnings in an EDT project. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_project_errors')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", "Filter by EDT project name; omit to scan all projects (optional)") //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("severity", "Filter by one exact severity (optional); NONE is the level of a marker " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT stores without a severity, not 'all levels' - omit severity for every level", //$NON-NLS-1$
                "ERRORS", "BLOCKER", "CRITICAL", "MAJOR", "MINOR", "TRIVIAL", "NONE") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            .stringProperty("checkId", "Filter by check-id substring; matches the symbolic id (e.g. 'ql-temp-table-index') or short UID (e.g. 'SU23') (optional)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty(ProblemFields.PARAM_OBJECTS, "Loose case-insensitive SUBSTRING match against the reported location; mutually exclusive " //$NON-NLS-1$
                + "with objectFqns." ) //$NON-NLS-1$
            .stringArrayProperty(ProblemFields.PARAM_OBJECT_FQNS,
                "EXACT model addresses; mutually exclusive with objects. A MEMBER address " //$NON-NLS-1$
                    + "(Catalog.Products.Attribute.Weight) widens the scan to its OWNING object - " //$NON-NLS-1$
                    + "EDT indexes the marker there - so the result can carry problems from " //$NON-NLS-1$
                    + "elsewhere in that object. Returns objectsNotFound / objectsUnsupported." ) //$NON-NLS-1$
            .stringArrayProperty(ProblemFields.PARAM_MODULE_PATHS,
                "Exact module paths as shown in the Module path column, e.g. 'CommonModules/X/Module.bsl'; " //$NON-NLS-1$
                    + "AND-ed with the other filters.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Max problems per page; default 100, max 1000 (optional)") //$NON-NLS-1$
            .integerProperty(ProblemFields.PARAM_OFFSET, "Skip this many matching problems - the next page; default 0 (optional)") //$NON-NLS-1$
            .enumProperty("responseFormat", //$NON-NLS-1$
                "Output verbosity (optional): concise (default) = leaner table; detailed = adds stored Offset/Length and 'Has docs'", //$NON-NLS-1$
                "concise", "detailed") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    /**
     * A successful exact-address call returns a machine-readable payload (rows, the Markdown report and
     * the {@code objectsResolved} / {@code objectsNotFound} / {@code objectsUnsupported} verdicts)
     * in {@code structuredContent}; an all-miss exact call is refused, and other calls keep
     * the Markdown response format. Mirrors {@code list_projects}' per-call
     * format switch.
     */
    @Override
    public ResponseType getResponseType(Map<String, String> params)
    {
        return exactAddressesOf(params).isEmpty() ? ResponseType.MARKDOWN : ResponseType.JSON;
    }

    /** The cleaned {@code objectFqns} entries of a call (never {@code null}). */
    static List<String> exactAddressesOf(Map<String, String> params)
    {
        return cleanedEntries(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECT_FQNS));
    }

    /**
     * Drops {@code null}/blank entries and trims the rest, so a caller that padded the array does
     * not silently get a filter on the empty string.
     *
     * @param raw the parsed array argument, may be {@code null}
     * @return the cleaned entries in request order (never {@code null})
     */
    private static List<String> cleanedEntries(List<String> raw)
    {
        // Entries are NOT deduplicated here: the verdict lists echo the caller's entries back, so
        // collapsing them would change an externally visible list - and it would miss the real case
        // anyway, since two differently spaced spellings of one address are distinct strings. The
        // expensive work is bounded where it is actually done instead (see resolveInProject: one
        // form-content read per DISTINCT probe, however many entries ask for it).
        List<String> cleaned = new ArrayList<>();
        if (raw != null)
        {
            for (String entry : raw)
            {
                if (entry != null && !entry.trim().isEmpty())
                {
                    cleaned.add(entry.trim());
                }
            }
        }
        return cleaned;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String severity = JsonUtils.extractStringArgument(params, "severity"); //$NON-NLS-1$
        String checkId = JsonUtils.extractStringArgument(params, "checkId"); //$NON-NLS-1$

        // Detailed adds saved text ranges and documentation availability to the compact table.
        // An absent/blank/unrecognized value falls back to concise.
        String responseFormat = JsonUtils.extractStringArgument(params, "responseFormat"); //$NON-NLS-1$
        boolean detailed = responseFormat != null && responseFormat.equalsIgnoreCase("detailed"); //$NON-NLS-1$

        // Reject an out-of-set severity instead of silently widening the filter to "all".
        if (severity != null && !severity.isEmpty()
            && !ProblemFields.SEVERITY_VALUES.contains(severity.toUpperCase(Locale.ROOT)))
        {
            return ToolResult.error("Invalid severity: '" + severity + "'. Must be one of: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", ProblemFields.SEVERITY_VALUES)).toJson(); //$NON-NLS-1$
        }

        // A non-blank modulePaths entry that normalises to nothing would silently widen the scope.
        String unusablePaths = MarkerRows.unusableModulePathsError(
            JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_MODULE_PATHS));
        if (unusablePaths != null)
        {
            return ToolResult.error(unusablePaths).toJson();
        }

        // Refuse only the transient BUILDING state (buildingErrorOrNull skips a
        // null/empty name itself); a missing/closed project falls through to the
        // value-naming "Project not found: <name>" in getProjectErrors instead of a
        // misleading "Project does not exist. Please wait and retry."
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return ToolResult.error(building).toJson();
        }

        // Both object filters accept a JSON array (["Catalog.Products"]) or a comma-separated
        // string, via the shared extractArrayArgument helper.
        List<String> objects = cleanedEntries(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECTS));
        List<String> objectFqns = exactAddressesOf(params);

        // The two filters answer different questions (a fragment that may match many nodes vs one
        // exact address whose existence is asserted), and combining them would silently pick one
        // semantics for the other's entries. Refuse instead of guessing.
        if (!objects.isEmpty() && !objectFqns.isEmpty())
        {
            return ToolResult.error("Use either '" + ProblemFields.PARAM_OBJECTS + "' or '" + ProblemFields.PARAM_OBJECT_FQNS //$NON-NLS-1$ //$NON-NLS-2$
                + "', not both: '" + ProblemFields.PARAM_OBJECTS + "' is a loose substring filter over the reported " //$NON-NLS-1$ //$NON-NLS-2$
                + "location, while '" + ProblemFields.PARAM_OBJECT_FQNS + "' resolves each entry as an exact model " //$NON-NLS-1$ //$NON-NLS-2$
                + "address and reports the ones that do not exist. Received " + ProblemFields.PARAM_OBJECTS + "=" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", objects) + " and " + ProblemFields.PARAM_OBJECT_FQNS + "=" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + String.join(", ", objectFqns) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        int defaultLimit = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, McpKeys.LIMIT, 100);

        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, defaultLimit);
        limit = Pagination.clampLimit(limit, 1000);
        int offset = Math.max(0, JsonUtils.extractIntArgument(params, ProblemFields.PARAM_OFFSET, 0));

        List<String> modulePaths = modulePathsOf(params);

        if (!objectFqns.isEmpty())
        {
            return AddressProblemReport.getProjectErrorsByAddress(
                new AddressProblemReport.AddressQuery(projectName, severity, checkId, objectFqns, modulePaths), limit,
                detailed, offset);
        }
        return ProjectProblems.getProjectErrors(projectName, severity, checkId, objects, limit, detailed, false, modulePaths,
            offset);
    }

    /** The normalised, non-blank {@code modulePaths} entries of a call, in request order (never {@code null}). */
    public static List<String> modulePathsOf(Map<String, String> params)
    {
        List<String> paths = new ArrayList<>();
        for (String entry : cleanedEntries(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_MODULE_PATHS)))
        {
            String normalized = MarkerRows.normalizeModulePath(entry);
            if (normalized != null)
            {
                paths.add(normalized);
            }
        }
        return paths;
    }
}
