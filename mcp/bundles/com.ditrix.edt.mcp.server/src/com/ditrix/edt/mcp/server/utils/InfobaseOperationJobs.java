// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;

/**
 * The job mode of the JSON tools that act on one application's infobase or server ({@code infobase_extensions},
 * {@code standalone_server}). The call refuses what it can check and obtains consent first; only then the operation
 * starts as a job. A job that ends within {@code waitSeconds} answers the tool's own JSON unchanged, otherwise the
 * answer carries the {@code jobId} and {@code get_job_status} delivers that same JSON.
 */
public final class InfobaseOperationJobs
{
    /** The default per-call wait, in seconds. */
    public static final int DEFAULT_WAIT_SECONDS = WriteReadinessWait.DEFAULT_WAIT_SECONDS;

    /** The largest per-call wait, in seconds. */
    public static final int MAX_WAIT_SECONDS = WriteReadinessWait.MAX_WAIT_SECONDS;

    /** Output key: the job's status; only a running job's answer carries it. */
    public static final String KEY_STATUS = "status"; //$NON-NLS-1$

    private InfobaseOperationJobs()
    {
    }

    /** The application one job of a tool holds; a second operation of that tool on it is refused. */
    public record Target(String projectName, String applicationId)
    {
    }

    /** The operation, run on a background worker. */
    @FunctionalInterface
    public interface Work
    {
        /**
         * Runs the operation and answers every failure as the tool's error JSON.
         *
         * @param progress the job's reporter; {@code tryCommit()} precedes the first irreversible step
         * @return the tool's answer JSON, or {@code null} when the job was cancelled before that step
         */
        String run(ProgressReporter progress);
    }

    /**
     * What one call says about its job besides the tool's own answer.
     *
     * @param tool the owning tool
     * @param operation the operation as the messages name it, e.g. {@code stop of the standalone server}
     * @param changes whether the operation can change anything
     * @param cancelScope what {@code cancel_job} can still do to it
     * @param identity the call's identifying fields, put on the running answer
     */
    public record Call(String tool, String operation, boolean changes, String cancelScope, Map<String, Object> identity)
    {
    }

    /**
     * The refusal of a call whose application an earlier job of the tool still holds, asked before consent.
     *
     * @param admission the tool's admission
     * @param target the application
     * @param call the call
     * @return the refusal, or {@code null} when the application is free
     */
    public static String busyRefusal(BackgroundJobAdmission admission, Object target, Call call)
    {
        JobSnapshot active = admission.activeJob(target, java.util.List.of());
        return active == null ? null : busy(call, active);
    }

    /**
     * Starts the operation and waits up to {@code waitSeconds} for it.
     *
     * @param admission the tool's admission
     * @param target what the job holds
     * @param call the call
     * @param waitSeconds the validated per-call wait
     * @param work the operation
     * @return the answer
     */
    public static String run(BackgroundJobAdmission admission, Object target, Call call, int waitSeconds, Work work)
    {
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.start(target, progress -> runWork(work, progress));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, call.tool(),
                PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
        if (!submission.admitted())
        {
            return busy(call, submission.job());
        }
        return render(call, admission.await(submission.job().getId(), waitSeconds));
    }

    /** An error answer fails the job with its own marker, so get_job_status keeps both. */
    private static Object runWork(Work work, ProgressReporter progress) throws MarkedFailure
    {
        String answer = work.run(progress);
        if (ToolResult.isErrorPayload(answer))
        {
            throw new MarkedFailure(answer, MutationMarkers.markerOf(answer));
        }
        return answer;
    }

    private static String busy(Call call, JobSnapshot active)
    {
        // A timed-out or cancelled job holds the application until the EDT operation behind it really ends.
        String next = active.getStatus() == BackgroundJobs.Status.RUNNING
            ? "Poll get_job_status with that jobId and call again after it ends." //$NON-NLS-1$
            : "That job has answered, but the EDT operation it started has not ended yet; read its answer with " //$NON-NLS-1$
                + "get_job_status and call again later."; //$NON-NLS-1$
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "the " + call.operation(), //$NON-NLS-1$
            "another " + call.tool() + " job '" + active.getId() + "' still holds this application") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " " + McpConstants.NOTHING_RAN + " " + next) //$NON-NLS-1$ //$NON-NLS-2$
            .put(BackgroundJobPolling.KEY_JOB_ID, active.getId()).toJson();
    }

    /** The answer of a job snapshot; package-visible for tests. */
    static String render(Call call, JobSnapshot latest)
    {
        if (latest == null)
        {
            String lost = "The job of the " + call.operation() + " is no longer available."; //$NON-NLS-1$ //$NON-NLS-2$
            return (call.changes() ? ToolResult.errorWithUnknownMutationOutcome(lost + " " //$NON-NLS-1$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL) : ToolResult.error(lost + " Call " + call.tool() //$NON-NLS-1$
                    + " again.")).toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            // The tool's own error JSON, byte for byte; its marker is in it.
            String error = latest.getErrorMessage();
            return ToolResult.isErrorPayload(error) ? error : BackgroundJobPolling.failedAnswer(latest);
        case CANCELLED:
            return ToolResult.error("The " + call.operation() + " job was cancelled. " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(BackgroundJobPolling.KEY_JOB_ID, latest.getId()).toJson();
        default:
            ToolResult running = ToolResult.success().put(BackgroundJobPolling.KEY_JOB_ID, latest.getId())
                .put(KEY_STATUS, latest.getStatus().value());
            call.identity().forEach(running::put);
            return running.put(McpKeys.MESSAGE, "The " + call.operation() + " is not finished yet. Poll " //$NON-NLS-1$ //$NON-NLS-2$
                + "get_job_status with this jobId for the final answer; do not repeat the call. " //$NON-NLS-1$
                + call.cancelScope()).toJson();
        }
    }
}
