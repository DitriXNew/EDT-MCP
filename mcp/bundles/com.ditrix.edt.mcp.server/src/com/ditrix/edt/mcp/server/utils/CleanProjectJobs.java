/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/**
 * The job contract of {@code clean_project}: what the call says when it accepts a clean, refuses a second one, and
 * reports the job's outcome. One clean runs at a time; a clean of all projects also waits for every project job.
 */
public final class CleanProjectJobs
{
    /** The owning tool of the job. */
    public static final String NAME = "clean_project"; //$NON-NLS-1$

    /** Result key: the background clean job. */
    public static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Result key: the job that holds the project or the clean slot, whose result is not this call's answer. */
    public static final String KEY_BLOCKING_JOB_ID = "blockingJobId"; //$NON-NLS-1$

    /** Result key: {@code running} on a pending answer. */
    public static final String KEY_STATUS = "status"; //$NON-NLS-1$

    private static final String PENDING = NAME + " continues as background job %s: accepted, nothing is reported " //$NON-NLS-1$
        + "cleaned yet. Poll get_job_status with this jobId until it ends; do not call " + NAME + " again while it " //$NON-NLS-1$ //$NON-NLS-2$
        + "runs. cancel_job stops it only before the first CLEAN_BUILD; after that the clean and EDT's " //$NON-NLS-1$
        + "revalidation run to their end. If it stays in one phase for long, get_bm_activity tells busy from " //$NON-NLS-1$
        + "deadlocked."; //$NON-NLS-1$

    private CleanProjectJobs()
    {
        // Utility class
    }

    /**
     * @param projectName the cleaned project, or {@code null}/empty for all EDT projects
     * @return the first progress line of the job; also how a duplicate recognises a clean of the same scope
     */
    public static String accepted(String projectName)
    {
        return NAME + " accepted for " + scope(projectName); //$NON-NLS-1$
    }

    private static String scope(String projectName)
    {
        return isAll(projectName) ? "all EDT projects" : "project '" + projectName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** @return whether the name means a clean of all projects */
    public static boolean isAll(String projectName)
    {
        return projectName == null || projectName.isEmpty();
    }

    /**
     * @param budgetMs the whole job's budget, counted from submission
     * @return the owner's wording for a budget that ends before or after the first CLEAN_BUILD
     */
    public static TimeoutMessages timeoutMessages(long budgetMs)
    {
        long seconds = Math.max(1, Math.round(budgetMs / 1000.0));
        String before = noRun("the clean build", "the " + NAME + " budget of " + seconds //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " s (timeout + 180 s, counted from the call) expired before the first CLEAN_BUILD") //$NON-NLS-1$
            + " Check list_projects and EDT responsiveness (get_bm_activity) before retrying."; //$NON-NLS-1$
        String after = "The " + NAME + " budget of " + seconds + " s expired after the first CLEAN_BUILD was handed " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "to EDT; the job reports what it observed when its own bounded waits end. Do not clean again; poll " //$NON-NLS-1$
            + "get_job_status."; //$NON-NLS-1$
        return new TimeoutMessages(before, after);
    }

    /** @return the sentence of a call that ended before it began, and that retrying is safe */
    public static String noRun(String what, String why)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, what, why) + " " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
    }

    /**
     * @param registry the registry that holds the jobs
     * @param projectName the cleaned project, or {@code null}/empty for all
     * @param budgetMs the whole job's budget
     * @return the admission of one clean of this scope
     */
    public static BackgroundJobAdmission admission(BackgroundJobs registry, String projectName, long budgetMs)
    {
        return new BackgroundJobAdmission(registry, NAME, "the clean of " + scope(projectName), //$NON-NLS-1$
            accepted(projectName), budgetMs, timeoutMessages(budgetMs));
    }

