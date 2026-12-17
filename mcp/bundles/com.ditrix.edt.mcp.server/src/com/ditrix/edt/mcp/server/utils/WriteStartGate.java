// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Bounds a workspace write's wait for its scheduling rule (#1341). {@link #monitor()} cancels the rule wait once
 * the gate has expired, and {@link #enter()}, called under the rule right before the mutation, decides ONCE whether
 * the write may start. Expiry and entry have exactly one winner: a gate that refused never admits later, so a write
 * answered "nothing was written" cannot land afterwards, and a write that entered reports its real outcome.
 */
public final class WriteStartGate
{
    /** At most this many rule holders are named in a refusal. */
    private static final int MAX_HOLDERS = 5;

    private final BooleanSupplier expired;
    private final BooleanSupplier commit;
    private final long budgetMs;
    private boolean entered;
    private boolean refused;

    private WriteStartGate(BooleanSupplier expired, BooleanSupplier commit, long budgetMs)
    {
        this.expired = expired;
        this.commit = commit;
        this.budgetMs = budgetMs;
    }

    /**
     * @param expired whether the wait is over; once true the gate never admits
     * @param commit the final admission, asked once while the gate is still live (a job's commit handshake)
     * @param budgetMs the wait the gate allows, for the refusal
     * @return the gate
     */
    public static WriteStartGate of(BooleanSupplier expired, BooleanSupplier commit, long budgetMs)
    {
        return new WriteStartGate(expired, commit, budgetMs);
    }

    /** A gate that expires {@code budgetMs} from now. */
    public static WriteStartGate within(long budgetMs)
    {
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(budgetMs);
        return of(() -> deadline.remainingMs() == 0L, deadline::admit, budgetMs);
    }

    /**
     * A gate of a background job: it expires on {@code cancel_job} or with {@code reserveMs} of the job's budget left
     * (time to answer before the registry's own deadline), and the job's commit handshake admits the write.
     *
     * @param progress the job's reporter
     * @param budgetMs the job's total budget
     * @param reserveMs the part of the budget kept for the answer
     * @return the gate
     */
    public static WriteStartGate forJob(BackgroundJobs.ProgressReporter progress, long budgetMs, long reserveMs)
    {
        return of(() -> progress.isCancellationRequested() || progress.remainingMillis() <= reserveMs,
            progress::tryCommit, budgetMs - reserveMs);
    }

    /** The monitor for the rule wait: cancelled once the gate has closed, or the thread is interrupted. */
    public IProgressMonitor monitor()
    {
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                if (!super.isCanceled() && closed())
                {
                    setCanceled(true);
                }
                return super.isCanceled();
            }
        };
    }

    /**
     * Admits the write. Call it under the rule, right before the mutation.
     *
     * @return {@code true} when the write may start; {@code false} when the gate expired first (then it never will)
     */
    public synchronized boolean enter()
    {
        if (entered)
        {
            return true;
        }
        if (closed() || !commit.getAsBoolean())
        {
            refused = true;
            return false;
        }
        entered = true;
        return true;
    }

    /** @return whether {@link #enter()} admitted the write */
    public synchronized boolean entered()
    {
        return entered;
    }

    /**
     * Closes the gate unless the write has already entered: the caller stops waiting (interrupted, or its job left
     * the scheduler without a result) and the write must not start later.
     *
     * @return {@code true} when the write had not entered and now never will
     */
    public synchronized boolean giveUp()
    {
        if (!entered)
        {
            refused = true;
        }
        return !entered;
    }

    /** @return whether the gate refused because its deadline passed (not an interrupt or a give-up) */
    public synchronized boolean expiredBeforeEntry()
    {
        return refused && !entered && expired.getAsBoolean();
    }

    private synchronized boolean closed()
    {
        if (!entered && !refused && (expired.getAsBoolean() || Thread.currentThread().isInterrupted()))
        {
            refused = true;
        }
        return refused;
    }

    /**
     * The answer to a write the gate kept from starting: nothing ran, retrying is safe, and who holds the rule.
     *
     * @param tool the tool name
     * @param what what waited, e.g. the module path
     * @param rule the rule the write waited for
     * @return the error JSON
     */
    public String refusal(String tool, String what, ISchedulingRule rule)
    {
        List<String> holders = holders(rule, runningJobs());
        ToolResult result = ToolResult.error(refusalMessage(tool, what, holders));
        result.put("reason", "workspaceBusy"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!holders.isEmpty())
        {
            result.put("busyWith", holders); //$NON-NLS-1$
        }
        return result.toJson();
    }

    /** {@link #refusal} as a sentence, for a caller that reports it through an exception. */
    public String refusalMessage(String tool, String what, ISchedulingRule rule)
    {
        return refusalMessage(tool, what, holders(rule, runningJobs()));
    }

    private String refusalMessage(String tool, String what, List<String> holders)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, tool, lockNotFree(what, holders))
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE + " Repeat the call once EDT has finished."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Why the wait ended, without the refusal's "nothing ran": for a step that is not the call's mutation. */
    public String lockNotFree(String what, ISchedulingRule rule)
    {
        return lockNotFree(what, holders(rule, runningJobs()));
    }

    private String lockNotFree(String what, List<String> holders)
    {
        String held = holders.isEmpty() ? "the operation holding it is not known" //$NON-NLS-1$
            : "EDT is busy with: " + String.join(", ", holders); //$NON-NLS-1$ //$NON-NLS-2$
        return "the workspace lock on " + what + " was not free within " + Math.max(1L, budgetMs / 1000L) + " s; " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + held;
    }

    /**
     * The running jobs whose rule conflicts with {@code rule}, by name, excluding the calling thread's own.
     * Package-visible for tests.
     */
    static List<String> holders(ISchedulingRule rule, Job[] jobs)
    {
        List<String> names = new ArrayList<>();
        if (rule == null || jobs == null)
        {
            return names;
        }
        for (Job job : jobs)
        {
            ISchedulingRule held = job.getRule();
            Thread thread = job.getThread();
            if (job.getState() != Job.RUNNING || held == null || thread == Thread.currentThread()
                || !(held.isConflicting(rule) || rule.isConflicting(held)))
            {
                continue;
            }
            String name = job.getName();
            if (thread != null)
            {
                name += " (thread " + thread.getName() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!names.contains(name) && names.size() < MAX_HOLDERS)
            {
                names.add(name);
            }
        }
        return names;
    }

    private static Job[] runningJobs()
    {
        try
        {
            return Job.getJobManager().find(null);
        }
        catch (RuntimeException e)
        {
            return new Job[0];
        }
    }
}
