// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.launch;

import java.util.concurrent.atomic.AtomicInteger;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * This call's restartIfRunning evidence: whether it stopped a running session of the target, and whether every stop
 * was confirmed. A stop is counted before it is attempted, so one that throws or is not confirmed stays unknown.
 * Also the one owner of how a failed launch answers that evidence.
 */
final class RestartTermination
{
    /** What the call's stops left behind. */
    enum State
    {
        /** No session was stopped. */
        NONE,
        /** Every stopped session was confirmed ended. */
        CONFIRMED,
        /** A stop was attempted but its end was not confirmed: the session may still run. */
        UNCONFIRMED
    }

    private final AtomicInteger attempted = new AtomicInteger();

    private final AtomicInteger confirmed = new AtomicInteger();

    /** Records a stop about to be attempted. */
    void attempting()
    {
        attempted.incrementAndGet();
    }

    /**
     * Records the outcome of the stop last {@link #attempting() attempted}.
     *
     * @param ended whether the session was confirmed ended
     */
    void ended(boolean ended)
    {
        if (ended)
        {
            confirmed.incrementAndGet();
        }
    }

    State state()
    {
        int tried = attempted.get();
        if (tried == 0)
        {
            return State.NONE;
        }
        return confirmed.get() >= tried ? State.CONFIRMED : State.UNCONFIRMED;
    }

    /**
     * A refusal on which no new client was launched. After restartIfRunning stopped the target's session the call
     * did change something, so the answer says so instead of {@code unrestartedTail}; a stop whose end was not
     * confirmed is an unknown outcome.
     */
    static ToolResult notLaunched(String reason, String unrestartedTail, State restarted, String target)
    {
        if (restarted == State.NONE)
        {
            return ToolResult.error(unrestartedTail.isEmpty() ? reason : reason + " " + unrestartedTail); //$NON-NLS-1$
        }
        return withRestart(ToolResult.error(reason), restarted, false, target);
    }

    /** The same for an already-built error answer; with no stop, or for a non-error, it is returned unchanged. */
    static String notLaunched(String errorJson, State restarted, String target)
    {
        return annotate(errorJson, restarted, false, target);
    }

    /**
     * An error after EDT may already have the new launch: with a stop behind it the outcome is unknown. With no stop,
     * or for a non-error, the answer is returned unchanged.
     */
    static String mayHaveLaunched(String errorJson, State restarted, String target)
    {
        return annotate(errorJson, restarted, true, target);
    }

    private static String annotate(String errorJson, State restarted, boolean launchHandedOver, String target)
    {
        if (restarted == State.NONE || !ToolResult.isErrorPayload(errorJson))
        {
            return errorJson;
        }
        return withRestart(ToolResult.parse(errorJson), restarted, launchHandedOver, target).toJson();
    }

    private static ToolResult withRestart(ToolResult error, State restarted, boolean launchHandedOver, String target)
    {
        String session = "the running session of '" + target + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        String stop = restarted == State.CONFIRMED
            ? "restartIfRunning=true already terminated " + session //$NON-NLS-1$
            : "restartIfRunning=true tried to terminate " + session //$NON-NLS-1$
                + ", but its end was not confirmed: it may still be running and hold the infobase."; //$NON-NLS-1$
        if (launchHandedOver)
        {
            String launched = "EDT may have started the new launch before this failure; check debug_status before " //$NON-NLS-1$
                + "launching again."; //$NON-NLS-1$
            error.withNote(restarted == State.CONFIRMED ? stop + ", and " + launched : stop + " " + launched); //$NON-NLS-1$ //$NON-NLS-2$
            return error.put(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
        }
        if (restarted == State.CONFIRMED)
        {
            error.withNote(stop + ", and no new client was launched; call launch again to start one."); //$NON-NLS-1$
            return error.put(ToolResult.KEY_MUTATION_COMMITTED, true);
        }
        error.withNote(stop + " No new client was launched; check debug_status before launching again."); //$NON-NLS-1$
        return error.put(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
    }
}
