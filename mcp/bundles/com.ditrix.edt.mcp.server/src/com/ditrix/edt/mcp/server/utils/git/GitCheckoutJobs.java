// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WorkHold;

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
        + "once the checkout is scheduled the job runs to its end."; //$NON-NLS-1$

    /** Where to look when an answer is lost or unclear. */
    public static final String WHAT_TO_CHECK = "list_git_branches shows the branch checked out now, and list_projects " //$NON-NLS-1$
        + "shows when EDT has loaded it (the project is ready)."; //$NON-NLS-1$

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
     * @param projectName the addressed project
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
            reached("The checkout is scheduled and may take up to " //$NON-NLS-1$
                + GitCheckoutSupport.CHECKOUT_TIMEOUT_SECONDS + " s. From here the job is not cancellable."); //$NON-NLS-1$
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
     * @param projects the projects the checkout rewrites ({@link WorkTreeProjects#rewrittenWith}): the job holds them
     * @param refreshing the progress line when the checkout ended and the workspace refresh starts
     * @param waitSeconds the validated per-call wait
     * @param work the work
     * @param notQueued the answer when the registry refuses the job, given why
     * @return the answer
     */
    public static String run(BackgroundJobAdmission admission, Call call, Collection<String> projects, String refreshing,
        int waitSeconds, Work work, UnaryOperator<String> notQueued)
    {
        AtomicReference<String> stage = new AtomicReference<>(call.accepted());
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.start(null, ProjectUse.REWRITE, projects, null,
                progress -> {
                    // A checkout or a refresh that outlives its wait keeps the projects until it ends.
                    try (WorkHold hold = WorkHold.enter(progress.retainSlot())) // NOSONAR a scope: it is only closed
                    {
                        return runWork(work, new Steps(progress, stage, refreshing));
                    }
                });
        }
        catch (RejectedExecutionException e)
        {
            return notQueued.apply(PlatformFailures.describe(e));
        }
        String jobId = submission.job().getId();
        if (!submission.admitted())
        {
            return notQueued.apply(activeJobReason(projects, submission.job()));
        }
        JobSnapshot latest = admission.await(jobId, waitSeconds);
        return render(call, stage.get(), latest);
    }

    /**
     * The refusal of a call while a job works on a project its checkout would rewrite, or {@code null}. Asked before
     * the call's own pre-checks: they would read a repository that job may be moving.
     *
     * @param projects the projects the checkout rewrites ({@link WorkTreeProjects#rewrittenWith})
     * @param notQueued the answer when the registry refuses the job, given why (as {@link #run} takes it)
     * @return the refusal, or {@code null} when no job holds the project
     */
    public static String activeJobRefusal(Collection<String> projects, UnaryOperator<String> notQueued)
    {
        return activeJobRefusal(BackgroundJobs.shared(), projects, notQueued);
    }

    /** {@link #activeJobRefusal(Collection, UnaryOperator)} over a given registry; package-visible for tests. */
    static String activeJobRefusal(BackgroundJobs jobs, Collection<String> projects,
        UnaryOperator<String> notQueued)
    {
        JobSnapshot active = BackgroundJobAdmission.activeProjectJob(jobs, ProjectUse.REWRITE, projects);
        return active == null ? null : notQueued.apply(activeJobReason(projects, active));
    }

    private static String activeJobReason(Collection<String> projects, JobSnapshot active)
    {
        String names = "'" + String.join("', '", projects) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return (projects.size() == 1 ? "project " + names : "one of the projects of the work tree (" + names + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " already has an active project job '" + active.getId() + "' (poll it with get_job_status)"; //$NON-NLS-1$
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
        return nothingChanged(tool, reason, McpConstants.NOTHING_RAN_RETRY_IS_SAFE);
    }

    static String nothingChanged(String tool, String reason, String advice)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, tool, reason) + " " //$NON-NLS-1$
            + advice).toJson();
    }
}
