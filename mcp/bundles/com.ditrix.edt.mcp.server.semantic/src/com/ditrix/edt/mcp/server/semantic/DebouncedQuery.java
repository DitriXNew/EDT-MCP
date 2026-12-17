// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/** Scheduler returns a cancellation handle; generations also guard stale completions. */
final class DebouncedQuery {
    interface Scheduler { Runnable schedule(Runnable action, int delayMillis); }
    private final Scheduler scheduler;
    private Runnable cancel = () -> {};
    private String last = "";
    private final AtomicLong generation = new AtomicLong();
    DebouncedQuery(Scheduler scheduler) { this.scheduler = scheduler; }
    long generation() { return generation.get(); }
    void reset() { cancel.run(); last = ""; generation.incrementAndGet(); }
    void submit(String value, boolean selection, LongConsumer execute) {
        String query = value.strip();
        if (selection && (query.length() < 3 || query.equals(last))) { return; }
        cancel.run();
        long id = generation.incrementAndGet();
        last = query;
        if (query.length() >= 3) { cancel = scheduler.schedule(() -> {
            if (generation.get() == id) { execute.accept(id); }
        }, 400); }
    }
}
