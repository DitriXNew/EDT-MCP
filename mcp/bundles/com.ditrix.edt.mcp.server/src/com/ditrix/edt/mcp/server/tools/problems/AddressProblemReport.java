/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MarkerRows;

import com.ditrix.edt.mcp.server.tools.problems.AddressLookup.AddressResolution;
import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.CollectContext;
import com.ditrix.edt.mcp.server.tools.problems.ProblemMarkers.ErrorInfo;

/** Builds the exact-address report and the matching machine-readable page. */
public final class AddressProblemReport
{
    private AddressProblemReport()
    {
    }

    /**
     * The {@code objectFqns} variant of {@link ProjectProblems#getProjectErrors}: every requested address is
     * resolved against the model FIRST, only the resolved ones scope the marker scan, and the
     * verdicts travel back in {@code structuredContent} next to the Markdown report.
     *
     * <p>Matching is SEGMENT-BOUNDARY scoped ({@code exactScope}): a marker belongs to the request
     * when its location is the resolved node itself or something strictly under it. That is
     * deliberately not string equality on the whole presentation - EDT renders a BSL problem on
     * {@code CommonModule.X} as {@code CommonModule.X.Module}, and a form problem descends into the
     * form's item tree, so equality would report zero problems for a node that clearly has them.</p>
     *
     * @param projectName the project filter, may be {@code null}/empty for all projects
     * @param severity the severity filter, already validated by {@code get_project_errors}
     * @param checkId the check-id substring filter, may be {@code null}
     * @param objectFqns the requested exact addresses (non-empty, already cleaned)
     * @param limit maximum number of rows on the page
     * @param detailed whether to render the full table
     * @return the JSON payload for {@code structuredContent}
     */
    public static String getProjectErrorsByAddress(String projectName, String severity, String checkId,
        List<String> objectFqns, int limit, boolean detailed)
    {
        return getProjectErrorsByAddress(projectName, severity, checkId, objectFqns, limit, detailed,
            Collections.<String> emptyList());
    }

    /**
     * As {@link #getProjectErrorsByAddress(String, String, String, List, int, boolean)} plus the
     * {@code modulePaths} filter, AND-ed with the resolved addresses and applied before the limit.
     */
    public static String getProjectErrorsByAddress(String projectName, String severity, String checkId,
        List<String> objectFqns, int limit, boolean detailed, List<String> modulePaths)
    {
        return getProjectErrorsByAddress(projectName, severity, checkId, objectFqns, limit, detailed,
            modulePaths, 0);
    }

