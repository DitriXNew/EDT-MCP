// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.remainingMs;
import static com.ditrix.edt.mcp.server.tools.extension.RestartChecks.settle;
import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Collection;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BoundedJob;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

final class RestartJobs
{
    private RestartJobs() { }

    /**
     * Gives {@code release} back once nothing is about to restart the extension any more and its context is
     * started, or {@code budgetMs} has passed - in a background job, because the caller must not block (it is
     * the notification that a {@code setParent} job has ended, or a call that is out of time).
     *
     * <p>The watch is a new one: the restart request is already in EDT's queue when a {@code setParent} has
     * returned, and the queue is what the watch asks first. A restart job that fails does not end the waiting:
     * EDT can hold one more request for the same projects.
     *
     * <p>The budget is counted from this call, not from the start of the job, and it is enforced by a timer of
     * its own ({@link BoundedJob.DeferredCleanup}): a job that EDT's job manager accepts and does not run (it is
     * suspended) would otherwise keep the projects for good. The job, its terminal notification, a scheduler
     * that refuses it and the timer all end in the same release, which runs exactly once.
     *
     * @param scheduler what hands the job to the job manager
     */
    static void releaseAfterRestart(Platform platform, String extension, Collection<String> bases, long budgetMs,
        Runnable release, BoundedJob.IJobScheduler scheduler)
    {
        long deadline = System.nanoTime() + budgetMs * 1_000_000L;
        BoundedJob.DeferredCleanup hold =
            new BoundedJob.DeferredCleanup(release, budgetMs, NAME + ": restart wait deadline"); //$NON-NLS-1$
        // Starts the timer before the job is handed over: from here on the hold comes back at the deadline at
        // the latest, whatever happens to the job.
        hold.afterBoundedWait(false);
        boolean scheduled = false;
        try
        {
            scheduleRestartWait(platform, extension, bases, deadline, hold, scheduler);
            scheduled = true;
        }
        catch (RuntimeException e)
        {
            Log.warning(NAME + ": could not schedule the wait for the restart of '" + extension //$NON-NLS-1$
                + "': " + e); //$NON-NLS-1$
        }
        finally
        {
            // Whatever kept the job from the scheduler, an Error included: nothing waits, the hold comes back.
            if (!scheduled)
            {
                hold.jobFinished();
            }
        }
    }

    /** The job of {@link #releaseAfterRestart}: waits the restart out and ends in {@code hold}. */
    private static void scheduleRestartWait(Platform platform, String extension, Collection<String> bases,
        long deadline, BoundedJob.DeferredCleanup hold, BoundedJob.IJobScheduler scheduler)
    {
        Job drain = new Job(NAME + ": wait for the restart of " + extension) //$NON-NLS-1$
        {
            private final Object ending = new Object();
            private boolean over;

            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    // A job that ran only after its deadline has nothing left to wait for.
                    if (remainingMs(deadline) > 0)
                    {
                        awaitRestartIsOver(platform, extension, bases, deadline);
                    }
                }
                catch (RuntimeException e)
                {
                    Log.warning(NAME + ": could not wait for the restart of '" + extension + "': " + e); //$NON-NLS-1$ //$NON-NLS-2$
                }
                finally
                {
                    hold.jobFinished();
                    synchronized (ending)
                    {
                        // an interrupt of canceling() must not stay with the worker for its next job, and none
                        // may come after this
                        over = true;
                        Thread.interrupted();
                    }
                }
                return Status.OK_STATUS;
            }

            @Override
            protected void canceling()
            {
                // The waits poll with sleeps and end on an interrupt: a cancelled job (EDT is shutting down)
                // gives the hold back at once instead of sitting out the budget.
                synchronized (ending)
                {
                    Thread worker = getThread();
                    if (worker != null && !over)
                    {
                        worker.interrupt();
                    }
                }
            }
        };
        drain.setSystem(true);
        drain.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                hold.jobFinished();
            }
        });
        scheduler.schedule(drain);
    }

    private static void awaitRestartIsOver(Platform platform, String extension, Collection<String> bases,
        long deadline)
    {
        try (Restart restart = platform.prepareRestart(extension, bases))
        {
            if (restart != null)
            {
                settle(restart, extension, deadline, platform, false, false);
            }
        }
    }
}
