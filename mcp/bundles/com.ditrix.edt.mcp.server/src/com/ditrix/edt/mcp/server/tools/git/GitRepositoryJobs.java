// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CommittedCancellation;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.utils.git.GitJobAnswer;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The job mode of {@code git fetch}, {@code pull}, {@code push} and {@code merge} (#1080). Initial checks and
 * consent happen in the call. The job takes the lock if needed, rechecks, runs Git and refreshes the workspace. A job
 * that ends within {@code waitSeconds} answers exactly as an inline command does; otherwise the answer is the
 * running job ({@link GitJobAnswer}) and {@code get_job_status} delivers that same answer.
 * <p>
 * A job holds its repository and every project of the work tree until its work has ended: another write command
 * there is refused, and a {@code fetch} or {@code push} keeps only a deletion off the projects. The start of the process is the
 * point of no return: a cancel before it changes nothing; after it {@code fetch} and {@code push} can be killed,
 * {@code pull} and {@code merge} cannot, because a kill would leave a half-updated work tree.
 */
final class GitRepositoryJobs
{
    private static final String FETCH = "fetch"; //$NON-NLS-1$

    private static final String PUSH = "push"; //$NON-NLS-1$

    /** The subcommands that run as a job. */
    static final Set<String> SUBCOMMANDS = Set.of(FETCH, "pull", PUSH, "merge"); //$NON-NLS-1$ //$NON-NLS-2$

    /** The most such a git process may run before it is killed, as for a clone. */
    static final long TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(GitClone.CLONE_TIMEOUT_SECONDS);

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
    private record Run(List<String> argv, File workTree, Supplier<String> recheck, GitRunControl control)
    {
        String subcommand()
        {
            return argv.get(1);
        }

        String safeCommand()
        {
            return GitRedaction.safeCommand(argv);
        }
    }

    static boolean runsAsJob(List<String> argv)
    {
        return SUBCOMMANDS.contains(argv.get(1));
    }

    /**
     * The refusal of a write command while a job holds its repository or, when the command rewrites files, a project of
     * the work tree; or {@code null}. Reading commands are never refused.
     *
     * @param argv the validated argument vector
     * @param workTree the repository's work tree
     * @param projectName the addressed project
     * @return the error JSON, or {@code null} when the command may run
     */
    String activeJobRefusal(List<String> argv, File workTree, String projectName)
    {
        return GitRepositoryCommand.destructiveForm(argv) == null ? null
            : OperationJob.busyRefusal(jobs, call(argv, workTree, projectName));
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
        Run run = new Run(argv, workTree, recheck, controls.get());
        try (var caller = LocationScrubber.asCaller(callerValues(argv))) // NOSONAR a scope: it is only closed
        {
            return OperationJob.run(jobs, call(argv, workTree, projectName), waitSeconds, cancellation(run),
                steps -> work(run, steps), job -> running(run, job.getId()));
        }
    }

    /** The registry keeps the values of the call that starts a job: a text for the server must not be among them. */
    private static List<String> callerValues(List<String> argv)
    {
        List<String> payloads = new ArrayList<>();
        List<String> safe = GitRedaction.withoutServerPayloads(argv, payloads);
        if (payloads.isEmpty())
        {
            return LocationScrubber.callerValues();
        }
        safe.add(String.join(" ", safe)); //$NON-NLS-1$
        return safe;
    }

    /** What the answers say about the job of a command, and what it holds. */
    private static OperationJob.Call call(List<String> argv, File workTree, String projectName)
    {
        String subcommand = argv.get(1);
        boolean rewrites = GitRefresh.changesWorkTree(argv);
        // The job budget bounds only the queue and the lock wait; a started git has its own limit.
        return new OperationJob.Call(GitCommand.NAME, "git " + subcommand, whatIsLeft(subcommand), //$NON-NLS-1$
            OperationJob.DEFAULT_BUDGET_MS, new OperationJob.Hold("this repository or a project of its work tree", //$NON-NLS-1$
                repositoryKey(workTree), rewrites ? ProjectUse.REWRITE : ProjectUse.REPOSITORY,
                rewrites ? WorkTreeProjects.rewrittenWith(workTree, projectName)
                    : WorkTreeProjects.insideWith(workTree, projectName)),
            Map.of(GitCommand.KEY_COMMAND, GitRedaction.safeCommand(argv)));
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

    // ==================== the job ====================

    private String work(Run run, OperationJob.Steps steps)
    {
        String json;
        try
        {
            json = runCommand(run, steps);
        }
        catch (RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly("git: job failed", e), null); //$NON-NLS-1$
            json = unfinished(run, ToolResult.error("Failed to run git. Check the repository and access " //$NON-NLS-1$
                + "permissions.").put(GitCommand.KEY_COMMAND, run.safeCommand()).toJson()); //$NON-NLS-1$
        }
        if (json == null || steps.cancelled() && !run.control().stopRequested())
        {
            return null; // a cancel or the budget won before git started: the registry has answered
        }
        if (run.control().stopRequested())
        {
            // A cancel that gave up waiting settled the job without this report.
            steps.cancellationResult(json);
        }
        run.control().finished(json);
        return json;
    }

    private String runCommand(Run run, OperationJob.Steps steps)
    {
        AtomicReference<String> refusal = new AtomicReference<>();
        String json = GitRepositoryCommand.runGitWith(run.argv(), run.workTree(), () -> {
            refusal.set(run.recheck().get());
            return refusal.get() == null && steps.commit("Preparing the git command."); //$NON-NLS-1$
        }, () -> runProcess(run, steps), change -> {
            if (GitRefresh.changesWorkTree(run.argv()))
            {
                steps.reached("git ended; the projects of the work tree are being refreshed."); //$NON-NLS-1$
                BoundedJob.Deadline deadline = new BoundedJob.Deadline(
                    TimeUnit.SECONDS.toMillis(GitCheckoutSupport.REFRESH_TIMEOUT_SECONDS));
                GitRefresh.refreshWorkTree(run.workTree(), deadline::remainingMs, change);
            }
        });
        return json == null ? refusal.get() : json;
    }

    private String runProcess(Run run, OperationJob.Steps steps)
    {
        GitRunControl control = run.control();
        if (control.stopRequested())
        {
            return cancelledBeforeStart(run);
        }
        String json;
        try
        {
            json = GitProcess.runGitProcess(run.argv(), run.workTree(), timeoutMillis, null, control.watch(),
                () -> steps.reached("git started.")); //$NON-NLS-1$
        }
        finally
        {
            // A killed git, or a child it started, may still write: the repository stays held until each has exited.
            control.watch().whenExited(steps.retainSlot());
        }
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

    private String running(Run run, String jobId)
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
}
