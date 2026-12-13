// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/**
 * What is known about one call of EDT's {@code setParent}: the only evidence a failure is labelled by.
 *
 * <p>Written by the job right around the manager call ({@link #enter()} before it, {@link #returned} after
 * it), read by the caller. {@link #revoke()} and {@link #enter()} exclude each other: once a caller that
 * stopped waiting has revoked the call, the job cannot enter the manager any more, however late it runs.
 * So "not entered" is a fact about the past AND the future, and it does not depend on when EDT reports the
 * job done.
 */
final class SetParentCall extends BoundedJob.CallEvidence
{
    private volatile boolean failed;
    private volatile String failure;
    private volatile BoundedJob.Outcome wait;

    /** The job, immediately after the manager returned ({@code raised} null) or raised. */
    void returned(Throwable raised)
    {
        if (raised != null)
        {
            failure = PlatformFailures.describe(raised);
            failed = true;
        }
        super.returned();
    }

    /** Why the manager was not reached (the job was not scheduled, or failed before the call). */
    void notReached(Throwable why)
    {
        failure = PlatformFailures.describe(why);
    }

    /** Whether the manager call ended by raising; meaningful once {@link #hasReturned()}. */
    boolean failed()
    {
        return failed;
    }

    /** What the manager raised, or why it was not reached; null when neither. */
    String failure()
    {
        return failure;
    }

    /** How the bounded wait for the job ended; null when the job was never handed to the scheduler. */
    BoundedJob.Outcome waitOutcome()
    {
        return wait;
    }

    void waited(BoundedJob.Outcome outcome)
    {
        wait = outcome;
    }
}
