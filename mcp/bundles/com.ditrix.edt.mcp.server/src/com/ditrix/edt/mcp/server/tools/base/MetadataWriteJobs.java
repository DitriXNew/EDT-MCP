// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/**
 * The background-job mode of a metadata writer (#582): a call that asks to wait for the project to become ready
 * ({@code waitForReadySeconds} > 0) runs the SAME gated pipeline in a job instead of on the HTTP call.
 * <p>
 * Request validation runs first, on the calling thread, and an invalid request starts nothing. Admission is per
 * project and shared with every other project job (export, external-object build): a second call while one runs gets
 * the running {@code jobId} and starts nothing. The caller then waits up to {@code waitSeconds}: a job that ended in
 * time answers inline with exactly the synchronous answer, otherwise the pending JSON with the {@code jobId}, whose
 * {@code get_job_status} result is that same answer later. The worker waits for readiness (cancellable), then runs
 * the writer's gates and pre-flight; a writing call commits ({@code tryCommit}) immediately before the UI hand-off, a
 * preview never commits. Every answer of the pipeline - refusals, the readiness-deadline refusal and an
 * outcome-unknown confirm included - is the job's DONE result; FAILED is only a job-level failure.
 */
final class MetadataWriteJobs
{
    /** Output key: the background job's id. */
    static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Output key: the background job's status on the pending branch. */
    static final String KEY_STATUS = "status"; //$NON-NLS-1$

    private MetadataWriteJobs()
    {
    }

    static String submit(AbstractMetadataWriteTool tool, Map<String, String> params)
    {
        String validationError = tool.validateRequest(params);
        if (validationError != null)
        {
            return tool.finishAnswer(params, validationError);
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WriteReadinessWait.KEY_WAIT_SECONDS,
            WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return tool.finishAnswer(params, BackgroundJobPolling.waitSecondsError(WriteReadinessWait.KEY_WAIT_SECONDS,
                params.get(WriteReadinessWait.KEY_WAIT_SECONDS), WriteReadinessWait.DEFAULT_WAIT_SECONDS,
                WriteReadinessWait.MAX_WAIT_SECONDS));
        }
        String name = tool.getName();
        String projectName = params.get(McpKeys.PROJECT_NAME);
        boolean mutating = tool.mutatingCall(params);
        long budgetMs = tool.jobBudgetMs(params);
        long readyWaitMs = tool.waitForReadyMs(params);
        BackgroundJobs jobs = tool.backgroundJobs();
        String accepted = name + " accepted: waiting for project '" + projectName //$NON-NLS-1$
            + "' to become ready, then " + (mutating ? "the write" : "the preview") + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        BackgroundJobAdmission admission = new BackgroundJobAdmission(jobs, name, accepted, budgetMs,
            timeoutMessages(name, budgetMs));
        try
        {
            BackgroundJobAdmission.Submission submission = admission.startProject(projectName, null,
                progress -> run(tool, params, readyWaitMs, mutating, progress));
            if (!submission.admitted())
            {
                return tool.finishAnswer(params, ToolResult.error("Project '" + projectName //$NON-NLS-1$
                    + "' is owned by an active project job (" + submission.job().getOwningTool() //$NON-NLS-1$
                    + "). Poll get_job_status with this jobId; no second job was started.") //$NON-NLS-1$
                    .put(KEY_JOB_ID, submission.job().getId())
                    .put(KEY_STATUS, submission.job().getStatus().value()).toJson());
            }
            String jobId = submission.job().getId();
            JobSnapshot latest = admission.await(jobId, waitSeconds.intValue());
            if (latest == null)
            {
                return tool.finishAnswer(params, ToolResult.errorWithUnknownMutationOutcome(name
                    + " job " + jobId + " is no longer available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL //$NON-NLS-1$ //$NON-NLS-2$
                    + " Inspect the target before retrying.").put(KEY_JOB_ID, jobId).toJson()); //$NON-NLS-1$
            }
            return answer(tool, params, latest);
        }
        catch (RejectedExecutionException e)
        {
            return tool.finishAnswer(params, ToolResult.error(String.format(Locale.ROOT,
                McpConstants.EDT_DID_NOT_START, name, PlatformFailures.describe(e)) + " " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson());
        }
    }

    /**
     * The answer for a job snapshot: the job's own result when DONE (the synchronous answer, byte for byte), the
     * job-level failure or cancellation, or the pending JSON. Package-visible for tests.
     */
    static String answer(AbstractMetadataWriteTool tool, Map<String, String> params, JobSnapshot latest)
    {
        String jobId = latest.getId();
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            String failed = ToolResult.error(latest.getErrorMessage()).put(KEY_JOB_ID, jobId).toJson();
            return tool.finishAnswer(params, latest.getErrorMarker() == null ? failed
                : ToolResult.markErrorWithUnknownMutationOutcome(failed));
        case CANCELLED:
            return tool.finishAnswer(params, ToolResult.error(tool.getName()
                + " job was cancelled before the write. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE) //$NON-NLS-1$
                .put(KEY_JOB_ID, jobId).toJson());
        default:
            // JSON pending branch (update_database / build_external_objects precedent): success means accepted.
            return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, latest.getStatus().value())
                .put(McpKeys.MESSAGE, tool.getName() + " is running as job " + jobId //$NON-NLS-1$
                    + ": accepted, not finished - nothing is reported changed yet. Poll get_job_status with this " //$NON-NLS-1$
                    + "jobId for the final answer; do not repeat the call while it runs. cancel_job stops it " //$NON-NLS-1$
                    + "before the write.") //$NON-NLS-1$
                .toJson();
        }
    }

    /** The worker: the gated pipeline with the readiness wait, the cancel check and the hand-off commit. */
    private static Object run(AbstractMetadataWriteTool tool, Map<String, String> params, long readyWaitMs,
        boolean mutating, BackgroundJobs.ProgressReporter progress) throws BackgroundJobs.MarkedFailure
    {
        AtomicBoolean committed = new AtomicBoolean();
        AbstractMetadataWriteTool.WriteRun run = writeRun(readyWaitMs, mutating, progress, committed);
        try
        {
            return tool.finishAnswer(params, tool.executeGated(params, run));
        }
        catch (RuntimeException e)
        {
            if (committed.get())
            {
                throw new BackgroundJobs.MarkedFailure(tool.getName() + " failed after the write was handed to EDT: " //$NON-NLS-1$
                    + PlatformFailures.describe(e) + ". " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL //$NON-NLS-1$
                    + " Inspect the target before retrying.", ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN); //$NON-NLS-1$
            }
            throw e;
        }
    }

    /**
     * The job's drive of the gated pipeline. Cancelled: a cancellation won, or the job budget ran out. Before the
     * hand-off a writing call commits ({@code tryCommit}, recorded in {@code committed}) and proceeds only when that
     * won; a preview never commits and proceeds unless cancelled. Package-visible for tests.
     */
    static AbstractMetadataWriteTool.WriteRun writeRun(long readyWaitMs, boolean mutating,
        BackgroundJobs.ProgressReporter progress, AtomicBoolean committed)
    {
        BooleanSupplier cancelled = () -> progress.isCancellationRequested() || progress.remainingMillis() <= 0L;
        return new AbstractMetadataWriteTool.WriteRun(readyWaitMs, () -> {
            if (!mutating)
            {
                return !cancelled.getAsBoolean(); // a preview never commits: abandonable throughout
            }
            boolean go = progress.tryCommit();
            committed.set(go);
            if (go)
            {
                progress.add("Project ready; the write was handed to EDT."); //$NON-NLS-1$
            }
            return go;
        }, cancelled);
    }

    private static TimeoutMessages timeoutMessages(String name, long budgetMs)
    {
        String budget = budgetMs / 1000L + " s"; //$NON-NLS-1$
        return new TimeoutMessages(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, name,
            "the job budget of " + budget + " expired before the write") + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE,
            "The job budget of " + budget + " expired after the write was handed to EDT; the job reports its " //$NON-NLS-1$ //$NON-NLS-2$
                + "outcome when the write ends. Poll get_job_status; do not repeat the call."); //$NON-NLS-1$
    }
}
