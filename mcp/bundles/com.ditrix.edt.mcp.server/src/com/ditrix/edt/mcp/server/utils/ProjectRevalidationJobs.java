// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobWork;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/** Atomic per-project admission shared with export, including retained platform-job lifetimes. */
public final class ProjectRevalidationJobs
{
    private static ProjectRevalidationJobs shared;
    private static final long DEFAULT_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(30);
    private final BackgroundJobs jobs;
    private final BackgroundJobAdmission admission;

    /** Uses a 30-minute budget; edt.mcp.revalidation.timeoutMs can set another positive millisecond limit. */
    public ProjectRevalidationJobs(BackgroundJobs jobs)
    {
        this(jobs, Long.getLong("edt.mcp.revalidation.timeoutMs", DEFAULT_TIMEOUT_MS)); //$NON-NLS-1$
    }

    /** Total owner budget, including queue time; committed work must observe remainingMillis itself. */
    public ProjectRevalidationJobs(BackgroundJobs jobs, long timeoutMs)
    {
        this.jobs = jobs;
        long budgetMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
        String budget = budgetMs + " ms (including queue and project resolution)"; //$NON-NLS-1$
        TimeoutMessages messages = new TimeoutMessages(
            String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "revalidate_objects", //$NON-NLS-1$
                "the revalidation owner budget of " + budget + " expired before refresh") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
                + " Check list_projects and EDT responsiveness before retrying revalidate_objects.", //$NON-NLS-1$
            "The revalidation owner budget of " + budget //$NON-NLS-1$
                + " expired after commit to EDT handoff; poll get_job_status for the owner's result."); //$NON-NLS-1$
        this.admission = new BackgroundJobAdmission(jobs, "revalidate_objects", //$NON-NLS-1$
            "Accepted revalidation. Cancellation can prevent EDT handoff; after handoff, " //$NON-NLS-1$
                + "shared validation is left to finish. No model edits are rolled back.", budgetMs, messages); //$NON-NLS-1$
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
    public Submission start(String projectName, JobWork work)
    {
        BackgroundJobAdmission.Submission submitted = admission.startProject(projectName, null, work);
        return new Submission(submitted.job(), submitted.admitted());
    }

    public JobSnapshot await(String jobId, int waitSeconds)
    {
        return admission.await(jobId, waitSeconds);
    }

    /** Cooperative platform cancellation follows the submission budget, never a fresh per-step timeout. */
    public static IProgressMonitor deadlineMonitor(ProgressReporter progress)
    {
        return BackgroundJobAdmission.deadlineMonitor(progress);
    }

    public record Submission(JobSnapshot job, boolean admitted) { }
}
