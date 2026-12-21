// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner.Env;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/** Admits a project job and publishes its answer to polling and cancellation callers. */
final class MetadataBatchJob
{
    private MetadataBatchJob()
    {
    }

    private static final long DEFAULT_BUDGET_MS = 30L * 60_000L;

    static String submit(Env env, Map<String, String> params, MetadataChangeBatch batch, boolean preview,
        String hash, int readySeconds, int waitSeconds)
    {
        String projectName = batch.projectName();
        long readyMs = readySeconds * 1000L;
        long budgetMs = readyMs + Long.getLong(MetadataBatchRunner.BUDGET_PROPERTY, DEFAULT_BUDGET_MS);
        String accepted = MetadataBatchRunner.NAME + " accepted: " + batch.steps().size() + " step(s) on project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
            + "' (" + (preview ? "preview" : "write") + ")."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String beforeCommit = MetadataBatchAnswers.stopped(batch, "notReady", "The batch job ran out of its budget before the first " //$NON-NLS-1$ //$NON-NLS-2$
            + "write. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE); //$NON-NLS-1$
        TimeoutMessages messages = new TimeoutMessages(beforeCommit, "The batch job ran out of its budget after the " //$NON-NLS-1$
            + "first write; it stops before the next step and reports what was done. Poll get_job_status."); //$NON-NLS-1$
        BackgroundJobAdmission admission = new BackgroundJobAdmission(env.jobs(), MetadataBatchRunner.NAME, accepted, budgetMs, messages);
        AtomicBoolean stop = new AtomicBoolean();
        AtomicBoolean committed = new AtomicBoolean();
        AtomicReference<String> finalAnswer = new AtomicReference<>();
        try
        {
            MetadataWriteJobs.Capped capped = MetadataWriteJobs.startCapped(env.jobs(), MetadataBatchRunner.NAME,
                () -> admission.startProject(projectName, null, MetadataBatchRunner.stopCapability(stop, finalAnswer),
                    progress -> run(env, params, batch, preview, hash,
                        new MetadataBatchSteps.JobRun(readyMs, progress, committed, stop), finalAnswer)));
            if (capped.limitHolder() != null)
            {
                return MetadataWriteJobs.limitRefusal(MetadataBatchRunner.NAME, capped.limitHolder());
            }
            BackgroundJobAdmission.Submission submission = capped.submission();
            if (!submission.admitted())
            {
                return MetadataWriteJobs.busy(MetadataBatchRunner.NAME, "project '" + projectName + "' is held by another job", //$NON-NLS-1$ //$NON-NLS-2$
                    submission.job());
            }
            String jobId = submission.job().getId();
            JobSnapshot latest = admission.await(jobId, waitSeconds);
            if (latest == null)
            {
                return ToolResult.errorWithUnknownMutationOutcome(MetadataBatchRunner.NAME + " job " + jobId + " is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                    + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the targets before retrying.") //$NON-NLS-1$
                    .put(MetadataBatchRunner.KEY_JOB_ID, jobId).toJson();
            }
            return MetadataBatchRunner.answer(latest, committed.get());
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, MetadataBatchRunner.NAME,
                PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
    }

    private static Object run(Env env, Map<String, String> params, MetadataChangeBatch batch, boolean preview,
        String hash, MetadataBatchSteps.JobRun job, AtomicReference<String> finalAnswer)
        throws BackgroundJobs.MarkedFailure
    {
        BackgroundJobs.ProgressReporter progress = job.progress();
        try
        {
            String answer = MetadataBatchRunner.withJobId(MetadataBatchExecution.work(env, batch, preview, hash,
                params.get(MetadataBatchRunner.KEY_EXPECTED_HASH), job), progress.jobId());
            // A batch stopped by cancel_job ends cancelled: this hands it the same final answer. Set first, so a
            // cancel landing right after this point already reads it in the stop handler.
            finalAnswer.set(answer);
            progress.cancellationResult(answer);
            return answer;
        }
        catch (RuntimeException | Error e) // NOSONAR rethrows VirtualMachineError; any other failure becomes the answer, before or after the first write
        {
            if (e instanceof VirtualMachineError)
            {
                throw (VirtualMachineError)e;
            }
            if (!job.committed().get())
            {
                throw new BackgroundJobs.MarkedFailure(ToolResult.error(MetadataBatchRunner.NAME + " failed before the first write: " //$NON-NLS-1$
                    + PlatformFailures.describe(e) + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), null); //$NON-NLS-1$
            }
            Log.error(MetadataBatchRunner.NAME + " job failed after the first write", e); //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(ToolResult.errorWithUnknownMutationOutcome(MetadataBatchRunner.NAME
                + " failed after a write was handed to EDT: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the targets before retrying.").toJson(), //$NON-NLS-1$
                ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
        }
    }
}
