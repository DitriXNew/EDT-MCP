// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress;

/** One-pass Path B cannot know the method count before extracting the remaining modules. */
final class IndexRate
{
    private static final long WARMUP_MS = 30_000;
    private static final long WINDOW_MS = 60_000;
    private record Sample(long time, long documents) { }

    private final LongSupplier clock;
    private final long started;
    private final long totalModules;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long processedModules, documents, windowDocuments;

    IndexRate(LongSupplier clock, long totalModules)
    {
        this.clock = clock;
        this.totalModules = totalModules;
        this.started = clock.getAsLong();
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
        samples.addLast(new Sample(now, added));
        windowDocuments += added;
        expire(now);
    }

    private void expire(long now)
    {
        while (!samples.isEmpty() && samples.peekFirst().time() <= now - WINDOW_MS) {
            windowDocuments -= samples.removeFirst().documents();
        }
    }

    synchronized PhaseProgress snapshot()
    {
        long now = clock.getAsLong();
        expire(now);
        long elapsed = now - started;
        long remainingModules = Math.max(0, totalModules - processedModules);
        Long remaining = remainingModules == 0 ? Long.valueOf(0)
            : processedModules == 0 ? null : Long.valueOf(Math.round((double) documents / processedModules * remainingModules));
        boolean warming = elapsed < WARMUP_MS || processedModules == 0;
        Double rate = warming ? null : Double.valueOf(windowDocuments * 1000.0 / Math.min(elapsed, WINDOW_MS));
        if (remainingModules == 0) {
            return new PhaseProgress("Checkpointing", rate, 0L, 0L);
        }
        if (warming) {
            return new PhaseProgress("Warming up", null, remaining, null);
        }
        Long eta = rate > 0 && remaining != null ? Long.valueOf((long) Math.ceil(remaining / rate)) : null;
        return new PhaseProgress(rate > 0 ? "Indexing" : "Waiting for documents", rate, remaining, eta);
    }
}
