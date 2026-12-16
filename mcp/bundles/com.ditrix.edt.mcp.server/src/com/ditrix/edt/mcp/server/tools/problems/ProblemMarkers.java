/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MarkerRows;

/** Filters markers and computes page totals inside project read transactions. */
final class ProblemMarkers
{
    private ProblemMarkers()
    {
    }

    /**
     * Collects matching {@link ErrorInfo} entries from the per-project markers, applying the
     * severity/checkId/objects filters and respecting {@code limit}. Each project's markers are
     * processed inside a BM read transaction (when a model is available) so that
     * {@link Marker#getObjectPresentation()} can resolve lazily; projects without a BM model are
     * processed best-effort. The {@code unresolvedShown}/{@code unresolvedFilteredOut} holders
     * are advanced as markers fail to resolve.
     *
     * @param markersByProject the markers grouped by project, in processing order
     * @param bmModelManager the BM model manager, may be {@code null}
     * @param context the immutable collection context (filters, repository, limit and the
     *     two unresolved-marker out-counters)
     * @return the collected errors, capped at {@code context.limit}
     */
    static List<ErrorInfo> collectErrors(Map<IProject, List<Marker>> markersByProject,
        IBmModelManager bmModelManager, CollectContext context)
    {
        final List<ErrorInfo> errors = new ArrayList<>();
        // EVERY marker is tested, also past the page: the total is what tells the caller the answer is
        // partial, and stopping at the limit is how a long answer used to end without saying so (#917).
        // Past the page a marker is only MATCHED (no row is built, and the object presentation - the one
        // model read - is read only when an objects filter needs it), so counting stays cheap.
        forEachScopedProject(markersByProject, bmModelManager, context, (projectObjects, projectMarkers) -> {
            for (Marker marker : projectMarkers)
            {
                // The modulePaths filter is part of the match, so it narrows the stream BEFORE the page.
                MarkerRows.Match match = MarkerRows.matchOf(marker, context.severityFilter, context.checkId,
                    projectObjects, context.modulePathKeys, context.checkRepository, context.unresolvedFilteredOut,
                    context.exactScope);
                if (match == null)
                {
                    continue;
                }
                int index = context.matchCount[0]++;
                if (index < context.offset || errors.size() >= context.limit)
                {
                    continue;
                }
                // The row is built from THIS decision, never from a second filter pass: the presentation and
                // the check-repository lookup are best-effort, so a rerun could reject the marker that was just
                // counted and given this page position, and the next marker would take its place.
                // A placeholder location is only COUNTED once the row is really rendered: the size budget may move
                // the tail of this page to the next one (see appendProblemsPage), so the row carries the flag.
                int[] placeholder = new int[1];
                ErrorInfo row = MarkerRows.buildRow(marker, match, context.checkRepository, context.fixRepository,
                    placeholder, true, ErrorInfo::new);
                row.presentationUnresolved = placeholder[0] > 0;
                errors.add(row);
            }
        });
        return errors;
    }

    /**
     * Runs {@code scan} over each project's markers inside that project's BM read boundary (when a model
     * is available), with the object filter that applies to THAT project. A project that must contribute
     * nothing ({@link CollectContext#objectsFor} returns {@code null}) is skipped.
     */
    private static void forEachScopedProject(Map<IProject, List<Marker>> markersByProject,
        IBmModelManager bmModelManager, CollectContext context,
        BiConsumer<Set<String>, List<Marker>> scan)
    {
        for (Map.Entry<IProject, List<Marker>> entry : markersByProject.entrySet())
        {
            // The objects filter of THIS project. An exact-address call scopes each project by the
            // spellings that resolved THERE, so a project that resolved nothing contributes no
            // marker: an exact address is a claim about one node, and a project the node does not
            // live in cannot own its problems. (This is also what keeps a CLOSED project - whose
            // markers are in the index but whose model cannot be resolved against - from being
            // matched by another project's spelling.)
            final Set<String> projectObjects = context.objectsFor(entry.getKey());
            if (projectObjects == null)
            {
                continue;
            }
            final List<Marker> projectMarkers = entry.getValue();

            // Resolve the project's BM model so getObjectPresentation() can lazily
            // resolve the marker target inside a read transaction. The getModel(IProject)
            // overload is the idiomatic path used across the plugin (FindReferencesTool,
            // CreateMetadataTool, tag tools), so no IDtProjectManager is needed.
            IBmModel bmModel = bmModelManager != null ? BmModelResolver.resolve(entry.getKey(), bmModelManager).getModel() : null;
            if (bmModel != null)
            {
                BmTransactions.<Void>read(bmModel, "CollectProjectErrors", (tx, pm) -> { //$NON-NLS-1$
                    scan.accept(projectObjects, projectMarkers);
                    return null;
                });
            }
            else
            {
                // Not an EDT project (no BM model): best effort. Per-marker access is
                // still guarded, so an unresolved marker is reported, never dropped.
                scan.accept(projectObjects, projectMarkers);
            }
        }
    }

