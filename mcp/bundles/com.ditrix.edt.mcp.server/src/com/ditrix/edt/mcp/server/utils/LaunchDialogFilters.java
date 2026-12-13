/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;

/** Installation and reconciliation of workbench dialog filters. */
final class LaunchDialogFilters
{
    private LaunchDialogFilters() { }

    static Display filterDisplay;
    private static Listener filter;

    /** Whether the shared filter is already installed on this display. */
    static boolean filterInstalledOn(Display display)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return filter != null && filterDisplay == display && !display.isDisposed();
        }
    }

    /**
     * Hands one runnable to another thread and waits a bounded time for it to finish.
     *
     * @param submit how the work reaches the other thread
     * @param work the work to run there
     * @param timeoutMs how long to wait for it
     * @return {@code true} when the work finished within the bound
     */
    static boolean runBounded(Consumer<Runnable> submit, Runnable work, long timeoutMs)
    {
        return BoundedUiCall.run(submit, work, timeoutMs);
    }

    /**
     * Marshals {@link #reconcileFilter(Display)} to the UI thread, bounded. Called WITHOUT
     * holding {@code LaunchUpdateDialogAutoConfirmer.LOCK} (blocking under the monitor was a deadlock, R1). Never throws: a
     * display disposed during the hop (workbench shutdown race) is benign - the filter dies with
     * the display and the counter stays consistent.
     *
     * @param display the display carrying the filter (never {@code null})
     * @return {@code true} when the reconciliation ran; {@code false} when the UI thread did not
     *         run it within {@link LaunchUpdateDialogAutoConfirmer#UI_RECONCILE_TIMEOUT_MS}
     */
    static boolean reconcileOnUiThread(Display display)
    {
        return reconcileOnUiThread(display, LaunchUpdateDialogAutoConfirmer.UI_RECONCILE_TIMEOUT_MS);
    }

    /**
     * Marshals {@link #reconcileFilter(Display)} to the UI thread within the given bound.
     * {@link LaunchUpdateDialogAutoConfirmer#QUEUE_ONLY_MS} hands the work over and returns at once - the reconcile still
     * runs, the caller just does not wait for it.
     *
     * @param display the display carrying the filter (never {@code null})
     * @param timeoutMs how long to wait for the UI thread to run it
     * @return {@code true} when the reconciliation ran within the bound
     */
    static boolean reconcileOnUiThread(Display display, long timeoutMs)
    {
        BoundedUiCall.Dispatch dispatched = BoundedUiCall.dispatch(BoundedUiCall.executorOrNull(display),
            () -> reconcileFilter(display), timeoutMs, BoundedUiCall.UiThreadPolicy.RUN_INLINE);
        if (dispatched.outcome() == BoundedUiCall.Outcome.SUBMISSION_FAILED)
        {
            if (dispatched.failure() instanceof SWTException)
            {
                return true;
            }
            throw dispatched.failure();
        }
        return dispatched.outcome() != BoundedUiCall.Outcome.TIMED_OUT;
    }

    /**
     * Brings the single installed {@link Display} filter in line with the current
     * arm counts. The ONE global filter is installed while EITHER matcher is armed
     * ({@code LaunchUpdateDialogAutoConfirmer.updateArmCount + LaunchUpdateDialogAutoConfirmer.sessionArmCount > 0}) and removed once both reach
     * zero; which branch the listener acts on is decided per-event from the live
     * counts. Runs on the UI thread only; takes {@code LaunchUpdateDialogAutoConfirmer.LOCK} just for the state
     * decision (never blocks inside the monitor), then performs the actual
     * {@code addFilter}/{@code removeFilter} outside it. Because every install and
     * removal funnels through here on the UI thread against the live counters, a
     * concurrent arm/disarm pair can never leave a filter installed with no armed
     * owner (or vice versa).
     */
    private static void reconcileFilter(Display display)
    {
        Listener toInstall = null;
        Listener toRemove = null;
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            // A filter whose display died with the workbench is already gone —
            // drop the stale reference so a future arm() can reinstall.
            if (filter != null && displayGone())
            {
                filter = null;
                filterDisplay = null;
            }
            boolean anyArmed = anyArmed();
            if (anyArmed && filter == null)
            {
                toInstall = LaunchDialogSweep.createFilterListener();
                filter = toInstall;
                filterDisplay = display;
            }
            else if (!anyArmed && filter != null)
            {
                toRemove = filter;
                filter = null;
                filterDisplay = null;
            }
        }
        if (toInstall != null)
        {
            display.addFilter(SWT.Activate, toInstall);
            display.addFilter(SWT.Show, toInstall);
        }
        if (toRemove != null)
        {
            display.removeFilter(SWT.Activate, toRemove);
            display.removeFilter(SWT.Show, toRemove);
        }
        LaunchDialogSweep.sweepAlreadyOpenShells(display);
    }

    private static boolean displayGone()
    {
        return filterDisplay == null || filterDisplay.isDisposed();
    }

    private static boolean anyArmed()
    {
        return LaunchUpdateDialogAutoConfirmer.updateArmCount > 0
            || LaunchUpdateDialogAutoConfirmer.sessionArmCount > 0
            || LaunchUpdateDialogAutoConfirmer.restructureArmCount > 0
            || !LaunchUpdateDialogAutoConfirmer.PORT_CONFLICT_ARMS.isEmpty() || !LaunchUpdateDialogAutoConfirmer.CONFLICT_ARMS.isEmpty();
    }

    /**
     * Returns the workbench {@link Display} or {@code null} when no workbench is
     * running (headless CI / EDT CLI), via
     * {@link LaunchShells#workbenchDisplayOrNull()} — the probe NEVER
     * creates a display.
     *
     * <p>The previous {@code Display.getDefault()} probe did exactly that on the
     * headless synchronous launch path: the first {@link LaunchUpdateDialogAutoConfirmer#arm()} created a stray
     * display owned by its MCP worker thread, and a later {@code arm()} /
     * {@code disarm()} from a different worker would then {@code syncExec} onto
     * that never-pumped display and hang forever.
     */
    static Display safeDisplay()
    {
        Display display = LaunchShells.workbenchDisplayOrNull();
        return display != null && !display.isDisposed() ? display : null;
    }
}
