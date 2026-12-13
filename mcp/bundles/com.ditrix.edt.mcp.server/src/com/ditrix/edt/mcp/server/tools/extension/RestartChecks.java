// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.ParentChange.handOver;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicReference;

final class RestartChecks
{
    private RestartChecks() { }

    /** Who answers for the restart a {@code setParent} may have asked EDT for, once the manager call has ended. */
    enum Custody
    {
        /** Nobody yet: the call has not seen the restart over and has not handed its reservation over. */
        WITH_THE_CALL,
        /** A {@code setParent} job that has not ended: it keeps its own hold and hands it over when it ends. */
        WITH_THE_JOB,
        /** The background wait: one hold of the reservation was handed to it. */
        HANDED_OVER,
        /** Nobody needs to: the restart was seen over, or none was seen ahead of a call that changed nothing. */
        OVER
    }

    /**
     * What the waits after a {@code setParent} share: the watch, one deadline, the reservation they run under and
     * who answers for the restart. A call that leaves while it is still {@link #undecided()} after its manager
     * call ended hands the reservation over - {@code apply} does that in a {@code finally}, so no way out of the
     * call (an answer, an exception, an Error) can skip it.
     */
    record RestartWait(Restart restart, long deadline, Collection<String> bases, UpdateGate gate,
        AtomicReference<Custody> custody)
    {
        boolean undecided()
        {
            return custody.get() == Custody.WITH_THE_CALL;
        }

        /** A job that has not ended keeps the projects; a hand-over that already happened stays one. */
        void leftWithTheJob()
        {
            custody.compareAndSet(Custody.WITH_THE_CALL, Custody.WITH_THE_JOB);
        }

        void nothingAhead()
        {
            custody.compareAndSet(Custody.WITH_THE_CALL, Custody.OVER);
        }

        /** @return true for the one caller that has to hand the reservation over */
        boolean handOverOnce()
        {
            return custody.getAndSet(Custody.HANDED_OVER) != Custody.HANDED_OVER;
        }
    }

    /**
     * Keeps the projects reserved beyond this call, until the restart that is still ahead is over: one more hold
     * of the gate goes to the background wait. The only way a call's reservation outlives it without a running
     * {@code setParent} job, used by every exit - the answer the call gives does not matter - and at most once
     * per call.
     */
    static void keepUntilRestartIsOver(Platform platform, String extension, RestartWait wait)
    {
        if (wait.handOverOnce())
        {
            handOver(platform, extension, wait.bases(), wait.gate().retain());
        }
    }

    /**
     * {@link #keepUntilRestartIsOver} unless the restart was seen over: nothing about to restart the extension
     * for the quiet period and its context started. A restart job that failed does not make it over - EDT can
     * hold another request for the same projects in its queue.
     */
    static void keepUnlessOver(Settled settled, Platform platform, String extension, RestartWait wait)
    {
        if (settled.quiet() && settled.started())
        {
            wait.nothingAhead();
        }
        else
        {
            keepUntilRestartIsOver(platform, extension, wait);
        }
    }

    /** What {@link #settle} saw, all of it in one generation of the extension's context. */
    record Settled(boolean quiet, boolean started, boolean derived)
    {
    }

    /**
     * Waits, under one deadline, until nothing is about to restart the extension, its context is started and
     * (when asked for) its derived data is computed - and until all of that was seen in ONE generation of the
     * context.
     *
     * <p>The three are looked at one after another, and the last can take minutes: a restart that begins while
     * the derived data is awaited makes "nothing pending" and "started" stale, and EDT answers a derived-data
     * wait "done" for a context that is going away. So each pass notes the count of lifecycle events first and
     * is believed only if, at its end, the count is the same and nothing is pending again; otherwise the pass is
     * repeated while time is left. A pass that saw the context move reports nothing as seen. A pass is repeated
     * only after a quiet wait that succeeded - one that ran out of time, or was interrupted, ends the waiting -
     * so the loop cannot spin.
     *
     * <p>No wait is entered without time left. EDT in particular reads a derived-data timeout that is not
     * positive as "no limit".
     *
     * @param endAtFailure whether a restart job that failed ends the waiting when something is pending again: a
     *     call does (it answers the failure, and keeps the projects for what is pending); the background wait
     *     does not - it has nothing to answer, only the restarts to wait out
     */
    static Settled settle(Restart restart, String extension, long deadline, Platform platform,
        boolean withDerivedData, boolean endAtFailure)
    {
        while (true)
        {
            long generation = restart.lifecycleEvents();
            boolean quiet = restart.awaitRestartJobs(remainingMs(deadline));
            boolean started = platform.isStarted(extension);
            boolean derived = false;
            if (quiet && started && withDerivedData)
            {
                derived = awaitDerived(extension, deadline, platform);
            }
            if (sameGeneration(restart, generation))
            {
                return new Settled(quiet, started, derived);
            }
            if (cannotRetry(restart, quiet, endAtFailure, deadline))
            {
                return new Settled(false, false, false);
            }
        }
    }

    private static boolean cannotRetry(Restart restart, boolean quiet, boolean endAtFailure, long deadline)
    {
        return !quiet || endAtFailure && restart.hasFailed() || remainingMs(deadline) <= 0;
    }

    private static boolean sameGeneration(Restart restart, long generation)
    {
        return restart.lifecycleEvents() == generation && !restart.restartPending();
    }

    private static boolean awaitDerived(String extension, long deadline, Platform platform)
    {
        long left = remainingMs(deadline);
        return left > 0 && platform.awaitDerivedData(extension, left);
    }

    static long remainingMs(long deadlineNanos)
    {
        return Math.max(0L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
    }
}
