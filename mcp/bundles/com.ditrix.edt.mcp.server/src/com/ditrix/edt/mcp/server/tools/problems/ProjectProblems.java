/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MarkerRows;
import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.CollectContext;
import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.ErrorInfo;
import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.ProblemFilter;

/** Reads project markers using the loose object filter or an existing resolved scope. */
public final class ProjectProblems
{
    private ProjectProblems()
    {
    }

    /**
     * Parses a severity filter name into a {@link MarkerSeverity}. Returns {@code null} for a
     * null/empty input or an unrecognized name, in which case all severities are shown.
     *
     * @param severity the severity name (case-insensitive), may be {@code null}
     * @return the parsed {@link MarkerSeverity}, or {@code null} to apply no severity filter
     */
    static MarkerSeverity parseSeverityFilter(String severity)
    {
        if (severity != null && !severity.isEmpty())
        {
            try
            {
                return MarkerSeverity.valueOf(severity.toUpperCase(Locale.ROOT));
            }
            catch (IllegalArgumentException e)
            {
                // Invalid severity, will show all
            }
        }
        return null;
    }

    /**
     * Gets project errors with filters using EDT IMarkerManager.
     *
     * @param projectName filter by project name (null for all)
     * @param severity filter by severity (ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL)
     * @param checkId filter by check ID substring
     * @param objects filter by object FQNs (empty list for all objects)
     * @param limit maximum number of rows on the page (the total is still counted)
     * @param detailed when {@code true} include saved text ranges and {@code Has docs};
     *        when {@code false} (the default) render the existing compact table.
     *        Only the table presentation changes — the
     *        marker collection, model reads and transaction boundaries are identical.
     * @return Markdown formatted string with error details
     */
    public static String getProjectErrors(String projectName, String severity, String checkId, List<String> objects, int limit, boolean detailed)
    {
        return getProjectErrors(projectName, severity, checkId, objects, limit, detailed, false);
    }

