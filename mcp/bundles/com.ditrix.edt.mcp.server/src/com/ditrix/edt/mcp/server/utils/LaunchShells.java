/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;

import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ShellProbe;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.ShellProbeOutcome;

/** Workbench display access and bounded active shell probes. */
public final class LaunchShells
{
    private LaunchShells() { }

    /**
     * Returns the workbench {@link Display} WITHOUT creating one, or {@code null}
     * in a headless runtime (no workbench).
     *
     * <p>{@code Display.getDefault()} is the wrong probe for "is there a UI?":
     * per the SWT contract it CREATES a display owned by the calling thread when
     * none exists, so it never returns {@code null}. On a headless MCP worker
     * that stray display is never pumped — an {@code asyncExec} queued on it
     * silently never runs (see {@code ClientLaunchDispatch.performLaunch}),
     * and a later {@code syncExec} against it from a different thread blocks
     * forever (see {@link LaunchUpdateDialogAutoConfirmer}). The
     * workbench probe hands out only a display that a real UI thread is already
     * dispatching.
     *
     * <p>Shared by {@code LaunchTool} and
     * {@link LaunchUpdateDialogAutoConfirmer} so the probe idiom lives in
     * exactly one place.
     */
    public static Display workbenchDisplayOrNull()
    {
        if (!PlatformUI.isWorkbenchRunning())
        {
            return null;
        }
        try
        {
            return PlatformUI.getWorkbench().getDisplay();
        }
        catch (IllegalStateException e)
        {
            // Workbench shut down between the check and the call (shutdown race).
            return null;
        }
    }

    /**
     * Returns the active SWT {@link Shell} (or the first available one) to seed
     * an {@link ExecutionContext} so EDT can parent its dialogs correctly.
     * Returns {@code null} in headless environments where no shell exists.
     *
     * <p>Probes via {@link #workbenchDisplayOrNull()} — NOT
     * {@code Display.getDefault()}, which would CREATE a display owned by the
     * calling thread in a headless runtime: the stray
     * display is never pumped, so the {@code syncExec} below would block forever
     * when issued from another thread. With the workbench probe, headless
     * callers simply get {@code null} (no dialogs can appear there anyway).
     *
     * <p>Shared by every tool that builds an {@code ExecutionContext} before
     * calling {@link IApplicationManager#update} (update_database, launch,
     * the YAXUnit auto-chain) so the SWT-grab logic lives in exactly one place.
     */
    public static Shell grabActiveShell()
    {
        Display display = workbenchDisplayOrNull();
        if (display == null || display.isDisposed())
        {
            return null;
        }
        final Shell[] holder = new Shell[1];
        display.syncExec(() -> holder[0] = activeOrFirstShell(display));
        return holder[0];
    }

    /**
     * The shell this class hands out: the active one, or the first one there is. Extracted so the
     * unbounded and bounded probes cannot drift apart on WHICH shell they mean.
     * <p>
     * Must run on the UI thread.
     * </p>
     *
     * @param display the live display
     * @return a shell, or {@code null} when the workbench has none
     */
    private static Shell activeOrFirstShell(Display display)
    {
        Shell active = display.getActiveShell();
        if (active != null)
        {
            return active;
        }
        Shell[] shells = display.getShells();
        return shells.length > 0 ? shells[0] : null;
    }

    /**
     * {@link #grabActiveShell()} with a deadline, for callers that must not wait forever.
     * <p>
     * The unbounded form asks the UI thread with {@code syncExec} and waits as long as that thread
     * takes. On a workbench whose UI thread is wedged that is forever - and a caller holding a
     * lock goes on holding it, so every later call for the same resource queues behind a wait that
     * will not end. The destructive-consent gate is exactly such a caller.
     * </p>
     * <p>
     * {@link BoundedUiCall} dispatches the read inline or waits at most {@code timeoutMillis}.
     * A late answer only fills a holder nobody is waiting on any more.
     * </p>
     * <p>
     * A timeout is its OWN outcome and is never reported as "no shell". Collapsing the two would
     * tell a stuck operator they are running headless and send them to the launch bypass, when
     * what they actually need is to free the UI thread - and inside a gate, "there is no UI" has
     * to keep meaning precisely that.
     * </p>
     *
     * @param timeoutMillis how long to wait for the UI thread, in milliseconds
     * @return how the probe ended, and the shell when one was obtained
     */
    public static ShellProbe grabActiveShellWithin(long timeoutMillis)
    {
        return grabActiveShellWithin(BoundedUiCall.workbenchExecutorOrNull(),
            () -> activeOrFirstShell(Display.getCurrent()), timeoutMillis);
    }

    static ShellProbe grabActiveShellWithin(BoundedUiCall.UiExecutor executor,
        Supplier<Shell> readShell, long timeoutMillis)
    {
        final Shell[] holder = new Shell[1];
        BoundedUiCall.Dispatch dispatched = BoundedUiCall.dispatch(executor,
            () -> holder[0] = readShell.get(), timeoutMillis, BoundedUiCall.UiThreadPolicy.RUN_INLINE);
        switch (dispatched.outcome())
        {
            case COMPLETED:
                return inlineShellAnswer(holder[0]);
            case NO_UI, SUBMISSION_FAILED:
                return new ShellProbe(ShellProbeOutcome.NO_SHELL, null);
            case TIMED_OUT:
                return new ShellProbe(ShellProbeOutcome.TIMED_OUT, null);
            default:
                throw new IllegalStateException("Unexpected shell dispatch outcome: " + dispatched.outcome());
        }
    }

    /**
     * Turns a shell read that needed no waiting into an outcome.
     * <p>
     * Package-visible for the test that pins the property this branch must keep: an answer given
     * INLINE is never a timeout. "No shell" and "nobody answered" are different verdicts with
     * different remedies, and the caller on the UI thread has, by definition, an answer.
     * </p>
     *
     * @param shell the shell read on the calling (UI) thread, or {@code null} when there is none
     * @return {@link ShellProbeOutcome#SHELL} with that shell, else {@link ShellProbeOutcome#NO_SHELL}
     */
    static ShellProbe inlineShellAnswer(Shell shell)
    {
        return shell != null ? new ShellProbe(ShellProbeOutcome.SHELL, shell)
            : new ShellProbe(ShellProbeOutcome.NO_SHELL, null);
    }

    /**
     * Waits for a posted shell question to be answered, and turns the wait into an outcome.
     * <p>
     * Package-visible and free of SWT ON PURPOSE: the deadline is the whole point of the bounded
     * probe, and a UI thread that never answers is precisely what cannot be arranged in a
     * headless test runtime. Given the latch, it can - a latch that is never counted down IS a
     * wedged UI thread, as far as this code is concerned.
     * </p>
     *
     * @param answered counted down by the UI thread once it has filled {@code holder}
     * @param holder receives the shell, or keeps {@code null} when there is none
     * @param timeoutMillis how long to wait
     * @return {@link ShellProbeOutcome#TIMED_OUT} when the answer did not arrive in time,
     *         otherwise what the answer was
     */
    static ShellProbe awaitShellAnswer(CountDownLatch answered, Shell[] holder, long timeoutMillis)
    {
        if (!BoundedUiCall.await(answered, timeoutMillis))
        {
            return new ShellProbe(ShellProbeOutcome.TIMED_OUT, null);
        }
        return inlineShellAnswer(holder[0]);
    }
}
