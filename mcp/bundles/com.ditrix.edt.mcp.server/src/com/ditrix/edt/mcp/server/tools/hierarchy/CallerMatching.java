/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.Discovered;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.Target;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.UnresolvedCall;
import com.ditrix.edt.mcp.server.utils.BslCallPreparation;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Match;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;

/** Matches prepared invocations against the targets of a traversal step. */
final class CallerMatching
{
    private CallerMatching()
    {
    }

    /**
     * Parses and searches one chunk of candidate modules inside one BM read, which is why it is a
     * chunk and not the whole level. The request's resource set is not thread-safe: only the calling
     * thread uses it.
     *
     * @param ctx the per-request context
     * @param chunk the candidate files to search
     * @param byName lower-cased method name to the targets carrying that name
     * @param found the level's accumulator, keyed by discovered method
     * @param diag the accumulator for modules that could not be loaded or parsed
     * @param expired the cooperative time signal, consulted between modules
     * @return {@code true} when the time budget stopped this chunk before it was finished
     */
    private static boolean matchChunk(TransitiveContext ctx, List<IFile> chunk, Map<String, List<Target>> byName,
        Map<String, Discovered> found, CallGraphTraversal.Diagnostics diag, BooleanSupplier expired,
        List<IFile> deferred)
    {
        for (IFile file : chunk)
        {
            // Between MODULES, not just between chunks: the deadline cannot interrupt a parse that
            // has already started, so the finest granularity available is one module. A single
            // pathological module can still overrun it - that is a real limit, not a hidden one.
            if (expired.getAsBoolean())
            {
                return true;
            }
            String relToSrc = file.getProjectRelativePath().removeFirstSegments(1).toString();
            Module candidateModule = CandidateModules.loadCandidate(ctx, relToSrc, diag);
            if (candidateModule == null)
            {
                continue;
            }
            Map<String, Discovered> matches = new LinkedHashMap<>();
            Map<URI, UnresolvedCall> gaps = new LinkedHashMap<>();
            boolean cut = scanForTargets(candidateModule, relToSrc, byName, matches,
                new SemanticGaps(new CallGraphTraversal.Diagnostics(), gaps), expired, ctx.preparation);
            if (!cut && deferred != null && ctx.preparation.hasPending(candidateModule))
            {
                deferred.add(file);
            }
            else
            {
                found.putAll(matches);
                countGaps(ctx, diag, gaps);
            }
            if (cut)
            {
                return true;
            }
        }
        return false;
    }

    private static void countGaps(TransitiveContext ctx, CallGraphTraversal.Diagnostics diag,
        Map<URI, UnresolvedCall> gaps)
    {
        gaps.forEach((uri, call) -> {
            if (ctx.unresolved.putIfAbsent(uri, call) == null)
            {
                diag.addUnresolvedCall();
            }
        });
    }

    /** Match once under the host boundary, then prepare and revisit only unresolved modules. */
    static boolean scanAndPrepareChunk(TransitiveContext ctx, List<IFile> chunk, Map<String, List<Target>> byName,
        Map<String, Discovered> found, CallGraphTraversal.Diagnostics diag, BooleanSupplier expired)
    {
        List<IFile> deferred = new ArrayList<>();
        boolean[] cut = { false };
        ctx.readExecutor.accept(() -> {
            try
            {
                cut[0] = matchChunk(ctx, chunk, byName, found, diag, expired, deferred);
            }
            finally
            {
                CandidateModules.unloadWalkResources(ctx);
            }
        });
        if (!cut[0] && !deferred.isEmpty())
        {
            ctx.preparation.preparePending(ctx.project, expired);
            ctx.readExecutor.accept(() -> {
                try
                {
                    cut[0] = matchChunk(ctx, deferred, byName, found, diag, expired, null);
                }
                finally
                {
                    CandidateModules.unloadWalkResources(ctx);
                }
            });
        }
        return cut[0];
    }

