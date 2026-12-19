/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FileProbe;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.git.GitCloneStaging;
import com.ditrix.edt.mcp.server.utils.git.GitCloneTarget;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Background clone lifecycle, staging, cancellation and rollback. */
final class GitClone
{
    private static final String WAS_NOT_TOUCHED = "' was not touched."; //$NON-NLS-1$

    /** The most a clone may run before its process is killed: a large repository over a slow link. */
    static final long CLONE_TIMEOUT_SECONDS = 30L * 60;

    /**
     * How long the {@code clone} call itself waits for the job before it answers with the job id: a
     * clone that fails at once - no credentials, an unknown host - comes back in the same call.
     */
    static final int CLONE_CALL_WAIT_SECONDS = 20;

    /** Job budget on top of the clone's own limit: room to kill the process and take the partial clone back. */
    private static final long CLONE_CLEANUP_MARGIN_MILLIS = 60_000;

    /** The background-job registry a clone runs in. */
    private final BackgroundJobs jobs;

    /** Test seam: makes each clone's cancellation state. */
    java.util.function.Supplier<CloneControl> controls = CloneControl::new;

    /** A clone handler on the bundle-wide job registry. */
    GitClone()
    {
        this(BackgroundJobs.shared());
    }

    /** @param jobs the job registry a clone runs in (a test passes its own) */
    GitClone(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }

    // ==================== clone (#934) ====================

