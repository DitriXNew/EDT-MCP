// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.launch;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.LaunchOperation;
import com.ditrix.edt.mcp.server.utils.LaunchShells;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.PublicationAdmission;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.utils.clientwindow.WindowRequest;

/**
 * The job mode of a launch whose dispatch holds the calling thread until the client is up: no workbench (EDT's
 * launch delegate then runs, with its database update, on the caller) or {@code windowMode=isolated}. The launch
 * runs as a job; a call that ends within {@code waitSeconds} answers exactly as before, otherwise with the
 * {@code jobId}, and {@code get_job_status} delivers the same answer. A launch that updates the infobase first is
 * the target's update job ({@link ApplicationUpdateJobs}), so {@code update_database} and another launch see it.
 */
final class LaunchJobs
{
    /** The default per-call wait, in seconds. */
    static final int DEFAULT_WAIT_SECONDS = 20;

    /** The largest per-call wait, in seconds. */
    static final int MAX_WAIT_SECONDS = (int)(ServerTiming.CLIENT_ANSWER_BUDGET_MS / 1000L);

    private static final String ACCEPTED =
        "Accepted the launch. Once EDT has the launch, cancel_job cannot stop it; it is left to finish."; //$NON-NLS-1$

    private LaunchJobs()
    {
    }

    /**
     * The launch target lease: re-taken on the job's thread, where the dispatch runs.
     *
     * @param project the project of the lease, or {@code null}
     * @param applicationId the application of the lease, or {@code null}
     * @param acquire takes the lease on the calling thread (may answer {@code null}: nothing to hold)
     */
    record Lease(String project, String applicationId, Supplier<LaunchOperation> acquire)
    {
        boolean keyed()
        {
            return project != null && !project.isBlank() && applicationId != null && !applicationId.isBlank()
                && !LaunchConfigUtils.isSyntheticApplicationId(applicationId);
        }
    }

    /** Whether dispatching this request holds the calling thread until the client is up. */
    static boolean synchronous(WindowRequest request)
    {
        if (request.mode() == WindowRequest.Mode.ISOLATED)
        {
            return true;
        }
        Display display = LaunchShells.workbenchDisplayOrNull();
        return display == null || display.isDisposed();
    }

    /** Production registries. */
    static String run(LaunchOperation held, Lease lease, boolean updates, RestartTermination.State restarted,
        String configName, int waitSeconds, Function<LaunchOperation, String> dispatch)
    {
        return run(BackgroundJobs.shared(), ApplicationUpdateJobs.shared(), held, lease, updates, restarted,
            configName, waitSeconds, dispatch);
    }

