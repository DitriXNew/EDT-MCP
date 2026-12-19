/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.debug.core.ILaunch;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.YaxunitJobCancellation;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.CallState;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Owns submission keys, job attachment and handoff to the launch worker. */
final class YaxunitJobSubmission
{
    /**
     * Submission identities map to running registry jobs. This closes the short window before the
     * launch context has been resolved and the final {@link YaxunitRunKey#buildRunKey} is available: an immediate
     * repeat with the same request attaches to the first job instead of starting another resolver.
     */
    private static final Map<String, String> SUBMISSION_JOBS = new ConcurrentHashMap<>();

    /**
     * Final run keys map to running registry jobs. Completed entries are never reused: their result
     * remains fetchable by job id in {@link BackgroundJobs}, while a new argument-based call starts a
     * fresh run. This keeps the run key in its real role as an in-flight duplicate guard.
     */
    private static final Map<String, String> RUN_JOBS = new ConcurrentHashMap<>();

    /** Serialises lookup + admission in both job indexes. */
    private static final Object RUN_JOBS_LOCK = new Object();

    /**
     * The public timeout is a per-call wait, not the lifetime of the YAXUnit run. Once EDT has
     * accepted preparation or launch, only that work can say when it is finished.
     */
    private static final long BACKGROUND_JOB_TIMEOUT_MS = Long.MAX_VALUE;

    final BackgroundJobs jobs;

    /**
     * Starts one registry-owned run, or attaches this call to the job already executing the same
     * submission. The caller waits only for its clamped transport-safe window; the job continues
     * until it has collected the launch result.
     */
    String startOrAttach(RunRequest request)
    {
        YaxunitJobCancellation cancellation =
            new YaxunitJobCancellation(YaxunitLaunchRegistry::evict);
        return startOrAttachJob(YaxunitRunKey.buildSubmissionKey(request), request.timeout,
            cancellation, (jobId, progress) ->
                runJobToCompletion(request, jobId, progress, cancellation));
    }

    /** Package-private seam over the production admission + synchronous-wait path. */
    String startOrAttachJob(String submissionKey, int waitSeconds, NamedJobWork work)
    {
        return startOrAttachJob(submissionKey, waitSeconds, null, work);
    }

