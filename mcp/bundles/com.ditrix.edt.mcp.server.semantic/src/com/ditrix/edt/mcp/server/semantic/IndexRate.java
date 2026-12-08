// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress;

/** Use prior counts for known work and extrapolate density for paths without a matching prior. */
final class IndexRate
{
    private static final long WARMUP_MS = 30_000;
    private static final long WINDOW_MS = 60_000;
    private record Sample(long time, long modules, long documents) { }

    private final LongSupplier clock;
    private final long started;
    private final long totalModules;
    private final Map<String, Long> prior;
    private long priorRemaining;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long processedModules, documents, windowDocuments, windowModules;

    IndexRate(LongSupplier clock, long totalModules)
    {
        this(clock, totalModules, null);
    }

    IndexRate(LongSupplier clock, long totalModules, Map<String, Long> prior)
    {
        this.clock = clock;
        this.totalModules = totalModules;
        this.started = clock.getAsLong();
        this.prior = prior == null ? null : new HashMap<>(prior);
        this.priorRemaining = prior == null ? 0 : prior.values().stream().mapToLong(Long::longValue).sum();
    }

    private void consumePrior(String key) {
        if (prior != null) {
            Long count = prior.remove(key);
            if (count != null) { priorRemaining -= count; }
        }
    }

    synchronized void resume(String key, long added) {
        consumePrior(key);
        resume(1, added);
    }

    synchronized void moduleCompleted(String key, long added) {
        consumePrior(key);
        moduleCompleted(added);
    }

    private Long remainingDocuments() {
        long remainingModules = Math.max(0, totalModules - processedModules);
        if (remainingModules == 0) { return 0L; }
        long remainingPriorKeys = prior == null ? 0 : prior.size();
        long unknown = Math.max(0, remainingModules - remainingPriorKeys);
        if (unknown == 0) { return priorRemaining; }
        if (processedModules == 0 && remainingPriorKeys == 0) { return null; }
        // Keep the remaining prior in the population until its keys are
        // observed, so a skewed first module cannot dominate extrapolation.
        double density = ((double) documents + priorRemaining) / (processedModules + remainingPriorKeys);
        // A zero-density sample cannot establish that unobserved paths are
        // empty. Never report checkpointing while unknown work remains.
        return priorRemaining + Math.max(1L, Math.round(density * unknown));
    }

    synchronized Long estimatedTotalDocuments() {
        Long remaining = remainingDocuments();
        return remaining == null ? null : documents + remaining;
    }

    synchronized int percent() {
        return totalModules == 0 ? 100 : (int)Math.min(100, processedModules * 100 / totalModules);
    }

    synchronized long documents() { return documents; }

    synchronized void resume(long modules, long added)
    {
        processedModules += modules;
        documents += added;
    }

    synchronized void moduleCompleted(long added)
    {
        modulesCompleted(1, added);
    }

    synchronized void modulesCompleted(long modules, long added)
    {
        long now = clock.getAsLong();
        processedModules += modules;
        documents += added;
        samples.addLast(new Sample(now, modules, added));
        windowDocuments += added;
        windowModules += modules;
        expire(now);
    }

    private void expire(long now)
    {
        while (!samples.isEmpty() && samples.peekFirst().time() <= now - WINDOW_MS) {
            var sample = samples.removeFirst();
            windowDocuments -= sample.documents();
            windowModules -= sample.modules();
        }
    }

    synchronized PhaseProgress snapshot()
    {
        long now = clock.getAsLong();
        expire(now);
        long elapsed = now - started;
        long remainingModules = Math.max(0, totalModules - processedModules);
        Long remaining = remainingDocuments();
        boolean warming = elapsed < WARMUP_MS || processedModules == 0;
        Double rate = warming ? null : Double.valueOf(windowDocuments * 1000.0 / Math.min(elapsed, WINDOW_MS));
        if (remainingModules == 0) {
            return new PhaseProgress("Checkpointing", rate, 0L, 0L, null, null, percent());
        }
        if (warming) {
            return new PhaseProgress("Warming up", null, remaining, null, null, null, percent());
        }
        double moduleRate = windowModules * 1000.0 / Math.min(elapsed, WINDOW_MS);
        Long eta = moduleRate > 0 ? Long.valueOf((long) Math.ceil(remainingModules / moduleRate)) : null;
        return new PhaseProgress(moduleRate > 0 ? "Indexing" : "Waiting for modules", rate, remaining, eta, null, null, percent());
    }
    synchronized PhaseProgress embeddingSnapshot(Long remaining)
    {
        long now = clock.getAsLong();
        expire(now);
        long elapsed = now - started;
        boolean warming = elapsed < WARMUP_MS || (processedModules == 0 && documents == 0);
        Double rate = warming ? null : Double.valueOf(windowDocuments * 1000.0 / Math.min(elapsed, WINDOW_MS));
        Long eta = null;
        if (remaining != null) {
            if (remaining == 0) { eta = 0L; }
            else if (rate != null && rate > 0) { eta = (long) Math.ceil(remaining / rate); }
        }
        String state = remaining != null && remaining == 0 ? "Checkpointing"
            : warming ? "Warming up" : rate > 0 ? "Embedding" : "Waiting for embeddings";
        return new PhaseProgress(state, rate, remaining, eta, null, null, percent());
    }
}