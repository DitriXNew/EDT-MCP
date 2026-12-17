// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import com.ditrix.edt.mcp.server.utils.BoundedJob;

import org.eclipse.core.runtime.IProgressMonitor;

final class ParentJobs
{
    private ParentJobs() { }

    /** The manager call of one {@code setParent}, as {@link SetParentPreparation} resolved it. */
    @FunctionalInterface
    interface ManagerCall
    {
        void invoke(IProgressMonitor monitor) throws Exception; // NOSONAR platform code
    }

    /** What a {@code setParent} job does before it may call the manager; a failure here changed nothing. */
    @FunctionalInterface
    interface SetParentPreparation
    {
        ManagerCall prepare() throws Exception; // NOSONAR platform code
    }

    /**
     * Runs one {@code setParent} in a bounded job: records in {@code call} how far it got, and gives
     * {@code ended} back only when the job can change nothing any more.
     *
     * <p>The job first prepares (resolves the projects and the manager) and only then enters the manager, with
     * {@link SetParentCall#enter()} immediately before the call and {@link SetParentCall#returned} immediately
     * after it. A failure of the preparation, of the scheduling, or a wait that ends before the manager was
     * entered therefore leaves the call "not entered" - and {@link SetParentCall#revoke()} makes that final, so
     * a job a suspended job manager still holds does nothing when it runs at last.
     *
     * <p>{@code ended} runs before this method returns when the job has ended
     * ({@link BoundedJob.Outcome#COMPLETED}, or an exception out of the bounded run, raised only for a job that
     * ended or was never scheduled) or was revoked. Otherwise the manager is running: {@code ended} waits for
     * the job's terminal notification, with no time cap (see the class comment for why).
     *
     * @param scheduler what hands the job to the job manager; a test holds the job back with it
     */
    static void runSetParentJob(String jobName, long timeoutMs, SetParentPreparation preparation, SetParentCall call,
        Runnable ended, BoundedJob.IJobScheduler scheduler)
    {
        BoundedJob.DeferredCleanup hold = BoundedJob.DeferredCleanup.untilJobFinished(ended);
        BoundedJob.Result result = null;
        try
        {
            result = BoundedJob.run(jobName, timeoutMs, monitor -> enterManager(preparation, call, monitor),
                hold::jobFinished, scheduler);
            call.waited(result.getOutcome());
        }
        catch (RuntimeException e)
        {
            // The job was not handed to the scheduler: it has not run and it will not.
            call.notReached(e);
        }
        finally
        {
            // Over when the job has ended, or when the manager can no longer be entered. An exception out of the
            // bounded run proves neither by itself, so it is the evidence that decides here too.
            hold.afterBoundedWait(result != null && BoundedJob.provablyEnded(result) || call.revoke());
        }
    }

    /** The body of the job: the preparation, then the manager call with its evidence right around it. */
    private static void enterManager(SetParentPreparation preparation, SetParentCall call,
        IProgressMonitor monitor)
    {
        if (call.isRevoked())
        {
            // Given up before the job ran (it was held back, or caught by the deadline in the queue).
            return;
        }
        ManagerCall manager;
        try
        {
            manager = preparation.prepare();
        }
        catch (Exception e) // NOSONAR whatever the preparation raises, the manager was not called
        {
            call.notReached(e);
            return;
        }
        if (!call.enter())
        {
            return;
        }
        try
        {
            manager.invoke(monitor);
            call.returned(null);
        }
        catch (Exception e) // NOSONAR the failure of the manager call is the outcome of the call
        {
            call.returned(e);
        }
        catch (Error e) // NOSONAR record that the call returned, then rethrow the Error
        {
            // Not a reportable outcome (BoundedJob rethrows it on the calling thread), but the call has ended.
            call.returned(e);
            throw e;
        }
    }
}
