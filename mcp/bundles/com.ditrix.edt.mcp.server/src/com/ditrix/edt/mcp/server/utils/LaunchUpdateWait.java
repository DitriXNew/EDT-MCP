/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationEvent.ApplicationEventType;
import com.e1c.g5.dt.applications.IApplicationListener;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.utils.LaunchSyncStates.SyncCategory;

/** Event-driven waits for infobase synchronization. */
final class LaunchUpdateWait
{
    private LaunchUpdateWait() { }

    /**
     * Builds the explicit, actionable message returned when the IB does not reach
     * {@link ApplicationUpdateState#UPDATED} within {@link LaunchSyncStates#syncApplyTimeoutMs}. The point is
     * to ABORT the run rather than execute it against a not-yet-applied IB (which would yield
     * a stale green result).
     *
     * <p>The two ways of not reaching UPDATED are told apart, because they need different
     * actions from the caller (#433): a {@code …UPDATE_REQUIRED} state IS the out-of-sync
     * claim, while {@code UNKNOWN} claims nothing of the sort — EDT returns it when it has no
     * live connection to the infobase, so what the DB contains is simply not known. Reporting
     * the second as "DB requires update; extension changes not yet applied" states a fact
     * nobody observed and sends the caller after the wrong thing.
     *
     * @param finalState the last state observed (may be {@code null})
     */
    static String staleInfobaseError(ApplicationUpdateState finalState)
    {
        // ONLY the UNKNOWN category is re-worded. A timed-out BEING_UPDATED (IN_PROGRESS) really
        // is an infobase left mid-update — "out of sync" describes it correctly — so it keeps the
        // original text; the unit test that pins that case is the guard against widening this.
        if (LaunchSyncStates.classify(finalState) == SyncCategory.UNKNOWN)
        {
            return "Infobase state is still UNKNOWN after " + (LaunchSyncStates.syncApplyTimeoutMs / 1000) //$NON-NLS-1$
                + "s (final update state: " + finalState + ") — EDT reports this when it has " //$NON-NLS-1$ //$NON-NLS-2$
                + "no live connection to the infobase, so whether the DB matches the project " //$NON-NLS-1$
                + "cannot be told and the run was refused rather than executed blind. Check " //$NON-NLS-1$
                + "that the infobase is reachable and, for a standalone server, that the " //$NON-NLS-1$
                + "server is running (get_applications reports the state it reads); then " //$NON-NLS-1$
                + "retry."; //$NON-NLS-1$
        }
        return "Infobase is still out of sync (DB requires update; extension changes " //$NON-NLS-1$
            + "not yet applied) after " + (LaunchSyncStates.syncApplyTimeoutMs / 1000) //$NON-NLS-1$
            + "s (final update state: " + finalState + ") — results would be stale, " //$NON-NLS-1$ //$NON-NLS-2$
            + "so the run was refused. Retry the run; if it persists, call " //$NON-NLS-1$
            + "`update_database` (optionally with `fullUpdate=true`) and " //$NON-NLS-1$
            + "inspect the EDT problems view."; //$NON-NLS-1$
    }

    /**
     * Builds the "infobase is out of sync and the programmatic update cannot fix
     * it" message returned when {@link IApplicationManager#update} itself comes
     * back with a terminal {@code …UPDATE_REQUIRED} state (e.g. a restructure
     * that needs interactive confirmation). Unlike {@link #staleInfobaseError}
     * there is nothing to wait for — no further state transition can happen
     * without user action — so the caller is told immediately instead of after
     * the full apply timeout.
     */
    static String terminalOutOfSyncError(ApplicationUpdateState finalState)
    {
        return "Infobase is still out of sync after the programmatic update " //$NON-NLS-1$
            + "(final update state: " + finalState + ") — the update requires user " //$NON-NLS-1$ //$NON-NLS-2$
            + "action (e.g. an interactive restructure), so the run was refused " //$NON-NLS-1$
            + "immediately rather than executed stale. Call `update_database` " //$NON-NLS-1$
            + "(optionally with `fullUpdate=true`) and " //$NON-NLS-1$
            + "inspect the EDT problems view, then retry."; //$NON-NLS-1$
    }

    /**
     * Waits (event-driven) until the given application's infobase is observed to be
     * {@link ApplicationUpdateState#UPDATED} (the DB has actually applied the
     * configuration/extension change), treating {@link ApplicationUpdateState#BEING_UPDATED}
     * as "keep waiting", up to {@link LaunchSyncStates#syncApplyTimeoutMs}. Package-private on
     * purpose: nothing in production calls it today — the auto-chain
     * ({@link LaunchApplicationUpdate#updateApplicationIfNeeded}) applies the same
     * {@link #awaitUpdateState} gate inline — so this is kept only as the
     * canonical "block until the IB applied the update" wrapper (and its unit-test
     * seam), NOT as public API. Wakes on EDT's
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event rather than polling
     * the lagging cached state.
     *
     * <p>Null-safe: a {@code null} {@code appManager}/{@code application} returns
     * {@link ApplicationUpdateState#UNKNOWN} without throwing.
     *
     * @return the last observed state; {@link ApplicationUpdateState#UPDATED} on
     *         success, otherwise the terminal/last state on timeout
     */
    static ApplicationUpdateState waitForInfobaseApplied(IApplicationManager appManager,
            IApplication application)
    {
        return awaitUpdateState(appManager, application,
            s -> LaunchSyncStates.classify(s) == SyncCategory.SYNCED, LaunchSyncStates.syncApplyTimeoutMs);
    }

