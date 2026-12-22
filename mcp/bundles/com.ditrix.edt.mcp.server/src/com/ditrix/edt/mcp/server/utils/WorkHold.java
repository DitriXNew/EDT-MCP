// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.core.runtime.QualifiedName;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Runnables;

/**
 * Keeps what a background operation holds until the work it started has ended, also the work that outlives the
 * operation's bounded wait for it.
 * <p>
 * {@link McpJobs#schedule} retains the hold for every Eclipse job scheduled by the operation's worker, by such a job, or
 * by a listener that was added to such a job before it was scheduled. Work that is no Eclipse job (an operating system
 * process) takes {@link #retain()} itself.
 */
public final class WorkHold implements AutoCloseable
{
    private static final QualifiedName KEY = new QualifiedName("com.ditrix.edt.mcp.server", "workHold"); //$NON-NLS-1$ //$NON-NLS-2$

    /** How long {@link #close} lets the end of a finished job be reported, so its hold does not outlive the answer. */
    private static final long END_REPORT_MILLIS = 1_000;

    /** Bound while a thread only watches EDT. */
    private static final WorkHold NONE = new WorkHold(() -> { });

    private static final ThreadLocal<WorkHold> CURRENT = new ThreadLocal<>();

    private final Runnable release;
    private final Set<Job> jobs = new HashSet<>();
    private int holds = 1;

    private WorkHold(Runnable release)
    {
        this.release = release;
    }

    /**
     * Starts the operation on this thread; close it here when the operation has returned.
     *
     * @param release runs once, when the operation and all the work it started have ended
     * @return the hold
     */
    public static WorkHold enter(Runnable release)
    {
        WorkHold hold = new WorkHold(release);
        CURRENT.set(hold);
        return hold;
    }

    /** @return the hold of the operation this thread works for, or {@code null} */
    static WorkHold current()
    {
        WorkHold hold = CURRENT.get();
        if (hold != null)
        {
            return hold == NONE ? null : hold;
        }
        Job job = Job.getJobManager().currentJob();
        return job == null ? null : (WorkHold)job.getProperty(KEY);
    }

    /**
     * Runs a bounded wait that only watches EDT: its job changes nothing, so one that never returns must not keep the
     * hold.
     *
     * @param <T> the answer
     * @param wait schedules the job and waits for it
     * @return its answer
     */
    public static <T> T observing(Supplier<T> wait)
    {
        WorkHold previous = CURRENT.get();
        CURRENT.set(NONE);
        try
        {
            return wait.get();
        }
        finally
        {
            if (previous == null)
            {
                CURRENT.remove();
            }
            else
            {
                CURRENT.set(previous);
            }
        }
    }

    /** @return ends one more part of the hold; idempotent */
    public synchronized Runnable retain()
    {
        if (holds == 0)
        {
            return () -> { };
        }
        holds++;
        return Runnables.once(this::giveBack);
    }

    /** {@link #retain()} for a job about to be scheduled; the callback runs when the job has ended or was not taken. */
    synchronized Runnable retain(Job job)
    {
        Runnable end = retain();
        jobs.add(job);
        job.setProperty(KEY, this);
        return Runnables.once(() -> {
            end.run();
            synchronized (this)
            {
                jobs.remove(job);
                notifyAll();
            }
        });
    }

    /** Ends the operation's own part. */
    @Override
    public void close()
    {
        CURRENT.remove();
        awaitEndReports();
        giveBack();
    }

    /** A job is joined before its listeners have heard of its end: waits for that, not for a running job. */
    private synchronized void awaitEndReports()
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(END_REPORT_MILLIS);
        while (jobs.stream().anyMatch(job -> job.getState() == Job.NONE) && System.nanoTime() < deadline)
        {
            try
            {
                wait(10);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void giveBack()
    {
        synchronized (this)
        {
            if (--holds > 0)
            {
                return;
            }
        }
        release.run();
    }
}
