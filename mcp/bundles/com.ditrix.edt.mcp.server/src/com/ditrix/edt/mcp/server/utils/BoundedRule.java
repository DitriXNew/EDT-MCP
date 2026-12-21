// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.progress.UIJob;

import com.ditrix.edt.mcp.server.host.HostKind;

/**
 * The bounded wait for a workspace scheduling rule (#1341, #1352). A {@link WriteStartGate} ends the wait, and work
 * that gave up waiting never runs later.
 */
public final class BoundedRule
{
    /** The bound of a rule wait that blocks no UI thread. */
    public static final long RULE_WAIT_MS = 30_000L;

    /** The bound of a rule wait that freezes EDT's UI thread while it lasts: kept short. */
    public static final long UI_THREAD_RULE_WAIT_MS = 5_000L;

    /** How often a caller looks at the gate while it waits for a job. */
    private static final long POLL_MS = 100L;

    /** Holds a rule while a body runs: the platform's ways, or a test's. */
    @FunctionalInterface
    interface Holder
    {
        /**
         * Runs {@code body} holding {@code rule}, unless the gate closes while waiting for it: then the body never
         * runs. Returns once the body has run or never will.
         */
        void hold(ISchedulingRule rule, WriteStartGate gate, Runnable body);
    }

    private BoundedRule()
    {
    }

    /** @return the bound for a rule wait on the calling thread: short on EDT's UI thread */
    public static long waitMsForThisThread()
    {
        return Display.getCurrent() != null ? UI_THREAD_RULE_WAIT_MS : RULE_WAIT_MS;
    }

    /**
     * Runs {@code operation} in one workspace operation holding {@code rule}; the gate bounds the wait. A nested call
     * whose rule the thread already holds does not wait at all.
     *
     * @return {@code false} when nothing was admitted: the wait gave up (the operation never runs now), or the
     *         operation was cancelled before the gate admitted it
     * @throws CoreException what the operation threw
     */
    public static boolean run(IWorkspace workspace, ISchedulingRule rule, WriteStartGate gate,
        ICoreRunnable operation) throws CoreException
    {
        try
        {
            workspace.run(operation, rule, IWorkspace.AVOID_UPDATE, gate.monitor());
            return true;
        }
        catch (OperationCanceledException e)
        {
            if (gate.entered())
            {
                throw e;
            }
            // workspace.run is synchronous: an operation that gave up waiting never runs.
            gate.giveUp();
            return false;
        }
    }

    /**
     * Runs {@code work} holding {@code rule}, for work that keeps the rule across a model transaction (#1352). Off
     * the UI thread of a windowed EDT a UIJob takes the rule - its wait blocks no SWT - and runs {@code work} on the
     * UI thread with the rule; elsewhere the calling thread takes it. The gate bounds the wait and admits
     * {@code work} once, right before it starts.
     *
     * @return whether {@code work} ran; {@code false}: the gate closed first, and {@code work} never runs
     */
    public static boolean handOff(String name, ISchedulingRule rule, WriteStartGate gate, Runnable work)
    {
        Holder holder = onCallerThread() ? BoundedRule::holdOnThisThread
            : (r, g, body) -> holdInUiJob(name, r, g, body);
        return handOff(holder, rule, gate, work);
    }

    static boolean handOff(Holder holder, ISchedulingRule rule, WriteStartGate gate, Runnable work)
    {
        AtomicBoolean ran = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        holder.hold(rule, gate, () -> {
            if (!gate.enter())
            {
                return;
            }
            ran.set(true);
            try
            {
                work.run();
            }
            catch (RuntimeException | Error e) // NOSONAR rethrown on the caller's thread below
            {
                failure.set(e);
            }
        });
        Throwable thrown = failure.get();
        if (thrown instanceof RuntimeException)
        {
            throw (RuntimeException)thrown;
        }
        if (thrown instanceof Error)
        {
            throw (Error)thrown;
        }
        return ran.get();
    }

    private static boolean onCallerThread()
    {
        return HostKind.current() == HostKind.HEADLESS || Display.getCurrent() != null
            || !PlatformUI.isWorkbenchRunning();
    }

    private static void holdOnThisThread(ISchedulingRule rule, WriteStartGate gate, Runnable body)
    {
        IJobManager jobs = Job.getJobManager();
        try
        {
            try
            {
                jobs.beginRule(rule, gate.monitor());
            }
            catch (OperationCanceledException e)
            {
                gate.giveUp();
                return;
            }
            body.run();
        }
        finally
        {
            // Also after a failed beginRule: the job manager requires the matching endRule.
            jobs.endRule(rule);
        }
    }

    private static void holdInUiJob(String name, ISchedulingRule rule, WriteStartGate gate, Runnable body)
    {
        // A UIJob acquires its rule before it queues work on SWT, and the UI thread runs that work under the rule.
        Job job = UIJob.create(name, (ICoreRunnable)monitor -> {
            if (!monitor.isCanceled())
            {
                body.run();
            }
        });
        job.setRule(rule);
        job.setSystem(true);
        try
        {
            McpJobs.schedule(job);
        }
        catch (RuntimeException e)
        {
            gate.giveUp();
            throw e;
        }
        await(job, gate);
    }

    /**
     * Waits for the job until it ends or the gate closes before the work entered: then the job is cancelled -
     * waiting for its rule, or already queued on SWT - and the gate keeps a late run from starting. Work that entered
     * is waited for to its actual result.
     */
    public static IStatus await(Job job, WriteStartGate gate)
    {
        IProgressMonitor expiry = gate.monitor();
        boolean interrupted = false;
        try
        {
            for (;;)
            {
                try
                {
                    IStatus result = job.join(POLL_MS, new NullProgressMonitor()) ? joinedResult(job, gate) : null;
                    if (result != null)
                    {
                        return result;
                    }
                }
                catch (InterruptedException e)
                {
                    interrupted = true;
                    if (gate.giveUp())
                    {
                        job.cancel();
                        return Status.CANCEL_STATUS;
                    }
                    // Work already admitted must report its actual result.
                }
                if (expiry.isCanceled())
                {
                    job.cancel();
                    return Status.CANCEL_STATUS;
                }
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** The result of a job whose join returned, a refusal once the gate closed, or {@code null} to keep waiting. */
    private static IStatus joinedResult(Job job, WriteStartGate gate)
    {
        var result = job.getResult();
        if (result != null)
        {
            return result;
        }
        // A suspended job manager can let join return while still holding the job.
        // Do not report a refusal unless we also prevent a later start.
        if (gate.giveUp())
        {
            job.cancel();
            return Status.CANCEL_STATUS;
        }
        return null;
    }

    /** @return the resources a rule covers, for an answer */
    public static String describe(ISchedulingRule rule)
    {
        if (rule instanceof IResource)
        {
            return ((IResource)rule).getFullPath().toString();
        }
        if (rule instanceof MultiRule)
        {
            List<String> parts = new ArrayList<>();
            for (ISchedulingRule child : ((MultiRule)rule).getChildren())
            {
                String part = describe(child);
                if (!parts.contains(part))
                {
                    parts.add(part);
                }
            }
            return String.join(", ", parts); //$NON-NLS-1$
        }
        return String.valueOf(rule);
    }
}