    /**
     * As {@link #getProjectErrors(String, String, String, List, int, boolean)} but with an
     * {@code exactScope} objects filter: segment-boundary matching instead of the default substring
     * (see {@link ObjectScopeFilter#excludes}). Only validate_xdto_package needs exact per-object scoping
     * (a substring match across prefix-sharing package names would report a sibling package's problems).
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, boolean detailed, boolean exactScope)
    {
        return getProjectErrors(projectName, severity, checkId, objects, new ProblemPage(limit, 0, detailed),
            exactScope, ProblemModules.NONE);
    }

    /**
     * As {@link #getProjectErrors(String, String, String, List, int, boolean, boolean)} for one {@code page} of
     * the named {@code modules} (none = every module): the module filter is applied to each marker BEFORE the
     * page, the first {@code page.offset()} matching problems are skipped and at most {@code page.limit()} rows
     * follow. Every matching problem is still counted, so the report states the total and the offset of the
     * next page.
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, ProblemPage page, boolean exactScope, ProblemModules modules)
    {
        final int limit = page.limit();
        final boolean detailed = page.detailed();
        final int offset = page.offset();
        try
        {
            IMarkerManager markerManager = EdtAccess.validation().getMarkerManager();

            if (markerManager == null)
            {
                return ToolResult.error("IMarkerManager service is not available").toJson(); //$NON-NLS-1$
            }

            final ICheckRepository checkRepository = EdtAccess.validation().getCheckRepository();
            // Optional: when the fix repository is available, each marker is flagged with
            // hasQuickFix (its check has a registered EDT auto-fix) so the caller knows which
            // rows apply_quick_fix can act on. A null repository simply leaves every row unflagged.
            final IFixRepository fixRepository = EdtAccess.validation().getFixRepository();
            IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();

            // Parse severity filter
            final MarkerSeverity finalSeverityFilter = parseSeverityFilter(severity);
            final String finalCheckId = checkId;

            // Validate project if specified
            String projectNotFound = projectNotFoundErrorOrNull(projectName);
            if (projectNotFound != null)
            {
                return projectNotFound;
            }
            // A closed project has no indexed markers: answering would read as "No Errors Found".
            if (projectName != null && !projectName.isEmpty() && !ProjectContext.of(projectName).isOpen())
            {
                return ToolResult.error(ProjectContext.closedMessage(projectName)).toJson();
            }

            final Set<String> finalObjects = ObjectScopeFilter.variants(objects, exactScope);

            IProject indexProject = MarkerRows.indexProject(projectName);
            // Read BEFORE the markers: a build that ends while they are collected still left them
            // incomplete, and reading the state afterwards would drop the warning.
            List<String> stillBuilding = projectName == null || projectName.isEmpty()
                ? ProblemWarnings.stillBuilding() : List.of();
            Set<String> moduleIds = modules.objectIds();
            Map<IProject, List<Marker>> markersByProject = MarkerRows.groupMarkersByProject(markerManager,
                projectName, indexProject, finalSeverityFilter, moduleIds);

            // Markers whose presentation could not be resolved even inside a transaction.
            // They are NOT dropped, but they are surfaced differently depending on context,
            // so we track the two cases separately to keep the warning text honest:
            //  - unresolvedShown: reported in the table with a "<unresolved: ...>" placeholder.
            //  - unresolvedFilteredOut: excluded from the result because an explicit objects
            //    filter is active and the location could not be resolved to test membership.
            final int[] unresolvedShown = {0};
            final int[] unresolvedFilteredOut = {0};

            final CollectContext collectContext = new CollectContext(new ProblemFilter(finalSeverityFilter,
                finalCheckId, finalObjects, null, MarkerRows.modulePathKeys(modules.paths()), exactScope),
                checkRepository, fixRepository, limit, offset, unresolvedShown, unresolvedFilteredOut);
            final List<ErrorInfo> errors = ProblemMarkers.collectErrors(markersByProject, bmModelManager,
                collectContext);

            // Build Markdown response for better readability and context efficiency
            StringBuilder md = new StringBuilder();

            if (collectContext.total() == 0)
            {
                ProblemTable.appendNoErrorsSection(md, projectName, severity, objects, ProblemFields.PARAM_OBJECTS,
                    modules.labels());
                ProblemMarkers.appendOtherSeverities(md, MarkerRows.otherSeveritiesScope(markerManager, projectName,
                    indexProject, finalSeverityFilter, markersByProject, moduleIds), bmModelManager, collectContext);
            }
            else
            {
                ProblemTable.appendProblemsPage(md, errors, offset, collectContext.total(), detailed,
                    ProblemFields.REPORT_TABLE_BUDGET_CHARS, unresolvedShown);
            }

            // NOTE: no objectsNotFound here, on purpose. This filter is a documented SUBSTRING
            // test, so a fragment that names no object of its own is a legitimate input, and an
            // entry that matched nothing is indistinguishable from a typo. Only the exact
            // objectFqns input can answer that question - see getProjectErrorsByAddress.
            ProblemWarnings.appendUnresolvedWarnings(md, unresolvedShown, unresolvedFilteredOut);
            // A named module that was never written is a provable miss, not a clean module.
            modules.appendWithoutFileNote(md);
            ProblemWarnings.appendSkippedChecks(md, SkippedChecks.of(projectName));
            ProblemWarnings.appendStillBuilding(md, stillBuilding);

            return md.toString();
        }
        catch (Exception e)
        {
            Log.error("Error getting project errors", e); //$NON-NLS-1$
            return ToolResult.error("Failed to get project errors: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Validates an explicit {@code projectName} filter. Returns the ready-to-return JSON error
     * payload when the project is specified but does not exist, or {@code null} when no project
     * was specified or it exists (in which case processing continues).
     *
     * @param projectName the project name filter, may be {@code null}/empty
     * @return the JSON error string to return, or {@code null} to continue
     */
    static String projectNotFoundErrorOrNull(String projectName)
    {
        if (projectName != null && !projectName.isEmpty())
        {
            ProjectContext ctx = ProjectContext.of(projectName);
            if (!ctx.exists())
            {
                return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
            }
        }
        return null;
    }
}
