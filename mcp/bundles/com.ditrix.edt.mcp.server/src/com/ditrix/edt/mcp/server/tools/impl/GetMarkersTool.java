/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.problems.ExactObjectScope;
import com.ditrix.edt.mcp.server.tools.problems.ProblemFields;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MarkerRows;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Tool to list workspace markers - bookmarks and/or task markers - in a single report.
 *
 * <p>Consolidates the former {@code get_bookmarks} and {@code get_tasks} tools,
 * which were mirror scans of the same Eclipse workspace markers over
 * {@link IProject#findMarkers}. The {@code markerKind} selector chooses which
 * marker families to scan (bookmark, task, or both); {@code priority} sub-filters
 * the task family only (a bookmark has no priority). A marker's file is named by its
 * module address ({@code fqn} + {@code moduleType}), by its object's FQN, or outside the
 * metadata tree by its project-relative name; {@code objects} / {@code objectFqns} filter
 * on that address with get_project_errors' own matcher ({@link ObjectScopeFilter}).</p>
 */
public class GetMarkersTool implements IMcpTool
{
    public static final String NAME = "get_markers"; //$NON-NLS-1$

    /** Marker-kind selector value (and row kind) for navigation bookmarks. */
    private static final String KEY_BOOKMARK = "bookmark"; //$NON-NLS-1$

    /** Priority value for normal-priority task markers. */
    private static final String KEY_NORMAL = "normal"; //$NON-NLS-1$

    /** Closed set of {@code markerKind} selector values. */
    static final List<String> MARKER_KINDS = Arrays.asList(KEY_BOOKMARK, "task"); //$NON-NLS-1$

    /** Closed set of priority filter values accepted by the {@code priority} parameter. */
    static final List<String> PRIORITY_VALUES = Arrays.asList("high", KEY_NORMAL, "low"); //$NON-NLS-1$ //$NON-NLS-2$

    private static final String BOOKMARK_MARKER_TYPE = "org.eclipse.core.resources.bookmark"; //$NON-NLS-1$
    private static final String TASK_MARKER_TYPE = "org.eclipse.core.resources.taskmarker"; //$NON-NLS-1$
    private static final String XTEXT_TASK_MARKER_TYPE = "org.eclipse.xtext.ui.task"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Find bookmarks and TODO-style task markers in the workspace. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_markers')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", "Filter by project name (optional)") //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("markerKind", //$NON-NLS-1$
                "'bookmark' = manual navigation bookmarks; 'task' = TODO/FIXME/XXX/HACK code markers. " //$NON-NLS-1$
                + "Omit for both.", //$NON-NLS-1$
                KEY_BOOKMARK, "task") //$NON-NLS-1$
            .enumProperty("priority", //$NON-NLS-1$
                "Filter task markers by priority (optional). Applies to task markers only; " //$NON-NLS-1$
                + "bookmarks have no priority and are unaffected. Cannot be combined with " //$NON-NLS-1$
                + "markerKind=bookmark.", //$NON-NLS-1$
                "high", KEY_NORMAL, "low") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty(ProblemFields.PARAM_OBJECTS, "Loose case-insensitive SUBSTRING match against the " //$NON-NLS-1$
                + "marker's object or module ('Catalog.Goods', 'CommonModule.Calc.Module'); mutually exclusive with " //$NON-NLS-1$
                + "objectFqns.") //$NON-NLS-1$
            .stringArrayProperty(ProblemFields.PARAM_OBJECT_FQNS, "EXACT model addresses; a marker matches when " //$NON-NLS-1$
                + "its object or module is the address or under it. Mutually exclusive with objects; unknown " //$NON-NLS-1$
                + "addresses are reported as objectsNotFound.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Maximum number of results (default: 100, max: 1000)") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String markerKind = JsonUtils.extractStringArgument(params, "markerKind"); //$NON-NLS-1$
        String priority = JsonUtils.extractStringArgument(params, "priority"); //$NON-NLS-1$

        boolean hasKind = markerKind != null && !markerKind.isEmpty();
        boolean hasPriority = priority != null && !priority.isEmpty();

        // Validate the closed-vocabulary parameters up front (before any live
        // workspace access) so the validation branches are headless-testable.
        if (hasKind && !MARKER_KINDS.contains(markerKind.toLowerCase(Locale.ROOT)))
        {
            return ToolResult.error("Invalid markerKind: '" + markerKind //$NON-NLS-1$
                + "'. Must be one of: " + String.join(", ", MARKER_KINDS)).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasPriority && !PRIORITY_VALUES.contains(priority.toLowerCase(Locale.ROOT)))
        {
            return ToolResult.error("Invalid priority: '" + priority //$NON-NLS-1$
                + "'. Must be one of: " + String.join(", ", PRIORITY_VALUES)).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // priority sub-filters the task family only; combining it with
        // markerKind=bookmark selects no rows it could apply to, so reject the
        // contradiction with an actionable message instead of silently emptying.
        if (hasPriority && hasKind && KEY_BOOKMARK.equalsIgnoreCase(markerKind))
        {
            return ToolResult.error("priority filter applies to task markers only; " //$NON-NLS-1$
                + "markerKind=bookmark selects none. Remove priority, or use markerKind=task " //$NON-NLS-1$
                + "(or omit markerKind to list both).").toJson(); //$NON-NLS-1$
        }

        List<String> objects = cleaned(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECTS));
        List<String> objectFqns =
            cleaned(JsonArrayArguments.extractArrayArgument(params, ProblemFields.PARAM_OBJECT_FQNS));
        if (!objects.isEmpty() && !objectFqns.isEmpty())
        {
            return ToolResult.error("Use either '" + ProblemFields.PARAM_OBJECTS + "' or '" //$NON-NLS-1$ //$NON-NLS-2$
                + ProblemFields.PARAM_OBJECT_FQNS + "', not both: '" + ProblemFields.PARAM_OBJECTS //$NON-NLS-1$
                + "' is a loose substring filter, '" + ProblemFields.PARAM_OBJECT_FQNS //$NON-NLS-1$
                + "' resolves each entry as an exact model address.").toJson(); //$NON-NLS-1$
        }

        boolean includeBookmarks = !hasKind || KEY_BOOKMARK.equalsIgnoreCase(markerKind);
        boolean includeTasks = !hasKind || "task".equalsIgnoreCase(markerKind); //$NON-NLS-1$

        int defaultLimit = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, McpKeys.LIMIT, 100);

        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, defaultLimit);
        limit = Pagination.clampLimit(limit, 1000);

        return getMarkers(projectName, objects, objectFqns, includeBookmarks, includeTasks, priority, limit);
    }

    /** The non-blank entries, trimmed, in request order. */
    private static List<String> cleaned(List<String> raw)
    {
        List<String> entries = new ArrayList<>();
        if (raw != null)
        {
            for (String entry : raw)
            {
                if (entry != null && !entry.isBlank())
                {
                    entries.add(entry.trim());
                }
            }
        }
        return entries;
    }

    /**
     * Collects the selected markers across the resolved projects and renders them
     * as a markdown report.
     *
     * @param projectName filter by project name (null/empty for all open projects)
     * @param objects loose object fragments (empty = no filter)
     * @param objectFqns exact addresses (empty = no filter); exclusive with {@code objects}
     * @param includeBookmarks whether to scan bookmark markers
     * @param includeTasks whether to scan task markers
     * @param priority task priority filter (null/empty = no filter); ignored for bookmarks
     * @param limit maximum number of results (already clamped)
     * @return Markdown string, or a {@link ToolResult#error} JSON on a bad project
     */
    public static String getMarkers(String projectName, List<String> objects, List<String> objectFqns,
        boolean includeBookmarks, boolean includeTasks, String priority, int limit)
    {
        try
        {
            Integer priorityFilter = priorityToInt(priority);

            IProject[] projects;
            if (projectName != null && !projectName.isEmpty())
            {
                ProjectContext ctx = ProjectContext.of(projectName);
                if (!ctx.exists())
                {
                    return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
                }
                if (!ctx.isOpen())
                {
                    return ToolResult.error(ProjectContext.closedMessage(projectName)).toJson();
                }
                projects = new IProject[] { ctx.project() };
            }
            else
            {
                projects = ProjectContext.allProjects();
            }

            ExactObjectScope exact = objectFqns.isEmpty() ? null : ExactObjectScope.forMarkers(projectName, objectFqns);
            if (exact != null && exact.errorJson() != null)
            {
                return exact.errorJson();
            }
            Set<String> loose = ObjectScopeFilter.variants(objects, false);
            MarkerScan scan = new MarkerScan(includeBookmarks, includeTasks,
                project -> {
                    if (!project.isOpen() && (projectName == null || projectName.isEmpty())) return null;
                    return exact != null ? exact.variantsFor(project.getName()) : loose;
                }, exact != null,
                priorityFilter, limit);
            return scanMarkers(projects, scan, exact);
        }
        catch (Exception e)
        {
            Log.error("Error getting markers", e); //$NON-NLS-1$
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    static String scanMarkers(IProject[] projects, MarkerScan scan, ExactObjectScope exact)
    {
        StringBuilder md = new StringBuilder();
        try
        {
            List<MarkerRow> rows = new ArrayList<>();
            // Dedup set shared across the two task marker types: a BSL TODO/FIXME // NOSONAR tracking FIXME, intentionally retained; tracking TODO, intentionally retained
            // surfaces under both the base task marker and the Xtext task marker
            // subtype and must be counted once.
            Set<String> seenTasks = new HashSet<>();

            collectMarkerRows(projects, scan, rows, seenTasks);
            appendMarkersTable(md, rows, scan.limit);
            if (exact != null)
            {
                exact.appendWarnings(md);
            }
            return md.toString();
        }
        catch (IllegalStateException e)
        {
            if (!(e instanceof Refusals.Marker)) throw e;
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    /**
     * Scans the resolved projects for the selected marker families, appending the
     * collected rows to {@code rows} (and de-duplicating task markers via
     * {@code seenTasks}). Stops once {@code limit} rows have been gathered.
     *
     * @param projects the projects to scan (already resolved/filtered)
     * @param scan the immutable scan criteria (marker families, filters and limit)
     * @param rows accumulator the collected rows are appended to
     * @param seenTasks dedup set shared across the two task marker types
     */
    private static void collectMarkerRows(IProject[] projects, MarkerScan scan,
        List<MarkerRow> rows, Set<String> seenTasks)
    {
        for (IProject project : projects) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            Set<String> variants = scan.variantsOf.apply(project);
            if (variants == null)
            {
                continue;
            }
            collectProjectRows(project, new ResourceFilter(variants, scan.exact), scan, rows, seenTasks);

            if (rows.size() >= scan.limit)
            {
                break;
            }
        }
    }

    /** Appends one project's bookmark, then task rows to {@code rows}, while under {@code scan.limit}. */
    private static void collectProjectRows(IProject project, ResourceFilter filter, MarkerScan scan,
        List<MarkerRow> rows, Set<String> seenTasks)
    {
        if (scan.includeBookmarks && rows.size() < scan.limit)
        {
            collectBookmarks(project, rows, filter, scan.limit);
        }
        if (scan.includeTasks && rows.size() < scan.limit)
        {
            collectTasks(project, TASK_MARKER_TYPE, rows, seenTasks, filter, scan.priorityFilter, scan.limit);
            if (rows.size() < scan.limit)
            {
                collectTasks(project, XTEXT_TASK_MARKER_TYPE, rows, seenTasks, filter, scan.priorityFilter, scan.limit);
            }
        }
    }

    /**
     * Immutable holder for the marker-scan criteria threaded through
     * {@link #collectMarkerRows}: which marker families to scan, the object filter of each
     * project ({@code null}: the project contributes nothing), the priority filter and the
     * (already clamped) row limit.
     */
    static final class MarkerScan
    {
        final boolean includeBookmarks;
        final boolean includeTasks;
        final Function<IProject, Set<String>> variantsOf;
        final boolean exact;
        final Integer priorityFilter;
        final int limit;

        MarkerScan(boolean includeBookmarks, boolean includeTasks, Function<IProject, Set<String>> variantsOf,
            boolean exact, Integer priorityFilter, int limit)
        {
            this.includeBookmarks = includeBookmarks;
            this.includeTasks = includeTasks;
            this.variantsOf = variantsOf;
            this.exact = exact;
            this.priorityFilter = priorityFilter;
            this.limit = limit;
        }
    }

    /** One project's object filter over a marker's file. */
    record ResourceFilter(Set<String> variants, boolean exact)
    {
        /** Whether the named file passes; a file outside the metadata tree passes only an empty filter. */
        boolean keeps(MarkerRow row)
        {
            return variants.isEmpty() || ObjectScopeFilter.matches(variants, MarkerRows.resourceLocation(row), exact);
        }
    }

    /**
     * Renders the collected marker {@code rows} as the markdown report body,
     * appending to {@code md}: the heading, the found-count (with the limit-reached
     * notice when applicable) and either the empty-state line or the markers table.
     *
     * @param md the buffer the report body is appended to
     * @param rows the collected marker rows
     * @param limit the (clamped) row limit, used to detect the limit-reached case
     */
    private static void appendMarkersTable(StringBuilder md, List<MarkerRow> rows, int limit)
    {
        md.append("## Markers\n\n"); //$NON-NLS-1$
        md.append("**Found:** ").append(rows.size()).append(" markers"); //$NON-NLS-1$ //$NON-NLS-2$
        if (rows.size() >= limit)
        {
            md.append(Pagination.limitReachedNotice(limit));
        }
        md.append("\n\n"); //$NON-NLS-1$

        if (rows.isEmpty())
        {
            md.append("*No markers found.*\n"); //$NON-NLS-1$
        }
        else
        {
            // Table header (cells escaped by MarkdownUtils.tableRow). The file is named by its address.
            md.append(MarkdownUtils.tableHeader("Kind", "Type", "Priority", "Message", "Project", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                McpKeys.FQN, McpKeys.MODULE_TYPE, "Line")); //$NON-NLS-1$

            for (MarkerRow row : rows)
            {
                String[] address = row.addressCells();
                md.append(MarkdownUtils.tableRow(
                    row.kind,
                    row.type,
                    row.priority,
                    row.message,
                    row.project,
                    address[0],
                    address[1],
                    String.valueOf(row.markerLine)));
            }
        }
    }

    /**
     * Collects bookmark markers from a project into {@code rows}.
     */
    private static void collectBookmarks(IProject project, List<MarkerRow> rows, ResourceFilter filter, int limit)
    {
        try
        {
            IMarker[] markers = project.findMarkers(BOOKMARK_MARKER_TYPE, true, IResource.DEPTH_INFINITE);

            for (IMarker marker : markers) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                if (rows.size() >= limit)
                {
                    break;
                }

                MarkerRow row = MarkerRow.of(project, marker);
                if (!filter.keeps(row))
                {
                    continue;
                }
                row.kind = KEY_BOOKMARK;
                row.type = "BOOKMARK"; //$NON-NLS-1$
                // A bookmark has no priority; render a placeholder so the column reads clearly.
                row.priority = "-"; //$NON-NLS-1$
                row.message = marker.getAttribute(IMarker.MESSAGE, ""); //$NON-NLS-1$
                row.markerLine = marker.getAttribute(IMarker.LINE_NUMBER, -1);
                rows.add(row);
            }
        }
        catch (CoreException e)
        {
            throw Refusals.state("Could not read bookmarks for " + project.getName()
                + ". Check that the project is open and retry.");
        }
    }

    /**
     * Collects task markers of a specific type from a project into {@code rows}.
     * <p>
     * The {@code seen} set is shared across the calls for the different task
     * marker types so that a task surfacing under both (e.g. a BSL task comment that
     * matches both the base task marker and the Xtext task marker subtype) is
     * added once, while any task unique to either type is preserved.
     */
    private static void collectTasks(IProject project, String markerType, List<MarkerRow> rows,
        Set<String> seen, ResourceFilter filter, Integer priorityFilter, int limit)
    {
        try
        {
            IMarker[] markers = project.findMarkers(markerType, true, IResource.DEPTH_INFINITE);

            for (IMarker marker : markers) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                if (rows.size() >= limit)
                {
                    break;
                }

                int markerPriority = marker.getAttribute(IMarker.PRIORITY, IMarker.PRIORITY_NORMAL);
                if (priorityFilter != null && markerPriority != priorityFilter)
                {
                    continue;
                }

                MarkerRow row = MarkerRow.of(project, marker);
                if (!filter.keeps(row))
                {
                    continue;
                }
                row.kind = "task"; //$NON-NLS-1$
                row.message = marker.getAttribute(IMarker.MESSAGE, ""); //$NON-NLS-1$
                row.markerLine = marker.getAttribute(IMarker.LINE_NUMBER, -1);
                row.priority = getPriorityString(markerPriority);
                row.type = getTaskType(row.message);

                // Skip duplicates across the two task marker types.
                if (!seen.add(taskKey(row.path, row.markerLine, row.message, row.priority)))
                {
                    continue;
                }

                rows.add(row);
            }
        }
        catch (CoreException e)
        {
            throw Refusals.state("Could not read tasks for " + project.getName()
                + ". Check that the project is open and retry.");
        }
    }

    /** Maps a priority filter string to the {@link IMarker} priority constant, or null. */
    private static Integer priorityToInt(String priority)
    {
        if (priority == null || priority.isEmpty())
        {
            return null;
        }
        switch (priority.toLowerCase(Locale.ROOT))
        {
            case "high": //$NON-NLS-1$
                return IMarker.PRIORITY_HIGH;
            case KEY_NORMAL:
                return IMarker.PRIORITY_NORMAL;
            case "low": //$NON-NLS-1$
                return IMarker.PRIORITY_LOW;
            default:
                return null;
        }
    }

    /**
     * Builds a stable dedup key for a task from its resource path, line number,
     * message and priority. Pure and headless-unit-testable: identical inputs
     * yield the same key, and a change in any component yields a different key.
     * A null path or message is treated as an empty string.
     *
     * @param path the resource path (may be null)
     * @param line the line number
     * @param message the task message (may be null)
     * @param priority the priority string (may be null)
     * @return a non-null key uniquely identifying the task
     */
    static String taskKey(String path, int line, String message, String priority)
    {
        String safePath = path != null ? path : ""; //$NON-NLS-1$
        String safeMessage = message != null ? message : ""; //$NON-NLS-1$
        String safePriority = priority != null ? priority : ""; //$NON-NLS-1$
        // Use a separator that cannot appear in a line number; the textual
        // fields are compared as-is, so collisions across fields are avoided
        // by the fixed field order plus the separator.
        return safePath + "\n" + line + "\n" + safeMessage + "\n" + safePriority; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Converts a priority integer to its filter string. */
    private static String getPriorityString(int priority)
    {
        switch (priority)
        {
            case IMarker.PRIORITY_HIGH:
                return "high"; //$NON-NLS-1$
            case IMarker.PRIORITY_NORMAL:
                return KEY_NORMAL;
            case IMarker.PRIORITY_LOW:
            default:
                return "low"; //$NON-NLS-1$
        }
    }

    /** Extracts the task type (TODO, FIXME, XXX, HACK) from the marker message. */ // NOSONAR tracking FIXME, intentionally retained; tracking TODO, intentionally retained
    private static String getTaskType(String message)
    {
        if (message == null || message.isEmpty())
        {
            return "TASK"; //$NON-NLS-1$
        }

        String upperMessage = message.toUpperCase(Locale.ROOT);
        if (upperMessage.contains("TODO")) //$NON-NLS-1$
        {
            return "TODO"; //$NON-NLS-1$
        }
        if (upperMessage.contains("FIXME")) //$NON-NLS-1$
        {
            return "FIXME"; //$NON-NLS-1$
        }
        if (upperMessage.contains("XXX")) //$NON-NLS-1$
        {
            return "XXX"; //$NON-NLS-1$
        }
        if (upperMessage.contains("HACK")) //$NON-NLS-1$
        {
            return "HACK"; //$NON-NLS-1$
        }
        return "TASK"; //$NON-NLS-1$
    }

    /** One marker row; the file is named by the shared row fields. */
    static final class MarkerRow extends MarkerRows.Row
    {
        String kind;
        String type;
        String priority;
        /** The workspace path, for de-duplication only; never printed. */
        String path;
        int markerLine;

        static MarkerRow of(IProject project, IMarker marker)
        {
            MarkerRow row = new MarkerRow();
            row.project = project.getName();
            IResource resource = marker.getResource();
            IPath full = resource.getFullPath();
            row.path = full != null ? full.toString() : ""; //$NON-NLS-1$
            if (resource.getType() == IResource.FILE)
            {
                MarkerRows.nameResource(resource.getProjectRelativePath().toString(), row);
            }
            return row;
        }
    }
}
