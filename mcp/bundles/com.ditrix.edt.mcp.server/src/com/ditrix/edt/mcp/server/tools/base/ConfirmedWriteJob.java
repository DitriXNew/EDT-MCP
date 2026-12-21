// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;


/**
 * Runs a confirmed write that is not an {@link AbstractMetadataWriteTool} as a job holding its project (#1080):
 * {@code rename_metadata_object} and {@code delete_project}. A job that ends within {@code waitSeconds} answers the
 * tool's own text unchanged, otherwise the tool's pending answer names the {@code jobId}. {@link Steps#commit} is the
 * one point of no return: {@code cancel_job} and the job budget win only before it.
 */
public final class ConfirmedWriteJob
{
    private ConfirmedWriteJob()
    {
    }

    /** The write, run on a job worker; answers the tool's text or error JSON. */
    @FunctionalInterface
    public interface Work
    {
        String run(Steps steps);
    }

    /**
     * What one call says about its job.
     *
     * @param tool the owning tool
     * @param projectName the project the job holds until its EDT work ends
     * @param accepted the first progress line
     * @param budgetMs the job budget, queue time included; it ends the job only before the commit
     * @param cancelled the error JSON of a job that a cancellation stopped before the commit
     * @param inspect what to check when the outcome is unknown, a full sentence
     */
    public record Call(String tool, String projectName, String accepted, long budgetMs, String cancelled,
        String inspect)
    {
    }

    /** The running work's handle on its job. */
    public static final class Steps
    {
        private final ProgressReporter progress;
        private volatile boolean committed;

        Steps(ProgressReporter progress)
        {
            this.progress = progress;
        }

        /**
         * Asked right before the change starts, in one step with {@code cancel_job} and the job budget.
         *
         * @param state the progress line once the change may start
         * @return {@code false} when one of them won: nothing may be changed
         */
        public boolean commit(String state)
        {
            if (!progress.tryCommit())
            {
                return false;
            }
            committed = true;
            progress.add(state);
            return true;
        }

        /** Records what runs now. */
        public void reached(String state)
        {
            progress.add(state);
        }

        /** @return whether a cancellation was accepted before the commit */
        public boolean cancelled()
        {
            return progress.isCancellationRequested();
        }

        /** Keeps the project held until the returned callback runs: for EDT work that outlives a bounded wait. */
        public Runnable retainSlot()
        {
            return progress.retainSlot();
        }
    }

    /**
     * The refusal of a call whose project another job holds, or {@code null}: asked before a consent prompt, so
     * nobody confirms a write that cannot start.
     */
    public static String heldRefusalOrNull(BackgroundJobs jobs, String tool, String projectName)
    {
        JobSnapshot holder = BackgroundJobAdmission.activeProjectJob(jobs, projectName);
        return holder == null ? null : held(tool, projectName, holder);
    }

    /**
     * Starts the write as a project job and waits up to {@code waitSeconds}; never on the UI thread, which the job
     * needs.
     *
     * @param pending renders the running job
     * @return the tool's answer, the pending answer, or a refusal
     */
    public static String run(BackgroundJobs jobs, Call call, int waitSeconds, Work work,
        Function<JobSnapshot, String> pending)
    {
        BackgroundJobAdmission admission = new BackgroundJobAdmission(jobs, call.tool(), call.accepted(),
            call.budgetMs(), timeoutMessages(call));
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.startProject(call.projectName(), null,
                progress -> runWork(call, work, new Steps(progress)));
        }
        catch (RejectedExecutionException e)
        {
            return notStarted(call, PlatformFailures.describe(e));
        }
        if (!submission.admitted())
        {
            return held(call.tool(), call.projectName(), submission.job());
        }
        String jobId = submission.job().getId();
        jobs.uncommittedCancellationAnswer(jobId, call.cancelled());
        return answer(call, jobId, admission.await(jobId, ProjectLifecycle.onUiThread() ? 0 : waitSeconds), pending);
    }

    private static String answer(Call call, String jobId, JobSnapshot latest, Function<JobSnapshot, String> pending)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(call.tool() + " job " + jobId //$NON-NLS-1$
                + " is no longer available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + call.inspect()) //$NON-NLS-1$ //$NON-NLS-2$
                .put(BackgroundJobPolling.KEY_JOB_ID, jobId).toJson();
        }
        return switch (latest.getStatus())
        {
            case DONE -> (String)latest.getResult();
            case FAILED -> ToolResult.isErrorPayload(latest.getErrorMessage()) ? latest.getErrorMessage()
                : BackgroundJobPolling.failedAnswer(latest);
            case CANCELLED -> call.cancelled();
            case RUNNING -> pending.apply(latest);
        };
    }

    /** An error answer fails the job with its own marker; whatever escapes after the commit has an unknown outcome. */
    private static Object runWork(Call call, Work work, Steps steps) throws MarkedFailure
    {
        String answer;
        try
        {
            answer = work.run(steps);
        }
        catch (RuntimeException | Error e) // NOSONAR a write that started must answer with its outcome, whatever ended it
        {
            if (!steps.committed)
            {
                if (e instanceof VirtualMachineError)
                {
                    throw e;
                }
                throw new MarkedFailure(notStarted(call, PlatformFailures.describe(e)), null);
            }
            Log.error(call.tool() + " job failed after the change started", e); //$NON-NLS-1$
            throw unknownOutcome(call, "failed after the change started: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }
        if (answer == null)
        {
            if (steps.committed)
            {
                throw unknownOutcome(call, "ended without an answer after the change started"); //$NON-NLS-1$
            }
            throw new MarkedFailure(notStarted(call, "its work ended without an answer"), null); //$NON-NLS-1$
        }
        if (ToolResult.isErrorPayload(answer))
        {
            throw new MarkedFailure(answer, MutationMarkers.markerOf(answer));
        }
        return answer;
    }

    private static MarkedFailure unknownOutcome(Call call, String why)
    {
        return new MarkedFailure(ToolResult.errorWithUnknownMutationOutcome(call.tool() + " " + why + ". " //$NON-NLS-1$ //$NON-NLS-2$
            + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + call.inspect()).toJson(), //$NON-NLS-1$
            ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
    }

    private static String held(String tool, String projectName, JobSnapshot holder)
    {
        return MetadataWriteJobs.busy(tool, "project '" + projectName + "' is held by another job", holder); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String notStarted(Call call, String why)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, call.tool(), why) + " " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
    }

    private static TimeoutMessages timeoutMessages(Call call)
    {
        String budget = "the job budget of " + call.budgetMs() / 1000L + " s"; //$NON-NLS-1$ //$NON-NLS-2$
        return new TimeoutMessages(notStarted(call, budget + " ran out before the change could start"), //$NON-NLS-1$
            budget + " ran out after the change started; the job reports its outcome when it ends. " //$NON-NLS-1$
                + "Poll get_job_status; do not repeat the call."); //$NON-NLS-1$
    }
}