    /**
     * Event-driven await for an application's {@link ApplicationUpdateState}.
     * Instead of repeatedly reading the <em>cached</em>
     * {@link IApplicationManager#getUpdateState} (which lags the freshly recomputed
     * {@code .cfe}), it registers an {@link IApplicationListener} and blocks on EDT's
     * push-style {@link ApplicationEventType#UPDATE_STATE_CHANGED} event — the very
     * signal the "Applications" view's {@code ApplicationsDecorator} uses to flip its
     * out-of-sync "*" star promptly.
     *
     * <p>Contract:
     * <ul>
     *   <li>BEFORE blocking, reads the current {@code getUpdateState} once (an event
     *       may already have fired) and returns immediately if {@code done} is
     *       already satisfied;</li>
     *   <li>otherwise blocks on a latch up to {@code timeoutMs}, re-evaluating
     *       {@code done} on every {@code UPDATE_STATE_CHANGED} signal for this
     *       application, and also waking every {@link LaunchSyncStates#syncPollIntervalMs} to
     *       re-read {@code getUpdateState} as a safety net against a missed event;</li>
     *   <li>ALWAYS {@code removeAppllicationListener(...)} in a {@code finally};</li>
     *   <li>returns the last observed state once {@code done} holds, or the last
     *       observed state when {@code timeoutMs} elapses.</li>
     * </ul>
     *
     * <p>Null-safe: a {@code null} {@code appManager}/{@code application} (or a
     * {@code null} {@code done}) returns {@link ApplicationUpdateState#UNKNOWN}
     * without throwing. Note the EDT API method name carries a real upstream typo —
     * {@code addAppllicationListener}/{@code removeAppllicationListener} (double "l").
     *
     * @param appManager the EDT application manager (event source)
     * @param application the application whose update state is awaited
     * @param done predicate that, once satisfied by an observed state, ends the wait
     * @param timeoutMs maximum time (ms) to wait for {@code done} to be satisfied
     * @return the last observed {@link ApplicationUpdateState}
     */
    static ApplicationUpdateState awaitUpdateState(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, long timeoutMs)
    {
        if (appManager == null || application == null || done == null)
        {
            return ApplicationUpdateState.UNKNOWN;
        }

        AwaitState awaitState = new AwaitState();
        IApplicationListener listener = buildUpdateStateListener(application, awaitState);

        appManager.addAppllicationListener(listener);
        try
        {
            // An event may already have fired before registration — read once now.
            //
            // SEED, do not overwrite: an event can also arrive between the registration above and
            // this read, and it pushes its state and counts the latch down. Storing the cached
            // (lagging) read over it loses that state for good — the latch is already spent, so
            // nothing pushes again and the wait runs to its full timeout reporting a state that
            // was superseded milliseconds after it was read.
            ApplicationUpdateState current = readUpdateState(appManager, application);
            awaitState.observed.compareAndSet(ApplicationUpdateState.UNKNOWN, current);
            ApplicationUpdateState seeded = awaitState.observed.get();
            if (done.test(seeded))
            {
                return seeded;
            }

            long deadline = System.currentTimeMillis() + timeoutMs;
            return pollUpdateStateUntilDone(appManager, application, done, deadline, awaitState);
        }
        finally
        {
            appManager.removeAppllicationListener(listener);
        }
    }

    /**
     * Mutable holder shared between {@link #awaitUpdateState}'s listener and its
     * wait loop: {@link #observed} is the latest state pushed by an
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event (or read directly), and
     * {@link #signal} is re-set on every relevant event so the waiter re-evaluates.
     * Bundled into one object so the loop helper takes a single seam rather than two
     * loose references.
     */
    private static final class AwaitState
    {
        final AtomicReference<ApplicationUpdateState> observed =
            new AtomicReference<>(ApplicationUpdateState.UNKNOWN);
        final AtomicReference<CountDownLatch> signal =
            new AtomicReference<>(new CountDownLatch(1));
    }

    /**
     * Builds the {@link IApplicationListener} that {@link #awaitUpdateState} registers:
     * an {@link ApplicationEventType#UPDATE_STATE_CHANGED} event for {@code application}
     * records the pushed state into {@code awaitState.observed} and wakes the waiter by
     * counting down {@code awaitState.signal}; every other event is ignored. Same filter
     * and side effects as the original inline lambda.
     */
    private static IApplicationListener buildUpdateStateListener(IApplication application,
            AwaitState awaitState)
    {
        return event -> {
            if (event == null || event.getEventType() != ApplicationEventType.UPDATE_STATE_CHANGED
                || !isSameApplication(event.getApplication(), application))
            {
                return;
            }
            ApplicationUpdateState pushed = event.getUpdateState();
            if (pushed != null)
            {
                awaitState.observed.set(pushed);
            }
            // Wake the waiter; it re-reads `observed` and re-evaluates `done`.
            awaitState.signal.get().countDown();
        };
    }

