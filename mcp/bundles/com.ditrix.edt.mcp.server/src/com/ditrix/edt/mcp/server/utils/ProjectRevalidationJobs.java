// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobWork;

/** Atomic per-project admission, held until the owner worker has actually returned. */
public final class ProjectRevalidationJobs
{
    private static ProjectRevalidationJobs shared;
    private static final long DEFAULT_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(30);
    private final BackgroundJobs jobs;
    private final long timeoutMs;
    private final Map<String, String> running = new HashMap<>();

    /** Uses a 30-minute budget; edt.mcp.revalidation.timeoutMs can set another positive millisecond limit. */
    public ProjectRevalidationJobs(BackgroundJobs jobs)
    {
        this(jobs, Long.getLong("edt.mcp.revalidation.timeoutMs", DEFAULT_TIMEOUT_MS)); //$NON-NLS-1$
    }

    /** Total owner budget, including queue time; committed work must observe remainingMillis itself. */
    public ProjectRevalidationJobs(BackgroundJobs jobs, long timeoutMs)
    {
        this.jobs = jobs;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
    }

    public static synchronized ProjectRevalidationJobs shared()
    {
        BackgroundJobs registry = BackgroundJobs.shared();
        if (shared == null || shared.jobs != registry)
        {
            shared = new ProjectRevalidationJobs(registry);
        }
        return shared;
    }

    /** A duplicate gets the existing identity; full and targeted work share the same key. */
    public synchronized Submission start(String projectName, JobWork work)
    {
        JobSnapshot existing = null;
        for (Iterator<Map.Entry<String, String>> entries = running.entrySet().iterator(); entries.hasNext();)
        {
            Map.Entry<String, String> entry = entries.next();
            JobSnapshot job = jobs.get(entry.getValue());
            if (job == null || (!job.isClaimed() && !job.isSlotHeld()))
            {
                entries.remove();
            }
            else if (entry.getKey().equals(projectName))
            {
                // Use this admission decision's snapshot: release/eviction may follow this read.
                existing = job;
            }
        }
        if (existing != null)
        {
            return new Submission(existing, false);
        }
        JobSnapshot started = jobs.start("revalidate_objects", timeoutMs, //$NON-NLS-1$
            "Accepted revalidation. Cancellation can prevent EDT handoff; after handoff, " //$NON-NLS-1$
                + "shared validation is left to finish. No model edits are rolled back.", work); //$NON-NLS-1$
        running.put(projectName, started.getId());
        return new Submission(started, true);
    }

    public JobSnapshot await(String jobId, int waitSeconds)
    {
        return BackgroundJobPolling.await(jobs, jobId, waitSeconds);
    }

    public record Submission(JobSnapshot job, boolean admitted) { }
}