    /**
     * As {@link #getProjectErrorsByAddress(String, String, String, List, int, boolean, List)} for one PAGE
     * starting at {@code offset}; the payload carries the total and the next offset next to the rows.
     */
    public static String getProjectErrorsByAddress(String projectName, String severity, String checkId,
        List<String> objectFqns, int limit, boolean detailed, List<String> modulePaths, int offset)
    {
        try
        {
            IMarkerManager markerManager = EdtAccess.validation().getMarkerManager();
            if (markerManager == null)
            {
                return ToolResult.error("IMarkerManager service is not available").toJson(); //$NON-NLS-1$
            }
            String projectNotFound = ProjectProblems.projectNotFoundErrorOrNull(projectName);
            if (projectNotFound != null)
            {
                return projectNotFound;
            }

            IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
            AddressResolution resolution =
                AddressLookup.resolveAddresses(objectFqns, AddressLookup.exactScopeProjects(projectName), bmModelManager);
            if (resolution.error != null)
            {
                return resolution.error;
            }

            final int[] unresolvedShown = {0};
            final int[] unresolvedFilteredOut = {0};
            List<ErrorInfo> errors = Collections.emptyList();
            int total = 0;
            StringBuilder otherSeverities = new StringBuilder();
            if (!resolution.resolved.isEmpty())
            {
                // The SCAN is scoped by the spellings that really resolved, PER PROJECT (see
                // AddressResolution.scopeByProject) - not by the caller's spelling (a yo spelling
                // that resolved through the fallback would match no marker at all) and not by one
                // merged set (that would apply one project's spelling to another's markers).
                CollectContext collectContext = new CollectContext(ProjectProblems.parseSeverityFilter(severity),
                    checkId, Collections.<String> emptySet(),
                    EdtAccess.validation().getCheckRepository(), EdtAccess.validation().getFixRepository(),
                    limit, unresolvedShown, unresolvedFilteredOut, true,
                    filterVariantsByProject(resolution.scopeByProject), MarkerRows.modulePathKeys(modulePaths),
                    offset);
                IProject indexProject = MarkerRows.indexProject(projectName);
                Set<String> moduleIds = MarkerRows.moduleObjectIds(indexProject, modulePaths);
                Map<IProject, List<Marker>> markersByProject = MarkerRows.groupMarkersByProject(markerManager,
                    projectName, indexProject, collectContext.severityFilter, moduleIds);
                errors = ProblemMarkers.collectErrors(markersByProject, bmModelManager, collectContext);
                total = collectContext.total();
                if (total == 0)
                {
                    ProblemMarkers.appendOtherSeverities(otherSeverities, MarkerRows.otherSeveritiesScope(markerManager,
                        projectName, indexProject, collectContext.severityFilter, markersByProject, moduleIds),
                        bmModelManager, collectContext);
                }
            }

            StringBuilder table = new StringBuilder();
            int shown = appendAddressPage(table, errors, offset, total, detailed, unresolvedShown);
            String report = assembleAddressReport(table.length() > 0 ? table.toString() : null, projectName,
                severity, objectFqns, resolution, unresolvedShown, unresolvedFilteredOut, modulePaths);
            if (resolution.error != null)
            {
                return resolution.error;
            }
            StringBuilder withModuleNote = new StringBuilder(report).append(otherSeverities);
            ProjectProblems.appendModulePathsNotFound(withModuleNote, projectName, modulePaths);
            // The machine rows are the rows the report shows: a row cut by the size budget is on the next page.
            return addressPayload(withModuleNote.toString(), errors.subList(0, Math.min(shown, errors.size())),
                resolution, total, offset);
        }
        catch (Exception e)
        {
            Log.error("Error getting project errors by address", e); //$NON-NLS-1$
            return ToolResult.error("Failed to get project errors: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Expands each project's resolved spellings into the lowercased bilingual variants the marker
     * scan compares against, keeping the per-project separation intact.
     *
     * @param scopeByProject project name -&gt; the spellings that resolved there
     * @return project name -&gt; its own filter variants (never {@code null})
     */
    static Map<String, Set<String>> filterVariantsByProject(Map<String, Set<String>> scopeByProject)
    {
        Map<String, Set<String>> variants = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : scopeByProject.entrySet())
        {
            // Full ADDRESSES: these spellings came back from a resolver, so the parity is known.
            variants.put(entry.getKey(), ProjectProblems.scanFilterVariants(entry.getValue(), true));
        }
        return variants;
    }

    /**
     * Assembles the result body an {@code objectFqns} call returns: a refusal when nothing resolved,
     * or the Markdown table / empty-report banner followed by EVERY applicable caveat.
     *
     * <p>Extracted so a test can pin that each warning is really EMITTED, not merely that its
     * renderer works when called by hand. A revert sweep found this gap the hard way: dropping the
     * partial-answer warning from the report reddened nothing, because the only test called
     * {@link ProblemWarnings#appendIncompleteScopeWarning} directly.</p>
     *
     * @param errors every matching problem row (the first {@code limit} are rendered as the page)
     * @param projectName the project filter, may be {@code null}/empty
     * @param severity the severity filter, may be {@code null}/empty
     * @param objectFqns the requested addresses, echoed in the banner
     * @param limit the page size
     * @param detailed whether to render the full table
     * @param resolution the per-address verdicts, including the partial-answer map
     * @param unresolvedShown out-counter of markers shown with a placeholder location
     * @param unresolvedFilteredOut out-counter of markers excluded because their location was unknown
     * @return the assembled Markdown, or a {@link ToolResult#error(String)} JSON refusal
     */
    static String assembleAddressReport(List<ErrorInfo> errors, String projectName, String severity,
        List<String> objectFqns, int limit, boolean detailed, AddressResolution resolution,
        int[] unresolvedShown, int[] unresolvedFilteredOut)
    {
        return assembleAddressReport(errors, projectName, severity, objectFqns, limit, detailed, resolution,
            unresolvedShown, unresolvedFilteredOut, Collections.<String> emptyList());
    }

    /** As the overload without {@code modulePaths}, echoing that filter in the empty-report banner. */
    static String assembleAddressReport(List<ErrorInfo> errors, String projectName, String severity,
        List<String> objectFqns, int limit, boolean detailed, AddressResolution resolution,
        int[] unresolvedShown, int[] unresolvedFilteredOut, List<String> modulePaths)
    {
        // Here the rows are the WHOLE match set and limit the page size: the first page is rendered, with
        // the total and the next offset when the set is longer than one page.
        String table = null;
        if (!errors.isEmpty())
        {
            StringBuilder rendered = new StringBuilder();
            ProblemTable.appendProblemsPage(rendered, errors.subList(0, Math.min(Math.max(1, limit), errors.size())), 0,
                errors.size(), detailed, ProblemFields.ADDRESS_TABLE_BUDGET_CHARS);
            table = rendered.toString();
        }
        return assembleAddressReport(table, projectName, severity, objectFqns, resolution, unresolvedShown,
            unresolvedFilteredOut, modulePaths);
    }

    /**
     * As the overloads taking the rows, with the problem table already rendered as one page
     * ({@link ProblemTable#appendProblemsPage}); {@code null} when nothing matched, which gives the empty-report banner.
     */
    static String assembleAddressReport(String table, String projectName, String severity,
        List<String> objectFqns, AddressResolution resolution, int[] unresolvedShown,
        int[] unresolvedFilteredOut, List<String> modulePaths)
    {
        if (resolution.resolved.isEmpty()
            && (!resolution.notFound.isEmpty() || !resolution.unsupported.isEmpty()))
        {
            // No resolved scope means no marker was scanned, so an all-clear would be invented.
            resolution.error = ToolResult.error(unscannableRefusal(resolution)).toJson();
            return resolution.error;
        }
        StringBuilder md = new StringBuilder();
        if (table == null)
        {
            ProblemTable.appendNoErrorsSection(md, projectName, severity, objectFqns, ProblemFields.PARAM_OBJECT_FQNS, modulePaths);
        }
        else
        {
            md.append(table);
        }
        // Appended AFTER either branch on purpose: a PARTIAL miss (some addresses resolved, some did
        // not) must be visible next to the results too, not only on an empty report.
        ProblemWarnings.appendObjectsNotFoundWarning(md, resolution.notFound);
        ProblemWarnings.appendObjectsUnsupportedWarning(md, resolution.unsupported);
        ProblemWarnings.appendIncompleteScopeWarning(md, resolution.incompleteFor);
        ProblemWarnings.appendUnresolvedWarnings(md, unresolvedShown, unresolvedFilteredOut);
        return md.toString();
    }

    /**
     * The refusal for a request in which NOTHING could be scanned, worded per address.
     *
     * <p>The two verdicts have different remedies and must not share one sentence: a MISS is
     * fixed by another spelling or the loose filter, while an UNSUPPORTED family is not a
     * misspelling at all - its reason already names the tool that owns it. Collapsing both into
     * "nothing resolved" sent half the callers to look up an FQN that was never wrong.</p>
     *
     * @param resolution the per-address verdicts, none of which resolved
     * @return the refusal message
     */
    private static String unscannableRefusal(AddressResolution resolution)
    {
        StringBuilder message = new StringBuilder("Cannot scan ").append(ProblemFields.PARAM_OBJECT_FQNS) //$NON-NLS-1$
            .append(" because no requested address could be scanned."); //$NON-NLS-1$
        if (!resolution.notFound.isEmpty())
        {
            message.append(" Not found: ").append(String.join(", ", resolution.notFound)) //$NON-NLS-1$ //$NON-NLS-2$
                .append(". Use the loose '").append(ProblemFields.PARAM_OBJECTS) //$NON-NLS-1$
                .append("' filter to match reported locations, or call get_metadata_objects to ") //$NON-NLS-1$
                .append("find valid FQNs."); //$NON-NLS-1$
        }
        for (Map<String, String> entry : resolution.unsupported)
        {
            message.append(' ').append(entry.get("fqn")).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(entry.get("reason")); //$NON-NLS-1$
        }
        return message.toString();
    }

    /**
     * Assembles the {@code structuredContent} payload of an {@code objectFqns} call: the Markdown
     * report a human reads, the detached problem rows and the three address verdicts a machine consumes. All three verdict
     * lists are ALWAYS emitted (empty when there is nothing to report), so a consumer never has to
     * distinguish "absent" from "none" - the consistency rule the response contract requires.
     *
     * @param report the rendered Markdown report
     * @param problems the detached marker rows, already filtered and limited
     * @param resolution the per-address verdicts
     * @return the JSON payload
     */
    static String addressPayload(String report, List<ErrorInfo> problems, AddressResolution resolution)
    {
        return addressPayload(report, problems, resolution, problems.size(), 0);
    }

    /**
     * As {@link #addressPayload(String, List, AddressResolution)} for one page of a longer result: next to
     * the rows of this page ({@code problemsFound}) it carries how many problems match in total
     * ({@code problemsTotal}), whether more remain ({@code hasMore}) and the {@code offset} that fetches
     * them ({@code nextOffset}). All four are always emitted.
     *
     * @param total how many problems match the filters across every page
     * @param offset the offset this page starts at
     */
    static String addressPayload(String report, List<ErrorInfo> problems, AddressResolution resolution,
        int total, int offset)
    {
        int nextOffset = offset + problems.size();
        return ToolResult.success()
            .put(ProblemFields.KEY_REPORT, report)
            .put(ProblemFields.KEY_PROBLEMS_FOUND, problems.size())
            .put(ProblemFields.KEY_PROBLEMS_TOTAL, total)
            .put(ProblemFields.KEY_HAS_MORE, nextOffset < total)
            .put(ProblemFields.KEY_NEXT_OFFSET, nextOffset)
            .put("problems", problems) //$NON-NLS-1$
            .put(ProblemFields.KEY_OBJECTS_RESOLVED, resolution.resolved)
            .put(ProblemFields.KEY_OBJECTS_NOT_FOUND, resolution.notFound)
            .put(ProblemFields.KEY_OBJECTS_UNSUPPORTED, resolution.unsupported)
            .toJson();
    }

    private static int appendAddressPage(StringBuilder table, List<ErrorInfo> errors, int offset, int total,
        boolean detailed, int[] unresolvedShown)
    {
        return total > 0 ? ProblemTable.appendProblemsPage(table, errors, offset, total, detailed, ProblemFields.ADDRESS_TABLE_BUDGET_CHARS,
            unresolvedShown) : 0;
    }
}
