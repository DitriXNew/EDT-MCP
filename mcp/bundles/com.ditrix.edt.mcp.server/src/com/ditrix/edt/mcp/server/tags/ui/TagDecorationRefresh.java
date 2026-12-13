/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.concurrent.atomic.AtomicLong;

import com.ditrix.edt.mcp.server.host.Log;

/** Coalesces decoration refresh requests on the display timer. */
final class TagDecorationRefresh
{
    /** Debounce delay in milliseconds */
    private static final long REFRESH_DEBOUNCE_MS = 100;

    /** Timestamp of last scheduled refresh */
    private final AtomicLong lastRefreshRequest = new AtomicLong(0);

    /** Flag to track if a refresh is pending */
    private volatile boolean refreshPending = false;

    /**
     * Schedules a debounced decoration refresh.
     * Multiple calls within REFRESH_DEBOUNCE_MS will be coalesced into a single refresh.
     */
    void schedule() {
        long now = System.currentTimeMillis();
        lastRefreshRequest.set(now);

        if (!refreshPending) {
            refreshPending = true;
            org.eclipse.swt.widgets.Display.getDefault().timerExec((int) REFRESH_DEBOUNCE_MS, () -> executeRefresh());
        }
    }

    /**
     * Executes the actual decoration refresh.
     * Checks if more refresh requests came in during the debounce period.
     */
    private void executeRefresh() {
        long lastRequest = lastRefreshRequest.get();
        long elapsed = System.currentTimeMillis() - lastRequest;

        if (elapsed < REFRESH_DEBOUNCE_MS) {
            // More requests came in, reschedule
            org.eclipse.swt.widgets.Display.getDefault().timerExec((int) (REFRESH_DEBOUNCE_MS - elapsed), () -> executeRefresh());
        } else {
            // Debounce period passed, execute refresh
            refreshPending = false;
            try {
                org.eclipse.ui.PlatformUI.getWorkbench()
                    .getDecoratorManager()
                    .update("com.ditrix.edt.mcp.server.tags.decorator");
            } catch (Exception e) {
                Log.debug("Failed to refresh decorations: " + e.getMessage());
            }
        }
    }
}
