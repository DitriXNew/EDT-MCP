/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;

import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.UnresolvedCall;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules.CandidateScan;
import com.ditrix.edt.mcp.server.utils.BslCallPreparation;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.ServerTiming;

/** Expands one caller graph frontier into ordered edges. */
public final class CallerExpansion
{
    private CallerExpansion()
    {
    }

    /**
     * Wall-clock ceiling (ms) on caller searches at every depth, including native type inference.
     *
     * <p>{@link ServerTiming#CLIENT_ANSWER_BUDGET_MS}: a walk allowed to run past it returns nothing the caller
     * ever sees, while stopping there yields a labelled partial answer. The deadline is checked between modules,
     * so a walk may overrun it by one module.
     *
     * <p>The budget covers the WHOLE call, not just the walk: the clock starts before the root is
     * resolved, so a root retry after an EDT context restart (750 ms pause, up to 10 s settle, a
     * second resolution) is paid out of these 45 s and the gap below the transport timeout stays
     * intact. See {@link #transitiveDeadlineNanos(long)}.
     */
    public static final long TRANSITIVE_TIME_BUDGET_MS = ServerTiming.CLIENT_ANSWER_BUDGET_MS;

    /**
     * The {@link System#nanoTime()} instant at which a caller search must stop, counted from the
     * moment the call started (not from when the walk begins), so everything spent before the walk
     * - the root resolution and its restart retry - comes out of {@link #TRANSITIVE_TIME_BUDGET_MS}.
     *
     * @param callStartedNanos {@code System.nanoTime()} taken before the root was resolved
     * @return the deadline on the same clock
     */
    public static long transitiveDeadlineNanos(long callStartedNanos)
    {
        return callStartedNanos + TimeUnit.MILLISECONDS.toNanos(TRANSITIVE_TIME_BUDGET_MS);
    }

    /** Everything a level expansion needs that does not change between levels. */
    static final class TransitiveContext
    {
        final IProject project;
        final String projectName;
        final ResourceSet resourceSet;
        final java.util.function.Consumer<Runnable> readExecutor;
        final BslCallPreparation preparation;

        /**
         * Paths already counted in each diagnostic category. The walk re-reads and re-scans the
         * same files at every level, so counting per ATTEMPT would report "3 unreadable files" for
         * one unreadable file in a three-level walk - a number about our own loop rather than about
         * the project. Each category counts distinct paths.
         */
        final Set<String> unreadable = new HashSet<>();

        /** Paths already counted as unloadable; see {@link #unreadable}. */
        final Set<String> unloadable = new HashSet<>();

        /** Why each path already counted has no verified parse; see {@link #unreadable}. */
        final Map<String, BslMethodRecovery.ParseGap> unverified = new LinkedHashMap<>();

        /** Calls already counted as semantic gaps across levels and targets, by invocation URI. */
        final Map<URI, UnresolvedCall> unresolved = new LinkedHashMap<>();

        /**
         * What the resource set held before the walk; {@link CandidateModules#unloadWalkResources} keeps these. The
         * caller lists them inside the root's model read: the live set is never enumerated here.
         */
        final Set<Resource> initialResources = Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        TransitiveContext(IProject project, String projectName, ResourceSet resourceSet,
            java.util.function.Consumer<Runnable> readExecutor, BslCallTargetResolver resolver,
            Collection<Resource> initialResources)
        {
            this.project = project;
            this.projectName = projectName;
            this.resourceSet = resourceSet;
            this.readExecutor = readExecutor;
            this.preparation = new BslCallPreparation(resolver);
            this.initialResources.addAll(initialResources);
        }
    }

    /**
     * One node of the transitive result: a method (or a module's top-level code) that calls into the
     * level below it.
     */
    static final class CallerNode
    {
        final String modulePath;

        /** {@code null} when the call sits in module-level code, which no method name addresses. */
        final String methodName;

        /** {@code null} for module-level code; otherwise the exact identity used when matching. */
        final URI methodUri;

        final int line;
        final boolean exported;

        CallerNode(String modulePath, String methodName, URI methodUri, int line, boolean exported)
        {
            this.modulePath = modulePath;
            this.methodName = methodName;
            this.methodUri = methodUri;
            this.line = line;
            this.exported = exported;
        }
    }

    /**
     * The full identity of one method being searched for in a level. Batching must carry ALL of it,
     * not just the URI: the fallback also needs the module kind, owner and export visibility.
     * These belong to each target, as does whether the candidate is the declaring module.
     * Sharing either across a same-name batch is exactly how a batched search stops being equivalent
     * to the single-hop searches it replaces.
     */
    static final class Target
    {
        final URI methodUri;
        final String methodName;
        final String modulePath;
        final BslCallTargetResolver.Target identity;
        final CallGraphTraversal.Node node;

