/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport.changesBranch;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jgit.api.CheckoutResult;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;
import com.ditrix.edt.mcp.server.utils.McpJobs;

/** Coordinates workspace refresh and the reload registration after a checkout. */
final class GitCheckoutRefresh
{
    private GitCheckoutRefresh()
    {
    }

    /**
     * The projects a successful checkout must refresh: the addressed {@code project} first, then every other
     * project in the repository's work tree, each once.
     * <p>
     * Issue #922: a checkout runs from the work tree's ROOT, so it rewrites the files of every project in it. Only
     * the addressed project used to be refreshed. A sibling that is not shared with EGit (its
     * {@code BranchOperation} then refreshes nothing) depended on Eclipse's automatic refresh to notice the
     * change at all - which EDT turns on but a bare Eclipse leaves off - and kept the previous branch in its model
     * until then; the write gate cannot see a change no refresh has reported. The {@code git} tool refreshes the
     * same set after its own branch-changing commands ({@link WorkTreeProjects}).
     *
     * @param addressed the project the checkout was requested for
     * @param inWorkTree the open projects inside the repository's work tree
     * @return the projects to refresh, the addressed one first, without duplicates (never {@code null})
     */
    static List<IProject> projectsToRefresh(IProject addressed, Collection<IProject> inWorkTree)
    {
        List<IProject> projects = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (addressed != null)
        {
            projects.add(addressed);
            names.add(addressed.getName());
        }
        for (IProject project : inWorkTree)
        {
            if (project != null && !names.contains(project.getName()))
            {
                projects.add(project);
                names.add(project.getName());
            }
        }
        return projects;
    }

    /**
     * Refreshes {@code projects} ({@code IResource.DEPTH_INFINITE}) after a successful checkout, in its own Job that
     * the caller - holding {@link BranchBindingLock} - waits for at most {@code timeoutMillis}. Never fails the
     * checkout: a refresh failure is caught, logged and worded; a refresh that outlives the wait is recorded as a
     * branch change still running ({@link BranchBindingLock#awaitOrTrack}) and worded as well.
     *
     * @param projects the projects to refresh ({@link #projectsToRefresh})
     * @param timeoutMillis how long to wait for the refresh
     * @return a short note for {@link com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport.CheckoutOutcome#refreshWarning()}, or {@code null} when the refresh ended cleanly
     */
    static String refreshAfterCheckout(List<IProject> projects, long timeoutMillis,
        CheckoutReloads.Registration reload)
    {
        AtomicReference<String> failure = new AtomicReference<>();
        Job refresh = scheduleRefresh(projects, reload, failure);
        return awaitRefresh(refresh, timeoutMillis, () -> WorkTreeProjects.names(projects), failure);
    }

