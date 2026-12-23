/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.CallerNode;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.CallerInfo;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.UnresolvedCall;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules.CandidateScan;
import com.ditrix.edt.mcp.server.utils.BslCallPreparation;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Match;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;

/** Finds single-hop caller invocations with semantic verification. */
final class DirectCallers
{
    private final BslCallTargetResolver callResolver;

    DirectCallers(BslCallTargetResolver callResolver)
    {
        this.callResolver = callResolver;
    }

    /**
     * Collects direct call sites using the same bounded read host as the transitive walk. Unless
     * {@code exactTotal} is set, the walk stops at the module where {@code limit} call sites have
     * been found and reports the total as a lower bound.
     */
    String findSingleHopCallers(TransitiveContext ctx, CallerNode root, int limit, boolean exactTotal,
        BooleanSupplier expired)
    {
        var diag = new CallGraphTraversal.Diagnostics();
        CandidateScan scan = CandidateModules.collectCandidatesMentioningAny(ctx.project, Set.of(CandidateModules.foldCase(root.methodName)),
            diag, expired, ctx.unreadable);
        CallerSearch search = new CallerSearch(new BslCallTargetResolver.Target(
            root.methodUri, root.methodName, root.modulePath, root.exported), limit, expired);
        search.preparation = ctx.preparation;
        search.exactTotal = exactTotal;
        List<CallerInfo> callers = new ArrayList<>();
        search.cutShort = scan.cutShort;
        scanSingleHopCandidates(ctx, scan.files, search, callers, diag);
        List<String> reasons = CallerReport.searchGapReasons(diag, search.cutShort);
        if (!search.unresolved.isEmpty())
        {
            reasons.add(CallerReport.semanticGapReason(search.unresolved.size()));
        }
        return CallerReport.formatCallersOutput(root.modulePath, root.methodName, callers, search.totalReferences,
            String.join("; ", reasons), search.stoppedAtLimit) //$NON-NLS-1$
            + CallerReport.gapTables(search.unresolved, ctx.unverified);
    }

    /** Each chunk releases both its heavy-parse slot and the BM read boundary before the next. */
    private void scanSingleHopCandidates(TransitiveContext ctx, List<IFile> candidates, CallerSearch search,
        List<CallerInfo> callers, CallGraphTraversal.Diagnostics diag)
    {
        for (int from = 0; from < candidates.size(); from += CandidateModules.READ_CHUNK_SIZE)
        {
            List<IFile> chunk = candidates.subList(from, Math.min(from + CandidateModules.READ_CHUNK_SIZE, candidates.size()));
            if (search.expired.getAsBoolean())
            {
                search.cutShort = true;
            }
            else
            {
                scanSingleHopChunk(ctx, chunk, search, callers, diag);
            }
            if (stopsAfterChunk(search, callers, candidates.size(), from, chunk))
            {
                break;
            }
        }
    }

    private void scanSingleHopChunk(TransitiveContext ctx, List<IFile> chunk, CallerSearch search,
        List<CallerInfo> callers, CallGraphTraversal.Diagnostics diag)
    {
        List<IFile> deferred = new ArrayList<>();
        Map<IFile, CandidateCallers> results = new HashMap<>();
        ctx.readExecutor.accept(() -> {
            try
            {
                matchSingleHopChunk(ctx, chunk, search, callers, diag, results, deferred);
            }
            finally
            {
                CandidateModules.unloadWalkResources(ctx);
            }
        });
        if (!search.cutShort && !deferred.isEmpty())
        {
            ctx.preparation.preparePending(ctx.project, search.expired);
            ctx.readExecutor.accept(() -> {
                try
                {
                    matchSingleHopChunk(ctx, deferred, search, callers, diag, results, null);
                }
                finally
                {
                    CandidateModules.unloadWalkResources(ctx);
                }
            });
        }
        // Preserve source order and the row limit even when an earlier file needed preparation.
        for (IFile file : chunk)
        {
            CandidateCallers result = results.get(file);
            if (result == null)
            {
                continue;
            }
            search.totalReferences += result.total();
            search.unresolved.addAll(result.unresolved());
            int remaining = Math.max(0, search.limit - callers.size());
            callers.addAll(result.callers().subList(0, Math.min(remaining, result.callers().size())));
        }
    }

