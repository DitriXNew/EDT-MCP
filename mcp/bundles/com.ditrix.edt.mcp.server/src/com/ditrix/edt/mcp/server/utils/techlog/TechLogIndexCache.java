// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.CACHE_WEIGHT;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.time;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogSources.capture;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogSources.sources;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Source;

final class TechLogIndexCache
{
    private TechLogIndexCache() { }

    private static final Map<String, Index> CACHE = new LinkedHashMap<>(8, .75f, true);
    /** Bumped by {@link #forget} under the cache lock; a scan caches its index only if it did not move. */
    private static long forgotten;

    /**
     * Drops the cached indexes that read {@code file} (as {@link Source#file()} records it) and keeps a scan
     * already running from caching its index: the file's size and time no longer tell that it changed.
     */
    static void forget(Path file)
    {
        synchronized (CACHE)
        {
            forgotten++;
            CACHE.values().removeIf(index -> index.sources.stream().anyMatch(s -> s.file().equals(file)));
        }
    }

    static Index read(Path named, int budgetMb, int budgetSeconds, String from, String to) throws IOException
    {
        Path path = TechLogSources.realPath(named);
        long deadline = System.nanoTime() + budgetSeconds * 1_000_000_000L;
        List<Source> sources = sources(path, named, deadline);
        LocalDateTime lower = bound(from, LocalDateTime.MIN);
        LocalDateTime upper = bound(to, LocalDateTime.MAX);
        if (lower.isAfter(upper)) throw new IllegalArgumentException("from must be <= to; use ISO date-times.");
        String signature = path + sources.toString() + budgetMb + ":" + budgetSeconds + ":" + from + ":" + to;
        Index cached;
        long generation;
        synchronized (CACHE)
        {
            cached = CACHE.get(signature);
            generation = forgotten;
        }
        if (cached != null) return cached.with(capture(named));
        Index index = new TechLogScan(budgetMb, budgetSeconds, deadline, lower, upper).read(sources);
        if (!index.limited && !sources.equals(sources(path, named, deadline)))
        {
            index.limited = true;
            index.limitReason = "Log files changed during the scan; repeat summary after stopping capture";
        }
        cache(signature, index, generation);
        return index.with(capture(named));
    }

    private static LocalDateTime bound(String value, LocalDateTime fallback)
    {
        return value == null || value.isBlank() ? fallback : time(value);
    }

    private static void cache(String signature, Index index, long generation)
    {
        synchronized (CACHE)
        {
            // Partial scans are not cached: a subsequent call can use its full time budget.
            if (!index.limited && generation == forgotten) CACHE.put(signature, index);
            long weight = CACHE.values().stream().mapToLong(i -> i.weight).sum();
            while (CACHE.size() > 4 || weight > CACHE_WEIGHT)
            {
                var first = CACHE.entrySet().iterator();
                weight -= first.next().getValue().weight; first.remove();
            }
        }
    }
}
