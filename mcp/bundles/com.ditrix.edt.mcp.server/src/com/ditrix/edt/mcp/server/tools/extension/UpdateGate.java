// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;

/**
 * The reservation that keeps publications away from the projects of one base change.
 *
 * <p>Refused when {@code runningJob}, {@code publishing} or {@code heldBy} is set; otherwise held. A held gate
 * is released when its last hold is given back: the caller's own ({@link #close()}) and one for every
 * {@code setParent} job started under it ({@link #retain()}), which the job gives back only when it has
 * ended. So closing the gate does not end the reservation while such a job can still change the base.
 */
final class UpdateGate implements AutoCloseable
{
    private final String runningJob;
    private final String publishing;
    private final String heldBy;
    private final Runnable release;
    private final AtomicInteger holds = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean();

    private UpdateGate(String runningJob, String publishing, String heldBy, Runnable release)
    {
        this.runningJob = runningJob;
        this.publishing = publishing;
        this.heldBy = heldBy;
        this.release = release;
    }

    /** A held gate; {@code release} (may be null) runs once, when the last hold is given back. */
    static UpdateGate held(Runnable release)
    {
        return new UpdateGate(null, null, null, release);
    }

    /** A refused gate: exactly one of the reasons is expected to be set. Nothing is held. */
    static UpdateGate refused(String runningJob, String publishing, String heldBy)
    {
        return new UpdateGate(runningJob, publishing, heldBy, null);
    }

    /** The live update_database job that prevented the reservation, or null. */
    String runningJob()
    {
        return runningJob;
    }

    /** What is publishing (a platform update, a launch) and so prevented the reservation, or null. */
    String publishing()
    {
        return publishing;
    }

    /** The other base change that prevented the reservation, or null. */
    String heldBy()
    {
        return heldBy;
    }

    /**
     * Takes one more hold for a {@code setParent} job about to start.
     *
     * @return what gives that hold back; running it more than once gives it back once
     */
    Runnable retain()
    {
        holds.incrementAndGet();
        AtomicBoolean given = new AtomicBoolean();
        return () -> {
            if (given.compareAndSet(false, true))
            {
                drop();
            }
        };
    }

    /** Gives the caller's own hold back, once. */
    @Override
    public void close()
    {
        if (closed.compareAndSet(false, true))
        {
            drop();
        }
    }

    private void drop()
    {
        if (holds.decrementAndGet() == 0 && release != null)
        {
            release.run();
        }
    }

    /** The gate of a reservation: a hold that releases it, or the reasons it was refused with. */
    static UpdateGate gateOf(ApplicationUpdateJobs.Reservation reservation)
    {
        return reservation.acquired() ? UpdateGate.held(reservation::close)
            : UpdateGate.refused(reservation.runningJobId(), reservation.publishing(), reservation.heldBy());
    }
}