    private static boolean stopsAfterChunk(CallerSearch search, List<CallerInfo> callers, int candidateCount, int from,
        List<IFile> chunk)
    {
        if (search.cutShort)
        {
            return true;
        }
        if (search.limitReachedAt != null)
        {
            // A lower bound only when something was left unread; reaching the limit on the
            // last candidate still saw every call site.
            search.stoppedAtLimit = from + chunk.indexOf(search.limitReachedAt) < candidateCount - 1;
            return true;
        }
        // Revisited modules may fill the limit only once final; the next slice is then not read.
        if (!search.exactTotal && callers.size() >= search.limit)
        {
            search.stoppedAtLimit = from + chunk.size() < candidateCount;
            return true;
        }
        return false;
    }

    /** Keep module results local until its unresolved calls have had one preparation attempt. */
    private void matchSingleHopChunk(TransitiveContext ctx, List<IFile> chunk, CallerSearch search,
        List<CallerInfo> callers, CallGraphTraversal.Diagnostics diag,
        Map<IFile, CandidateCallers> results, List<IFile> deferred)
    {
        int rows = callers.size();
        for (IFile file : chunk)
        {
            Candidate candidate = matchCandidate(ctx, file, search, callers, diag, results, deferred);
            if (candidate == Candidate.COUNTED)
            {
                rows += results.get(file).callers().size();
            }
            // Only the first pass stops: a deferred revisit re-reads modules already counted here.
            boolean full = candidate == Candidate.COUNTED && deferred != null && !search.exactTotal
                && rows >= search.limit;
            if (full)
            {
                search.limitReachedAt = file;
            }
            if (full || candidate == Candidate.CUT_SHORT)
            {
                break;
            }
        }
    }

    /** How {@link #matchCandidate} left one candidate module. */
    private enum Candidate
    {
        /** Not loaded, or queued for preparation: none of its rows count towards the limit yet. */
        UNCOUNTED,
        /** The deadline cut the walk short: the chunk ends here. */
        CUT_SHORT,
        /** A final result: its rows count towards the limit. */
        COUNTED
    }

    /** Matches one candidate of a chunk and keeps its result; a revisit passes {@code deferred == null}. */
    private Candidate matchCandidate(TransitiveContext ctx, IFile file, CallerSearch search, List<CallerInfo> callers,
        CallGraphTraversal.Diagnostics diag, Map<IFile, CandidateCallers> results, List<IFile> deferred)
    {
        if (search.expired.getAsBoolean())
        {
            search.cutShort = true;
            return Candidate.CUT_SHORT;
        }
        String path = file.getProjectRelativePath().removeFirstSegments(1).toString();
        Module module = CandidateModules.loadCandidate(ctx, path, diag);
        if (module == null)
        {
            return Candidate.UNCOUNTED;
        }
        var local = new CallerSearch(search.target, Math.max(0, search.limit - callers.size()), search.expired);
        local.preparation = ctx.preparation;
        List<CallerInfo> matches = new ArrayList<>();
        int count = scanCandidateInvocations(module, local,
            path.equalsIgnoreCase(search.target.modulePath()), path, matches);
        results.put(file, new CandidateCallers(count, List.copyOf(local.unresolved), List.copyOf(matches)));
        boolean provisional = !local.cutShort && deferred != null && ctx.preparation.hasPending(module);
        if (provisional)
        {
            deferred.add(file);
        }
        if (local.cutShort)
        {
            search.cutShort = true;
            return Candidate.CUT_SHORT;
        }
        // A module queued for preparation is provisional: its revisit may turn a shape match into
        // a semantic negative, so only final module results count towards the row limit.
        return provisional ? Candidate.UNCOUNTED : Candidate.COUNTED;
    }

