// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;


/** The waits of one restart; prepared BEFORE the change so no event is missed. */
interface Restart extends AutoCloseable
{
    /** Waits for STOPPED then STARTED of the extension's context within the time left. */
    boolean awaitRestart(long timeoutMs);

    /**
     * Waits until nothing has been about to restart the extension for a quiet period: no restart request in
     * EDT's queue and no restart job, of the extension or of a base that restarts it with its dependents (a
     * second restart caused by the manifest delta is asked for shortly after the first one ends).
     */
    boolean awaitRestartJobs(long timeoutMs);

    /** Whether something is about to restart the extension right now (a queued request or a restart job). */
    boolean restartPending();

    /**
     * How many lifecycle events of the extension's context were seen so far. Two equal readings mean it
     * neither stopped nor started in between.
     */
    long lifecycleEvents();

    boolean hasFailed();

    String failure();

    @Override
    void close();
}
