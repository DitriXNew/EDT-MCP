/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.util.List;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryBoundary;

/** Initialization in an EDT project folder that has no repository yet. */
final class GitInit
{
    private GitInit()
    {
    }

    /** {@code git init}'s long option for the initial branch, spelled in full. */
    private static final String INITIAL_BRANCH_OPTION = "--initial-branch"; //$NON-NLS-1$

    /**
     * What a successful {@code init} leaves to the user. Connecting the project to EGit is EGit's
     * {@code ConnectProviderOperation}, an internal ({@code x-friends}) API, so this tool does not do it.
     */
    static final String INIT_NEXT_STEP = "The repository is created but EDT does not use it yet: connect the " //$NON-NLS-1$
        + "project with Team -> Share Project -> Git in EDT (it finds this repository in the project " //$NON-NLS-1$
        + "folder), then commit."; //$NON-NLS-1$

    /**
     * {@code git init} for a project (#934): creates a repository in the project's own folder.
     * <p>
     * It cannot take the path every other subcommand takes, because that path starts by resolving
     * the repository and there is none yet. In its place {@link GitRepositoryBoundary#resolveInitTarget}
     * resolves the project folder and REFUSES when the project already belongs to a repository - an
     * EGit mapping or a {@code .git} up the tree - since {@code init} there would nest one repository
     * in another. Then the same order as {@link GitRepositoryCommand#execute}: consent last, the bounded process, and the
     * workspace refresh, which here makes Eclipse see the new {@code .git} folder.
     * <p>
     * EGit is not connected: its {@code ConnectProviderOperation} is internal API ({@code x-friends}),
     * so a successful answer names that step instead ({@link #INIT_NEXT_STEP}).
     *
     * @param projectName the EDT project whose folder becomes the work tree
     * @param argv the validated argument vector ({@code git init ...})
     * @return the result JSON
     */
    static String executeInit(String projectName, List<String> argv)
    {
        try
        {
            GitRepositoryBoundary.InitTarget target = GitRepositoryBoundary.resolveInitTarget(projectName);
            if (!target.ok())
            {
                return target.errorJson();
            }
            File folder = target.folder();
            String consentError = GitRepositoryCommand.requireConsent(GitCommand.INIT, initConsentPreview(argv, folder));
            if (consentError != null)
            {
                return consentError;
            }
            long startedAt = System.nanoTime();
            // No branch change: init moves no branch, so it refreshes like every non-branch command (null).
            return runInit(argv, folder, () -> GitRefresh.refreshWorkTree(folder, startedAt, null));
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Log.error(GitFailureLog.typesOnly("git init: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git init. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Runs a validated {@code git init} in {@code folder}, then {@code afterProcess}; a successful
     * answer carries {@link #INIT_NEXT_STEP}. The seam the process tests drive: everything
     * {@link #executeInit} adds before it needs an EDT project or a human.
     *
     * @param argv the validated argument vector ({@code git init ...})
     * @param folder the project folder to create the repository in
     * @param afterProcess the workspace refresh, or {@code null}
     * @return the result JSON
     */
    static String runInit(List<String> argv, File folder, Runnable afterProcess)
    {
        // Straight to the process: init changes no branch ({@link GitRefresh#changesBranch} is false for it), so
        // there is no binding lock to take and no branch change to register.
        String output = GitProcess.runGitProcess(argv, folder, result -> result.put(GitCommand.KEY_NEXT_STEP, INIT_NEXT_STEP));
        if (afterProcess != null)
        {
            afterProcess.run();
        }
        return output;
    }

    /**
     * The preview a human sees before {@code git init} runs. Unlike the other subcommands' preview
     * it names the FOLDER: what is being decided is where a repository appears, and the command
     * alone ({@code init -b main}) does not say that.
     *
     * @param argv the validated argument vector ({@code git init ...})
     * @param folder the project folder the repository is created in
     * @return the preview to put in front of the gate
     */
    static ConsentPreview initConsentPreview(List<String> argv, File folder)
    {
        return new ConsentPreview("git " + GitCommand.INIT, //$NON-NLS-1$
            "'git init' creates a new git repository (a '.git' folder) in the project folder '" + folder //$NON-NLS-1$
                + "'. Files already there stay untouched and untracked.", //$NON-NLS-1$
            1, argv.size() > 2 ? List.of(folder.getPath(), GitRepositoryCommand.renderArguments(argv.subList(1, argv.size())))
                : List.of(folder.getPath()));
    }

    /**
     * Refuses anything in a {@code git init} command but the two options it may carry here.
     * <p>
     * An ALLOW-list, unlike the deny-list every other subcommand gets: {@code init} takes no
     * operand this tool would want (the repository goes in the project folder, nowhere else), and
     * most of its options put the repository elsewhere or make it one the EDT side cannot use, so
     * listing the good ones is both shorter and safe by default:
     * <ul>
     * <li>{@code -q} / {@code --quiet};</li>
     * <li>{@code -b <name>} / {@code --initial-branch=<name>}, also {@code -b<name>},
     * {@code --initial-branch <name>} and a cluster such as {@code -qb <name>} - the letters are read
     * the way git reads them, so everything after {@code b} is the name.</li>
     * </ul>
     * Refused: a directory operand, {@code --bare} and {@code --separate-git-dir} (the repository
     * would not be the project folder's), {@code --shared} (permissions), {@code --object-format}
     * (a SHA-256 repository: the bundled JGit 6.8 opens one but cannot read a single object - measured
     * as {@code MissingObjectException} on the first commit), {@code --template} (already blocked for
     * every subcommand), and any other or abbreviated option. A branch name must not start with
     * {@code -} (it would read as a forgotten value) and must make a valid ref under
     * {@code refs/heads/}.
     *
     * @param args the tokens after {@code init}
     * @throws GitCommand.CommandRejectedException naming the token and what is accepted instead
     */
    static void checkInitGrammar(List<String> args) throws GitCommand.CommandRejectedException
    {
        for (int i = 0; i < args.size(); i++)
        {
            String token = args.get(i);
            if ("-q".equals(token) || "--quiet".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            if (INITIAL_BRANCH_OPTION.equals(token))
            {
                i++;
                checkInitialBranch(i < args.size() ? args.get(i) : null);
                continue;
            }
            if (token.startsWith(INITIAL_BRANCH_OPTION + '='))
            {
                checkInitialBranch(token.substring(INITIAL_BRANCH_OPTION.length() + 1));
                continue;
            }
            i = checkShortOption(token, args, i);
        }
    }

    private static int checkShortOption(String token, List<String> args, int index)
        throws GitCommand.CommandRejectedException
    {
        if (token.startsWith("--")) //$NON-NLS-1$
        {
            throw initOptionRefused(GitCommand.safeToken(token));
        }
        if (token.length() < 2 || token.charAt(0) != '-')
        {
            throw new GitCommand.CommandRejectedException("'git init' takes no directory or other operand here: " //$NON-NLS-1$
                + "the repository is always created in the project's own folder (projectName). Drop " //$NON-NLS-1$
                + "the operand; to create it elsewhere, use a project located there."); //$NON-NLS-1$
        }
        return checkInitCluster(token, args, index);
    }

    /**
     * One short-option cluster of {@code git init}: any number of {@code q}, then optionally
     * {@code b}, whose value is the rest of the cluster or, when that is empty, the next token.
     *
     * @return the index of the last token consumed
     */
    private static int checkInitCluster(String token, List<String> args, int index)
        throws GitCommand.CommandRejectedException
    {
        for (int c = 1; c < token.length(); c++)
        {
            char letter = token.charAt(c);
            if (letter == 'q')
            {
                continue;
            }
            if (letter == 'b')
            {
                String attached = token.substring(c + 1);
                if (!attached.isEmpty())
                {
                    checkInitialBranch(attached);
                    return index;
                }
                int next = index + 1;
                checkInitialBranch(next < args.size() ? args.get(next) : null);
                return next;
            }
            throw initOptionRefused("-" + letter); //$NON-NLS-1$
        }
        return index;
    }

    /** Refuses an initial branch name that is missing, looks like an option, or is not a valid branch. */
    private static void checkInitialBranch(String name) throws GitCommand.CommandRejectedException
    {
        if (name == null || name.isEmpty() || name.startsWith("-")) //$NON-NLS-1$
        {
            throw new GitCommand.CommandRejectedException("'git init -b' / '--initial-branch' needs a branch name " //$NON-NLS-1$
                + "right after it, e.g. 'init -b main'; the name must not start with '-'."); //$NON-NLS-1$
        }
        // 'HEAD' passes the ref-name rules and git 2.35 creates refs/heads/HEAD from it (measured), a
        // branch 'git branch' itself refuses to name - so it is refused here.
        if (Constants.HEAD.equals(name) || !Repository.isValidRefName(Constants.R_HEADS + name))
        {
            throw new GitCommand.CommandRejectedException("The initial branch name given to 'git init' is not a " //$NON-NLS-1$
                + "valid git branch name (no spaces, control characters, '..', '~', '^', ':', '?', '*', " //$NON-NLS-1$
                + "'[' or '\\', and it must not end with '/' or '.lock'). Pass a plain name such as 'main'."); //$NON-NLS-1$
        }
    }

    private static GitCommand.CommandRejectedException initOptionRefused(String option)
    {
        return new GitCommand.CommandRejectedException("The option '" + option + "' is not accepted for 'git init'. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Only -q/--quiet and -b <name>/--initial-branch=<name> are, spelled in full: the " //$NON-NLS-1$
            + "repository is always the project folder's own (no --bare, --separate-git-dir), " //$NON-NLS-1$
            + "--shared changes file permissions, and --object-format=sha256 makes a repository " //$NON-NLS-1$
            + "the git integration in EDT cannot read."); //$NON-NLS-1$
    }
}