    private String startOrAttachJob(String submissionKey, int waitSeconds,
        YaxunitJobCancellation cancellation, NamedJobWork work)
    {
        JobSnapshot started;
        boolean startedHere = false;
        try
        {
            synchronized (RUN_JOBS_LOCK)
            {
                purgeTerminalJobMappings();
                started = findRunningJob(SUBMISSION_JOBS.get(submissionKey));
                if (started == null)
                {
                    AtomicReference<String> jobId = new AtomicReference<>();
                    CountDownLatch jobIdReady = new CountDownLatch(1);
                    BackgroundJobs.CancellationCapability capability = cancellation != null
                        ? cancellation.capability() : null;
                    started = jobs.start(RunYaxunitTestsTool.NAME, BACKGROUND_JOB_TIMEOUT_MS,
                        "Accepted the YAXUnit request.", capability, progress -> { //$NON-NLS-1$
                            jobIdReady.await();
                            return work.run(jobId.get(), progress);
                        });
                    SUBMISSION_JOBS.put(submissionKey, started.getId());
                    startedHere = true;
                    jobId.set(started.getId());
                    jobIdReady.countDown();
                }
            }
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error("Could not start " + RunYaxunitTestsTool.NAME //$NON-NLS-1$
                + " because the background-job " //$NON-NLS-1$
                + "registry is full or stopping: " + e.getMessage() + ". Poll existing jobs with " //$NON-NLS-1$ //$NON-NLS-2$
                + "get_job_status and retry, or restart EDT if the bundle is stopping.").toJson(); //$NON-NLS-1$
        }

        // A call attached to an equivalent run must not cancel that run's job when it is cancelled.
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds, startedHere);
        if (latest == null)
        {
            return ToolResult.error("The YAXUnit background job '" + started.getId() //$NON-NLS-1$
                + "' expired before this call could poll it. Start " + RunYaxunitTestsTool.NAME + " again to " //$NON-NLS-1$ //$NON-NLS-2$
                + "create a new job.").toJson(); //$NON-NLS-1$
        }
        return YaxunitJobResult.renderStartResult(latest);
    }

    @FunctionalInterface
    interface NamedJobWork
    {
        Object run(String jobId, ProgressReporter progress) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    /** Runs the whole resolve -> prepare -> launch -> report pipeline inside one registry job. */
    private String runJobToCompletion(RunRequest request, String jobId,
        ProgressReporter progress, YaxunitJobCancellation cancellation)
    {
        CallState state = new CallState(progress);
        JobExecution execution = new JobExecution(jobId, progress, cancellation);
        InfobaseAuthDialogSuppressor.markActivityStart();
        try
        {
            while (true) // NOSONAR prep returns a bounded internal wait; the owning job keeps waiting
            {
                String result = YaxunitRun.runTests(request, state, Long.MAX_VALUE, execution);
                if (!YaxunitJobResult.isPendingResult(result))
                {
                    return result;
                }
                if (Thread.currentThread().isInterrupted())
                {
                    return ToolResult.error("The YAXUnit background job was interrupted while " //$NON-NLS-1$
                        + "waiting for pre-launch preparation. That preparation may already be " //$NON-NLS-1$
                        + "running separately in EDT; inspect EDT before starting " //$NON-NLS-1$
                        + "run_yaxunit_tests again.").toJson(); //$NON-NLS-1$
                }
                progress.add("Still working (phase: " + state.label() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
        }
    }

    /** Drops only unclaimed terminal/evicted mappings; retained results stay in the registry. */
    private void purgeTerminalJobMappings()
    {
        SUBMISSION_JOBS.entrySet().removeIf(entry -> findRunningJob(entry.getValue()) == null);
        RUN_JOBS.entrySet().removeIf(entry -> findRunningJob(entry.getValue()) == null);
    }

    JobSnapshot findRunningJob(String jobId)
    {
        if (jobId == null)
        {
            return null;
        }
        JobSnapshot snapshot = jobs.get(jobId);
        return snapshot != null && snapshot.isClaimed() ? snapshot : null;
    }

    /** Mirrors an equivalent live job instead of launching the same run a second time. */
    String awaitExistingRun(String existingJobId, ProgressReporter progress)
    {
        progress.add("Attached to existing YAXUnit job " + existingJobId + "."); //$NON-NLS-1$ //$NON-NLS-2$
        while (true) // NOSONAR the referenced registry job supplies the terminal condition
        {
            JobSnapshot existing = jobs.await(existingJobId, 1_000L);
            if (Thread.currentThread().isInterrupted())
            {
                return ToolResult.error("This attachment was cancelled. The YAXUnit run it was " //$NON-NLS-1$
                    + "mirroring is a separate background job '" + existingJobId //$NON-NLS-1$
                    + "' that keeps running. Poll it with get_job_status using jobId '" //$NON-NLS-1$
                    + existingJobId + "'.").toJson(); //$NON-NLS-1$
            }
            if (existing == null)
            {
                return ToolResult.error("The equivalent YAXUnit job '" + existingJobId //$NON-NLS-1$
                    + "' expired while this job was attached. Start run_yaxunit_tests again.") //$NON-NLS-1$
                    .toJson();
            }
            if (existing.getStatus() == BackgroundJobs.Status.DONE)
            {
                return YaxunitJobResult.renderStoredResult(existing.getResult());
            }
            if (existing.getStatus() == BackgroundJobs.Status.FAILED)
            {
                return ToolResult.error("Equivalent YAXUnit job '" + existingJobId //$NON-NLS-1$
                    + "' failed: " + existing.getErrorMessage() //$NON-NLS-1$
                    + ". Inspect it with get_job_status and fix the reported cause before retrying.") //$NON-NLS-1$
                    .toJson();
            }
            if (existing.getStatus() == BackgroundJobs.Status.CANCELLED)
            {
                if (existing.getResult() != null)
                {
                    // A committed destructive stop stores the owner's honest partial outcome on
                    // the cancelled job. An attached caller must receive that same result instead
                    // of being told the launch never happened.
                    return YaxunitJobResult.renderStoredResult(existing.getResult());
                }
                return ToolResult.error("Equivalent YAXUnit job '" + existingJobId //$NON-NLS-1$
                    + "' was cancelled before launch. Start run_yaxunit_tests again if the tests " //$NON-NLS-1$
                    + "still need to run.").toJson(); //$NON-NLS-1$
            }
        }
    }

    /** Job-local access to the registry identity and commit handshake. */
    final class JobExecution
    {
        final String jobId;
        final ProgressReporter progress;
        final YaxunitJobCancellation cancellation;

        JobExecution(String jobId, ProgressReporter progress,
            YaxunitJobCancellation cancellation)
        {
            this.jobId = jobId;
            this.progress = progress;
            this.cancellation = cancellation;
        }

        String awaitExisting(String existingJobId)
        {
            return awaitExistingRun(existingJobId, progress);
        }

        String claimOrExisting(String runKey)
        {
            return claimRunKey(runKey, jobId);
        }

        /**
         * Claims the final run key for this job, or returns the running job that claimed it first.
         */
        private String claimRunKey(String runKey, String jobId)
        {
            synchronized (RUN_JOBS_LOCK)
            {
                purgeTerminalJobMappings();
                JobSnapshot existing = findRunningJob(RUN_JOBS.get(runKey));
                if (existing != null && !existing.getId().equals(jobId))
                {
                    return existing.getId();
                }
                RUN_JOBS.put(runKey, jobId);
                return null;
            }
        }

        boolean tryCommit()
        {
            return progress.tryCommit();
        }

        void trackLaunch(ILaunch launch, Path reportDir)
        {
            if (cancellation != null)
            {
                cancellation.track(launch, reportDir);
            }
        }
    }

    YaxunitJobSubmission(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }
}
