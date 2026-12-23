/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.ui.progress.IProgressConstants;

import com.ditrix.edt.mcp.server.host.Runnables;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.HostKind;

/**
 * Schedules the background {@link Job}s this server runs on the caller's behalf.
 *
 * <h2>Why this exists</h2>
 * A workbench job that finishes with an {@code ERROR} status is reported by Eclipse itself: the
 * progress manager hands the result to the status manager with SHOW, which opens a MODAL error
 * dialog with a stack trace in it. That is the right default for something a human just clicked;
 * it is the wrong default for work an MCP client asked for, because the human sitting in front of
 * EDT gets an unexplained Eclipse error box for an operation they did not start, while the agent
 * that DID start it gets its answer through the protocol either way.
 *
 * <p>Setting {@code NO_IMMEDIATE_ERROR_PROMPT_PROPERTY} keeps the failure exactly where a
 * background job's failure belongs — attached to the job in the Progress view, still openable by
 * the user — and suppresses only the unrequested modal. It changes nothing about what the job
 * returns, what is logged, or what the tool reports.
 */
public final class McpJobs
{
    private McpJobs()
    {
        // Utility class
    }

    /**
     * Schedules a job whose failure must not raise a modal dialog in the user's workbench. A job scheduled
     * from a tool call's own thread is that call's work: the headless host stays up for it until the job has
     * ended, and the call keeps its execution permit until the job has ended - whether or not the tool waits
     * that long. A job that never ends keeps that permit; that is why the tools that end or inspect a job
     * ({@code ServerTiming.CONTROL_TOOLS}) have slots of their own. A job scheduled from any other thread - a job's
     * own thread, a listener of a job's end - belongs to no call and keeps no permit. What a background operation
     * holds is kept for all of them ({@link WorkHold}).
     * <p>
     * An interrupt pending on the calling thread is still pending afterwards, which {@link Job#schedule()} alone does
     * not grant: it takes the interrupt and drops it. So a wait that follows ends at once; work that must run all the
     * same goes through {@link PendingInterrupt#setAside}.
     *
     * @param job the job to schedule (never {@code null})
     * @throws java.util.concurrent.RejectedExecutionException when the headless host is draining and admits no
     *     more work ({@link HeadlessLifetime#nestedToolOrRefuse()}); the job is not scheduled
     */
    public static void schedule(Job job)
    {
        schedule(job, Job::schedule);
    }

    /** {@link #schedule(Job)} with the hand-over to the job manager as a seam. */
    static void schedule(Job job, BoundedJob.IJobScheduler platform)
    {
        Runnable restoreInterrupt = BackgroundJobs.keepInterrupt();
        try
        {
            scheduleForCall(job, platform);
        }
        finally
        {
            restoreInterrupt.run();
        }
    }

    private static void scheduleForCall(Job job, BoundedJob.IJobScheduler platform)
    {
        if (HostKind.current() == HostKind.WINDOWED)
        { markNoErrorDialog(job); }
        // This is the follow-up of a tool call that is already running, not a new request: it must
        // be admitted even after the drain begins, or the operation fails halfway through.
        var lease = HeadlessLifetime.nestedToolOrRefuse();
        // The job is work of the tool call that schedules it. That call's operation counts as running - its
        // execution permit stays taken - until the job has ended, also when the tool stops waiting for it.
        var call = ExecutingToolCall.current();
        Runnable endOfWork = call == null ? null : call.retainExecution();
        WorkHold operation = WorkHold.current();
        Runnable endOfHold = operation == null ? null : operation.retain(job);
        if (lease == null && endOfWork == null && endOfHold == null) { platform.schedule(job); return; }
        // A lease that fails to close - its drained step throws - must not keep the call's permit.
        Runnable finished = Runnables.once(Runnables.inOrder(() -> HeadlessLifetime.Lease.release(lease),
            Runnables.inOrder(() -> { if (endOfWork != null) { endOfWork.run(); } },
                () -> { if (endOfHold != null) { endOfHold.run(); } })));
        var taken = new java.util.concurrent.atomic.AtomicBoolean();
        var listener = new JobChangeAdapter() {
            @Override public void scheduled(IJobChangeEvent event) { taken.set(true); }
            @Override public void done(IJobChangeEvent event) {
                finished.run(); job.removeJobChangeListener(this);
            }
        };
        job.addJobChangeListener(listener);
        boolean scheduled = false;
        try { platform.schedule(job); scheduled = true; }
        finally { if (!scheduled) { job.removeJobChangeListener(listener); finished.run(); } }
        // The job manager tells the listeners that it took a job before schedule() returns. Without that the
        // job declined to be scheduled, or the manager refused it: no event of it will ever come, so nothing
        // may be kept for one. (Its state says nothing here: a job that ran already is idle again.)
        if (!taken.get()) { job.removeJobChangeListener(listener); finished.run(); }
    }

    /**
     * Marks a job so Eclipse reports an {@code ERROR} result in the Progress view instead of an
     * immediate modal dialog. Must be set before the job finishes; scheduling through
     * {@link #schedule(Job)} is the normal way to get it right.
     *
     * @param job the job to mark (never {@code null})
     * @return the same job, for chaining
     */
    public static Job markNoErrorDialog(Job job)
    {
        job.setProperty(IProgressConstants.NO_IMMEDIATE_ERROR_PROMPT_PROPERTY, Boolean.TRUE);
        return job;
    }
}
