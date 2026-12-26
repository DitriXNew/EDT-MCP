/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitModelGuard;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;

/** Refreshes affected EDT projects under one shared wait budget. */
final class GitRefresh
{
    /** The subcommand whose {@code branch} form checks a new branch out ({@code git stash branch <name>}). */
    private static final String STASH = "stash"; //$NON-NLS-1$

    /** {@code git stash}'s subcommand that checks a new branch out. */
    private static final String STASH_BRANCH = "branch"; //$NON-NLS-1$

    private GitRefresh()
    {
    }

    /**
     * Subcommands that rewrite the WORKING TREE, after which the Eclipse workspace must be refreshed
     * so the model sees the new file state (the branch-switch path refreshes for the same reason).
     */
    private static final Set<String> WORKTREE_CHANGING =
        Set.of("checkout", "switch", "pull", "merge", "restore", "rebase", "reset", STASH, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "clean", "apply", "cherry-pick", "revert"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Subcommands that can change the branch a project's repository has checked out ({@code branch} through
     * {@code -m}/{@code -M} on the checked-out branch; {@code pull} through {@code --rebase} or a configured
     * {@code pull.rebase}, which detaches HEAD while the rebase runs and leaves it detached when it stops on a
     * conflict): they run under {@link BranchBindingLock}, the lock {@code set_branch_infobase}'s binding changes
     * take (#656), so none lands between a detach's re-check and EDT's write. {@code stash} joins them in its
     * {@code stash branch <name>} form, which checks a new branch out ({@link #changesBranch}). The rest of
     * {@link GitCommand#ALLOWED_SUBCOMMANDS} moves no branch: {@code merge}, {@code cherry-pick} and {@code revert} commit
     * on the checked-out branch, conflict or not; {@code fetch} never moves HEAD; {@code rebase} itself is not on
     * it.
     */
    private static final Set<String> BRANCH_CHANGING = Set.of("checkout", "switch", "branch", "pull"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ // NOSONAR git branch, not STASH_BRANCH

    /**
     * Whether this command can rewrite the working tree, so the Eclipse workspace must be refreshed
     * afterwards. Keyed on the SUBCOMMAND (the first token after {@code git}), matching the set the
     * branch tools already treat as checkout-like.
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a worktree-changing subcommand
     */
    static boolean changesWorkTree(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return false;
        }
        return WORKTREE_CHANGING.contains(argv.get(1));
    }

    /** Keep the existing refresh and job policies. Exempt only forms known to leave work tree files alone. */
    static void checkModels(List<String> argv, File workTree)
    {
        if (requiresSavedModels(argv))
        {
            GitModelGuard.checkCommand(workTree);
        }
    }

    static boolean requiresSavedModels(List<String> argv)
    {
        if (!changesWorkTree(argv))
        {
            return false;
        }
        if (argv.size() < 3)
        {
            return true;
        }
        String first = argv.get(2);
        boolean leavesFilesAlone = switch (argv.get(1))
        {
            case STASH -> Set.of("list", "show", "create", "store", "drop", "clear", "export", "import").contains(first); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            case "restore" -> indexOnlyRestore(argv); //$NON-NLS-1$
            case "pull" -> "--dry-run".equals(first) && argv.stream().skip(3).noneMatch(s -> s.startsWith("-")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "merge", "cherry-pick", "revert" -> argv.size() == 3 && "--quit".equals(first); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> false;
        };
        return !leavesFilesAlone;
    }

    /** A path or an option value named --staged proves nothing. Guard unknown options, including abbreviations. */
    private static boolean indexOnlyRestore(List<String> argv)
    {
        boolean staged = false;
        Iterator<String> tokens = argv.subList(2, argv.size()).iterator();
        while (tokens.hasNext())
        {
            String token = tokens.next();
            if ("--".equals(token)) //$NON-NLS-1$
            {
                break;
            }
            if ("--staged".equals(token) || "-S".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                staged = true;
            }
            else if ("--source".equals(token) || "-s".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                if (tokens.hasNext())
                {
                    tokens.next(); // the value of --source
                }
            }
            else if (token.startsWith("-") && !token.startsWith("--source=") && !token.startsWith("-s") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                && !"-q".equals(token) && !"--quiet".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return false;
            }
        }
        return staged;
    }

    /**
     * Whether this command can change the branch the repository has checked out, so it runs under
     * {@link BranchBindingLock} (#656): a {@link #BRANCH_CHANGING} subcommand, or {@code stash} with
     * {@code branch} among its arguments. {@code git stash branch <name> [<stash>]} checks a new branch out
     * (measured on git 2.35.1: "Switched to a new branch"); there {@code branch} must come right after
     * {@code stash} (an option before it makes git refuse the command), but any {@code branch} argument is
     * taken, so a version that parses the subcommand later is covered too - a pathspec or message spelled
     * {@code branch} is then merely serialized with the binding changes, which is harmless.
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a command that can move the checked-out branch
     */
    static boolean changesBranch(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return false;
        }
        String subcommand = argv.get(1);
        if (BRANCH_CHANGING.contains(subcommand))
        {
            return true;
        }
        return STASH.equals(subcommand) && argv.subList(2, argv.size()).contains(STASH_BRANCH);
    }

    /**
     * Whether this command switches the work tree to another branch - it can move the checked-out branch
     * ({@link #changesBranch}) AND rewrites the work tree ({@link #changesWorkTree}): {@code checkout}, {@code switch},
     * {@code pull}, {@code stash branch}. Such a command is a branch change of this server, with the reload lifecycle
     * of {@code switch_git_branch} (#922).
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a command that switches the work tree
     */
    static boolean switchesWorkTree(List<String> argv)
    {
        return changesBranch(argv) && changesWorkTree(argv);
    }

    /** How long the MCP call waits for the post-command workspace refresh before returning. */
    private static final long REFRESH_WAIT_SECONDS = 30;

    /**
     * Refreshes every workspace project inside {@code workTree} so Eclipse - and the EDT model built
     * on it - picks up the files git changed on disk. Runs on ANY outcome, not just a successful one:
     * a merge or cherry-pick that hit conflicts, failed late or timed out has usually already updated
     * the worktree. Best-effort: a failure is logged and never turned into a failed git result.
     *
     * <p>
     * After a branch-changing command the refresh runs while the caller still holds {@link BranchBindingLock}
     * (#656): it is where EDT's workspace catches up with the new branch, so no detach is re-checked and written
     * in the middle of it. A refresh that outlives its bounded wait is recorded as still running for the
     * refreshed projects until it ends ({@link #awaitRefresh}), and a detach for them refuses meanwhile.
     *
     * @param workTree the repository work tree whose projects must be refreshed
     * @param waitMillis how long each refresh may be waited for, asked right before the wait: what is left of the
     *            call ({@link #callWait}) or of the job's own refresh wait
     * @param change the branch change of this server the command made ({@link GitRefresh#changesBranch}), or {@code null}
     */
    static void refreshWorkTree(File workTree, LongSupplier waitMillis, GitCheckoutSupport.BranchChange change)
    {
        try
        {
            if (change != null)
            {
                // A branch change of this server (#922): the shared refresh refreshes the projects checked out with
                // the work tree and concludes the reload registration made before the command ran.
                change.refresh(waitMillis.getAsLong());
                // The projects of nested repositories are refreshed as before, outside the registration: their
                // files belong to another repository, and a failed refresh of one must not pin the switch's own.
                refreshProjects(outsideTheChange(WorkTreeProjects.inside(workTree), change.projects()), waitMillis,
                    true);
                return;
            }
            refreshProjects(WorkTreeProjects.inside(workTree), waitMillis, false);
        }
        catch (RuntimeException e) // NOSONAR the git command already succeeded; a refresh never fails it
        {
            // Enumerating the workspace can throw while it is closing. The contract above says a
            // refresh failure is logged and never turned into a failed git result - without this it
            // would propagate into execute()'s catch and discard an ALREADY SUCCESSFUL command.
            Log.error("git: refreshing the work tree after the command failed", e); //$NON-NLS-1$
        }
    }

    /**
     * The refresh wait of a command that holds its call open: at most {@link #REFRESH_WAIT_SECONDS}, and no more than
     * what is left of the call's {@link GitProcess#TIMEOUT_SECONDS} budget, started at {@code startedAt}.
     */
    static LongSupplier callWait(long startedAt)
    {
        return () -> Math.min(REFRESH_WAIT_SECONDS * 1000L,
            GitProcess.TIMEOUT_SECONDS * 1000L - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
    }

    /**
     * The projects of {@code inside} that the branch change did not register - those of nested repositories, whose
     * files the outer command does not check out (#922). Package-visible for tests.
     *
     * @param inside every workspace project inside the work tree
     * @param registered the projects the change registered ({@link WorkTreeProjects#checkedOutWith})
     * @return the rest, in order
     */
    static List<IProject> outsideTheChange(List<IProject> inside, List<IProject> registered)
    {
        List<String> names = WorkTreeProjects.names(registered);
        List<IProject> rest = new ArrayList<>();
        for (IProject project : inside)
        {
            if (project != null && !names.contains(project.getName()))
            {
                rest.add(project);
            }
        }
        return rest;
    }

    private static void refreshProjects(List<IProject> projects, LongSupplier waitMillis, boolean branchChanging)
    {
        if (projects.isEmpty())
        {
            return;
        }
        Job refresh = new Job("Refresh projects after a git command") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                for (IProject project : projects)
                {
                    if (monitor.isCanceled())
                    {
                        return Status.CANCEL_STATUS;
                    }
                    refreshProject(project, monitor);
                }
                return Status.OK_STATUS;
            }
        };
        refresh.setUser(false);
        McpJobs.schedule(refresh);
        try
        {
            // The Job keeps running after the wait expires, so the workspace still catches up - the caller
            // simply is not made to wait for it.
            awaitRefresh(refresh, waitMillis.getAsLong(), branchChanging, WorkTreeProjects.names(projects));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (OperationCanceledException e) // NOSONAR the refresh is best-effort
        {
            Log.error("git: the post-command refresh was cancelled", e); //$NON-NLS-1$
        }
    }

    /**
     * Waits for the post-command refresh. After a branch-changing command the wait goes through
     * {@link BranchBindingLock#awaitOrTrack}: a refresh that outlives it ({@code waitMillis <= 0} waits not at
     * all) is recorded as still running for {@code projects} until it ends, before the caller releases the lock.
     * After any other command it is a plain bounded join.
     *
     * @param refresh the scheduled refresh Job
     * @param waitMillis what is left of the call's budget for the wait
     * @param branchChanging whether the command could change the checked-out branch
     * @param projects the names of the projects the Job refreshes
     * @throws InterruptedException when the waiting thread was interrupted (the refresh is recorded first)
     */
    static void awaitRefresh(Job refresh, long waitMillis, boolean branchChanging, List<String> projects)
        throws InterruptedException
    {
        if (branchChanging)
        {
            BranchBindingLock.awaitOrTrack(refresh, waitMillis, () -> projects);
        }
        else if (waitMillis > 0)
        {
            refresh.join(waitMillis, null);
        }
    }

    private static void refreshProject(IProject project, IProgressMonitor monitor)
    {
        if (project == null || !project.exists())
        {
            return;
        }
        try
        {
            project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
        }
        catch (CoreException | RuntimeException e) // NOSONAR logged here, or it is lost in the Job
        {
            // RuntimeException too: inside a Job it would otherwise be swallowed by Eclipse's own
            // generic handler, and a shutdown-time failure would not show in THIS tool's log.
            Log.error("git: refreshing project '" + project.getName() //$NON-NLS-1$
                + "' after a worktree-changing command failed", e); //$NON-NLS-1$
        }
    }
}
