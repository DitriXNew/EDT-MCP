// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/**
 * The job mode of a confirmed base change (#1080). A preview, a refusal and "unchanged" answer in the call; the
 * change and the wait for the restart run as a job of the extension, which refuses a second one meanwhile. A job
 * that ends within the wait answers exactly as the change does; otherwise the answer is the running job and
 * {@code get_job_status} delivers that same answer, its mutation marker included.
 *
 * <p>The commit is taken right before EDT is asked for the change: {@code cancel_job} and the job budget win only
 * before it.
 */
public final class BaseProjectJobs
{
    /** The job budget: it bounds only the queue; the change and the restart have their own limits. */
    static final long START_BUDGET_MS = TimeUnit.MINUTES.toMillis(10);

    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    private static final String WHAT_TO_CHECK = "Check list_projects and DT-INF/PROJECT.PMF of the extension before " //$NON-NLS-1$
        + "calling again."; //$NON-NLS-1$

    private BaseProjectJobs() { }

    public static String run(String extension, String base, boolean confirm, int waitSeconds)
    {
        return run(new Request(extension, base, confirm, BaseProjectChange.RESTART_BUDGET_MS), new EdtPlatform(),
            BackgroundJobs.shared(), waitSeconds);
    }

    static String run(Request request, Platform platform, BackgroundJobs jobs, int waitSeconds)
    {
        if (!request.confirm())
        {
            return BaseProjectChange.run(request, platform);
        }
        String extension = request.projectName();
        JobSnapshot active = BackgroundJobAdmission.activeProjectJob(jobs, extension);
        if (active != null)
        {
            // Asked first: the checks below would read what that job is changing.
            return busy(extension, active);
        }
        String answer = BaseProjectChange.answerWithoutChange(request, platform);
        if (answer != null)
        {
            return answer;
        }
        BackgroundJobAdmission admission = admission(jobs, request);
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.startProject(extension, null, progress -> work(request, platform, progress));
        }
        catch (RejectedExecutionException e)
        {
            return notStarted(extension, PlatformFailures.describe(e));
        }
        String jobId = submission.job().getId();
        return submission.admitted() ? render(request, jobId, admission.await(jobId, waitSeconds))
            : busy(extension, submission.job());
    }

    private static BackgroundJobAdmission admission(BackgroundJobs jobs, Request request)
    {
        return new BackgroundJobAdmission(jobs, NAME, "Accepted the change of the base project of '" //$NON-NLS-1$
            + request.projectName() + "' to '" + request.baseProjectName() + "'; EDT has not been asked for it yet.", //$NON-NLS-1$ //$NON-NLS-2$
            START_BUDGET_MS, new TimeoutMessages(
                notStarted(request.projectName(), "the job waited " + START_BUDGET_MS / 60_000 + " minutes for its turn"), //$NON-NLS-1$ //$NON-NLS-2$
                "EDT was already asked for the change; the job reports its outcome when the restart wait ends.")); //$NON-NLS-1$
    }

    /** The job: the whole confirmed call, committed right before EDT is asked for the change. */
    private static Object work(Request request, Platform platform, ProgressReporter progress) throws MarkedFailure
    {
        AtomicBoolean committed = new AtomicBoolean();
        String answer;
        try
        {
            answer = BaseProjectChange.run(request, platform, () -> {
                if (!progress.tryCommit())
                {
                    return false;
                }
                committed.set(true);
                progress.add("EDT was asked to change the base project; it then restarts the extension. From here the " //$NON-NLS-1$
                    + "job is not cancellable."); //$NON-NLS-1$
                return true;
            });
        }
        catch (Error e) // NOSONAR the change may be in: the job must not end without a marker
        {
            if (!committed.get())
            {
                throw e;
            }
            Log.error("Error in " + NAME, e); //$NON-NLS-1$
            answer = ToolResult.errorWithUnknownMutationOutcome("The base project change of '" + request.projectName() //$NON-NLS-1$
                + "' failed unexpectedly after EDT was asked for it: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + WHAT_TO_CHECK).toJson();
        }
        if (answer != null && ToolResult.isErrorPayload(answer))
        {
            throw new MarkedFailure(answer, MutationMarkers.markerOf(answer));
        }
        return answer;
    }

    private static String render(Request request, String jobId, JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(NAME + " job " + jobId + " is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + WHAT_TO_CHECK).toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            return ToolResult.isErrorPayload(latest.getErrorMessage()) ? latest.getErrorMessage()
                : BackgroundJobPolling.failedAnswer(latest);
        case CANCELLED:
            return ToolResult.error("The base project change of '" + request.projectName() //$NON-NLS-1$
                + "' was cancelled before EDT was asked for it. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        default:
            return ToolResult.success().put(BackgroundJobPolling.KEY_JOB_ID, jobId)
                .put(KEY_STATUS, latest.getStatus().value()).put(McpKeys.PROJECT, request.projectName())
                .put("baseProject", request.baseProjectName()) //$NON-NLS-1$
                .put(McpKeys.MESSAGE, "The base project change of '" + request.projectName() + "' is not finished. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Poll get_job_status with this jobId for the final answer; do not call again meanwhile. " //$NON-NLS-1$
                    + "cancel_job stops it only before EDT is asked for the change.").toJson(); //$NON-NLS-1$
        }
    }

    private static String busy(String extension, JobSnapshot holder)
    {
        return BaseProjectChange.refuse("The " + holder.getOwningTool() + " job " + holder.getId() //$NON-NLS-1$ //$NON-NLS-2$
            + " is still working on '" + extension + "'; retry when it has ended (get_job_status)."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String notStarted(String extension, String reason)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
            "the base project change of '" + extension + "'", reason) + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
    }
}
