// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.launch;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * This call's restartIfRunning evidence: whether it stopped a running session of the target, and whether every stop
 * was confirmed. A stop is counted before it is attempted, so one that throws or is not confirmed stays unknown.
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
}
