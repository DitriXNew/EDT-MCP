/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitModelGuard;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;

/** Commands on an existing repository share one preflight, consent and branch-lock sequence. */
final class GitRepositoryCommand
{
    private GitRepositoryCommand()
    {
    }

    /**
     * The subcommands whose ARGUMENTS may be written to the unattended-bypass audit line: their
     * grammar carries refs and paths - WHAT was destroyed - and no caller-authored message.
     * <p>
     * The distinction is needed because the two halves pull opposite ways. A message is the
     * caller's own text and can hold a token, so it must not reach a log; but
     * {@code restore --worktree <path>}, {@code branch -D <name>} and {@code checkout -- <path>}
     * destroy something and leave NO other record - no commit, no reflog entry, no remote - so
     * for those the audit line is the only place the target is written down at all, and a line
     * carrying just a subcommand and a character count would be evidence of nothing.
     * </p>
     * <p>
     * It is an ALLOW-list, so the default is redaction: a subcommand added to
     * {@link GitCommand#ALLOWED_SUBCOMMANDS} later is redacted until someone reads its grammar and puts it
     * here. {@code commit}, {@code tag}, {@code stash}, {@code merge} and {@code pull} are
     * deliberately absent - each accepts a message ({@code -m}, {@code -F}, or {@code stash save}
     * positionally), and the choice is per SUBCOMMAND rather than per invocation because judging
     * {@code tag -d} apart from {@code tag -m} means tracking git's per-option arity, which is
     * exactly the thing this class refuses to reimplement elsewhere. {@code push} and {@code fetch} are
     * absent for the same reason under a different spelling: {@code --push-option} /
     * {@code --server-option} transmit an arbitrary server-specific payload (a CI variable, say),
     * which is caller text and not a ref - and both leave their own trace anyway, in the
     * remote-tracking refs they move.
     * </p>
     */
    private static final Set<String> LOGGABLE_ARGUMENT_SUBCOMMANDS = Set.of(
        "restore", "checkout", "switch", "add", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "branch", "remote", "revert", "cherry-pick", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // init's accepted grammar is -q and a branch NAME (checkInitGrammar); its preview adds the
        // folder the repository is created in - a path, the record of where it happened.
        GitCommand.INIT,
        // clone's accepted grammar is a URL that may carry no credential (parseCommand refuses one),
        // a target directory, branch/remote names, a depth and a filter spec (checkCloneGrammar) - no
        // caller-authored message; the record of what was copied where.
        GitCommand.CLONE);

