// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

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

/**
 * The job mode of a checkout by {@code switch_git_branch} and {@code create_git_branch} (#1080). The call's own
 * refusals answer before the job; the wait for the branch-binding lock, the checkout, the workspace refresh, EDT's
 * model reload and {@code create_git_branch}'s attach run as a project job. A job that ends within
 * {@code waitSeconds} answers the tool's own JSON with its {@code jobId} and {@code status}; otherwise the answer is
 * the running job ({@link GitJobAnswer}) and {@code get_job_status} delivers the same final answer.
 * <p>
 * The checkout is the point of no return: {@code cancel_job} and the job budget win only before it is scheduled
 * ({@link Steps#beforeCheckout()}, one atomic handshake); from then on the job reports its own outcome, and a
 * checkout that outlives its own wait is still concluded when it ends ({@link GitCheckoutSupport}).
 */
public final class GitCheckoutJobs
{
    /** The per-call wait parameter. */
    public static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** The default per-call wait, in seconds. */
    public static final int DEFAULT_WAIT_SECONDS = 20;

    /** The largest per-call wait, in seconds. */
    public static final int MAX_WAIT_SECONDS = 45;

    /** The job budget: it bounds only the queue and the lock wait; past the checkout the job ends on its own waits. */
    static final long BUDGET_MS = TimeUnit.MINUTES.toMillis(10);

    /** What {@code cancel_job} does to such a job. */
    public static final String CANCEL_SCOPE = "cancel_job stops it only while it waits for the branch-binding lock; " //$NON-NLS-1$
        + "once the checkout is scheduled the working tree is being rewritten and the job runs to its end."; //$NON-NLS-1$

    /** Where to look when an answer is lost or unclear. */
    public static final String WHAT_TO_CHECK = "list_git_branches shows the branch checked out now, and list_projects " //$NON-NLS-1$
        + "shows when EDT has loaded it (the project is ready)."; //$NON-NLS-1$

