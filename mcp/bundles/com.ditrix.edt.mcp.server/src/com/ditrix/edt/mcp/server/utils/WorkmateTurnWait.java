/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import com.ditrix.edt.mcp.server.host.BridgeActivity;

/** Tracks concurrent turns and distinguishes inactivity from an exhausted job budget. */
final class WorkmateTurnWait
{
    private WorkmateTurnWait()
    {
    }

    /**
     * How long ONE turn may stay silent before the conversation is wound up.
     *
     * <p>Separate from the job's total budget on purpose: a conversation that stopped moving is
     * done in every sense that matters to the caller, and waiting out the whole budget only
     * delays the answer already in hand. What is NOT done is pretending it finished cleanly -
     * the result says the completion marker never arrived.
     *
     * <p>IDLE, not elapsed: a turn that is working - calling this plugin's tools through the
     * bridge, which reports both started calls and calls still running ({@link BridgeActivity}) -
     * keeps the clock reset. Only silence counts, because a tool loop that legitimately runs for
     * minutes must not be cut off (a project question measured 75 s here, and a bigger project
     * takes longer).
     */
    static final long DEFAULT_IDLE_TURN_TIMEOUT_MS = 120_000L;

    /** How often the wait wakes up to see whether the turn is still doing anything. */
    static final long DEFAULT_IDLE_POLL_MS = 5_000L;

    /** Mutable only so a test can shrink the window; production never changes them. */
    private static volatile long idleTurnTimeoutMs = DEFAULT_IDLE_TURN_TIMEOUT_MS;

    private static volatile long idlePollMs = DEFAULT_IDLE_POLL_MS;

    /**
     * How many Workmate turns this bundle is waiting on right now. The idle rule needs it because
     * the activity it reads is process-wide: see {@link #isOnlyAwaitedTurn()}.
     */
    private static final AtomicInteger AWAITED_TURNS = new AtomicInteger();

    /**
     * Waits for the turn, giving up early only when it has gone SILENT.
     *
     * <p>Activity is the calls Workmate makes back into this plugin, read from
     * {@link BridgeActivity}: calls STARTED since the last look, plus calls still executing. Both
     * are needed - a single tool that runs for minutes starts once and would otherwise read as
     * silence - and neither can stand still while work goes on, which is why the retained call
     * history is not the signal (it is bounded, and it can be switched off).
     *
     * @param future the turn's future
     * @param budgetMillis what is left of the caller's total budget
     * @return the turn's result
     * @throws IdleTimeoutException when nothing happened for the idle window
     * @throws TimeoutException when the caller's budget ran out first
     * @throws InterruptedException if the wait is interrupted
     * @throws ExecutionException if the turn failed
     */
    static Object awaitTurn(CompletableFuture<?> future, long budgetMillis)
        throws TimeoutException, InterruptedException, ExecutionException
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        long lastActivity = System.nanoTime();
        long seenCalls = BridgeActivity.ticks();
        AWAITED_TURNS.incrementAndGet();
        try
        {
            while (true)
            {
                long leftMs =
                    Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                if (leftMs <= 0)
                {
                    throw new TimeoutException("the job's budget ran out"); //$NON-NLS-1$
                }
                try
                {
                    return future.get(Math.min(leftMs, idlePollMs), TimeUnit.MILLISECONDS);
                }
                catch (TimeoutException stillRunning)
                {
                    long calls = BridgeActivity.ticks();
                    if (resetIdleClock(calls, seenCalls))
                    {
                        seenCalls = calls;
                        lastActivity = System.nanoTime();
                    }
                    else if (System.nanoTime() - lastActivity
                        >= TimeUnit.MILLISECONDS.toNanos(idleTurnTimeoutMs))
                    {
                        throw new IdleTimeoutException();
                    }
                }
            }
        }
        finally
        {
            AWAITED_TURNS.decrementAndGet();
        }
    }

    private static boolean resetIdleClock(long calls, long seenCalls)
    {
        // Either signal means "alive": a new call since the last look, or one that is
        // still running now. Without the second, a single long tool call - the very
        // case this timeout must not interrupt - would look like silence after its
        // one tick.
        //
        // The third case is not evidence at all: while a second turn is awaited the
        // signal cannot be attributed, so the clock does not RUN rather than merely
        // not firing. Without this reset, the silence measured during the ambiguous
        // stretch would be spent the instant the other turn ended, and the survivor
        // would be cut without ever having been watched alone for a full window.
        return calls != seenCalls || BridgeActivity.inFlight() > 0 || !isOnlyAwaitedTurn();
    }

    /**
     * Whether this is the only Workmate turn being awaited right now.
     *
     * <p>The bridge counters are process-wide, and Workmate's API offers nothing to attribute a
     * call to a conversation: {@code IEdtMcpBridge.callTool} carries a tool name and arguments,
     * nothing else. So while two jobs run at once, activity proves only that SOMETHING is
     * working - it cannot prove that THIS turn is. Cutting a turn on that evidence would end a
     * live conversation because a different one went quiet, so the idle rule stands down and the
     * job's own budget is the bound. With one job - the ordinary case - nothing changes.
     *
     * @return {@code true} when exactly one turn is waiting on Workmate
     */
    private static boolean isOnlyAwaitedTurn()
    {
        return AWAITED_TURNS.get() <= 1;
    }

    /**
     * Whether this timeout means "the turn went silent" rather than "the budget ran out".
     *
     * @param e the timeout that ended a wait
     * @return {@code true} for the idle kind
     */
    static boolean isIdleTimeout(TimeoutException e)
    {
        return e instanceof IdleTimeoutException;
    }

    /**
     * @return how many Workmate turns are being awaited right now
     */
    static int awaitedTurns()
    {
        return AWAITED_TURNS.get();
    }

    /** Test seam: shrinks the idle window so a test does not wait two minutes. */
    static void setIdleTimingsForTest(long timeoutMs, long pollMs)
    {
        idleTurnTimeoutMs = timeoutMs;
        idlePollMs = pollMs;
    }

    /** Test seam: restores the production idle window. */
    static void resetIdleTimingsForTest()
    {
        idleTurnTimeoutMs = DEFAULT_IDLE_TURN_TIMEOUT_MS;
        idlePollMs = DEFAULT_IDLE_POLL_MS;
    }

    /** A turn that stopped doing anything, as opposed to one that ran out of budget. */
    private static final class IdleTimeoutException extends TimeoutException
    {
        private static final long serialVersionUID = 1L;
    }

    static long idleTimeoutSeconds()
    {
        return idleTurnTimeoutMs / 1000;
    }
}
