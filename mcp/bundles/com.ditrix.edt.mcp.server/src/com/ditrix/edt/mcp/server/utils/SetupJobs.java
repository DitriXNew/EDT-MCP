// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobWork;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/**
 * The job mode of {@code create_project}, {@code create_infobase} and {@code delete_infobase} (#1080): the call's own
 * refusals answer before the job; a job that ends within {@code waitSeconds} answers the tool's own JSON unchanged,
 * otherwise the call answers the running job and {@code get_job_status} delivers that JSON.
 * <p>
 * {@link Steps#commit} is the point of no return: {@code cancel_job} and the job budget win only before it.
 */
public final class SetupJobs
{
    /** The per-call wait parameter. */
    public static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** The default per-call wait, in seconds. */
    public static final int DEFAULT_WAIT_SECONDS = 20;

    /** The largest per-call wait, in seconds. */
    public static final int MAX_WAIT_SECONDS = (int)(ServerTiming.CLIENT_ANSWER_BUDGET_MS / 1000L);

    /** The clause of each tool's description that says it may answer a job. */
    public static final String DESCRIPTION = "Runs in background: an unfinished call returns a jobId - poll " //$NON-NLS-1$
        + "get_job_status, do not call again. "; //$NON-NLS-1$

    /** Output key: {@code running} while the job runs; a finished answer has no such key. */
    public static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** The job budget: it bounds the queue and the checks before the first change. */
    static final long BUDGET_MS = TimeUnit.MINUTES.toMillis(10);

    private SetupJobs()
    {
    }

    /** The job's work, run on a background worker. */
    @FunctionalInterface
    public interface Work
    {
        /**
         * @param steps the job's handshake and progress
         * @return the tool's answer JSON; anything, e.g. {@code null}, when {@link Steps#commit} declined: the job
         *         is settled then
         */
        String run(Steps steps);
    }

    /**
     * What one call says about its job besides the tool's own answer.
     *
     * @param tool the owning tool
     * @param operation the operation as a noun phrase, e.g. {@code the creation of project 'X'}
     * @param whatToCheck the sentence that names where the outcome shows
     * @param identity the call's identifying fields, put on the running answer
     */
    public record Call(String tool, String operation, String whatToCheck, Map<String, Object> identity)
    {
    }

    /** The job's handle on its registry record: the commit handshake and the stage it has reached. */
    public static final class Steps
    {
        private final ProgressReporter progress;

        private volatile boolean committed;

        Steps(ProgressReporter progress)
        {
            this.progress = progress;
        }

        /**
         * Commits the job right before its first change, in one step with {@code cancel_job} and the budget.
         *
         * @param state what runs now
         * @return {@code false} when one of them won: nothing may be changed
         */
        public boolean commit(String state)
        {
            if (!committed && !progress.tryCommit())
            {
                return false;
            }
            committed = true;
            reached(state);
            return true;
        }

        /**
         * Records the stage the job has reached.
         *
         * @param state what has happened and what runs now
         */
        public void reached(String state)
        {
            progress.add(state);
        }

        /** @return the callback that ends the hold: the job keeps its claims until then ({@link ProgressReporter#retainSlot}) */
        public Runnable retainSlot()
        {
            return progress.retainSlot();
        }
    }

    /**
     * Adds the wait parameter to a tool's input schema.
     *
     * @param schema the schema
     * @return the schema
     */
    public static JsonSchemaBuilder waitProperty(JsonSchemaBuilder schema)
    {
        return schema.integerProperty(WAIT_SECONDS, "Seconds this call waits before returning the job; default " //$NON-NLS-1$
            + DEFAULT_WAIT_SECONDS + ", integer 0.." + MAX_WAIT_SECONDS //$NON-NLS-1$
            + "; expiry does not cancel the operation", 0, MAX_WAIT_SECONDS); //$NON-NLS-1$
    }

    /**
     * Adds the running answer's fields to a tool's output schema.
     *
     * @param schema the schema
     * @return the schema
     */
    public static JsonSchemaBuilder jobProperties(JsonSchemaBuilder schema)
    {
        return schema
            .stringProperty(BackgroundJobPolling.KEY_JOB_ID,
                "Only while the job runs: pass it to get_job_status for the final answer") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "'running' while the job runs; absent from the final answer"); //$NON-NLS-1$
    }

    /**
     * @param params the tool arguments
     * @return the validated wait, or {@code null} when the value is invalid ({@link #waitSecondsError})
     */
    public static Integer readWaitSeconds(Map<String, String> params)
    {
        return BackgroundJobPolling.readWaitSeconds(params, WAIT_SECONDS, DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
    }

    /**
     * @param params the tool arguments
     * @return the error of an invalid wait
     */
    public static String waitSecondsError(Map<String, String> params)
    {
        return BackgroundJobPolling.waitSecondsError(WAIT_SECONDS, params.get(WAIT_SECONDS), DEFAULT_WAIT_SECONDS,
            MAX_WAIT_SECONDS);
    }

    /**
     * Starts the work as a job and waits up to {@code waitSeconds} for it.
     *
     * @param jobs the registry
     * @param call the call
     * @param waitSeconds the validated per-call wait
     * @param work the work
     * @return the answer
     */
    public static String run(BackgroundJobs jobs, Call call, int waitSeconds, Work work)
    {
        JobSnapshot started;
        try
        {
            started = start(jobs, call, work);
        }
        catch (RejectedExecutionException e)
        {
            return notStarted(call, e);
        }
        return await(jobs, call, started.getId(), waitSeconds);
    }

    /** Starts the work as a job; a registry that takes no job throws {@link RejectedExecutionException}. */
    static JobSnapshot start(BackgroundJobs jobs, Call call, Work work)
    {
        JobSnapshot started = jobs.startWithTimeoutMessages(call.tool(), BUDGET_MS, accepted(call), timeoutMessages(call),
            jobWork(call, work));
        jobs.uncommittedCancellationAnswer(started.getId(), cancelled(call));
        return started;
    }

    /**
     * Starts the work as the one project job of {@code projectName} (the exclusion shared by all project jobs).
     *
     * @param jobs the registry
     * @param call the call
     * @param projectName the project to hold
     * @param work the work
     * @return the started job
     * @throws RejectedExecutionException when the registry takes no job or another job holds the project
     */
    public static JobSnapshot startOnProject(BackgroundJobs jobs, Call call, String projectName, Work work)
    {
        var submission = new BackgroundJobAdmission(jobs, call.tool(), accepted(call), BUDGET_MS, timeoutMessages(call))
            .startProject(projectName, null, jobWork(call, work));
        if (!submission.admitted())
        {
            throw new RejectedExecutionException("project '" + projectName + "' is held by job '" //$NON-NLS-1$ //$NON-NLS-2$
                + submission.job().getId() + "' of " + submission.job().getOwningTool() //$NON-NLS-1$
                + " (poll it with get_job_status)"); //$NON-NLS-1$
        }
        jobs.uncommittedCancellationAnswer(submission.job().getId(), cancelled(call));
        return submission.job();
    }

    /**
     * Waits up to {@code waitSeconds} for a job this call started.
     *
     * @param jobs the registry
     * @param call the call
     * @param jobId the job
     * @param waitSeconds the validated per-call wait
     * @return the answer
     */
    public static String await(BackgroundJobs jobs, Call call, String jobId, int waitSeconds)
    {
        return render(call, BackgroundJobPolling.await(jobs, jobId, waitSeconds));
    }

    /**
     * The answer of a call whose job the registry refused.
     *
     * @param call the call
     * @param refusal the registry's refusal
     * @return the error JSON
     */
    public static String notStarted(Call call, RejectedExecutionException refusal)
    {
        return notStarted(call, PlatformFailures.describe(refusal));
    }

    private static String notStarted(Call call, String reason)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, call.operation(), reason)
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
    }

    private static String accepted(Call call)
    {
        return "Accepted: " + call.operation() + ". Nothing is changed yet."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String cancelled(Call call)
    {
        return notStarted(call, "it was cancelled before the first change"); //$NON-NLS-1$
    }

    private static TimeoutMessages timeoutMessages(Call call)
    {
        long minutes = TimeUnit.MILLISECONDS.toMinutes(BUDGET_MS);
        return new TimeoutMessages(
            notStarted(call, "the job budget of " + minutes + " minutes ran out before the first change"), //$NON-NLS-1$ //$NON-NLS-2$
            "The job budget of " + minutes + " minutes ran out while " + call.operation() //$NON-NLS-1$ //$NON-NLS-2$
                + " was under way; the job reports its outcome when it ends. Do not call " + call.tool() //$NON-NLS-1$
                + " again meanwhile."); //$NON-NLS-1$
    }

    private static JobWork jobWork(Call call, Work work)
    {
        return progress -> settle(call, new Steps(progress), work);
    }

    /** An error answer fails the job; one that ends a committed job always says that something may have changed. */
    private static String settle(Call call, Steps steps, Work work) throws MarkedFailure
    {
        String answer;
        try
        {
            answer = work.run(steps);
        }
        catch (RuntimeException e)
        {
            if (!steps.committed)
            {
                throw e;
            }
            Log.error(call.tool() + ": " + call.operation() + " failed after it began", e); //$NON-NLS-1$ //$NON-NLS-2$
            answer = ToolResult.error("After " + call.operation() + " began, it failed (" //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getSimpleName() + "). " + call.whatToCheck()).toJson(); //$NON-NLS-1$
        }
        if (!ToolResult.isErrorPayload(answer))
        {
            return answer;
        }
        String marker = MutationMarkers.markerOf(answer);
        if (steps.committed && marker == null)
        {
            answer = MutationMarkers.markErrorWithUnknownMutationOutcome(answer);
            marker = MutationMarkers.markerOf(answer);
        }
        throw new MarkedFailure(answer, marker);
    }

    /**
     * The answer for one snapshot; package-visible for tests.
     *
     * @param call the call
     * @param latest the snapshot, or {@code null} when the record is gone
     * @return the answer
     */
    static String render(Call call, JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome("The record of the job of " + call.operation() //$NON-NLS-1$
                + " is gone. " + call.whatToCheck()).toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            // The tool's own error, with its marker in it; anything else is the registry's text.
            return ToolResult.isErrorPayload(latest.getErrorMessage()) ? latest.getErrorMessage()
                : BackgroundJobPolling.failedAnswer(latest);
        case CANCELLED:
            return cancelled(call);
        default:
            return running(call, latest);
        }
    }

    private static String running(Call call, JobSnapshot job)
    {
        ToolResult answer = ToolResult.success().put(BackgroundJobPolling.KEY_JOB_ID, job.getId())
            .put(KEY_STATUS, job.getStatus().value());
        call.identity().forEach(answer::put);
        List<ProgressEntry> progress = job.getProgress();
        String stage = progress.isEmpty() ? accepted(call) : progress.get(progress.size() - 1).getMessage();
        return answer.put(McpKeys.MESSAGE, stage + " Poll get_job_status with this jobId for the final answer; do not " //$NON-NLS-1$
            + "call " + call.tool() + " again meanwhile. cancel_job stops the job only before its first change" //$NON-NLS-1$ //$NON-NLS-2$
            + (job.isCommitted() ? ", which has begun. " : ". ") //$NON-NLS-1$ //$NON-NLS-2$
            + "If the job is lost: " + call.whatToCheck()).toJson(); //$NON-NLS-1$
    }
}
