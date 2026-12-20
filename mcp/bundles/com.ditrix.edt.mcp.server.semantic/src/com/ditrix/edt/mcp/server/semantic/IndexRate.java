// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress;

/**
 * Use prior counts for known work and extrapolate density for paths without a matching prior.
 * Sized units (folder files, whose byte size is known before they are chunked) extrapolate chunks
 * per byte; other units (BSL modules) extrapolate documents per module.
 */
final class IndexRate
{
    private static final long WARMUP_MS = 30_000;
    private static final long WINDOW_MS = 60_000;
    private record Sample(long time, long modules, long documents) { }

    private final LongSupplier clock;
    private final long started;
    private final long totalModules;
    private final Map<String, Long> prior;
    private final Map<String, Long> sizes;
    private final long totalSized, totalBytes;
    private long priorRemaining, priorSizedRemaining, priorSizedKeys, priorSizedBytes;
    private long processedSized, sizedDocuments, sizedBytes;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long processedModules, documents, windowDocuments, windowModules;

    IndexRate(LongSupplier clock, long totalModules)
    {
        this(clock, totalModules, null);
    }

    IndexRate(LongSupplier clock, long totalModules, Map<String, Long> prior)
    {
        this(clock, totalModules, prior, null);
    }

    /** @param sizes byte size of every sized unit of this pass, by key; counted within totalModules */
    IndexRate(LongSupplier clock, long totalModules, Map<String, Long> prior, Map<String, Long> sizes)
    {
        this.clock = clock;
        this.totalModules = totalModules;
        this.started = clock.getAsLong();
        this.prior = prior == null ? null : new HashMap<>(prior);
        this.sizes = sizes == null ? Map.of() : Map.copyOf(sizes);
        this.totalSized = this.sizes.size();
        this.totalBytes = this.sizes.values().stream().mapToLong(Long::longValue).sum();
        if (this.prior != null) {
            for (var entry : this.prior.entrySet()) {
                Long size = this.sizes.get(entry.getKey());
                if (size == null) { priorRemaining += entry.getValue(); }
                else { priorSizedRemaining += entry.getValue(); priorSizedKeys++; priorSizedBytes += size; }
            }
        }
    }

    private void consumePrior(String key) {
        if (prior != null) {
            Long count = prior.remove(key);
            if (count != null) {
                Long size = sizes.get(key);
                if (size == null) { priorRemaining -= count; }
                else { priorSizedRemaining -= count; priorSizedKeys--; priorSizedBytes -= size; }
            }
        }
    }

    private void sized(String key, long added) {
        Long size = sizes.get(key);
        if (size != null) { processedSized++; sizedDocuments += added; sizedBytes += size; }
    }

    synchronized void resume(String key, long added) {
        consumePrior(key);
        sized(key, added);
        resume(1, added);
    }

    synchronized void moduleCompleted(String key, long added) {
        consumePrior(key);
        sized(key, added);
        moduleCompleted(added);
    }

    private Long remainingDocuments() {
        long remainingModules = Math.max(0, totalModules - processedModules);
        if (remainingModules == 0) { return 0L; }
        long remainingSized = Math.max(0, totalSized - processedSized);
        long remainingPlain = remainingModules - remainingSized;
        // Per-unit density over everything observed: the fallback for a kind with no observation yet.
        long observedUnits = processedModules + (prior == null ? 0 : prior.size());
        Double unitDensity = observedUnits == 0 ? null
            : ((double) documents + priorRemaining + priorSizedRemaining) / observedUnits;
        long result = 0;
        if (remainingPlain > 0) {
            Long plain = plainRemaining(remainingPlain, unitDensity);
            if (plain == null) { return null; }
            result += plain;
        }
        if (remainingSized > 0) {
            Long sized = sizedRemaining(remainingSized, unitDensity);
            if (sized == null) { return null; }
            result += sized;
        }
        return result;
    }

    /** Remaining documents of the plain (unsized) units; null while nothing allows an estimate. */
    private Long plainRemaining(long remainingPlain, Double unitDensity) {
        long processedPlain = processedModules - processedSized;
        long plainDocuments = documents - sizedDocuments;
        long plainPriorKeys = prior == null ? 0 : prior.size() - priorSizedKeys;
        long unknown = Math.max(0, remainingPlain - plainPriorKeys);
        long result = priorRemaining;
        if (unknown > 0) {
            // Keep the remaining prior in the population until its keys are
            // observed, so a skewed first module cannot dominate extrapolation.
            Double density = processedPlain + plainPriorKeys > 0
                ? Double.valueOf(((double) plainDocuments + priorRemaining) / (processedPlain + plainPriorKeys)) : unitDensity;
            if (density == null) { return null; }
            // A zero-density sample cannot establish that unobserved paths are
            // empty. Never report checkpointing while unknown work remains.
            result += Math.max(1L, Math.round(density * unknown));
        }
        return result;
    }

    /** Remaining documents of the sized units; null while nothing allows an estimate. */
    private Long sizedRemaining(long remainingSized, Double unitDensity) {
        long unknown = Math.max(0, remainingSized - priorSizedKeys);
        long result = priorSizedRemaining;
        if (unknown > 0) {
            Long estimate = sizedEstimate(unknown, unitDensity);
            if (estimate == null) { return null; }
            result += Math.max(1L, estimate);
        }
        return result;
    }

    /** Documents in the unknown sized units, by bytes when any are known; null with no observation at all. */
    private Long sizedEstimate(long unknown, Double unitDensity) {
        long unknownBytes = Math.max(0, totalBytes - sizedBytes - priorSizedBytes);
        long observedBytes = sizedBytes + priorSizedBytes;
        if (observedBytes > 0) {
            // Files differ in size by orders of magnitude: chunks follow bytes, not file count.
            return Math.round(((double) sizedDocuments + priorSizedRemaining) / observedBytes * unknownBytes);
        }
        if (processedSized + priorSizedKeys > 0) {
            return Math.round(((double) sizedDocuments + priorSizedRemaining) / (processedSized + priorSizedKeys) * unknown);
        }
        if (unitDensity != null) {
            return Math.round(unitDensity * unknown);
        }
        return null;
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
        String state;
        if (remaining != null && remaining == 0) { state = "Checkpointing"; }
        else if (warming) { state = "Warming up"; }
        else { state = rate > 0 ? "Embedding" : "Waiting for embeddings"; }
        return new PhaseProgress(state, rate, remaining, eta, null, null, percent());
    }
}