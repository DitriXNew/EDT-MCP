/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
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
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.CollectContext;
import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.ErrorInfo;

/** Reads project markers using the loose object filter or an existing resolved scope. */
public final class ProjectProblems
{
    private ProjectProblems()
    {
    }

    /**
     * Appends the not-found note for {@code modulePaths} entries that name no module file - only when
     * {@code projectName} is given (with no project there is no single place to look the path up).
     */
    static void appendModulePathsNotFound(StringBuilder md, String projectName, List<String> modulePaths)
    {
        if (projectName == null || projectName.isEmpty() || modulePaths == null || modulePaths.isEmpty())
        {
            return;
        }
        ProjectContext ctx = ProjectContext.of(projectName);
        if (ctx.exists())
        {
            MarkerRows.appendModulePathsNotFoundWarning(md, projectName,
                MarkerRows.missingModulePaths(ctx.project(), modulePaths));
        }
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
     * (see {@link ProblemMarkers#excludedByObjectsFilter(Set, boolean, String, int[], boolean)}). Package-private -
     * only validate_xdto_package needs exact per-object scoping (a substring match across
     * prefix-sharing package names would report a sibling package's problems).
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, boolean detailed, boolean exactScope)
    {
        return getProjectErrors(projectName, severity, checkId, objects, limit, detailed, exactScope,
            Collections.<String> emptyList());
    }

    /**
     * As {@link #getProjectErrors(String, String, String, List, int, boolean, boolean)} plus the
     * {@code modulePaths} filter (normalised paths; empty = no module filter). The filter is applied to
     * each marker BEFORE the limit, so {@code limit} counts only the rows of the requested modules.
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, boolean detailed, boolean exactScope, List<String> modulePaths)
    {
        return getProjectErrors(projectName, severity, checkId, objects, limit, detailed, exactScope, modulePaths, 0);
    }

    /**
     * As {@link #getProjectErrors(String, String, String, List, int, boolean, boolean, List)} for one PAGE:
     * the first {@code offset} matching problems are skipped and at most {@code limit} rows follow. Every
     * matching problem is still counted, so the report states the total and the offset of the next page
     * instead of ending silently at the limit.
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, boolean detailed, boolean exactScope, List<String> modulePaths,
        int offset)
    {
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

            final Set<String> finalObjects = scanFilterVariants(objects, exactScope);

            IProject indexProject = MarkerRows.indexProject(projectName);
            Set<String> moduleIds = MarkerRows.moduleObjectIds(indexProject, modulePaths);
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

            final CollectContext collectContext = new CollectContext(finalSeverityFilter,
                finalCheckId, finalObjects, checkRepository, fixRepository, limit, unresolvedShown,
                unresolvedFilteredOut, exactScope, null, MarkerRows.modulePathKeys(modulePaths), offset);
            final List<ErrorInfo> errors = ProblemMarkers.collectErrors(markersByProject, bmModelManager,
                collectContext);

            // Build Markdown response for better readability and context efficiency
            StringBuilder md = new StringBuilder();

            if (collectContext.total() == 0)
            {
                ProblemTable.appendNoErrorsSection(md, projectName, severity, objects, ProblemFields.PARAM_OBJECTS, modulePaths);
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
            // modulePaths, by contrast, names files: an unknown path is a provable miss.
            appendModulePathsNotFound(md, projectName, modulePaths);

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

    /**
     * The variants ONE marker scan compares against, derived from {@code exactScope}.
     *
     * <p>THE single producer of filter variants - there is deliberately no second helper and no
     * defaulting overload. A caller that asked for segment-boundary matching gave a full ADDRESS,
     * whose offset is known, so only the one parity may be expanded; a loose entry is a FRAGMENT
     * whose offset is unknown, so both are. {@code validate_xdto_package} is an exact caller, and
     * when this choice was a hardcoded literal at the call site it gave {@code XDTOPackage.Package}
     * the variant {@code xdtopackage.<Paket>}, which matches the markers of a DIFFERENT package
     * named {@code <Paket>} - exact validation reporting a sibling's problems. Taking
     * {@code exactScope} itself, rather than an inverted "fragments" flag, is what keeps a caller
     * from picking the wrong polarity.</p>
     *
     * @param objects the requested entries, may be {@code null}
     * @param exactScope whether the caller asked for segment-boundary matching (a full address)
     * @return the deduplicated, lowercased variants (never {@code null})
     */
    static Set<String> scanFilterVariants(Collection<String> objects, boolean exactScope)
    {
        final Set<String> finalObjects = new HashSet<>();
        if (objects != null)
        {
            for (String fqn : objects)
            {
                finalObjects.addAll(exactScope ? MetadataTypeUtils.getAllFqnVariants(fqn)
                    : MetadataTypeUtils.getAllFragmentVariants(fqn));
            }
        }
        return finalObjects;
    }
}