    /**
     * The subcommands that only READ. Everything else in {@link GitCommand#ALLOWED_SUBCOMMANDS} is
     * write-capable and therefore asks for consent - including a read-only FORM of one, such as
     * {@code remote -v} - see {@link #destructiveForm}.
     */
    private static final Set<String> READ_ONLY_SUBCOMMANDS = Set.of(
        "status", "diff", "log", "show", "blame", "ls-files", "rev-parse", "describe"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$

    static String execute(String projectName, List<String> argv, int waitSeconds)
    {
        GitRepositoryResolver.Resolution resolution = null;
        try
        {
            resolution = GitRepositoryResolver.resolve(projectName);
            if (!resolution.ok())
            {
                return resolution.errorJson();
            }
            Repository repo = resolution.repository();
            File workTree = repo.getWorkTree(); // NoWorkTreeException for a bare repo -> caught below
            // Every read-only refusal, behind ONE entry point so a test can drive it (see
            // preflightRefusal): a check reachable only from here would be pinned by nothing.
            String refusal = preflightRefusal(repo, argv, workTree);
            if (refusal != null)
            {
                return refusal;
            }
            GitRepositoryJobs jobs = new GitRepositoryJobs();
            refusal = jobs.activeJobRefusal(argv, workTree, projectName);
            if (refusal != null)
            {
                return refusal;
            }
            GitRefresh.checkModels(argv, workTree);
            // Consent LAST, after every read-only check has passed: a stale project name or a command
            // this tool would refuse anyway must fail on its own error, not sit in front of a human
            // (or burn the consent timeout) for a call that could never run.
            String consentError = requireConsentFor(argv);
            if (consentError != null)
            {
                return consentError;
            }
            if (GitRepositoryJobs.runsAsJob(argv))
            {
                return jobs.start(argv, workTree, projectName, waitSeconds, () -> recheck(projectName, argv, workTree));
            }
            // A job may have started while a human was deciding.
            refusal = jobs.activeJobRefusal(argv, workTree, projectName);
            if (refusal != null)
            {
                return refusal;
            }
            // The refresh budget starts HERE, not before the consent prompt: an operator taking a
            // minute to approve must not eat the wait the workspace refresh needs afterwards.
            long startedAt = System.nanoTime();
            // A command that rewrites the working tree changed files behind Eclipse's back: refresh the
            // project so the workspace - and the EDT model built on it - sees them. Refreshed on ANY
            // outcome of the process, not just success: a merge/cherry-pick/revert that hits conflicts, fails
            // late (e.g. while signing) or times out has usually ALREADY updated the index and worktree, and
            // leaving EDT stale after that is worse than a redundant refresh. Best-effort: a refresh
            // failure is logged, never turned into a failed git result. A branch-changing command keeps
            // the binding lock through it (runGit).
            boolean worktreeChanging = GitRefresh.changesWorkTree(argv);
            return runGitWith(argv, workTree, change -> {
                if (worktreeChanging)
                {
                    GitRefresh.refreshWorkTree(workTree, GitRefresh.callWait(startedAt), change);
                }
            });
        }
        catch (GitModelGuard.Refusal e)
        {
            return modelRefusal(argv, e);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error(GitFailureLog.typesOnly("git: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
        finally
        {
            if (resolution != null)
            {
                try
                {
                    resolution.closeIfOwned();
                }
                catch (RuntimeException e) // NOSONAR closing must never turn a good result into a thrown error
                {
                    Log.error("git: closing repository failed", e); //$NON-NLS-1$
                }
            }
        }
    }

    /**
     * The read-only refusals once more, right before a job starts git: the job may have waited, and the consent was
     * given for this work tree.
     */
    private static String recheck(String projectName, List<String> argv, File workTree)
    {
        GitRepositoryResolver.Resolution resolution = GitRepositoryResolver.resolve(projectName);
        if (!resolution.ok())
        {
            return resolution.errorJson();
        }
        try
        {
            Repository repo = resolution.repository();
            if (!workTree.equals(repo.getWorkTree()))
            {
                return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START,
                    "git " + argv.get(1), "project '" + projectName + "' belongs to another repository now") + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
            }
            return preflightRefusal(repo, argv, workTree);
        }
        finally
        {
            resolution.closeIfOwned();
        }
    }

    /**
     * Runs every READ-ONLY refusal a command must survive once the repository is known, and returns
     * the ready-to-send error JSON of the first one that fires.
     * <p>
     * The two checks share ONE package-visible entry point so the pre-run gauntlet is reachable from
     * a test. {@link #execute(String, List)} needs a resolved EDT project - and, past this point, a consent
     * gate that can ASK a human - so a check invoked only from inside it is pinned by nothing:
     * deleting it, or sliding it below the consent gate, would leave the whole suite green while a
     * poisoned remote printed verbatim. Everything here therefore leaves the repository untouched
     * and is answerable from it alone (the fail-closed path logs, nothing more), and
     * {@code execute()} keeps exactly one call to it.
     * <p>
     * The containment check runs FIRST: an operand outside the work tree is the cheaper and more
     * specific error, and it is about the command the caller just sent rather than about the
     * repository's stored state.
     * <p>
     * The stored-remote check is the one that cannot be replaced by masking, and it asks exactly
     * that: what {@link GitRedaction#redactCredentialUrls} would be ABLE to do to the value once git printed it.
     * A credential behind ASCII whitespace, behind a {@code ?} / {@code #}, or outside any
     * {@code scheme://} URL at all is invisible to that redaction (its userinfo scan stops at the
     * first three and never looks at the fourth; {@link GitRedaction#urlLimit} does not stop, but it only bounds
     * where one URL ends), so {@code remote -v} / {@code push} would print such a stored remote
     * verbatim; a raw control character is refused alongside them because the redaction masks
     * credentials and never removes a byte. {@link GitOutput#escapeControlBytes} spells MOST such bytes
     * {@code \xNN} on the way out - but NOT tab, LF or CR, which it deliberately keeps, and a stored
     * remote carrying one of those three is refused here all the same. Either way that escaping is a
     * safeguard on how the output RENDERS and does not lift this refusal: what is judged here is the
     * stored entry, and a control character can never occur in a legitimate remote address. The
     * remotes are read from the {@link Repository} this
     * call already holds - no extra git process is started for it.
     * <p>
     * {@link #requireConsentFor} deliberately stays OUT of this seam: it may block on a human, which
     * an unattended run - and a unit test - must never trigger, and it has to stay LAST anyway.
     *
     * @param repo the repository the command would run in
     * @param argv the validated argument vector ({@code argv[0]} is git)
     * @param workTree the repository work tree
     * @return the error JSON to hand back, or {@code null} when the command may proceed
     */
    static String preflightRefusal(Repository repo, List<String> argv, File workTree)
    {
        String outsideOperand = GitOperands.outsideRepositoryOperand(argv, workTree);
        if (outsideOperand != null)
        {
            return ToolResult.error(outsideOperand).toJson();
        }
        String storedRefusal = GitRemoteCheck.storedRemoteRefusal(repo, argv);
        if (storedRefusal != null)
        {
            return ToolResult.error(storedRefusal).toJson();
        }
        return null;
    }

    // ==================== exec ====================

    /**
     * Runs {@code argv} as a bounded external process in {@code workTree}, combining stdout+stderr,
     * capping the output and killing the process on a {@link GitProcess#TIMEOUT_SECONDS} timeout. Never prompts
     * (auth failures fail fast). The output stream is drained on a separate thread so a large output can
     * never deadlock the wait.
     * <p>
     * Every exit path below - success, non-zero, timeout, interrupt - takes its text from
     * {@link GitOutput#capture}, so what leaves here is credential-redacted and has its control bytes escaped
     * as {@code \xNN}. What that does and does not promise is stated at
     * {@link GitOutput#escapeControlBytes}.
     * <p>
     * A command that can change the checked-out branch ({@link GitRefresh#changesBranch}) runs under
     * {@link BranchBindingLock}, taken here - after the consent prompt, never across it - and held for the bounded
     * process and its bounded post-process step; one that waits {@link BranchBindingLock#WAIT_SECONDS} for it is
     * not run.
     */
    static String runGit(List<String> argv, File workTree)
    {
        return runGit(argv, workTree, null);
    }

    /**
     * {@link #runGit(List, File)}, then {@code afterProcess} (the workspace refresh, or {@code null}) once the
     * process has run, whatever its outcome - inside the lock when the command can change the checked-out branch,
     * so EDT's workspace catches up with the new branch before a detach can take the lock (#656). A command that
     * was not run, because the lock stayed busy, runs no step either.
     */
    static String runGit(List<String> argv, File workTree, Runnable afterProcess)
    {
        return runGitWith(argv, workTree, change -> {
            if (afterProcess != null)
            {
                afterProcess.run();
            }
        });
    }

    /**
     * {@link #runGit(List, File, Runnable)} with a step that receives the command's branch change: a command that can
     * change the checked-out branch is a branch change of this server (#922), registered as reloading before the
     * process runs ({@link GitCheckoutSupport.BranchChange}) - the same lifecycle {@code switch_git_branch} uses. The
     * step gets that change to refresh through ({@link GitCheckoutSupport.BranchChange#refresh}); one that did not
     * refresh leaves it held until the expiry. Every other command's step gets {@code null}.
     */
    static String runGitWith(List<String> argv, File workTree,
        Consumer<GitCheckoutSupport.BranchChange> afterProcess)
    {
        return runGitWith(argv, workTree, () -> true, () -> GitProcess.runGitProcess(argv, workTree), afterProcess);
    }

    /**
     * {@link #runGitWith(List, File, Consumer)} with the process and the admission of a job.
     *
     * @param admitted asked right before the process, inside the lock when the command takes it; {@code false} runs
     *            nothing
     * @param process runs the process and returns its result JSON
     * @return the result JSON, or {@code null} when the command was not admitted
     */
    static String runGitWith(List<String> argv, File workTree, BooleanSupplier admitted, Supplier<String> process,
        Consumer<GitCheckoutSupport.BranchChange> afterProcess)
    {
        if (!GitRefresh.changesBranch(argv))
        {
            if (!admitted.getAsBoolean())
            {
                return null;
            }
            return runAndRefresh(argv, process, afterProcess, null);
        }
        if (!BranchBindingLock.tryLock())
        {
            String safeCommand = GitRedaction.safeCommand(argv);
            return ToolResult.error("'" + safeCommand + "' was not run: " + BranchBindingLock.busyReason() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was changed; retry.") //$NON-NLS-1$
                .put(GitCommand.KEY_COMMAND, safeCommand).toJson();
        }
        try
        {
            if (!admitted.getAsBoolean())
            {
                return null;
            }
            if (!GitRefresh.switchesWorkTree(argv))
            {
                // Moves a ref without rewriting the work tree (git branch -f / -m): nothing for EDT to reload.
                return runAndRefresh(argv, process, afterProcess, null);
            }
            // Only the projects this repository checks out: a nested clone or submodule is another repository,
            // whose files the command does not rewrite (#922).
            GitCheckoutSupport.BranchChange change =
                GitCheckoutSupport.BranchChange.begin(WorkTreeProjects.checkedOutWith(workTree));
            return change.run(() -> runAndRefresh(argv, process, afterProcess, change));
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

    private static String runAndRefresh(List<String> argv, Supplier<String> process,
        Consumer<GitCheckoutSupport.BranchChange> afterProcess, GitCheckoutSupport.BranchChange change)
    {
        String output;
        try
        {
            output = process.get();
        }
        catch (GitModelGuard.Refusal e)
        {
            // The final check ran after registration but before ProcessBuilder.start(). No refresh or stale hold.
            if (change != null)
            {
                change.registration().release();
            }
            return modelRefusal(argv, e);
        }
        afterProcess.accept(change);
        if (change != null)
        {
            change.concludeWithoutRefresh();
        }
        return output;
    }

    private static String modelRefusal(List<String> argv, GitModelGuard.Refusal refusal)
    {
        return ToolResult.parse(refusal.nothingChanged("git " + argv.get(1))) //$NON-NLS-1$
            .put(GitCommand.KEY_COMMAND, GitRedaction.safeCommand(argv)).toJson();
    }

    /**
     * Asks the destructive-consent gate when the command is write-capable.
     *
     * @param argv the validated argument vector
     * @return an error JSON when consent was refused, or {@code null} when the command may run
     */
    private static String requireConsentFor(List<String> argv)
    {
        String destructiveForm = destructiveForm(argv);
        if (destructiveForm == null)
        {
            return null;
        }
        return requireConsent(destructiveForm, consentPreview(destructiveForm, argv));
    }

    /**
     * Asks the destructive-consent gate with {@code preview}.
     *
     * @param subcommand the validated subcommand for this session grant
     * @param preview what the human sees
     * @return an error JSON when consent was refused, or {@code null} when the command may run
     */
    static String requireConsent(String subcommand, ConsentPreview preview)
    {
        String operation = GitCommand.NAME + ":" + subcommand; //$NON-NLS-1$
        DestructiveConsentGate.ConsentDecision decision =
            DestructiveConsentGate.getInstance().requireConsent(operation, preview);
        if (decision == DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return null;
        }
        return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, operation)).toJson();
    }

    /**
     * The preview a human sees before a write-capable git command runs - and which the unattended
     * bypass audits.
     * <p>
     * The arguments are always shown in FULL: deciding whether to allow
     * {@code push --force origin main} means reading it. Whether they may also be WRITTEN DOWN is
     * decided per subcommand by {@link #LOGGABLE_ARGUMENT_SUBCOMMANDS} - refs and paths are the
     * record of what was destroyed, a message is the caller's own text and may hold a token.
     * </p>
     * <p>
     * A credential URL is a separate and stricter story: {@code parseCommand} refuses one outright
     * (userinfo, a {@code ?}/{@code #} credential, a transport helper, an unsafe scheme), so it
     * never reaches this method at all.
     * </p>
     *
     * @param destructiveForm the write-capable subcommand, as named by {@link #destructiveForm}
     * @param argv the validated argument vector ({@code argv[0]} is git)
     * @return the preview to put in front of the gate
     */
    static ConsentPreview consentPreview(String destructiveForm, List<String> argv)
    {
        String title = "git " + destructiveForm; //$NON-NLS-1$
        String subtitle = "'git " + destructiveForm + "' is a write-capable subcommand."; //$NON-NLS-1$ //$NON-NLS-2$
        List<String> arguments = List.of(renderArguments(argv.subList(1, argv.size())));
        return LOGGABLE_ARGUMENT_SUBCOMMANDS.contains(destructiveForm)
            ? new ConsentPreview(title, subtitle, 1, arguments)
            : ConsentPreview.withUnloggableNames(title, subtitle, 1, arguments);
    }

    /**
     * Renders an argument vector as ONE line without losing where each argument ended.
     * <p>
     * A plain join cannot do that: restoring the single path {@code a b} and restoring the two
     * paths {@code a} and {@code b} both flatten to {@code restore -- a b}, and since the audit
     * line is the ONLY record those operations leave, it would not say which files were
     * overwritten. So a token that holds whitespace, a quote, a backslash - or nothing at all -
     * is quoted the way a shell would show it, and every other token is passed through unchanged
     * so the common line stays exactly what the caller sent.
     * </p>
     *
     * @param arguments the argument tokens, without the leading {@code git}
     * @return a single line in which each token's boundaries survive
     */
    static String renderArguments(List<String> arguments)
    {
        StringBuilder line = new StringBuilder();
        for (String argument : arguments)
        {
            if (line.length() > 0)
            {
                line.append(' ');
            }
            if (argument.isEmpty() || argument.chars().anyMatch(
                c -> Character.isWhitespace(c) || c == '"' || c == '\\'))
            {
                line.append('"').append(argument.replace("\\", "\\\\").replace("\"", "\\\"")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    .append('"');
            }
            else
            {
                line.append(argument);
            }
        }
        return line.toString();
    }

    /**
     * Names the subcommand when it is WRITE-CAPABLE, or {@code null} when it only reads.
     * <p>
     * The rule is deliberately coarse: every WRITE-CAPABLE subcommand asks, only the read-only ones
     * are silent - so a read-only FORM of a write-capable subcommand ({@code remote -v},
     * {@code branch --list}, {@code stash list}) prompts too. Whether a
     * given {@code push}, {@code checkout} or {@code merge} actually destroys work depends on options
     * git resolves per subcommand, with bundles ({@code -fq}), attached values ({@code -bfeature})
     * and accepted abbreviations ({@code --forc}); every attempt to classify at that level both
     * missed real forms ({@code push +main:main}, {@code merge --abort} discarding conflict
     * resolutions) and prompted for safe ones. Under-asking loses work that git cannot bring back;
     * over-asking costs one click - or none, once the operator sets the destructive-consent level
     * (the preference, or {@code EDT_MCP_DESTRUCTIVE_CONSENT} at launch) for unattended use.
     * <p>
     * Reading never asks, so an agent can inspect the repository freely; for listing branches there
     * is the dedicated {@code list_git_branches} tool.
     *
     * @param argv the validated argument vector ({@code argv[0]} is git, {@code argv[1]} the subcommand)
     * @return the subcommand when it writes, or {@code null} when it only reads
     */
    static String destructiveForm(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return null;
        }
        String subcommand = argv.get(1);
        return READ_ONLY_SUBCOMMANDS.contains(subcommand) ? null : subcommand;
    }
}