        Target(CallerNode payload, CallGraphTraversal.Node node)
        {
            this.methodUri = payload.methodUri;
            this.methodName = payload.methodName;
            this.modulePath = payload.modulePath;
            this.identity = new BslCallTargetResolver.Target(
                methodUri, methodName, modulePath, payload.exported);
            this.node = node;
        }
    }

    /** A caller found during one level, before it becomes a traversal edge. */
    static final class Discovered
    {
        final CallGraphTraversal.Node parent;
        final String key;
        final String modulePath;
        final String methodName;
        final URI methodUri;
        int line;
        final boolean exported;

        Discovered(CallGraphTraversal.Node parent, String key, String modulePath, String methodName,
            URI methodUri, int line, boolean exported)
        {
            this.parent = parent;
            this.key = key;
            this.modulePath = modulePath;
            this.methodName = methodName;
            this.methodUri = methodUri;
            this.line = line;
            this.exported = exported;
        }
    }

    /**
     * Expands one BFS level: finds every caller - a method, or a module body - that calls any
     * method in {@code frontier}.
     * <p>
     * One level is ONE pass over the project's sources testing every frontier name at once - which
     * is the whole point of doing this server-side. A per-node walk would re-read the project once
     * per discovered method; this re-reads it once per LEVEL.
     *
     * @param ctx the per-request context
     * @param frontier the methods whose callers are wanted
     * @param expired the cooperative time signal
     * @return the level's edges and everything that could not be searched
     */
    static CallGraphTraversal.Expansion expandCallers(TransitiveContext ctx,
        List<CallGraphTraversal.Node> frontier, BooleanSupplier expired)
    {
        CallGraphTraversal.Diagnostics diag = new CallGraphTraversal.Diagnostics();

        Map<String, List<Target>> byName = groupTargets(frontier);
        if (byName.isEmpty())
        {
            return new CallGraphTraversal.Expansion(Collections.emptyList(), diag, false);
        }

        CandidateScan scan =
            CandidateModules.collectCandidatesMentioningAny(ctx.project, byName.keySet(), diag, expired, ctx.unreadable);
        List<IFile> candidates = scan.files;

        // Keyed by the (caller, target) PAIR in first-seen order: repeated call sites from one
        // caller to one target collapse into a single edge (keeping the earliest line) instead of
        // looking like graph re-convergence, while a caller that calls two different frontier
        // methods still contributes both relations.
        Map<String, Discovered> found = new LinkedHashMap<>();
        // A prefilter that ran out of time left an unknown number of modules unexamined. That is the
        // same kind of silent hole as an unreadable file and must travel with the result.
        boolean cutShort = scan.cutShort;
        for (int from = 0; from < candidates.size(); from += CandidateModules.READ_CHUNK_SIZE)
        {
            List<IFile> chunk = candidates.subList(from, Math.min(from + CandidateModules.READ_CHUNK_SIZE, candidates.size()));
            if (expired.getAsBoolean() || CallerMatching.scanAndPrepareChunk(ctx, chunk, byName, found, diag, expired))
            {
                cutShort = true;
                break;
            }
        }

        return new CallGraphTraversal.Expansion(orderedEdges(found), diag, cutShort);
    }

    static Map<String, List<Target>> groupTargets(List<CallGraphTraversal.Node> frontier)
    {
        Map<String, List<Target>> byName = new HashMap<>();
        for (CallGraphTraversal.Node node : frontier)
        {
            CallerNode payload = (CallerNode)node.getPayload();
            if (payload == null || payload.methodName == null || payload.methodUri == null)
            {
                continue;
            }
            byName.computeIfAbsent(CandidateModules.foldCase(payload.methodName), k -> new ArrayList<>())
                .add(new Target(payload, node));
        }
        return byName;
    }

    private static List<CallGraphTraversal.Edge> orderedEdges(Map<String, Discovered> found)
    {
        List<Discovered> ordered = new ArrayList<>(found.values());
        // A stable order makes the whole result reproducible: the engine emits edges as given, and
        // the FIRST edge to a method is the one whose parent becomes its witness.
        ordered.sort(Comparator.comparing((Discovered d) -> CandidateModules.foldCase(d.modulePath))
            .thenComparing(d -> d.methodName == null ? "" : CandidateModules.foldCase(d.methodName)) //$NON-NLS-1$
            .thenComparing(d -> d.key)
            // Two edges can now share a caller (it calls two frontier methods); the parent's own
            // position is what still makes the order total, and with it the chosen witness.
            .thenComparing(d -> d.parent.getIndex()));

        List<CallGraphTraversal.Edge> edges = new ArrayList<>(ordered.size());
        for (Discovered d : ordered)
        {
            edges.add(new CallGraphTraversal.Edge(d.parent, d.key,
                new CallerNode(d.modulePath, d.methodName, d.methodUri, d.line, d.exported), d.methodName != null));
        }
        return edges;
    }
}
