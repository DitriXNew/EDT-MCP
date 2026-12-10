// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic.api;

import java.util.List;

/** A separate executor exposes its jobs without joining the core background pool. */
public interface SemanticJobSource
{
    enum State { RUNNING, DONE, FAILED, CANCELLED }
    // A committed checkpointing job reports TERMINATION_REQUESTED until its exit is confirmed.
    enum Outcome { CANCELLED, TERMINATED, TERMINATION_REQUESTED, ALREADY_COMMITTED, ALREADY_TERMINAL }

    record Progress(long timestampMs, String message) { }

    record Snapshot(String jobId, String owningTool, State state, long startedAtMs, long completedAtMs,
        long elapsedMs, List<Progress> progress, String result, String errorMessage, String cancellationPreview)
    {
        public Snapshot { progress = List.copyOf(progress); }
    }

    record Cancellation(Outcome outcome, Snapshot snapshot, String detail) { }

    /** Return null immediately for unknown IDs; otherwise wait at most waitMillis (zero for preview). */
    Snapshot await(String jobId, long waitMillis);

    /** Request cancellation only after confirmation; null for unknown IDs. */
    Cancellation cancel(String jobId);
}