    /**
     * The wait loop of {@link #awaitUpdateState}: blocks on the event latch (re-waking
     * every {@link LaunchSyncStates#syncPollIntervalMs} as a missed-event safety net) until {@code done}
     * is satisfied or {@code deadline} passes. Preserves the original control flow
     * exactly — including returning the last observed state on timeout and on an
     * interruption (after re-asserting the interrupt flag).
     *
     * @return the last observed {@link ApplicationUpdateState} once {@code done} holds,
     *         or the last observed state when {@code deadline} elapses / the wait breaks
     */
    private static ApplicationUpdateState pollUpdateStateUntilDone(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, long deadline,
            AwaitState awaitState)
    {
        while (true)
        {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
            {
                return awaitState.observed.get();
            }
            CountDownLatch latch = awaitState.signal.get();
            // Wake on the event OR every LaunchSyncStates.syncPollIntervalMs (safety net for a
            // missed event), whichever comes first.
            long waitMs = Math.min(remaining, Math.max(1L, LaunchSyncStates.syncPollIntervalMs));
            boolean signalled;
            try
            {
                signalled = latch.await(waitMs, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return awaitState.observed.get();
            }
            ApplicationUpdateState reached =
                evaluateAwaitWake(appManager, application, done, signalled, awaitState);
            if (reached != null)
            {
                return reached;
            }
        }
    }

    /**
     * Evaluates one wake of {@link #pollUpdateStateUntilDone}. On a signalled wake the
     * event latch is reset (so an event arriving during evaluation is not lost) and the
     * pushed {@code observed} state is tested; on a timed wake the cached state is
     * re-read into {@code observed} and tested. Returns the satisfying state when
     * {@code done} now holds, otherwise {@code null} to keep waiting.
     *
     * @param signalled {@code true} when the latch fired (event), {@code false} on a
     *            timed safety-net wake
     * @return the state that satisfied {@code done}, or {@code null} to continue the loop
     */
    private static ApplicationUpdateState evaluateAwaitWake(IApplicationManager appManager,
            IApplication application, Predicate<ApplicationUpdateState> done, boolean signalled,
            AwaitState awaitState)
    {
        if (signalled)
        {
            // Reset the latch for the next event before re-evaluating, so an
            // event arriving during evaluation is not lost.
            awaitState.signal.set(new CountDownLatch(1));
            ApplicationUpdateState observed = awaitState.observed.get();
            return done.test(observed) ? observed : null;
        }
        // Timed wake — re-read the cached state as a fallback.
        // Same reason as the seeding read: replace only the value this loop last saw. A state
        // pushed by an event while we were polling is newer than the cached read, and storing
        // the read over it would drop the event this wait exists to catch.
        ApplicationUpdateState previous = awaitState.observed.get();
        ApplicationUpdateState polled = readUpdateState(appManager, application);
        ApplicationUpdateState current =
            awaitState.observed.compareAndSet(previous, polled) ? polled : awaitState.observed.get();
        return done.test(current) ? current : null;
    }

    /**
     * Value-based application match used to filter {@link IApplicationListener}
     * events. EDT may re-materialize {@link IApplication} instances for the same
     * application (implementations such as {@code InfobaseApplication} carry value
     * semantics with their own {@code equals}/{@code hashCode}), so a
     * reference-identity comparison would silently drop ALL push events for a
     * re-materialized instance and degrade the event-driven wait to polling the
     * lagging cached state — the exact lag this event-driven wait exists to avoid. Prefers
     * {@link IApplication#getId()} equality; falls back to {@code equals(...)}.
     * Null-safe and never throws into the listener.
     */
    static boolean isSameApplication(IApplication left, IApplication right)
    {
        if (left == right)
        {
            return true;
        }
        if (left == null || right == null)
        {
            return false;
        }
        try
        {
            String leftId = left.getId();
            String rightId = right.getId();
            if (leftId != null && rightId != null)
            {
                return leftId.equals(rightId);
            }
        }
        catch (RuntimeException e)
        {
            // Defensive: a flaky getId() implementation must not kill the event
            // listener — fall through to equals().
        }
        return left.equals(right);
    }

    /**
     * Reads {@link IApplicationManager#getUpdateState} defensively: any
     * {@link ApplicationException} is logged and mapped to
     * {@link ApplicationUpdateState#UNKNOWN} so the event-await never throws into
     * the launch hot path.
     */
    private static ApplicationUpdateState readUpdateState(IApplicationManager appManager,
            IApplication application)
    {
        try
        {
            ApplicationUpdateState state = appManager.getUpdateState(application);
            return state != null ? state : ApplicationUpdateState.UNKNOWN;
        }
        catch (ApplicationException e)
        {
            Log.error("Error reading application update state", e); //$NON-NLS-1$
            return ApplicationUpdateState.UNKNOWN;
        }
    }
}
