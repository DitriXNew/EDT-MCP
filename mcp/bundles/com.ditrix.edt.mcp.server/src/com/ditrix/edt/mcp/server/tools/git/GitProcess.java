/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Launches non-interactive git and bounds the lifetimes of the process and its children. */
final class GitProcess
{
    private GitProcess()
    {
    }

    /** Wall-clock bound for the git process; a stalled network op is killed at this point. */
    static final long TIMEOUT_SECONDS = 120;

    /** Milliseconds to wait for the output drain thread after the process itself has ended. */
    static final long DRAIN_JOIN_MILLIS = 1000;

    /** {@link GitRepositoryCommand#runGit}'s process, under {@link BranchBindingLock} when the subcommand needs it. */
    static String runGitProcess(List<String> argv, File workTree)
    {
        return runGitProcess(argv, workTree, null);
    }

    /**
     * {@link #runGitProcess(List, File)}, with {@code onSuccess} given the result of a process that exited 0
     * before it is serialised - how a subcommand adds a field of its own ({@link GitInit#runInit}).
     */
    static String runGitProcess(List<String> argv, File workTree, Consumer<ToolResult> onSuccess)
    {
        return runGitProcess(argv, workTree, TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS), onSuccess, null);
    }

    /**
     * {@link #runGitProcess(List, File, Consumer)} with its own limit - {@code clone} runs far longer than
     * the {@link #TIMEOUT_SECONDS} of a call ({@link GitClone#CLONE_TIMEOUT_SECONDS}, inside a background job) - and,
     * for a clone, a {@link GitProcessTree.ProcessWatch} that records the process and the children seen (or {@code null}).
     */
    static String runGitProcess(List<String> argv, File workTree, long timeoutMillis, Consumer<ToolResult> onSuccess,
        GitProcessTree.ProcessWatch watch)
    {
        return runGitProcess(argv, workTree, timeoutMillis, onSuccess, watch, null);
    }

    /** A repository job reports a start only after the final model check and a successful process launch. */
    static String runGitProcess(List<String> argv, File workTree, long timeoutMillis, Consumer<ToolResult> onSuccess,
        GitProcessTree.ProcessWatch watch, Runnable onStarted)
    {
        // Started BEFORE hardenEnv (inside processFor): that call may run the core.sshCommand probe,
        // whose own timeout would otherwise be added to the command's - a stalled config would push a
        // fetch past the 120 s the guide promises.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long timeoutSeconds = TimeUnit.MILLISECONDS.toSeconds(timeoutMillis);
        ProcessBuilder builder = GitEnvironment.processFor(argv, workTree);

        // Echoed back in every result and error: redacted like the output, so a credential that
        // reached argv through a spelling the parser allows cannot ride the 'command' field out.
        String safeCommand = GitRedaction.safeCommand(argv);
        Process process = null;
        Thread drain = null;
        // Snapshotted WHILE git runs: once the parent exits its children are re-parented and
        // process.descendants() no longer reports them, so a late capture would find nothing.
        List<ProcessHandle> descendants = new ArrayList<>();
        boolean drainFinished = false;
        GitOutput.OutputBuffer out = new GitOutput.OutputBuffer();
        try
        {
            // Consent, queueing, the branch lock and even the environment probe can all take time.
            GitRefresh.checkModels(argv, workTree);
            process = builder.start();
            if (watch != null)
            {
                watch.started(process);
            }
            if (onStarted != null)
            {
                onStarted.run();
            }
            process.getOutputStream().close(); // no stdin
            final Process started = process;
            drain = new Thread(() -> GitOutput.drainBounded(started, out), "git-output-drain"); //$NON-NLS-1$
            drain.setDaemon(true);
            drain.start();

            if (!GitProcessTree.awaitExit(process, descendants, deadline))
            {
                GitProcessTree.killTree(process, deadline); // shares the call's budget, not a fresh one
                closeQuietly(process.getInputStream()); // unblock a drain a survivor still feeds
                drain.join(DRAIN_JOIN_MILLIS);
                drainFinished = !drain.isAlive();
                GitOutput.Capture captured = GitOutput.capture(out, drainFinished);
                ToolResult timeout = ToolResult.error("'" + safeCommand + "' timed out after " + timeoutSeconds //$NON-NLS-1$ //$NON-NLS-2$
                    + " seconds and was killed. Check network connectivity / the remote, or run a smaller " //$NON-NLS-1$
                    + "command."); //$NON-NLS-1$
                attachOutput(timeout, safeCommand, captured, argv, workTree);
                return timeout.toJson();
            }
            drain.join(DRAIN_JOIN_MILLIS);
            drainFinished = !drain.isAlive();
            int exitCode = process.exitValue();
            GitOutput.Capture captured = GitOutput.capture(out, drainFinished);
            ToolResult result = exitCode == 0
                ? ToolResult.success()
                : ToolResult.error("git exited with code " + exitCode + " for '" + safeCommand //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. See 'output' for git's own message."); //$NON-NLS-1$
            result.put(GitCommand.KEY_EXIT_CODE, exitCode);
            attachOutput(result, safeCommand, captured, argv, workTree);
            if (exitCode == 0 && onSuccess != null)
            {
                onSuccess.accept(result);
            }
            return result.toJson();
        }
        catch (IOException e)
        {
            Log.error(GitFailureLog.typesOnly("git: process failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git. Check the git installation and repository access.") //$NON-NLS-1$
                .put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_OUTPUT,
                    GitRedaction.redactServerPayloads(GitOutput.snapshot(out), argv)).toJson();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt(); // restore the interrupt flag
            // Carries the output like every other exit path: an interrupt can land AFTER git already
            // produced everything, and dropping it would hide what actually happened.
            GitOutput.Capture captured = GitOutput.capture(out, false);
            ToolResult interrupted = ToolResult.error("'" + safeCommand + "' was interrupted."); //$NON-NLS-1$ //$NON-NLS-2$
            attachOutput(interrupted, safeCommand, captured, argv, workTree);
            return interrupted.toJson();
        }
        finally
        {
            if (process != null)
            {
                cleanUp(process, descendants, deadline, watch, drain);
            }
        }
    }

    private static void attachOutput(ToolResult result, String safeCommand, GitOutput.Capture captured,
        List<String> argv, File workTree)
    {
        result.put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_OUTPUT,
            withoutLocations(GitRedaction.redactServerPayloads(captured.text, argv), argv, workTree));
        if (captured.truncated)
        {
            result.put(GitCommand.KEY_TRUNCATED, true);
        }
    }

    /** {@code init} prints a computed path and git's own messages only: its whole output is scrubbed by known roots. */
    static final java.util.Set<String> LOCATION_SUBCOMMANDS = java.util.Set.of(GitCommand.INIT);

    /**
     * The {@code rev-parse} options that print a location of this host; with one of them its whole output is scrubbed.
     * {@code --show-cdup} and {@code --show-prefix} print relative paths and are not here.
     */
    static final java.util.Set<String> REV_PARSE_LOCATION_OPTIONS = java.util.Set.of("--show-toplevel", "--git-dir", //$NON-NLS-1$ //$NON-NLS-2$
        "--absolute-git-dir", "--git-common-dir", "--git-path", "--show-superproject-working-tree", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "--resolve-git-dir", "--shared-index-path"); //$NON-NLS-1$ //$NON-NLS-2$

    /** How git starts a diagnostic line; its message language is pinned to C by {@link GitEnvironment}. */
    private static final java.util.regex.Pattern DIAGNOSTIC = java.util.regex.Pattern.compile(
        "^(?:fatal|error|warning|hint): "); //$NON-NLS-1$

    /**
     * The folders of this host that git itself prints are replaced by name, except what the command passed: the
     * whole output of the {@link #LOCATION_SUBCOMMANDS} and of a {@code rev-parse} with one of the
     * {@link #REV_PARSE_LOCATION_OPTIONS}, and elsewhere only git's diagnostic lines
     * ({@code fatal:}, {@code error:}, {@code warning:}, {@code hint:}). Every other line is passed through byte for
     * byte: git mixes repository content and stored configuration on arbitrary lines.
     */
    static String withoutLocations(String output, List<String> argv, File workTree)
    {
        if (output == null || output.isEmpty())
        {
            return output;
        }
        List<LocationScrubber.Root> repository = workTree == null ? List.of()
            : List.of(LocationScrubber.Root.of(workTree.getAbsolutePath(), LocationScrubber.REPOSITORY));
        LocationScrubber scrubber = LocationScrubber.current(repository);
        List<String> operands = argv.size() > 1 ? argv.subList(1, argv.size()) : List.of();
        if (argv.size() > 1 && (LOCATION_SUBCOMMANDS.contains(argv.get(1))
            || ("rev-parse".equals(argv.get(1)) && argv.stream().anyMatch(REV_PARSE_LOCATION_OPTIONS::contains)))) //$NON-NLS-1$
        {
            return scrubber.scrub(output, operands);
        }
        StringBuilder out = new StringBuilder(output.length());
        int start = 0;
        while (start < output.length())
        {
            int newline = output.indexOf('\n', start);
            int end = newline < 0 ? output.length() : newline + 1;
            String line = output.substring(start, end);
            out.append(DIAGNOSTIC.matcher(line).lookingAt() ? scrubber.scrub(line, operands) : line);
            start = end;
        }
        return out.toString();
    }

    private static void cleanUp(Process process, List<ProcessHandle> descendants, long deadline,
        GitProcessTree.ProcessWatch watch, Thread drain)
    {
        GitProcessTree.captureDescendants(process, descendants);
        // Kill the parent when it is still running (an early return / exception), and in any
        // case the descendants captured while it ran: a hook, filter, credential helper or ssh
        // wrapper can BACKGROUND a child that inherits the output pipe and outlives git.
        if (process.isAlive())
        {
            GitProcessTree.killTree(process, deadline);
        }
        // Always the captured handles too: a child that DETACHED before this point is no
        // longer a descendant of the parent, so killTree alone would leave it running.
        GitProcessTree.killAll(descendants, deadline);
        if (watch != null)
        {
            watch.saw(descendants);
        }
        if (drain != null && drain.isAlive())
        {
            // Something still holds the write end, so the drain would block forever. Closing
            // our read end ends that thread; a re-parented grandchild we can no longer
            // identify is out of reach, but it costs us no thread and no pipe from here on.
            closeQuietly(process.getInputStream());
        }
    }

    /** Closes a stream, ignoring any failure - used only to unblock a reader. */
    static void closeQuietly(java.io.Closeable stream)
    {
        try
        {
            stream.close();
        }
        catch (IOException e) // NOSONAR closing is best-effort: the reader is what matters
        {
            Log.error("git: closing the output pipe failed", e); //$NON-NLS-1$
        }
    }

}