    /**
     * Counts, per severity, the markers that pass every filter of {@code context} EXCEPT the severity one.
     * Run only when a severity filter left nothing: it is what turns that empty answer into "nothing at this
     * level, but N problems at these levels" instead of a report that reads like a clean scope (#918).
     *
     * @return severity -&gt; count, in severity order; empty when no severity filter is set or nothing else
     *     matches either
     */
    static Map<MarkerSeverity, Integer> countOtherSeverities(Map<IProject, List<Marker>> markersByProject,
        IBmModelManager bmModelManager, CollectContext context)
    {
        Map<MarkerSeverity, Integer> counts = new EnumMap<>(MarkerSeverity.class);
        if (context.severityFilter == null)
        {
            return counts;
        }
        // Scratch counter: this second look must not double the unresolved-location warning of the scan.
        int[] scratch = new int[1];
        forEachScopedProject(markersByProject, bmModelManager, context, (projectObjects, projectMarkers) -> {
            for (Marker marker : projectMarkers)
            {
                MarkerSeverity severity = marker.getSeverity() != null ? marker.getSeverity() : MarkerSeverity.NONE;
                if (severity != context.severityFilter
                    && MarkerRows.matches(marker, null, context.checkId, projectObjects, context.modulePathKeys,
                        context.checkRepository, scratch, context.exactScope))
                {
                    counts.merge(severity, 1, Integer::sum);
                }
            }
        });
        return counts;
    }

    /** Appends the note of {@link MarkerRows#appendOtherSeveritiesNote} for a severity filter that left nothing. */
    static void appendOtherSeverities(StringBuilder md, Map<IProject, List<Marker>> markersByProject,
        IBmModelManager bmModelManager, CollectContext context)
    {
        if (context.severityFilter != null)
        {
            MarkerRows.appendOtherSeveritiesNote(md, context.severityFilter,
                countOtherSeverities(markersByProject, bmModelManager, context));
        }
    }

    /**
     * Immutable holder for the per-call collection context threaded through {@link #collectErrors}:
     * the severity / checkId / objects filters, the check repository, the result {@code limit} and
     * the two unresolved-marker out-counters. The {@code int[]} counters are shared references whose
     * contents are advanced exactly as before. Bundles the parameters without changing any value.
     */
    static final class CollectContext
    {
        final MarkerSeverity severityFilter;
        final String checkId;
        final Set<String> objects;
        final ICheckRepository checkRepository;
        final IFixRepository fixRepository;
        final int limit;
        final int[] unresolvedShown;
        final int[] unresolvedFilteredOut;
        final boolean exactScope;
        /**
         * PER-PROJECT object filters, or {@code null} when {@link #objects} applies to every
         * project. Only an exact-address call sets it: each project is scoped by the spellings that
         * resolved THERE, and a project that is absent resolved nothing and must contribute no
         * marker at all.
         */
        final Map<String, Set<String>> objectsByProject;
        /** The {@code modulePaths} keys ({@link MarkerRows#modulePathKeys}); empty = no module filter. */
        final Set<String> modulePathKeys;
        /** How many matching problems precede the page ({@code offset}). */
        final int offset;
        /** Out-counter: how many problems match the filters, over every page. */
        final int[] matchCount = new int[1];

        CollectContext(MarkerSeverity severityFilter, String checkId, Set<String> objects,
            ICheckRepository checkRepository, IFixRepository fixRepository, int limit,
            int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope,
            Map<String, Set<String>> objectsByProject, Set<String> modulePathKeys)
        {
            this(severityFilter, checkId, objects, checkRepository, fixRepository, limit, unresolvedShown,
                unresolvedFilteredOut, exactScope, objectsByProject, modulePathKeys, 0);
        }

