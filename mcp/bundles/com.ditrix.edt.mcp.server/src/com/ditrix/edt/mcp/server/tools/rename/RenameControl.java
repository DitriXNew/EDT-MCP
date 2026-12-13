/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

/** Propagates cancellation to each pass without reusing the caller's progress reporting. */
final class RenameControl
{
    /**
     * The monitor this call's preview passes poll; a never-cancelled one unless the adapter handed
     * in its job's monitor. A confirm keeps the never-cancelled default: its apply path is not cut
     * short by a deadline (see the tool adapter).
     */
    private IProgressMonitor monitor = new NullProgressMonitor();

    /**
     * Sets the monitor this call's preview passes poll. Package-visible so the cancellation checks
     * can be exercised without a workbench.
     *
     * @param callMonitor the monitor to poll, or {@code null} for a never-cancelled one
     */
    void useMonitor(IProgressMonitor callMonitor)
    {
        monitor = callMonitor == null ? new NullProgressMonitor() : callMonitor;
    }

    /** Stops the preview between two steps once its monitor is cancelled. */
    void checkCanceled()
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    /**
     * Called first in a catch that degrades a failed pass to "no data": when the failure came from the
     * preview being stopped - EDT raises its own {@link OperationCanceledException}, which reflection
     * wraps - it stops the preview instead of being logged as an error and carried on past.
     */
    void rethrowIfCanceled()
    {
        checkCanceled();
    }

    /**
     * A monitor to hand one platform pass: it reports progress nowhere (several passes share a job,
     * and its own monitor takes {@code beginTask} once) but answers {@code isCanceled()} from this
     * call's monitor, so a pass that polls it unwinds when the preview is stopped.
     *
     * @return the monitor for one pass
     */
    IProgressMonitor passMonitor()
    {
        IProgressMonitor outer = monitor;
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                return super.isCanceled() || outer.isCanceled();
            }
        };
    }

}
