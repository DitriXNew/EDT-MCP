/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Tells a wait on a debug session that ended apart from one that saw no suspend in time. Shared by
 * {@code wait_for_break} and {@code step}: both answer {@code reason: "terminated"} for an ended
 * session instead of {@code "timeout"}, whose guide advice is to call again.
 */
public final class DebugSessionEnd
{
    /** {@code reason} value for an ended session. */
    public static final String REASON_TERMINATED = "terminated"; //$NON-NLS-1$

    /** Longest slice of a wait between two checks of whether the session still runs. */
    static final long CHECK_INTERVAL_MS = 500L;

    private DebugSessionEnd()
    {
        // utility class
    }

    /** How a wait ended. */
    public enum State
    {
        /** A suspend snapshot arrived. */
        SUSPENDED,
        /** The window elapsed with the session still running. */
        TIMEOUT,
        /** The session ended during the wait. */
        TERMINATED
    }

    /** Outcome of {@link #await}: the state, and the snapshot when {@link State#SUSPENDED}. */
    public static final class Outcome
    {
        public final State state;
        public final DebugSessionRegistry.SuspendSnapshot snapshot;

        Outcome(State state, DebugSessionRegistry.SuspendSnapshot snapshot)
        {
            this.state = state;
            this.snapshot = snapshot;
        }
    }

    /**
     * Whether a launch or debug target still answers to {@code applicationId}.
     *
     * @param applicationId the application id (real or synthetic)
     * @return {@code true} if a running session resolves for it
     */
    public static boolean isLive(String applicationId)
    {
        return DebugTargetResolver.resolve(applicationId) != null
            || DebugSessionRegistry.findActiveLaunch(applicationId) != null;
    }

    /**
     * Whether the session of {@code applicationId} is known to have ended: a TERMINATE event or
     * terminate_launch marked it, or its launch is still registered as terminated.
     *
     * @param registry the debug session registry
     * @param applicationId the application id (real or synthetic)
     * @return {@code true} if the session ended and has not suspended since
     */
    public static boolean hasEnded(DebugSessionRegistry registry, String applicationId)
    {
        return registry.hasEnded(applicationId) || DebugSessionRegistry.findTerminatedLaunch(applicationId) != null;
    }

    /**
     * The check {@link #await} runs after each slice: the session ended during the wait. A live session
     * never has, whatever mark an earlier session of the same id left. A session that is not live has
     * ended if it was live when the wait began, or if a TERMINATE marked it since.
     *
     * @param registry the debug session registry
     * @param applicationId the application id waited on
     * @param liveAtStart whether the session was live when the wait began
     * @return the check
     */
    public static BooleanSupplier endedDuringWait(DebugSessionRegistry registry, String applicationId,
        boolean liveAtStart)
    {
        return endedDuringWait(registry, applicationId, liveAtStart, DebugSessionEnd::isLive);
    }

    static BooleanSupplier endedDuringWait(DebugSessionRegistry registry, String applicationId,
        boolean liveAtStart, Predicate<String> live)
    {
        return () -> !live.test(applicationId) && (liveAtStart || registry.hasEnded(applicationId));
    }

    /**
     * Waits for a suspend of {@code applicationId} in slices of at most {@link #CHECK_INTERVAL_MS}, and
     * stops early when {@code ended} reports that the session ended.
     *
     * @param registry the debug session registry
     * @param applicationId the application id to wait on
     * @param timeoutMs the whole wait window in milliseconds
     * @param ended checked after each slice with no suspend; {@code true} ends the wait as terminated
     * @return the outcome
     * @throws InterruptedException if the waiting thread is interrupted
     */
    public static Outcome await(DebugSessionRegistry registry, String applicationId, long timeoutMs,
        BooleanSupplier ended) throws InterruptedException
    {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true)
        {
            long remaining = deadline - System.currentTimeMillis();
            DebugSessionRegistry.SuspendSnapshot snapshot =
                registry.waitForSuspend(applicationId, Math.max(0L, Math.min(remaining, CHECK_INTERVAL_MS)));
            if (snapshot != null)
            {
                return new Outcome(State.SUSPENDED, snapshot);
            }
            if (ended.getAsBoolean())
            {
                return new Outcome(State.TERMINATED, null);
            }
            if (deadline - System.currentTimeMillis() <= 0)
            {
                return new Outcome(State.TIMEOUT, null);
            }
        }
    }
}
