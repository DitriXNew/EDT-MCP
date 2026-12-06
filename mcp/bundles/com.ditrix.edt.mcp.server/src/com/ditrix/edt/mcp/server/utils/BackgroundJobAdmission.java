// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobWork;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/** Atomic target admission, retained until the owner worker has actually returned. */
public final class BackgroundJobAdmission
{
    private static final Map<String, BackgroundJobAdmission> SHARED = new HashMap<>();
    private final BackgroundJobs jobs;
    private final String owningTool;
    private final String acceptedMessage;
    private final long timeoutMs;
    private final TimeoutMessages messages;
    private final Map<Object, String> running = new HashMap<>();

    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage)
    {
        this(jobs, owningTool, acceptedMessage, Long.MAX_VALUE, null);
    }

    /** The owner supplies its total budget and recovery text; queue time counts against this budget. */
    public BackgroundJobAdmission(BackgroundJobs jobs, String owningTool, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        this.jobs = jobs;
        this.owningTool = owningTool;
        this.acceptedMessage = acceptedMessage;
        this.timeoutMs = timeoutMs;
        this.messages = messages;
    }

    public static synchronized BackgroundJobAdmission shared(String owningTool, String acceptedMessage,
        long timeoutMs, TimeoutMessages messages)
    {
        BackgroundJobs registry = BackgroundJobs.shared();
        BackgroundJobAdmission admission = SHARED.get(owningTool);
        if (admission == null || admission.jobs != registry)
        {
            admission = new BackgroundJobAdmission(registry, owningTool, acceptedMessage, timeoutMs, messages);
            SHARED.put(owningTool, admission);
        }
        return admission;
    }

    /** Uses immutable target keys; a duplicate gets the snapshot observed by this decision. */
    public synchronized Submission start(Object target, JobWork work)
    {
        JobSnapshot existing = null;
        for (Iterator<Map.Entry<Object, String>> entries = running.entrySet().iterator(); entries.hasNext();)
        {
            Map.Entry<Object, String> entry = entries.next();
            JobSnapshot job = jobs.get(entry.getValue());
            if (job == null || (!job.isClaimed() && !job.isSlotHeld()))
            {
                entries.remove();
            }
            else if (entry.getKey().equals(target))
            {
                existing = job;
            }
        }
        if (existing != null)
        {
            return new Submission(existing, false);
        }
        JobSnapshot started = jobs.startWithTimeoutMessages(owningTool, timeoutMs, acceptedMessage, messages, work);
        running.put(target, started.getId());
        return new Submission(started, true);
    }

    public JobSnapshot await(String jobId, int waitSeconds)
    {
        return BackgroundJobPolling.await(jobs, jobId, waitSeconds);
    }

    /** Cooperative cancellation follows the total owner budget, including time spent queued. */
    public static IProgressMonitor deadlineMonitor(ProgressReporter progress)
    {
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                if (progress.remainingMillis() <= 0 || Thread.currentThread().isInterrupted())
                {
                    setCanceled(true);
                }
                return super.isCanceled();
            }
        };
    }

    public record Submission(JobSnapshot job, boolean admitted) { }
}
