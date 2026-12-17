// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.concurrent.TimeUnit;

/** Bounded wait of an automatic refresh for a busy EDT; explicit starts never consult it. Not thread-safe. */
final class RefreshDeferral
{
    static final long RECHECK_MS = 5_000;
    static final long MAX_MS = TimeUnit.MINUTES.toMillis(3);

    private long since = -1;

    /** Milliseconds to wait before the next check, or 0 to run now; the total wait never exceeds {@link #MAX_MS}. */
    long next(long nowMs, boolean busy)
    {
        if (!busy) { since = -1; return 0; }
        if (since < 0) { since = nowMs; }
        long left = since + MAX_MS - nowMs;
        if (left <= 0) { since = -1; return 0; }
        return Math.min(RECHECK_MS, left);
    }

    /** True while a refresh is waiting; new changes then join it instead of restarting the debounce. */
    boolean deferring() { return since >= 0; }
}