    /** The tools whose project jobs rewrite the work tree. */
    private static final Set<String> REWRITING_TOOLS = Set.of("git", "switch_git_branch", "create_git_branch"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private GitCheckoutJobs()
    {
    }

    /** The job's work, run on a background worker. */
    @FunctionalInterface
    public interface Work
    {
        /**
         * Runs the checkout and what follows it.
         *
         * @param steps the job's handshake and progress
         * @return the tool's answer JSON, or {@code null} when {@link Steps#beforeCheckout()} declined (the registry
         *         has already settled the job)
         */
        String run(Steps steps);
    }

    /**
     * What one call says about its job besides the tool's own answer.
     *
     * @param tool the owning tool
     * @param projectName the project the job holds
     * @param accepted the first progress line: what has already happened and what the job does next
     * @param cancelled the error JSON of a job cancelled before its checkout was scheduled
     * @param lost the error of a job whose record is gone: what is known, what to check
     * @param identity the call's identifying fields, put on the running answer (e.g. {@code branch})
     */
    public record Call(String tool, String projectName, String accepted, String cancelled, String lost,
        Map<String, Object> identity)
    {
    }

    /** The job's handle on its registry record: the checkout handshake and the stage it has reached. */
    public static final class Steps implements GitCheckoutSupport.CheckoutSteps
    {
        private final ProgressReporter progress;

        private final AtomicReference<String> stage;

        private final String refreshing;

        private volatile boolean committed;

        Steps(ProgressReporter progress, AtomicReference<String> stage, String refreshing)
        {
            this.progress = progress;
            this.stage = stage;
            this.refreshing = refreshing;
        }

        /**
         * Commits the job right before the checkout is scheduled, in one step with {@code cancel_job} and the budget:
         * {@code false} means one of them won, and the checkout must not be scheduled.
         */
        @Override
        public boolean beforeCheckout()
        {
            if (!progress.tryCommit())
            {
                return false;
            }
            committed = true;
            reached("The checkout is scheduled: the working tree is being rewritten (up to " //$NON-NLS-1$
                + GitCheckoutSupport.CHECKOUT_TIMEOUT_SECONDS + " s). From here the job is not cancellable."); //$NON-NLS-1$
            return true;
        }

        /**
         * Commits the job before a binding write that no scheduled checkout committed (the lock was busy, the
         * repository was not resolved), in one step with {@code cancel_job} and the budget, then records the stage.
         *
         * @param state what runs now
         * @return {@code false} when one of them won: nothing may be written
         */
        public boolean beforeWrite(String state)
        {
            if (!committed && !progress.tryCommit())
            {
                return false;
            }
            reached(state);
            return true;
        }

        /** @return whether the checkout was scheduled: from then on the working tree may have changed */
        public boolean committed()
        {
            return committed;
        }

        @Override
        public void refreshing()
        {
            reached(refreshing);
        }

        /**
         * Records the stage the job has reached, for get_job_status and a running answer.
         *
         * @param state what has happened and what runs now
         */
        public void reached(String state)
        {
            stage.set(state);
            progress.add(state);
        }
    }

    /**
     * The tool's admission over the shared registry, with this call's budget messages.
     *
     * @param call the call
     * @param budgetExpired the error of a job whose budget ran out before its checkout was scheduled
     * @return the admission
     */
    public static BackgroundJobAdmission admission(Call call, String budgetExpired)
    {
        return admission(BackgroundJobs.shared(), call, budgetExpired);
    }

    /** {@link #admission(Call, String)} over a given registry; package-visible for tests. */
    static BackgroundJobAdmission admission(BackgroundJobs jobs, Call call, String budgetExpired)
    {
        return admission(jobs, call, budgetExpired, BUDGET_MS);
    }

    /** {@link #admission(BackgroundJobs, Call, String)} with a given budget; package-visible for tests. */
    static BackgroundJobAdmission admission(BackgroundJobs jobs, Call call, String budgetExpired, long budgetMs)
    {
        // A new admission per call keeps the shared project exclusion: it is held per registry, not per admission.
        return new BackgroundJobAdmission(jobs, call.tool(), call.accepted(), budgetMs,
            new TimeoutMessages(budgetExpired, "The job budget of " + budgetMs / 1000L //$NON-NLS-1$
                + " s ran out after the checkout was scheduled; the job reports its outcome when the checkout, the " //$NON-NLS-1$
                + "refresh and the model-reload wait end. Poll get_job_status; do not call " + call.tool() //$NON-NLS-1$
                + " again meanwhile.")); //$NON-NLS-1$
    }

    /**
     * Starts the work as a project job and waits up to {@code waitSeconds} for it.
     *
     * @param admission the call's admission ({@link #admission})
     * @param call the call
     * @param refreshing the progress line when the checkout ended and the workspace refresh starts
     * @param waitSeconds the validated per-call wait
     * @param work the work
     * @param notQueued the answer when the registry refuses the job, given why
     * @return the answer
     */
    public static String run(BackgroundJobAdmission admission, Call call, String refreshing, int waitSeconds,
        Work work, UnaryOperator<String> notQueued)
    {
        AtomicReference<String> stage = new AtomicReference<>(call.accepted());
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.startProject(call.projectName(), null,
                progress -> runWork(work, new Steps(progress, stage, refreshing)));
        }
        catch (RejectedExecutionException e)
        {
            return notQueued.apply(PlatformFailures.describe(e));
        }
        String jobId = submission.job().getId();
        if (!submission.admitted())
        {
            return notQueued.apply(activeJobReason(call.projectName(), jobId));
        }
        JobSnapshot latest = admission.await(jobId, waitSeconds);
        return render(call, stage.get(), latest);
    }