        CollectContext(MarkerSeverity severityFilter, String checkId, Set<String> objects,
            ICheckRepository checkRepository, IFixRepository fixRepository, int limit,
            int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope,
            Map<String, Set<String>> objectsByProject, Set<String> modulePathKeys, int offset)
        {
            this.offset = Math.max(0, offset);
            this.modulePathKeys = modulePathKeys != null ? modulePathKeys : Collections.<String> emptySet();
            this.severityFilter = severityFilter;
            this.checkId = checkId;
            this.objects = objects;
            this.checkRepository = checkRepository;
            this.fixRepository = fixRepository;
            this.limit = limit;
            this.unresolvedShown = unresolvedShown;
            this.unresolvedFilteredOut = unresolvedFilteredOut;
            this.exactScope = exactScope;
            this.objectsByProject = objectsByProject;
        }

        /**
         * The object filter to apply to {@code project}'s markers, or {@code null} when the project
         * must contribute nothing at all (an exact-address call whose addresses resolved in some
         * OTHER project).
         *
         * @param project the project whose markers are about to be scanned
         * @return the filter variants, or {@code null} to skip the project entirely
         */
        Set<String> objectsFor(IProject project)
        {
            return objectsForProject(objectsByProject, objects, project.getName());
        }

        /** How many problems matched the filters in the last {@link #collectErrors} run, over every page. */
        int total()
        {
            return matchCount[0];
        }
    }

    /**
     * The object filter that applies to one project's markers.
     *
     * @param objectsByProject the per-project filters of an exact-address call, or {@code null} when
     *     one filter applies to every project (the loose {@code objects} call)
     * @param objects the single filter to use when {@code objectsByProject} is {@code null}
     * @param projectName the project whose markers are about to be scanned
     * @return the filter variants, or {@code null} when the project must contribute nothing at all
     */
    static Set<String> objectsForProject(Map<String, Set<String>> objectsByProject,
        Set<String> objects, String projectName)
    {
        if (objectsByProject == null)
        {
            return objects;
        }
        Set<String> scoped = objectsByProject.get(projectName);
        return scoped == null || scoped.isEmpty() ? null : scoped;
    }

    /**
     * Applies the severity/checkId/objects filters to a single marker and, if it passes, builds its
     * {@link ErrorInfo}; {@code null} when filtered out. Must run inside a BM read transaction. The
     * row building lives in {@link MarkerRows#buildIfMatches}.
     */
    static ErrorInfo buildIfMatches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, ICheckRepository checkRepository, IFixRepository fixRepository,
        int[] unresolvedShown, int[] unresolvedFilteredOut)
    {
        return buildIfMatches(marker, severityFilter, checkId, objects, checkRepository, fixRepository,
            unresolvedShown, unresolvedFilteredOut, false);
    }

    /**
     * As {@link #buildIfMatches(Marker, MarkerSeverity, String, Set, ICheckRepository, IFixRepository, int[], int[])}
     * but threading {@code exactScope} into the objects filter (segment-boundary vs substring - see
     * {@link MarkerRows#excludedByObjectsFilter(Set, boolean, String, int[], boolean)}).
     */
    static ErrorInfo buildIfMatches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, ICheckRepository checkRepository, IFixRepository fixRepository,
        int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope)
    {
        return MarkerRows.buildIfMatches(marker, severityFilter, checkId, objects, checkRepository,
            fixRepository, unresolvedShown, unresolvedFilteredOut, exactScope, ErrorInfo::new);
    }

    /** @see MarkerRows#excludedByObjectsFilter(Set, boolean, String, int[], boolean) */
    static boolean excludedByObjectsFilter(Set<String> objects, boolean presentationResolved,
        String objectPresentation, int[] unresolvedFilteredOut)
    {
        return excludedByObjectsFilter(objects, presentationResolved, objectPresentation,
            unresolvedFilteredOut, false);
    }

    /** @see MarkerRows#excludedByObjectsFilter(Set, boolean, String, int[], boolean) */
    static boolean excludedByObjectsFilter(Set<String> objects, boolean presentationResolved,
        String objectPresentation, int[] unresolvedFilteredOut, boolean exactScope)
    {
        return MarkerRows.excludedByObjectsFilter(objects, presentationResolved, objectPresentation,
            unresolvedFilteredOut, exactScope);
    }

    /**
     * Helper class to store error info; the fields live in {@link MarkerRows.Row}.
     */
    static class ErrorInfo extends MarkerRows.Row
    {
        /**
         * Whether this row carries the unresolved-location placeholder; counted only among the rows a page
         * really renders. {@code transient}: internal, never part of the structured {@code problems} payload.
         */
        @SuppressWarnings("java:S2065") // transient is how Gson leaves a field out; this class is never serialized by Java
        transient boolean presentationUnresolved;
    }
}