    /**
     * Where a scan records its semantic gaps: the level's diagnostics, and the calls already counted across
     * levels, by invocation URI.
     */
    private record SemanticGaps(CallGraphTraversal.Diagnostics diag, Map<URI, UnresolvedCall> unresolved)
    {
    }

    /**
     * Walks one parsed module and records every invocation that resolves to one of the level's
     * targets. Each target is judged by the SAME predicate the single-hop search uses, with its own
     * declaration identity and its own "is this the declaring module" answer, and a caller that
     * matches several targets yields one edge PER TARGET - so one batched pass yields the same
     * distinct caller-to-target RELATIONS the separate single-hop searches would have.
     * <p>
     * Not the same ROWS: a single-hop search prints one row per call site, while a level collapses
     * repeated calls from one caller to one target into a single edge (keeping the earliest line),
     * because the transitive view answers "which callers", not "which call sites".
     *
     * @param candidateModule the parsed module to search
     * @param relToSrc the module's source-relative path
     * @param byName lower-cased method name to the targets carrying that name
     * @param found the level's accumulator, keyed by discovered method
     * @param gaps semantic gaps found in this level, and the calls already counted across levels
     * @param expired cooperative time signal, also passed into EDT resolution
     * @return whether the time budget stopped the scan
     */
    private static boolean scanForTargets(Module candidateModule, String relToSrc,
        Map<String, List<Target>> byName, Map<String, Discovered> found, SemanticGaps gaps, BooleanSupplier expired,
        BslCallPreparation preparation)
    {
        var prepared = preparation.preparedCalls(candidateModule);
        for (Iterator<EObject> iter = candidateModule.eAllContents(); iter.hasNext();)
        {
            if (stopScanning(expired))
            {
                return true;
            }
            EObject obj = iter.next();
            List<Target> targets = obj instanceof Invocation ? invocationTargets((Invocation)obj, byName) : null;
            if (targets == null)
            {
                continue;
            }
            Invocation inv = (Invocation)obj;
            if (expired.getAsBoolean())
            {
                return true;
            }
            var resolved = prepared.resolve(inv, expired);
            if (expired.getAsBoolean())
            {
                return true;
            }
            if (matchTargets(inv, relToSrc, resolved, targets, found))
            {
                recordGap(gaps, inv, relToSrc, targets);
            }
        }
        return false;
    }

    private static List<Target> invocationTargets(Invocation inv, Map<String, List<Target>> byName)
    {
        String callName = InvocationText.resolveInvocationName(inv);
        return callName == null || callName.isEmpty() ? null : byName.get(CandidateModules.foldCase(callName));
    }

    private static boolean matchTargets(Invocation inv, String relToSrc, BslCallTargetResolver.ResolvedCall resolved,
        List<Target> targets, Map<String, Discovered> found)
    {
        boolean gap = false;
        for (Target target : targets)
        {
            boolean candidateIsTarget = relToSrc.equalsIgnoreCase(target.identity.modulePath());
            Match match = resolved.match(target.identity, candidateIsTarget);
            gap |= match == Match.UNRESOLVED;
            if (match == Match.MATCH)
            {
                CallerLocations.recordDiscovered(inv, relToSrc, target, found);
            }
        }
        return gap;
    }

    private static boolean stopScanning(BooleanSupplier expired)
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new org.eclipse.core.runtime.OperationCanceledException();
        }
        return expired.getAsBoolean();
    }

    private static void recordGap(SemanticGaps gaps, Invocation inv, String relToSrc, List<Target> targets)
    {
        URI uri = EcoreUtil.getURI(inv);
        if (!gaps.unresolved().containsKey(uri))
        {
            gaps.unresolved().put(uri, CallerLocations.unresolvedCall(inv, relToSrc,
                targets.stream().map(target -> target.identity).toList()));
            gaps.diag().addUnresolvedCall();
        }
    }
}