    /**
     * Starts the dispatch as a job, releases the caller's lease and waits up to {@code waitSeconds}.
     *
     * @param jobs the registry {@code updateJobs} starts its jobs in
     * @param updateJobs the update-job admission
     * @param held the caller's lease, released here once the job is admitted or refused (may be {@code null})
     * @param lease what the job takes before dispatching
     * @param updates whether the launch loads the configuration into the infobase first
     * @param restarted what restartIfRunning's stop of the target's running session left, for this call
     * @param configName the launch configuration, as the answer names it
     * @param waitSeconds the validated per-call wait
     * @param dispatch the dispatch under the job's lease; answers as the inline launch did
     * @return the launch answer, or the running answer with the {@code jobId}
     */
    static String run(BackgroundJobs jobs, ApplicationUpdateJobs updateJobs, LaunchOperation held, Lease lease,
        boolean updates, RestartTermination.State restarted, String configName, int waitSeconds,
        Function<LaunchOperation, String> dispatch)
    {
        boolean updating = updates && lease.keyed();
        CountDownLatch released = new CountDownLatch(1);
        Supplier<String> work = () -> dispatchAfterRelease(released, lease, restarted, configName, dispatch);
        JobSnapshot job;
        try
        {
            if (updating)
            {
                ApplicationUpdateJobs.Submission submission = updateJobs.start(LaunchTool.NAME, ACCEPTED,
                    lease.project(), lease.applicationId(), work, List.of(lease.project()));
                if (submission.reservedBy() != null)
                {
                    return notLaunched(PublicationAdmission.refusal(submission.reservedBy(), lease.project()),
                        "Nothing was launched.", restarted, configName).toJson(); //$NON-NLS-1$
                }
                if (!submission.admitted())
                {
                    return notLaunched("Application '" + lease.applicationId() //$NON-NLS-1$
                        + "' already has a running update job '" + submission.job().getId() + "'.", //$NON-NLS-1$ //$NON-NLS-2$
                        "Nothing was launched; poll get_job_status with that jobId and launch after it finishes.", //$NON-NLS-1$
                        restarted, configName).put(LaunchTool.KEY_JOB_ID, submission.job().getId()).toJson();
                }
                job = submission.job();
            }
            else
            {
                job = jobs.start(LaunchTool.NAME, Long.MAX_VALUE, ACCEPTED,
                    progress -> progress.tryCommit() ? work.get() : null);
            }
        }
        catch (RejectedExecutionException e)
        {
            return notLaunched(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, LaunchTool.NAME,
                PlatformFailures.describe(e)), McpConstants.NOTHING_RAN_RETRY_IS_SAFE, restarted, configName).toJson();
        }
        finally
        {
            // The job takes the lease on its own thread; until it is released here the job waits.
            if (held != null)
            {
                held.close();
            }
            released.countDown();
        }
        // A cancellation before the commit answers with the restart's outcome in the job record too (#1080).
        jobs.uncommittedCancellationAnswer(job.getId(), cancelled(job.getId(), configName, restarted));
        return render(BackgroundJobPolling.await(jobs, job.getId(), waitSeconds), configName, updating, restarted);
    }

    /**
     * A refusal on which no new client was launched. After restartIfRunning stopped the target's session the call
     * did change something, so the answer says so instead of {@code unrestartedTail}; a stop whose end was not
     * confirmed is an unknown outcome.
     */
    private static ToolResult notLaunched(String reason, String unrestartedTail, RestartTermination.State restarted,
        String configName)
    {
        switch (restarted)
        {
        case CONFIRMED:
            return ToolResult.errorAfterMutation(reason + " restartIfRunning=true already terminated the running " //$NON-NLS-1$
                + "session of '" + configName + "', and no new client was launched; call launch again to start one."); //$NON-NLS-1$ //$NON-NLS-2$
        case UNCONFIRMED:
            return ToolResult.errorWithUnknownMutationOutcome(reason + " restartIfRunning=true tried to terminate the " //$NON-NLS-1$
                + "running session of '" + configName + "', but its end was not confirmed: it may still be running " //$NON-NLS-1$ //$NON-NLS-2$
                + "and hold the infobase. No new client was launched; check debug_status before launching again."); //$NON-NLS-1$
        default:
            return ToolResult.error(unrestartedTail.isEmpty() ? reason : reason + " " + unrestartedTail); //$NON-NLS-1$
        }
    }

    private static String cancelled(String jobId, String configName, RestartTermination.State restarted)
    {
        return notLaunched("cancel_job stopped the launch job of '" + configName + "' before EDT had the launch.", //$NON-NLS-1$ //$NON-NLS-2$
            McpConstants.NOTHING_RAN_RETRY_IS_SAFE, restarted, configName)
            .put(LaunchTool.KEY_JOB_ID, jobId).toJson();
    }

    private static String dispatchAfterRelease(CountDownLatch released, Lease lease,
        RestartTermination.State restarted, String configName, Function<LaunchOperation, String> dispatch)
    {
        try
        {
            released.await();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return notLaunched("The launch job of '" + configName + "' was interrupted while waiting for its lease.", //$NON-NLS-1$ //$NON-NLS-2$
                McpConstants.NOTHING_RAN_RETRY_IS_SAFE, restarted, configName).toJson();
        }
        try
        {
            LaunchOperation operation = lease.acquire().get();
            if (operation != null && operation.error() != null)
            {
                // Another operation took the target between the caller's release and this job's re-take.
                operation.close();
                return notLaunched(operation.error(), "", restarted, configName).toJson(); //$NON-NLS-1$
            }
            return dispatch.apply(operation);
        }
        catch (RuntimeException e)
        {
            Log.error("launch: the launch job of " + configName + " failed", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.errorWithUnknownMutationOutcome("The launch job of '" + configName + "' failed: " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e) + ". " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL //$NON-NLS-1$
                + " Check debug_status before launching again.").toJson(); //$NON-NLS-1$
        }
    }

    /** The answer of a job snapshot; package-visible for tests. */
    static String render(JobSnapshot latest, String configName, boolean updating, RestartTermination.State restarted)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome("The launch job of '" + configName //$NON-NLS-1$
                + "' is no longer available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL //$NON-NLS-1$
                + " Check debug_status before launching again.").toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            return BackgroundJobPolling.failedAnswer(latest);
        case CANCELLED:
            return cancelled(latest.getId(), configName, restarted);
        default:
            String started = updating
                ? "EDT loads the configuration into the infobase, then starts the client of '" //$NON-NLS-1$
                : "EDT starts the client of '"; //$NON-NLS-1$
            return ToolResult.success().put(LaunchTool.KEY_JOB_ID, latest.getId())
                .put(LaunchTool.KEY_STATUS, latest.getStatus().value())
                .put(LaunchTool.KEY_LAUNCH_CONFIGURATION, configName)
                .put(McpKeys.MESSAGE, "Started job " + latest.getId() + ": " + started + configName //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. Poll get_job_status with this jobId for the launch answer; do not repeat launch while " //$NON-NLS-1$
                    + "it runs. cancel_job cannot stop it once EDT has the launch.\n\n" //$NON-NLS-1$
                    + BackgroundJobRenderer.render(latest))
                .toJson();
        }
    }
}
