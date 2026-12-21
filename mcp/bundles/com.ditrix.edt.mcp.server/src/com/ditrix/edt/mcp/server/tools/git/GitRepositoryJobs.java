// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CommittedCancellation;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.utils.git.GitJobAnswer;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The job mode of {@code git fetch}, {@code pull}, {@code push} and {@code merge} (#1080). Every refusal and the
 * consent answer in the call; the branch-binding lock, the process and the workspace refresh run as a job. A job
 * that ends within {@code waitSeconds} answers exactly as an inline command does; otherwise the answer is the
 * running job ({@link GitJobAnswer}) and {@code get_job_status} delivers that same answer.
 * <p>
 * A job holds its repository, and a {@code pull} or {@code merge} also every project of the work tree, until its
 * work has ended: another write command there is refused. The start of the process is the point of no return: a
 * cancel before it changes nothing; after it {@code fetch} and {@code push} can be killed, {@code pull} and
 * {@code merge} cannot, because a kill would leave a half-updated work tree.
 */
final class GitRepositoryJobs
{
    private static final String FETCH = "fetch"; //$NON-NLS-1$

    private static final String PUSH = "push"; //$NON-NLS-1$

    /** The subcommands that run as a job. */
    static final Set<String> SUBCOMMANDS = Set.of(FETCH, "pull", PUSH, "merge"); //$NON-NLS-1$ //$NON-NLS-2$

    /** The most such a git process may run before it is killed, as for a clone. */
    static final long TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(GitClone.CLONE_TIMEOUT_SECONDS);

    /** The job budget: it bounds only the queue and the lock wait; a started git has its own limit. */
    private static final long START_BUDGET_MILLIS = TimeUnit.MINUTES.toMillis(10);

    private final BackgroundJobs jobs;

    /** Test seam: the limit of the git process. */
    long timeoutMillis = TIMEOUT_MILLIS;

    /** Test seam: makes each run's cancellation state. */
    Supplier<GitRunControl> controls = () -> new GitRunControl(new GitProcessTree.ProcessWatch());

    GitRepositoryJobs()
    {
        this(BackgroundJobs.shared());
    }

    /** @param jobs the job registry (a test passes its own) */
    GitRepositoryJobs(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }

    /** One command: what its job runs and what the job shares with the call that started it. */
    private record Run(List<String> argv, File workTree, Supplier<String> recheck, GitRunControl control,
        AtomicReference<String> outcome)
    {
        String subcommand()
        {
            return argv.get(1);
        }

        String safeCommand()
        {
            return GitRedaction.redactCredentialUrls(String.join(" ", argv)); //$NON-NLS-1$
        }
    }

    static boolean runsAsJob(List<String> argv)
    {
        return SUBCOMMANDS.contains(argv.get(1));
    }

    /**
     * The refusal of a write command while a job holds its repository (or, for a {@code pull} or {@code merge}, a
     * project of the work tree), or {@code null}. Reading commands are never refused.
     *
     * @param argv the validated argument vector
     * @param workTree the repository's work tree
     * @param projectName the addressed project
     * @return the error JSON, or {@code null} when the command may run
     */
    String activeJobRefusal(List<String> argv, File workTree, String projectName)
    {
        if (GitRepositoryCommand.destructiveForm(argv) == null)
        {
            return null;
        }
        JobSnapshot active = admission(argv.get(1)).activeJob(repositoryKey(workTree),
            heldProjects(argv, workTree, projectName));
        return active == null ? null : busy(argv, active);
    }