    /**
     * {@code git clone <url> <directory>} (#934): copies a remote repository into a NEW
     * directory, in a background job.
     * <p>
     * It takes no project - the target is the directory operand - so a {@code projectName} is refused
     * rather than ignored: it would suggest the clone lands in that project. The order is the one of the
     * other subcommands: every read-only refusal first ({@link GitCloneTarget#check}), consent LAST, and
     * the target judged once more after the prompt, since a human may take a while and the directory
     * can change meanwhile.
     *
     * @param projectName the {@code projectName} argument, which a clone must not carry
     * @param argv the validated argument vector ({@code git clone ...})
     * @return the result JSON: the clone's own result when it ends within
     *         {@link #CLONE_CALL_WAIT_SECONDS}, else the job to poll
     */
    String executeClone(String projectName, List<String> argv)
    {
        if (projectName != null && !projectName.isBlank())
        {
            return ToolResult.error("'git clone' takes no projectName: the repository goes into the " //$NON-NLS-1$
                + "directory named in the command ('clone <url> <directory>'), not into a project. Drop " //$NON-NLS-1$
                + "projectName and retry.").toJson(); //$NON-NLS-1$
        }
        try
        {
            GitCloneGrammar.CloneCommand clone = GitCloneGrammar.checkCloneGrammar(argv.subList(2, argv.size()));
            String rootProblem = targetRootProblem(clone.directory());
            if (rootProblem != null)
            {
                return ToolResult.error(rootProblem).toJson();
            }
            Path directory = Paths.get(clone.directory());
            GitCloneTarget.Checked target =
                GitCloneTarget.check(directory, GitCloneTarget.workspaceProjectFolders());
            if (!target.ok())
            {
                return ToolResult.error(target.refusal()).toJson();
            }
            String consentError = GitRepositoryCommand.requireConsent(GitCommand.CLONE, cloneConsentPreview(argv, clone, target));
            if (consentError != null)
            {
                return consentError;
            }
            String rootProblemAgain = targetRootProblem(clone.directory());
            if (rootProblemAgain != null)
            {
                return ToolResult.error(rootProblemAgain).toJson();
            }
            GitCloneTarget.Checked again =
                GitCloneTarget.check(directory, GitCloneTarget.workspaceProjectFolders());
            if (!again.ok())
            {
                return ToolResult.error(again.refusal()).toJson();
            }
            return startClone(argv, clone, again, TimeUnit.SECONDS.toMillis(CLONE_TIMEOUT_SECONDS),
                CLONE_CALL_WAIT_SECONDS);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error(GitFailureLog.typesOnly("git clone: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git clone. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * The clone target must lie under the Allowed roots, judged by name before anything probes it (a network share
     * outside them is refused without a connection) and then on its real location.
     */
    static String targetRootProblem(String directory)
    {
        return targetRootProblem(directory, FileProbe.SYSTEM);
    }

    /** Seam: {@code probe} answers every filesystem question the check asks. */
    static String targetRootProblem(String directory, FileProbe probe)
    {
        Path path;
        try
        {
            path = Paths.get(directory);
        }
        catch (InvalidPathException e)
        {
            return "The clone target '" + directory + "' is not a usable path. Name a new directory under Allowed " //$NON-NLS-1$ //$NON-NLS-2$
                + "roots in MCP preferences (mcpAllowedRoots)."; //$NON-NLS-1$
        }
        return WorkspacePaths.allowedRootProblem(path, "The clone target '" + directory + "'", probe); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** How long a cancel waits for the clone's own rollback before answering - below the registry's 30 s handler guard. */
    static final long CLONE_CANCEL_WAIT_MILLIS = 25_000;

    /** How long the rollback waits, after the kill, for git and every child it saw to exit before deleting anything. */
    static final long CLONE_EXIT_WAIT_MILLIS = 15_000;

    /** What cancel_job's preview says a cancel of a clone does. */
    static final String CLONE_CANCEL_PREVIEW = "Cancelling a running git clone kills its git process and every " //$NON-NLS-1$
        + "child process it saw, and removes the partial clone from the staging directory it was written to; " //$NON-NLS-1$
        + "the target directory is not touched. A clone that has already finished is left in place."; //$NON-NLS-1$

    /**
     * Starts a checked clone as a background job and waits up to {@code waitSeconds} for it: the seam
     * the process tests drive, past the consent prompt.
     * <p>
     * The target is CLAIMED for the clone ({@link GitCloneTarget#claim}), so a second clone of this server
     * into the same directory is refused. The job never queues (it is admitted only while a worker is
     * free) and COMMITS before it creates anything ({@code tryCommit}): from then on a cancel goes through
     * the clone's own handler ({@link CloneControl#cancel}), which kills git and returns the rollback
     * report as the job's cancellation result. A job cancelled before it committed did nothing.
     *
     * @param argv the validated argument vector
     * @param clone its parsed operands
     * @param target the checked target
     * @param timeoutMillis the clone's limit
     * @param waitSeconds how long this call waits for the job
     * @return the result JSON
     */
    String startClone(List<String> argv, GitCloneGrammar.CloneCommand clone, GitCloneTarget.Checked target, long timeoutMillis,
        int waitSeconds)
    {
        Path directory = target.real();
        GitCloneTarget.Claim claim = GitCloneTarget.claim(directory);
        if (claim == null)
        {
            return ToolResult.error("Another clone of this server is running into '" + directory //$NON-NLS-1$
                + "' (or a directory inside it or around it), or is still being cleaned up. Wait for that " //$NON-NLS-1$
                + "job to end (get_job_status) or name another directory.").toJson(); //$NON-NLS-1$
        }
        boolean handedOver = false;
        try
        {
            List<String> display = new ArrayList<>(argv);
            display.set(2 + clone.directoryIndex(), directory.toString());
            String safeCommand = GitRedaction.redactCredentialUrls(String.join(" ", display)); //$NON-NLS-1$
            CloneControl control = controls.get();
            control.claim.set(claim);
            AtomicReference<String> outcome = new AtomicReference<>();
            BackgroundJobs.JobSnapshot started;
            try
            {
                started = jobs.start(GitCommand.NAME, timeoutMillis + CLONE_CLEANUP_MARGIN_MILLIS, jobs.getWorkerThreads(),
                    "Cloning " + GitRedaction.redactCredentialUrls(clone.url()) + " into " + directory + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    BackgroundJobs.CancellationCapability.of(CLONE_CANCEL_PREVIEW, control::cancel),
                    progress -> {
                        try
                        {
                            if (!progress.tryCommit())
                            {
                                return null; // cancelled before anything was created
                            }
                            long limit = Math.max(1L,
                                Math.min(timeoutMillis, progress.remainingMillis() - CLONE_CLEANUP_MARGIN_MILLIS));
                            CloneRun result = cloneThroughStaging(argv, clone, target, control, limit);
                            outcome.set(result.json());
                            if (control.stopRequested())
                            {
                                // A cancel that gave up waiting settled the job without this report:
                                // hand it in now, so the poller still learns what was (not) removed.
                                progress.cancellationResult(result.json());
                            }
                            if (!result.success())
                            {
                                throw new BackgroundJobs.MarkedFailure(result.failure(), null);
                            }
                            progress.add("Cloned into " + directory + "."); //$NON-NLS-1$ //$NON-NLS-2$
                            return result.json();
                        }
                        finally
                        {
                            claim.close();
                        }
                    });
            }
            catch (java.util.concurrent.RejectedExecutionException e)
            {
                return ToolResult.error("The clone could not start: the background-job registry is full or " //$NON-NLS-1$
                    + "stopping. Nothing was cloned; poll the running jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
            }
            if (started == null)
            {
                return ToolResult.error("The clone could not start: every background worker is busy with " //$NON-NLS-1$
                    + "another job. Nothing was cloned; retry when one of them has ended (get_job_status).").toJson(); //$NON-NLS-1$
            }
            handedOver = true;
            String jobId = started.getId();
            claim.bindTo(() -> {
                BackgroundJobs.JobSnapshot snapshot = jobs.get(jobId);
                return snapshot != null && (snapshot.getStatus() == BackgroundJobs.Status.RUNNING || snapshot.isClaimed());
            });
            BackgroundJobs.JobSnapshot latest = BackgroundJobPolling.await(jobs, jobId, waitSeconds);
            return GitCloneResult.renderClone(latest, jobId, outcome.get(), safeCommand, directory);
        }
        finally
        {
            if (!handedOver)
            {
                claim.close();
            }
        }
    }

    /**
     * Clones into a staging directory this run creates ({@link GitCloneStaging#createStaging}) and, when
     * git succeeded and no cancel won first, moves the clone into the target
     * ({@link GitCloneStaging#install}). Anything else - a git failure, the limit, a cancel - takes the
     * staging directory back, and only after git and every child it saw are confirmed gone; the target
     * is never touched. The seam the process tests drive directly.
     *
     * @param argv the validated argument vector (its directory operand is replaced by the staging path)
     * @param clone its parsed operands
     * @param target the checked target
     * @param control the run's cancellation state
     * @param timeoutMillis the process limit
     * @return the outcome
     */
    CloneRun cloneThroughStaging(List<String> argv, GitCloneGrammar.CloneCommand clone, GitCloneTarget.Checked target,
        CloneControl control, long timeoutMillis)
    {
        Path directory = target.real();
        List<String> display = new ArrayList<>(argv);
        display.set(2 + clone.directoryIndex(), directory.toString());
        String safeCommand = GitRedaction.redactCredentialUrls(String.join(" ", display)); //$NON-NLS-1$
        GitCloneStaging.Staging staging;
        try
        {
            staging = GitCloneStaging.createStaging(target);
        }
        catch (IOException | RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly("git clone: creating the staging directory failed", e), null); //$NON-NLS-1$
            control.conclude();
            boolean replaced = e instanceof GitCloneStaging.StagingReplacedException;
            String error = replaced
                ? "The clone could not start: " + e.getMessage() + ". git was not started; the target '" + directory //$NON-NLS-1$ //$NON-NLS-2$
                    + WAS_NOT_TOUCHED
                : "The clone could not start: its staging directory beside '" + directory //$NON-NLS-1$
                    + "' could not be created (" + e.getClass().getSimpleName() + "). Nothing was written; " //$NON-NLS-1$ //$NON-NLS-2$
                    + "check that this user may create a directory there, then retry."; //$NON-NLS-1$
            String json = ToolResult.error(error).put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_DIRECTORY, directory.toString())
                .put(GitCommand.KEY_CLEANED_UP, !replaced).toJson();
            control.finished(json);
            return new CloneRun(false, json, error);
        }
        GitCloneTarget.Claim held = control.claim.get();
        if (held != null)
        {
            // No other clone of this server may target a path inside this staging directory meanwhile.
            held.coverStaging(staging.path());
        }
        List<String> run = new ArrayList<>(argv);
        run.set(2 + clone.directoryIndex(), staging.repository().toString());
        AtomicBoolean exitedZero = new AtomicBoolean();
        control.beforeGit.run();
        // git is handed the staging path only while it is provably this run's container: a link or junction
        // swapped in for it would make git write wherever that points.
        boolean replacedBeforeGit = !staging.unchanged();
        String json;
        if (replacedBeforeGit)
        {
            control.conclude();
            String error = "The staging directory '" + staging.path() + "' was replaced by something else (a link, " //$NON-NLS-1$ //$NON-NLS-2$
                + "a junction or another directory) before git started, so git was not started and nothing in it " //$NON-NLS-1$
                + "was touched; check that path by hand. The target '" + directory + WAS_NOT_TOUCHED; //$NON-NLS-1$
            String refused = ToolResult.error(error).put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_DIRECTORY, directory.toString())
                .put(GitCommand.KEY_CLEANED_UP, false).toJson();
            control.finished(refused);
            return new CloneRun(false, refused, error);
        }
        json = control.stopRequested() ? ToolResult.error("git was not started.").toJson() //$NON-NLS-1$
            : GitProcess.runGitProcess(run, staging.path().getParent().toFile(), timeoutMillis, result -> exitedZero.set(true),
                control.watch());
        control.afterGit.run();
        return finishClone(target, staging, control, safeCommand, json, exitedZero.get());
    }

    private static CloneRun finishClone(GitCloneTarget.Checked target, GitCloneStaging.Staging staging,
        CloneControl control, String safeCommand, String json, boolean exitedZero)
    {
        Path directory = target.real();
        // A registry shutdown interrupts this thread; the rollback must still wait and pause, and the flag
        // goes back afterwards.
        boolean interrupted = Thread.interrupted();
        try
        {
            boolean treeGone = control.watch().awaitExit(CLONE_EXIT_WAIT_MILLIS);
            String notInstalled = null;
            if (exitedZero && treeGone && control.conclude())
            {
                control.beforeInstall.accept(staging);
                GitCloneStaging.Installed installed = GitCloneStaging.install(staging, target);
                notInstalled = installed.refusal();
                if (installed.ok())
                {
                    JsonObject result = JsonParser.parseString(json).getAsJsonObject();
                    result.addProperty(GitCommand.KEY_COMMAND, safeCommand);
                    result.addProperty(GitCommand.KEY_DIRECTORY, directory.toString());
                    result.addProperty(GitCommand.KEY_NEXT_STEP, GitCloneResult.cloneNextStep(directory));
                    List<String> warnings = new ArrayList<>(GitCloneTarget.formatWarnings(directory));
                    if (installed.stagingLeftover() != null)
                    {
                        // The clone is in place; only its emptied staging directory could not be removed.
                        warnings.add("The clone is in place, but its emptied staging directory '" //$NON-NLS-1$
                            + installed.stagingLeftover() + "' could not be removed: delete it by hand."); //$NON-NLS-1$
                    }
                    if (!warnings.isEmpty())
                    {
                        result.add(GitCommand.KEY_WARNINGS, GsonProvider.get().toJsonTree(warnings));
                    }
                    String success = GsonProvider.toJson(result);
                    control.finished(success);
                    return new CloneRun(true, success, null);
                }
            }
            boolean cancelled = !control.conclude() && control.stopRequested();
            return rollBack(json, notInstalled, staging, directory, safeCommand, treeGone, cancelled, control);
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Takes a clone's staging directory back and builds the failure answer. */
    private static CloneRun rollBack(String processJson, String notInstalled, GitCloneStaging.Staging staging,
        Path directory, String safeCommand, boolean treeGone, boolean cancelled, CloneControl control)
    {
        boolean clean = treeGone && staging.remove();
        String cleanup;
        if (clean)
        {
            cleanup = " The partial clone was removed (it was written to the staging directory '" + staging.path() //$NON-NLS-1$
                + "'); the target '" + directory + WAS_NOT_TOUCHED; //$NON-NLS-1$
        }
        else if (!treeGone)
        {
            cleanup = " git (or a child process it started) had not exited " + CLONE_EXIT_WAIT_MILLIS / 1000 //$NON-NLS-1$
                + " s after it was killed, so nothing was removed: delete the staging directory '" + staging.path() //$NON-NLS-1$
                + "' by hand once it has. The target '" + directory + WAS_NOT_TOUCHED; //$NON-NLS-1$
        }
        else
        {
            cleanup = " The partial clone could not be removed: delete the staging directory '" + staging.path() //$NON-NLS-1$
                + "' by hand. The target '" + directory + WAS_NOT_TOUCHED; //$NON-NLS-1$
        }
        JsonObject result = JsonParser.parseString(processJson).getAsJsonObject();
        String error;
        if (notInstalled != null)
        {
            error = "git cloned successfully, but " + notInstalled; //$NON-NLS-1$
        }
        else
        {
            error = result.has(McpKeys.ERROR) ? result.get(McpKeys.ERROR).getAsString() : "git clone failed."; //$NON-NLS-1$
        }
        if (cancelled)
        {
            error = "The clone was cancelled (cancel_job) and its git process was killed. " + error; //$NON-NLS-1$
        }
        error += cleanup;
        result.addProperty("success", false); //$NON-NLS-1$
        result.addProperty(McpKeys.ERROR, error);
        result.addProperty(GitCommand.KEY_COMMAND, safeCommand);
        result.addProperty(GitCommand.KEY_DIRECTORY, directory.toString());
        result.addProperty(GitCommand.KEY_CLEANED_UP, clean);
        String output = result.has(GitCommand.KEY_OUTPUT) ? result.get(GitCommand.KEY_OUTPUT).getAsString() : ""; //$NON-NLS-1$
        String failure = output.isBlank() ? error : error + "\n\ngit output:\n\n" + fenced(output); //$NON-NLS-1$
        String json = GsonProvider.toJson(result);
        control.finished(json);
        return new CloneRun(false, json, failure);
    }

    /**
     * The state a clone's cancellation and its worker decide over, so exactly one of them wins (#934,
     * review round 1): either the worker CONCLUDES first - it is about to install a clone git finished,
     * or has failed on its own - and a later cancel leaves it alone, or the cancel STOPS it first, and
     * the worker then takes the staging directory back however git ended, an exit 0 included.
     * <p>
     * The test seams of this class are plain fields: production never writes them, and a test sets them
     * before it calls the run seam on its own thread, or before the clone job starts (the job's scheduling
     * publishes them to the worker that reads them).
     */
    static final class CloneControl
    {
        private enum State
        {
            RUNNING, STOPPING, CONCLUDED
        }

        private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
        private final GitProcessTree.ProcessWatch watch;

        /** How long a cancel waits for the rollback; a test shortens it. */
        volatile long cancelWaitMillis = CLONE_CANCEL_WAIT_MILLIS;

        /** The target's claim, extended to the staging directory once it exists (null in a direct test run). */
        private final AtomicReference<GitCloneTarget.Claim> claim = new AtomicReference<>();

        /** Test seam: runs once the staging directory exists, before it is proved and handed to git. */
        Runnable beforeGit = () -> { };

        /** Test seam: runs after git succeeded, right before the install, with the staging directory. */
        java.util.function.Consumer<GitCloneStaging.Staging> beforeInstall = staging -> { };

        /** Test seam: runs right after git's process has ended, before the worker concludes. */
        Runnable afterGit = () -> { };

        CloneControl()
        {
            this(new GitProcessTree.ProcessWatch());
        }

        /** @param watch the process watch (a test passes one whose processes do not exit) */
        CloneControl(GitProcessTree.ProcessWatch watch)
        {
            this.watch = watch;
        }
        private final java.util.concurrent.CompletableFuture<String> report = new java.util.concurrent.CompletableFuture<>();

        /** @return {@code true} when the worker concluded before any cancel (the cancel then leaves it alone) */
        boolean conclude()
        {
            return state.compareAndSet(State.RUNNING, State.CONCLUDED) || state.get() == State.CONCLUDED;
        }

        /** @return {@code true} once a cancel has won */
        boolean stopRequested()
        {
            return state.get() == State.STOPPING;
        }

        GitProcessTree.ProcessWatch watch()
        {
            return watch;
        }

        /** Publishes the run's final answer to a cancel waiting for it. */
        void finished(String json)
        {
            report.complete(json);
        }

        /**
         * Stops a running clone: wins the state for the cancel and kills git and every child it saw.
         *
         * @return {@code false} when the worker had already concluded
         */
        boolean requestStop()
        {
            if (!state.compareAndSet(State.RUNNING, State.STOPPING))
            {
                return false;
            }
            watch.killAll();
            return true;
        }

        /**
         * cancel_job's handler: stops a running clone - kills git and every child it saw - and waits
         * for the worker's rollback, whose report becomes the job's cancellation result.
         */
        BackgroundJobs.CommittedCancellation cancel()
        {
            if (!requestStop())
            {
                return BackgroundJobs.CommittedCancellation.notStopped("The clone had already finished (or failed on " //$NON-NLS-1$
                    + "its own) when the cancellation arrived, so nothing was stopped or removed; the job's own " //$NON-NLS-1$
                    + "result says where it stands."); //$NON-NLS-1$
            }
            try
            {
                String json = report.get(cancelWaitMillis, TimeUnit.MILLISECONDS);
                JsonObject result = JsonParser.parseString(json).getAsJsonObject();
                boolean clean = result.has(GitCommand.KEY_CLEANED_UP) && result.get(GitCommand.KEY_CLEANED_UP).getAsBoolean();
                String message = result.has(McpKeys.ERROR) ? result.get(McpKeys.ERROR).getAsString() : "The clone was stopped."; //$NON-NLS-1$
                return clean ? BackgroundJobs.CommittedCancellation.stopped(message, json)
                    : BackgroundJobs.CommittedCancellation.stopInitiated(message, json);
            }
            catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e)
            {
                return BackgroundJobs.CommittedCancellation.stopInitiated("git was killed, but the clone's rollback " //$NON-NLS-1$
                    + "had not finished within " + cancelWaitMillis / 1000 + " s; poll get_job_status: the rollback " //$NON-NLS-1$ //$NON-NLS-2$
                    + "report becomes the job's result when it ends.", null); //$NON-NLS-1$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return BackgroundJobs.CommittedCancellation.stopInitiated("git was killed; the wait for the clone's " //$NON-NLS-1$
                    + "rollback was interrupted.", null); //$NON-NLS-1$
            }
        }
    }

    /** {@code text} in a Markdown code fence longer than any backtick run inside it. */
    private static String fenced(String text)
    {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++)
        {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(Math.max(3, longest + 1)); //$NON-NLS-1$
        return fence + "\n" + text + (text.endsWith("\n") ? "" : "\n") + fence; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** What a clone's run ended with. */
    static final class CloneRun
    {
        private final boolean success;
        private final String json;
        private final String failure;

        CloneRun(boolean success, String json, String failure)
        {
            this.success = success;
            this.json = json;
            this.failure = failure;
        }

        /** @return {@code true} when the clone is in place */
        boolean success()
        {
            return success;
        }

        /** @return the result JSON */
        String json()
        {
            return json;
        }

        /** @return the failure as the job reports it (with git's output), or {@code null} */
        String failure()
        {
            return failure;
        }
    }

    /**
     * The preview a human sees before {@code git clone} runs: the URL (it carries no credential -
     * {@link GitCommand#parseCommand} refuses one) and the target's full REAL path, which is what is being
     * decided and what git is given.
     *
     * @param argv the validated argument vector
     * @param clone its parsed operands
     * @param target the checked target
     * @return the preview
     */
    static ConsentPreview cloneConsentPreview(List<String> argv, GitCloneGrammar.CloneCommand clone, GitCloneTarget.Checked target)
    {
        return new ConsentPreview("git " + GitCommand.CLONE, //$NON-NLS-1$
            "'git clone' downloads the repository '" + GitRedaction.redactCredentialUrls(clone.url()) + "' into " //$NON-NLS-1$ //$NON-NLS-2$
                + "the new directory '" //$NON-NLS-1$
                + target.real() + "'.", //$NON-NLS-1$
            1, List.of(target.real().toString(), GitRepositoryCommand.renderArguments(argv.subList(1, argv.size()))));
    }
}