    /**
     * The refusal of a call whose project already has an active project job, or {@code null}. Asked before the call's
     * own pre-checks: they would read a repository that job may be moving.
     *
     * @param projectName the project
     * @param notQueued the answer when the registry refuses the job, given why (as {@link #run} takes it)
     * @return the refusal, or {@code null} when no job holds the project
     */
    public static String activeJobRefusal(String projectName, UnaryOperator<String> notQueued)
    {
        return activeJobRefusal(BackgroundJobs.shared(), projectName, notQueued);
    }

    /** {@link #activeJobRefusal(String, UnaryOperator)} over a given registry; package-visible for tests. */
    static String activeJobRefusal(BackgroundJobs jobs, String projectName,
        UnaryOperator<String> notQueued)
    {
        JobSnapshot active = BackgroundJobAdmission.activeProjectJob(jobs, projectName);
        return active == null ? null : notQueued.apply(activeJobReason(projectName, active.getId()));
    }

    /**
     * The running job of a git tool that rewrites the files of one of {@code projects} (a pull, a merge, a checkout),
     * or {@code null}. A fetch and a push hold no project.
     *
     * @param jobs the registry
     * @param projects the projects a caller is about to publish
     * @return the job
     */
    public static JobSnapshot rewriting(BackgroundJobs jobs, Collection<String> projects)
    {
        return projects.stream().map(project -> BackgroundJobAdmission.activeProjectJob(jobs, project))
            .filter(job -> job != null && REWRITING_TOOLS.contains(job.getOwningTool())).findFirst().orElse(null);
    }

    private static String activeJobReason(String projectName, String jobId)
    {
        return "project '" + projectName + "' already has an active project job '" + jobId //$NON-NLS-1$ //$NON-NLS-2$
            + "' (poll it with get_job_status)"; //$NON-NLS-1$
    }

    /** The job's work: an error answer fails the job with its own marker, so get_job_status keeps it. */
    static Object runWork(Work work, Steps steps) throws MarkedFailure
    {
        String answer = work.run(steps);
        if (answer != null && ToolResult.isErrorPayload(answer))
        {
            throw new MarkedFailure(answer, MutationMarkers.markerOf(answer));
        }
        return answer;
    }

    /**
     * The answer of a job snapshot; package-visible for tests.
     *
     * @param call the call
     * @param stage the last stage the job reached
     * @param latest the snapshot, or {@code null} when the record is gone
     * @return the answer
     */
    static String render(Call call, String stage, JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(call.lost()).toJson();
        }
        String jobId = latest.getId();
        switch (latest.getStatus())
        {
        case DONE:
            // Every finished work hands in its JSON; anything else is reported as a job whose end is not known.
            return latest.getResult() instanceof String result
                ? GitJobAnswer.withJob(result, jobId, latest.getStatus())
                : ToolResult.errorWithUnknownMutationOutcome(call.lost()).toJson();
        case FAILED:
            String error = latest.getErrorMessage();
            return ToolResult.isErrorPayload(error) ? GitJobAnswer.withJob(error, jobId, latest.getStatus())
                : GitJobAnswer.withJob(BackgroundJobPolling.failedAnswer(latest), jobId, latest.getStatus());
        case CANCELLED:
            return GitJobAnswer.withJob(call.cancelled(), jobId, latest.getStatus());
        default:
            ToolResult running = GitJobAnswer.running(jobId);
            Map<String, Object> identity = new LinkedHashMap<>(call.identity());
            identity.forEach(running::put);
            return running.put(GitJobAnswer.KEY_NEXT_STEP, stage + " Poll get_job_status with this jobId until it " //$NON-NLS-1$
                + "ends; do not call " + call.tool() + " again meanwhile. " + CANCEL_SCOPE + " If this job is lost, " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + WHAT_TO_CHECK).toJson();
        }
    }

    /**
     * The error of a job the registry would not take, when nothing was changed by the call.
     *
     * @param tool the tool
     * @param reason why
     * @return the error JSON
     */
    public static String nothingChanged(String tool, String reason)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, tool, reason) + " " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
    }
}