    /**
     * @param cause what escaped the clean after the first CLEAN_BUILD was handed to EDT
     * @return the failure to publish: the outcome of the clean is unknown
     */
    public static BackgroundJobs.MarkedFailure failedAfterCommit(String cause)
    {
        return new BackgroundJobs.MarkedFailure(ToolResult.errorWithUnknownMutationOutcome(cause + ". " //$NON-NLS-1$
            + McpConstants.OUTCOME_UNKNOWN + " Do not clean again; check list_projects.").toJson(), //$NON-NLS-1$
            ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
    }

    /**
     * @param refused the admission that did not admit this clean
     * @param projectName the cleaned project, or {@code null}/empty for all
     * @return the answer: the running clean of the same scope is named by {@code jobId}, any other holder by
     *     {@code blockingJobId}; nothing was started either way
     */
    public static String refusal(BackgroundJobAdmission.Submission refused, String projectName)
    {
        JobSnapshot holder = refused.job();
        List<ProgressEntry> progress = holder.getProgress();
        String first = progress.isEmpty() ? "" : progress.get(0).getMessage(); //$NON-NLS-1$
        String id = holder.getId();
        boolean sameScope = NAME.equals(holder.getOwningTool()) && accepted(projectName).equals(first);
        if (sameScope && holder.getStatus() != Status.RUNNING)
        {
            // The job ended its wait, but its platform work (a clean build or recovery start) still holds the slot.
            return ToolResult.error(NAME + " was refused: the earlier " + NAME + " job " + id + " for this scope " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "ended its wait, but its EDT work (a clean build or recovery start that outlived its bound) is " //$NON-NLS-1$
                + "still running and keeps the project. " + McpConstants.NOTHING_RAN //$NON-NLS-1$
                + " This call started no second clean; repeat it later, or restart EDT if it stays stuck.") //$NON-NLS-1$
                .put(KEY_JOB_ID, id).toJson();
        }
        if (sameScope)
        {
            return ToolResult.error("A " + NAME + " job for " + scope(projectName) //$NON-NLS-1$ //$NON-NLS-2$
                + " is already running (job " + id + "). " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.NOTHING_RAN + " This call started no second clean. Poll get_job_status with this " //$NON-NLS-1$
                + "jobId for its answer.").put(KEY_JOB_ID, id).toJson(); //$NON-NLS-1$
        }
        String heldBy = NAME.equals(holder.getOwningTool()) ? "another " + NAME + " job" //$NON-NLS-1$ //$NON-NLS-2$
            : "a " + holder.getOwningTool() + " job"; //$NON-NLS-1$ //$NON-NLS-2$
        String repeat = holder.getStatus() == Status.RUNNING
            ? "Repeat this call after that job ends (get_job_status " + id + " shows when)." //$NON-NLS-1$ //$NON-NLS-2$
            : "That job has ended its wait, but its EDT work (a clean build or recovery start that outlived its " //$NON-NLS-1$
                + "bound) is still running and keeps the project; repeat later, or restart EDT if it stays stuck."; //$NON-NLS-1$
        return ToolResult.error(NAME + " was refused: held by " + heldBy + " (job " + id //$NON-NLS-1$ //$NON-NLS-2$
            + ", " + holder.getOperation() + "). " + McpConstants.NOTHING_RAN //$NON-NLS-1$ //$NON-NLS-2$
            + " This request started no job; that job's result is not the answer to this request. " + repeat) //$NON-NLS-1$
            .put(KEY_BLOCKING_JOB_ID, id).toJson();
    }

    /**
     * @param latest the snapshot after the call's wait; {@code null} when the registry no longer holds the job
     * @param jobId the job's id
     * @return the answer for this call: the clean's own JSON when it ended, otherwise the pending branch
     */
    public static String answer(JobSnapshot latest, String jobId)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(NAME + " job " + jobId + " is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Check list_projects; do not clean again until the " //$NON-NLS-1$
                + "projects read ready.").put(KEY_JOB_ID, jobId).toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            return failed(latest);
        case CANCELLED:
            return ToolResult.error(NAME + " job was cancelled before the first CLEAN_BUILD. Nothing was cleaned. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(KEY_JOB_ID, latest.getId()).toJson();
        default:
            return ToolResult.success().put(KEY_JOB_ID, latest.getId()).put(KEY_STATUS, "running") //$NON-NLS-1$
                .put("message", String.format(Locale.ROOT, PENDING, latest.getId()) + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                    + BackgroundJobRenderer.render(latest)).toJson();
        }
    }

    private static String failed(JobSnapshot job)
    {
        String text = job.getErrorMessage();
        String json = ToolResult.isErrorPayload(text) ? ToolResult.parse(text).put(KEY_JOB_ID, job.getId()).toJson()
            : ToolResult.error(text).put(KEY_JOB_ID, job.getId()).toJson();
        return ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN.equals(job.getErrorMarker())
            ? MutationMarkers.markErrorWithUnknownMutationOutcome(json) : json;
    }
}