    /**
     * Schedules the post-checkout refresh of {@code projects}; its end concludes {@code reload}
     * ({@link #concludeRefresh}). Does not wait.
     *
     * @param failure receives the refresh's failure note
     * @return the scheduled Job
     */
    private static Job scheduleRefresh(List<IProject> projects, CheckoutReloads.Registration reload,
        AtomicReference<String> failure)
    {
        AtomicBoolean ran = new AtomicBoolean();
        Job refresh = new Job("Refresh projects after a git checkout") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                failure.set(refreshAll(projects, monitor));
                ran.set(true);
                return Status.OK_STATUS;
            }
        };
        refresh.setUser(false);
        refresh.setSystem(true);
        // The projects count as reloading until this refresh has ENDED, not merely until its wait ran out: a refresh
        // that is still scanning has not reported the rewritten files yet, so no other signal shows the reload (#922).
        refresh.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                concludeRefresh(reload, ran.get(), failure.get());
            }
        });
        McpJobs.schedule(refresh);
        return refresh;
    }

    /**
     * The verdict of a checkout Job that has ended, for every outcome that needs no refresh (#922): a Job that never
     * ran its body rewrote nothing and releases; one that threw is pinned; a status that did not move HEAD releases
     * when JGit left the tree untouched and pins otherwise. Package-visible for tests.
     *
     * @param entered whether the Job's body started
     * @param jobError what the body threw, or {@code null}
     * @param status JGit's status, or {@code null}
     * @param reload the checkout's registration
     * @return {@code true} when HEAD moved and the caller must refresh (which concludes the registration)
     */
    static boolean refreshNeeded(boolean entered, Exception jobError, CheckoutResult.Status status,
        CheckoutReloads.Registration reload)
    {
        if (!entered)
        {
            reload.release();
            return false;
        }
        if (jobError != null)
        {
            reload.pin();
            return false;
        }
        if (changesBranch(status))
        {
            return true;
        }
        if (leavesTreeUntouched(status))
        {
            reload.release();
        }
        else
        {
            reload.pin();
        }
        return false;
    }

    /**
     * Concludes a checkout that ended after its wait ran out (#922): the same verdict as {@link #refreshNeeded}, and a
     * late success is refreshed - the refresh is the only thing that tells EDT about the checkout on the
     * discovery-fallback path - recorded as a branch change still running until it ends
     * ({@link BranchBindingLock#awaitOrTrack}, waiting not at all: this runs in the checkout Job's {@code done}).
     * Package-visible for tests.
     *
     * @return the scheduled refresh, or {@code null} when none was needed
     */
    static Job concludeLateCheckout(boolean entered, Exception jobError, CheckoutResult.Status status,
        List<IProject> projects, CheckoutReloads.Registration reload)
    {
        try
        {
            if (!refreshNeeded(entered, jobError, status, reload))
            {
                return null;
            }
            Job refresh = scheduleRefresh(projects, reload, new AtomicReference<>());
            BranchBindingLock.awaitOrTrack(refresh, 0L, () -> WorkTreeProjects.names(projects));
            return refresh;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
        catch (RuntimeException e) // NOSONAR runs in a Job listener: logged, and the registration is held
        {
            reload.pin();
            Log.error("git checkout: concluding a late checkout failed", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * What the end of the post-checkout refresh means for the reload registration (#922). A refresh that ran and
     * refreshed every project lets the projects settle once they are seen idle; a refresh that failed for a project,
     * or never ran (cancelled), told EDT nothing about the rewritten files, so no later signal would show the stale
     * model - the projects stay registered until the expiry. Package-visible for tests.
     *
     * @param reload the checkout's registration
     * @param ran whether the refresh ran to its end
     * @param failure the refresh's failure note, or {@code null}
     */
    static void concludeRefresh(CheckoutReloads.Registration reload, boolean ran, String failure)
    {
        if (ran && failure == null)
        {
            reload.done();
        }
        else
        {
            reload.pin();
        }
    }

    /**
     * Whether a JGit checkout status guarantees the work tree was not touched: {@code NOT_TRIED} and {@code CONFLICTS}
     * (JGit checks for conflicts before writing anything). {@code ERROR} and an absent status are not known to have
     * left the tree alone. Package-visible for tests.
     *
     * @param status the status, or {@code null}
     * @return {@code true} when nothing was rewritten
     */
    static boolean leavesTreeUntouched(CheckoutResult.Status status)
    {
        return status == CheckoutResult.Status.NOT_TRIED || status == CheckoutResult.Status.CONFLICTS;
    }

    /**
     * Waits for the post-checkout refresh Job and words its end (#922). Package-visible for tests.
     *
     * @param refresh the scheduled refresh Job
     * @param timeoutMillis how long to wait for it
     * @param projects names the projects it refreshes, recorded while it outlives the wait
     * @param failure the refresh's own failure note, read once it has ended
     * @return the note, or {@code null} when the refresh ended within the wait without a failure
     */
    static String awaitRefresh(Job refresh, long timeoutMillis, Supplier<? extends Collection<String>> projects,
        AtomicReference<String> failure)
    {
        try
        {
            if (BranchBindingLock.awaitOrTrack(refresh, timeoutMillis, projects))
            {
                return failure.get();
            }
            return "The workspace refresh after the checkout did not finish within " //$NON-NLS-1$
                + TimeUnit.MILLISECONDS.toSeconds(timeoutMillis) + " seconds and is still running; until it ends " //$NON-NLS-1$
                + "the EDT model may still show the previous branch. The checkout itself succeeded."; //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return "Waiting for the workspace refresh after the checkout was interrupted; it is still running, " //$NON-NLS-1$
                + "and until it ends the EDT model may still show the previous branch. The checkout itself " //$NON-NLS-1$
                + "succeeded."; //$NON-NLS-1$
        }
    }

    /** Refreshes each existing project; returns a failure note or {@code null}. */
    private static String refreshAll(List<IProject> projects, IProgressMonitor monitor)
    {
        List<String> failed = new ArrayList<>();
        String firstFailure = null;
        for (IProject project : projects)
        {
            if (!project.exists())
            {
                continue;
            }
            try
            {
                project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
            }
            catch (CoreException | RuntimeException e) // NOSONAR logged here, or it is lost in the Job
            {
                Log.error("git checkout: post-checkout workspace refresh failed for project '" //$NON-NLS-1$
                    + project.getName() + "'", e); //$NON-NLS-1$
                failed.add(project.getName());
                if (firstFailure == null)
                {
                    firstFailure = e.getMessage();
                }
            }
        }
        if (failed.isEmpty())
        {
            return null;
        }
        return "Workspace refresh after the checkout failed for " + String.join(", ", failed) //$NON-NLS-1$ //$NON-NLS-2$
            + " (" + firstFailure + "); the EDT model may be stale until a manual refresh."; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
