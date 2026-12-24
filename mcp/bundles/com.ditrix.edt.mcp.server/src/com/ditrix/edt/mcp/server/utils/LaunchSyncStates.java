/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.e1c.g5.dt.applications.ApplicationUpdateState;

/** Classification of EDT update states and polling windows. */
public final class LaunchSyncStates
{
    private LaunchSyncStates() { }

    /** Production default for {@link #syncSettleWindowMs}: 5 seconds. */
    static final long DEFAULT_SYNC_SETTLE_WINDOW_MS = 5000L;

    /** Production default for {@link #syncApplyTimeoutMs}: 120 seconds. */
    static final long DEFAULT_SYNC_APPLY_TIMEOUT_MS = 120_000L;

    /** Production default for {@link #syncPollIntervalMs}: 500 ms. */
    static final long DEFAULT_SYNC_POLL_INTERVAL_MS = 500L;

    /**
     * Bounded window (ms) during which, right after a forced derived-data
     * recompute, we wait for EDT's {@link ApplicationEventType#UPDATE_STATE_CHANGED}
     * event even though {@link IApplicationManager#getUpdateState} currently reads
     * {@link ApplicationUpdateState#UPDATED}, so a lagging {@code …UPDATE_REQUIRED}
     * desync flag pushed by that event has a chance to surface before we decide
     * "no update needed" (the cached {@code getUpdateState} flag lags
     * the just-regenerated extension {@code .cfe}, so an entry short-circuit on a
     * stale {@code UPDATED} skips the update and the run executes a stale IB).
     *
     * <p>Mutable only so unit tests can shrink the timing windows for speed and
     * determinism (see {@link #setSyncTimingsForTest}); production code never
     * reassigns it.
     */
    static volatile long syncSettleWindowMs = DEFAULT_SYNC_SETTLE_WINDOW_MS;

    /**
     * Generous upper bound (ms) for blocking until the infobase has actually
     * applied the configuration/extension changes — i.e. an
     * {@link ApplicationEventType#UPDATE_STATE_CHANGED} event reports (or
     * {@link IApplicationManager#getUpdateState} confirms)
     * {@link ApplicationUpdateState#UPDATED} after we issue
     * {@link IApplicationManager#update}. {@code update(...)} may return before
     * the DB application completes (async / {@code BEING_UPDATED}), so awaiting
     * the event is the real gate that prevents starting a run against a
     * not-yet-applied IB.
     *
     * <p>Mutable only for tests (see {@link #setSyncTimingsForTest}).
     */
    static volatile long syncApplyTimeoutMs = DEFAULT_SYNC_APPLY_TIMEOUT_MS;

    /**
     * Re-check interval (ms) used as a safety net inside the event-driven await:
     * even while blocked on the listener latch, we wake every {@code syncPollIntervalMs}
     * to re-read {@link IApplicationManager#getUpdateState} once, in case an event
     * was missed (e.g. fired between the initial read and listener registration).
     * Half a second balances responsiveness against churn; the primary signal is
     * the {@link ApplicationEventType#UPDATE_STATE_CHANGED} event, not this poll.
     *
     * <p>Mutable only for tests (see {@link #setSyncTimingsForTest}).
     */
    static volatile long syncPollIntervalMs = DEFAULT_SYNC_POLL_INTERVAL_MS;

    /**
     * Test hook: overrides the infobase-sync timing windows so unit tests run
     * fast and deterministically. Not part of the public API.
     */
    static void setSyncTimingsForTest(long settleWindowMs, long applyTimeoutMs, long pollIntervalMs)
    {
        syncSettleWindowMs = settleWindowMs;
        syncApplyTimeoutMs = applyTimeoutMs;
        syncPollIntervalMs = pollIntervalMs;
    }

    /** Test hook: restores the production sync timing windows. */
    static void resetSyncTimingsForTest()
    {
        syncSettleWindowMs = DEFAULT_SYNC_SETTLE_WINDOW_MS;
        syncApplyTimeoutMs = DEFAULT_SYNC_APPLY_TIMEOUT_MS;
        syncPollIntervalMs = DEFAULT_SYNC_POLL_INTERVAL_MS;
    }

    /**
     * Classification of an {@link ApplicationUpdateState} from the perspective
     * of "is the infobase in sync with the (recomputed) project/extension
     * configuration?". This is the same notion that raises EDT's interactive
     * "Update database?" dialog. Kept as a small pure helper so the
     * synced / needs-update / in-progress decision is unit-testable without an
     * EDT runtime.
     */
    enum SyncCategory
    {
        /** Infobase matches the project: {@link ApplicationUpdateState#UPDATED}. */
        SYNCED,
        /**
         * Infobase is out of sync and a (full or incremental) update is
         * required: {@link ApplicationUpdateState#INCREMENTAL_UPDATE_REQUIRED}
         * or {@link ApplicationUpdateState#FULL_UPDATE_REQUIRED}.
         */
        NEEDS_UPDATE,
        /** An update is running right now: {@link ApplicationUpdateState#BEING_UPDATED}. */
        IN_PROGRESS,
        /**
         * State is {@link ApplicationUpdateState#UNKNOWN} (or {@code null}).
         * Treated conservatively as "not yet known to be synced" so the caller
         * keeps waiting / does not claim a stale-green success.
         */
        UNKNOWN
    }

    /**
     * Classifies an {@link ApplicationUpdateState} into a {@link SyncCategory}.
     * Pure and null-safe ({@code null} → {@link SyncCategory#UNKNOWN}).
     */
    static SyncCategory classify(ApplicationUpdateState state)
    {
        if (state == null)
        {
            return SyncCategory.UNKNOWN;
        }
        switch (state)
        {
        case UPDATED:
            return SyncCategory.SYNCED;
        case INCREMENTAL_UPDATE_REQUIRED:
        case FULL_UPDATE_REQUIRED:
            return SyncCategory.NEEDS_UPDATE;
        case BEING_UPDATED:
            return SyncCategory.IN_PROGRESS;
        case UNKNOWN:
        default:
            return SyncCategory.UNKNOWN;
        }
    }

    /** {@code true} iff {@code state} means the IB is in sync (no update needed). */
    static boolean isSynced(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.SYNCED;
    }

    /** {@code true} iff {@code state} means the IB requires a (full/incremental) update. */
    public static boolean needsUpdate(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.NEEDS_UPDATE;
    }

    /** {@code true} iff an update is currently in progress for the IB. */
    public static boolean isInProgress(ApplicationUpdateState state)
    {
        return classify(state) == SyncCategory.IN_PROGRESS;
    }
}