    /**
     * Starts a checked and allowed command as a job and waits up to {@code waitSeconds} for it.
     *
     * @param argv the validated argument vector
     * @param workTree the repository's work tree
     * @param projectName the addressed project
     * @param waitSeconds the validated per-call wait
     * @param recheck asked right before git starts, since the job may have waited: an error JSON refuses the command
     * @return the command's answer, or the running job
     */
    String start(List<String> argv, File workTree, String projectName, int waitSeconds, Supplier<String> recheck)
    {
        Run run = new Run(argv, workTree, recheck, controls.get(), new AtomicReference<>());
        BackgroundJobAdmission admission = admission(run.subcommand());
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission.start(repositoryKey(workTree), heldProjects(argv, workTree, projectName),
                cancellation(run), progress -> work(run, progress));
        }
        catch (RejectedExecutionException e)
        {
            return notStarted(run.subcommand(), PlatformFailures.describe(e));
        }
        if (!submission.admitted())
        {
            return busy(argv, submission.job());
        }
        return answer(run, submission.job().getId(), admission.await(submission.job().getId(), waitSeconds));
    }

    private BackgroundJobAdmission admission(String subcommand)
    {
        return new BackgroundJobAdmission(jobs, GitCommand.NAME,
            "Accepted git " + subcommand + "; it waits for its turn.", START_BUDGET_MILLIS, //$NON-NLS-1$ //$NON-NLS-2$
            new TimeoutMessages(notStarted(subcommand, "the job waited " + START_BUDGET_MILLIS / 60_000 //$NON-NLS-1$
                + " minutes for its turn"), //$NON-NLS-1$
                "git " + subcommand + " is still running; it is killed after " + timeoutMillis / 60_000 //$NON-NLS-1$ //$NON-NLS-2$
                    + " minutes.")); //$NON-NLS-1$
    }

    /** The repository, however its folder is spelled. */
    private static Path repositoryKey(File workTree)
    {
        try
        {
            return workTree.toPath().toRealPath();
        }
        catch (IOException e)
        {
            return workTree.toPath().toAbsolutePath().normalize();
        }
    }

    private static Set<String> heldProjects(List<String> argv, File workTree, String projectName)
    {
        if (!runsAsJob(argv) || !GitRefresh.changesWorkTree(argv))
        {
            return Set.of();
        }
        Set<String> projects = new LinkedHashSet<>(WorkTreeProjects.names(WorkTreeProjects.checkedOutWith(workTree)));
        projects.add(projectName);
        return projects;
    }

    // ==================== the job ====================

    private Object work(Run run, ProgressReporter progress) throws MarkedFailure
    {
        String json;
        try
        {
            json = runCommand(run, progress);
        }
        catch (RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly("git: job failed", e), null); //$NON-NLS-1$
            json = unfinished(run, ToolResult.error("Failed to run git. Check the repository and access " //$NON-NLS-1$
                + "permissions.").put(GitCommand.KEY_COMMAND, run.safeCommand()).toJson()); //$NON-NLS-1$
        }
        if (json == null || progress.isCancellationRequested() && !run.control().stopRequested())
        {
            return null; // a cancel or the budget won before git started: the registry has answered
        }
        run.outcome().set(json);
        if (run.control().stopRequested())
        {
            // A cancel that gave up waiting settled the job without this report.
            progress.cancellationResult(json);
        }
        run.control().finished(json);
        if (ToolResult.isErrorPayload(json))
        {
            throw new MarkedFailure(json, MutationMarkers.markerOf(json));
        }
        return json;
    }

    private String runCommand(Run run, ProgressReporter progress)
    {
        AtomicReference<String> refusal = new AtomicReference<>();
        String json = GitRepositoryCommand.runGitWith(run.argv(), run.workTree(), () -> {
            refusal.set(run.recheck().get());
            return refusal.get() == null && progress.tryCommit();
        }, () -> {
            progress.add("git started."); //$NON-NLS-1$
            return runProcess(run);
        }, change -> {
            if (GitRefresh.changesWorkTree(run.argv()))
            {
                progress.add("git ended; the projects of the work tree are being refreshed."); //$NON-NLS-1$
                BoundedJob.Deadline deadline = new BoundedJob.Deadline(
                    TimeUnit.SECONDS.toMillis(GitCheckoutSupport.REFRESH_TIMEOUT_SECONDS));
                GitRefresh.refreshWorkTree(run.workTree(), deadline::remainingMs, change);
            }
        });
        return json == null ? refusal.get() : json;
    }

    private String runProcess(Run run)
    {
        GitRunControl control = run.control();
        if (control.stopRequested())
        {
            return cancelledBeforeStart(run);
        }
        String json = GitProcess.runGitProcess(run.argv(), run.workTree(), timeoutMillis, null, control.watch());
        return control.conclude() ? unfinished(run, json) : stopped(run, json);
    }

    /** A git that started and gave no exit code was killed midway: the answer says what that may have left. */
    private static String unfinished(Run run, String json)
    {
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        if (!ToolResult.isErrorPayload(json) || result.has(GitCommand.KEY_EXIT_CODE)
            || !run.control().watch().hasStarted())
        {
            return json;
        }
        return withError(run, result, result.get(McpKeys.ERROR).getAsString());
    }

    /** The report of a run cancel_job stopped; a git that had succeeded by then keeps its own answer. */
    private static String stopped(Run run, String json)
    {
        if (!ToolResult.isErrorPayload(json))
        {
            return json;
        }
        boolean gone = run.control().watch().awaitExit(GitRunControl.EXIT_WAIT_MILLIS);
        return withError(run, JsonParser.parseString(json).getAsJsonObject(), "'" + run.safeCommand() //$NON-NLS-1$
            + "' was cancelled (cancel_job) and its git process was killed" //$NON-NLS-1$
            + (gone ? "." : ", but git or a child process it started has not exited yet.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String withError(Run run, JsonObject result, String error)
    {
        result.addProperty(McpKeys.ERROR, error + " " + whatIsLeft(run.subcommand())); //$NON-NLS-1$
        String json = GsonProvider.toJson(result);
        return FETCH.equals(run.subcommand()) ? json : MutationMarkers.markErrorWithUnknownMutationOutcome(json);
    }

    /** What a git killed midway may have left, and what to check. */
    private static String whatIsLeft(String subcommand)
    {
        return switch (subcommand)
        {
            case FETCH -> "Refs it had already updated stay updated; repeating the fetch is safe."; //$NON-NLS-1$
            case PUSH -> "Whether the remote accepted the update is not known: run 'fetch' and compare your branch " //$NON-NLS-1$
                + "with the remote one before pushing again."; //$NON-NLS-1$
            default -> "The work tree and the index may be half-updated: check 'status' before anything else " //$NON-NLS-1$
                + "('merge --abort' undoes an unfinished merge)."; //$NON-NLS-1$
        };
    }

    // ==================== cancellation ====================

    /** fetch and push can be killed; pull and merge declare no stop, so cancel_job refuses once git started. */
    private static CancellationCapability cancellation(Run run)
    {
        if (GitRefresh.changesWorkTree(run.argv()))
        {
            return null;
        }
        return CancellationCapability.of("Cancelling a running git " + run.subcommand() //$NON-NLS-1$
            + " kills its git process and every child process it saw. " + whatIsLeft(run.subcommand()), //$NON-NLS-1$
            () -> run.control().cancel(new GitRunControl.Wording(
                "git had already ended when the cancellation arrived, so nothing was stopped; the job's own result " //$NON-NLS-1$
                    + "says how it ended.", //$NON-NLS-1$
                "git was killed, but had not ended yet. " + whatIsLeft(run.subcommand()), //$NON-NLS-1$
                "git was killed; the wait for its end was interrupted. " + whatIsLeft(run.subcommand())), //$NON-NLS-1$
                json -> settled(run, json)));
    }

    private static CommittedCancellation settled(Run run, String json)
    {
        if (!ToolResult.isErrorPayload(json))
        {
            return CommittedCancellation.notStopped("git " + run.subcommand() //$NON-NLS-1$
                + " finished successfully before the cancellation could stop it."); //$NON-NLS-1$
        }
        String message = JsonParser.parseString(json).getAsJsonObject().get(McpKeys.ERROR).getAsString();
        return run.control().watch().awaitExit(0) ? CommittedCancellation.stopped(message, json)
            : CommittedCancellation.stopInitiated(message, json);
    }

    private static String cancelledBeforeStart(Run run)
    {
        return ToolResult.error("'" + run.safeCommand() + "' was cancelled before git started. " //$NON-NLS-1$ //$NON-NLS-2$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(GitCommand.KEY_COMMAND, run.safeCommand()).toJson();
    }

    // ==================== answers ====================

    /** The answer of the call that started the job. */
    private String answer(Run run, String jobId, JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome("The git " + run.subcommand() + " job " + jobId //$NON-NLS-1$ //$NON-NLS-2$
                + " is no longer available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " //$NON-NLS-1$ //$NON-NLS-2$
                + whatIsLeft(run.subcommand())).put(GitCommand.KEY_COMMAND, run.safeCommand()).toJson();
        }
        if (latest.getStatus() == BackgroundJobs.Status.RUNNING)
        {
            return GitJobAnswer.running(jobId).put(GitCommand.KEY_COMMAND, run.safeCommand())
                .put(GitCommand.KEY_NEXT_STEP, "git " + run.subcommand() + " runs in the background (up to " //$NON-NLS-1$ //$NON-NLS-2$
                    + timeoutMillis / 60_000 + " minutes). Poll get_job_status with this jobId until it ends; do not " //$NON-NLS-1$
                    + "send the command again meanwhile - write commands for this repository are refused until then. " //$NON-NLS-1$
                    + (GitRefresh.changesWorkTree(run.argv())
                        ? "cancel_job stops it only before git starts: after that the work tree is being rewritten." //$NON-NLS-1$
                        : "cancel_job kills git.")) //$NON-NLS-1$
                .toJson();
        }
        String outcome = run.outcome().get();
        if (outcome != null)
        {
            return outcome;
        }
        if (latest.getStatus() == BackgroundJobs.Status.CANCELLED)
        {
            return cancelledBeforeStart(run);
        }
        return ToolResult.isErrorPayload(latest.getErrorMessage()) ? latest.getErrorMessage()
            : BackgroundJobPolling.failedAnswer(latest);
    }

    private static String busy(List<String> argv, JobSnapshot holder)
    {
        String safeCommand = GitRedaction.redactCredentialUrls(String.join(" ", argv)); //$NON-NLS-1$
        String reason = "the " + holder.getOwningTool() + " job " + holder.getId() //$NON-NLS-1$ //$NON-NLS-2$
            + " is still working on this repository or a project of its work tree"; //$NON-NLS-1$
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "'" + safeCommand + "'", reason) //$NON-NLS-1$ //$NON-NLS-2$
            + " " + McpConstants.NOTHING_RAN + " " + McpConstants.RETRY_SAME_CALL //$NON-NLS-1$ //$NON-NLS-2$
            + " when that job has ended (get_job_status).").put(GitCommand.KEY_COMMAND, safeCommand).toJson(); //$NON-NLS-1$
    }

    private static String notStarted(String subcommand, String reason)
    {
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "git " + subcommand, reason) //$NON-NLS-1$
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
    }
}