    private record CandidateCallers(int total, List<UnresolvedCall> unresolved, List<CallerInfo> callers) { }

    /**
     * Scans a single candidate module for invocations that resolve to the target method, appending a
     * {@link CallerInfo} for each match (up to {@code limit} total across all candidates) into the
     * shared {@code callers} list. The deadline is also passed into EDT's native resolver.
     *
     * @param candidateModule the module to scan
     * @param search the loop-invariant target-method identity (URI, name, declaring module, limit)
     * @param candidateIsTarget {@code true} when this candidate is the module declaring the method
     * @param relToSrc the candidate's source-relative path, used when building a {@link CallerInfo}
     * @param callers the shared accumulator of matched callers (appended to, never reassigned)
     * @return the number of invocations in this candidate that target the method
     */
    private int scanCandidateInvocations(Module candidateModule, CallerSearch search,
        boolean candidateIsTarget, String relToSrc, List<CallerInfo> callers)
    {
        int matched = 0;
        var preparation = preparationFor(search);
        var prepared = preparation.preparedCalls(candidateModule);
        for (Iterator<EObject> iter = candidateModule.eAllContents(); iter.hasNext();) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (Thread.currentThread().isInterrupted())
            {
                throw new org.eclipse.core.runtime.OperationCanceledException();
            }
            if (search.expired.getAsBoolean())
            {
                search.cutShort = true;
                break;
            }
            EObject obj = iter.next();
            if (!(obj instanceof Invocation))
            {
                continue;
            }
            Invocation inv = (Invocation)obj;
            if (!matchesName(inv, search.target.name()))
            {
                continue;
            }
            var resolved = prepared.resolve(inv, search.expired);
            if (search.expired.getAsBoolean())
            {
                search.cutShort = true;
                break;
            }
            if (recordMatch(resolved.match(search.target, candidateIsTarget), search, inv, relToSrc, callers))
            {
                matched++;
            }
        }
        return matched;
    }

    private static boolean matchesName(Invocation inv, String expected)
    {
        String name = InvocationText.resolveInvocationName(inv);
        return name != null && name.equalsIgnoreCase(expected);
    }

    private static boolean recordMatch(Match match, CallerSearch search, Invocation inv, String relToSrc,
        List<CallerInfo> callers)
    {
        if (match == Match.UNRESOLVED)
        {
            search.unresolved.add(CallerLocations.unresolvedCall(inv, relToSrc, List.of(search.target)));
        }
        if (match != Match.MATCH)
        {
            return false;
        }
        if (callers.size() < search.limit)
        {
            callers.add(CallerLocations.buildCallerInfo(inv, relToSrc, search.target.name()));
        }
        return true;
    }

    /**
     * Per-search target identity, deadline and counters shared by all direct-caller read slices.
     */
    private static final class CallerSearch
    {
        final BslCallTargetResolver.Target target;
        final int limit;
        final BooleanSupplier expired;
        final List<UnresolvedCall> unresolved = new ArrayList<>();
        int totalReferences;
        boolean cutShort;
        BslCallPreparation preparation;

        /** Walk every candidate for the exact total instead of stopping once {@link #limit} rows are found. */
        boolean exactTotal;

        /** The module at which the row limit was reached, or {@code null}. */
        IFile limitReachedAt;

        /** The walk stopped at the row limit with candidates left, so the total is a lower bound. */
        boolean stoppedAtLimit;

        CallerSearch(BslCallTargetResolver.Target target, int limit, BooleanSupplier expired)
        {
            this.target = target;
            this.limit = limit;
            this.expired = expired;
        }
    }

    private BslCallPreparation preparationFor(CallerSearch search)
    {
        return search.preparation == null ? new BslCallPreparation(callResolver) : search.preparation;
    }
}
