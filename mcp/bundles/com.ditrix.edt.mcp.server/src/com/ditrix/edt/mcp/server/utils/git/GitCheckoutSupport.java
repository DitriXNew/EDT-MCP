/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import static com.ditrix.edt.mcp.server.utils.git.GitCheckoutRefresh.concludeLateCheckout;
import static com.ditrix.edt.mcp.server.utils.git.GitCheckoutRefresh.projectsToRefresh;
import static com.ditrix.edt.mcp.server.utils.git.GitCheckoutRefresh.refreshAfterCheckout;
import static com.ditrix.edt.mcp.server.utils.git.GitCheckoutRefresh.refreshNeeded;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jgit.api.CheckoutResult;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.CheckoutReloads;
import com.ditrix.edt.mcp.server.utils.McpJobs;

/**
 * Runs a headless EGit checkout ({@code BranchOperation}) on a bounded background
 * {@link Job}, then, in a second bounded Job, unconditionally refreshes the project and the
 * other projects checked out with the repository's work tree ({@link GitCheckoutRefresh#projectsToRefresh}) - the shared mechanics
 * behind {@code switch_git_branch} and {@code create_git_branch}'s optional
 * checkout (issue #281 phase 2). Extracted from the original {@code
 * SwitchGitBranchTool} implementation so both callers run the SAME Job /
 * {@link CheckoutResult} / refresh logic instead of duplicating it - each caller
 * keeps its own {@link CheckoutResult#getStatus()}-to-error-message mapping (the
 * two tools need different wording: a switch failure leaves the tree on the
 * ORIGINAL branch, a create-then-checkout failure leaves a freshly created branch
 * that was simply never checked out), only the Job/refresh mechanics are shared
 * here.
 * <p>
 * The checkout runs under {@link BranchBindingLock}, the lock {@code set_branch_infobase}'s binding changes take
 * (#656), so no checkout of this server lands between a detach's re-check and EDT's write; a call that waits
 * {@link BranchBindingLock#WAIT_SECONDS} for it checks nothing out ({@link CheckoutOutcome#busy()}). A checkout
 * Job that outlives its bounded wait is recorded as still running ({@link BranchBindingLock#awaitOrTrack}) before
 * the lock is released, for every project in the repository's work tree, until the Job itself ends: a detach for
 * one of them refuses meanwhile, instead of the lock being held across a Job that may never end.
 * <p>
 * Never touches the UI thread; bounded by {@link #CHECKOUT_TIMEOUT_SECONDS}
 * (mirrors {@code CreateInfobaseTool}'s Job pattern). The unconditional
 * post-checkout refresh exists because on the {@link GitRepositoryResolver}
 * discovery-fallback path (project not EGit-shared) there is no other guarantee
 * the workspace notices the checkout at all - native-hook workspace auto-refresh
 * defaults OFF; on the EGit-mapped resolution path {@code BranchOperation}
 * already refreshes affected projects itself, so the refresh here is then a cheap
 * near no-op.
 */
public final class GitCheckoutSupport
{
    /** Background-Job timeout for the checkout (mirrors {@code CreateInfobaseTool}). */
    public static final long CHECKOUT_TIMEOUT_SECONDS = 120;

    /** What {@link #movedAwayFrom} answers when the repository's current branch cannot be read (#922). */
    public static final String UNREADABLE = "(unreadable)"; //$NON-NLS-1$

    /** How long the post-checkout workspace refresh is waited for before it becomes a note (#922). */
    public static final long REFRESH_TIMEOUT_SECONDS = 120;

    private GitCheckoutSupport()
    {
        // Utility class
    }

    /**
     * The outcome of a bounded checkout attempt. Exactly one of the following holds:
     * <ul>
     * <li>the Job ran to completion - {@link #result()} carries JGit's
     * {@link CheckoutResult} (map its {@link CheckoutResult#getStatus()} to a
     * caller-specific message) and {@link #refreshWarning()} an optional
     * post-checkout-refresh-failure note (only possible when the status is
     * {@link CheckoutResult.Status#OK});</li>
     * <li>{@link #timedOut()} - the Job did not finish within
     * {@link #CHECKOUT_TIMEOUT_SECONDS} and was asked to cancel; it may still be running, and stays recorded
     * as running until it ends ({@link BranchBindingLock#awaitOrTrack});</li>
     * <li>{@link #interrupted()} - the waiting thread was interrupted (the interrupt
     * flag has already been restored on it); the Job may still be running, recorded as above;</li>
     * <li>{@link #jobError()} - a {@link GitModelGuard.Refusal} before checkout or a
     * {@link org.eclipse.core.runtime.CoreException} from EGit;</li>
     * <li>{@link #busy()} - another infobase-binding change or checkout held
     * {@link BranchBindingLock} for the whole wait, so nothing was checked out;</li>
     * <li>{@link #abandoned()} - the caller's {@link CheckoutSteps#beforeCheckout()} declined the checkout, so
     * nothing was scheduled.</li>
     * </ul>
     */
    public static final class CheckoutOutcome
    {
        private final CheckoutResult result;

        private final String refreshWarning;

        private final boolean timedOut;

        private final boolean interrupted;

        private final Exception jobError;

        private final boolean busy;

        private boolean abandoned;

        /** The projects the post-checkout refresh covered (empty unless the checkout ran and was OK). */
        private List<IProject> refreshedProjects = List.of();

        private CheckoutOutcome(CheckoutResult result, String refreshWarning, boolean timedOut,
            boolean interrupted, Exception jobError, boolean busy)
        {
            this.result = result;
            this.refreshWarning = refreshWarning;
            this.timedOut = timedOut;
            this.interrupted = interrupted;
            this.jobError = jobError;
            this.busy = busy;
        }

        /**
         * Package-private test-only factory: builds a {@link CheckoutOutcome} directly, bypassing
         * {@link GitCheckoutSupport#checkout(IProject, Repository, String, GitCheckoutSupport.CheckoutSteps)}'s live background {@link Job},
         * so the pure accessors are unit-testable (issue #171 coverage). No behaviour change - mirrors the
         * private constructor exactly.
         */
        static CheckoutOutcome forTest(CheckoutResult result, String refreshWarning, boolean timedOut,
            boolean interrupted, Exception jobError)
        {
            return new CheckoutOutcome(result, refreshWarning, timedOut, interrupted, jobError, false);
        }

        /**
         * @return {@code true} when the Job ran to completion (the checkout may still have a
         *         non-OK {@link CheckoutResult} - that is a normal outcome, not this flag)
         */
        public boolean ranToCompletion()
        {
            return !timedOut && !interrupted && jobError == null && !busy && !abandoned;
        }

        /** @return JGit's checkout result, or {@code null} unless {@link #ranToCompletion()}. */
        public CheckoutResult result()
        {
            return result;
        }

        /**
         * @return a post-checkout workspace-refresh-failure warning, or {@code null} (either no
         *         failure, or the checkout status was not OK so no refresh was attempted)
         */
        public String refreshWarning()
        {
            return refreshWarning;
        }

        private CheckoutOutcome withRefreshedProjects(List<IProject> projects)
        {
            this.refreshedProjects = projects == null ? List.of() : List.copyOf(projects);
            return this;
        }

        /**
         * @return the projects the post-checkout refresh covered - the addressed one and every other project in the
         *         repository's work tree ({@link GitCheckoutRefresh#projectsToRefresh}); empty when no refresh ran
         */
        public List<IProject> refreshedProjects()
        {
            return refreshedProjects;
        }

        /** @return {@code true} if the Job did not finish within {@link #CHECKOUT_TIMEOUT_SECONDS}. */
        public boolean timedOut()
        {
            return timedOut;
        }

        /** @return {@code true} if the waiting thread was interrupted while awaiting the Job. */
        public boolean interrupted()
        {
            return interrupted;
        }

        /** @return the exception the checkout Job threw, or {@code null}. */
        public Exception jobError()
        {
            return jobError;
        }

        /**
         * @return {@code true} if another infobase-binding change or checkout held {@link BranchBindingLock} for
         *         the whole {@link BranchBindingLock#WAIT_SECONDS}: nothing was checked out
         *         ({@link BranchBindingLock#busyReason()} words it)
         */
        public boolean busy()
        {
            return busy;
        }

        /**
         * @return {@code true} if {@link CheckoutSteps#beforeCheckout()} declined: nothing was scheduled and the
         *         working tree was not touched
         */
        public boolean abandoned()
        {
            return abandoned;
        }

        private static CheckoutOutcome abandonedOutcome()
        {
            CheckoutOutcome outcome = new CheckoutOutcome(null, null, false, false, null, false);
            outcome.abandoned = true;
            return outcome;
        }
    }

    /** What a caller runs at the steps of a checkout; {@link #NONE} runs nothing and never declines. */
    public interface CheckoutSteps
    {
        /** Steps that only let the checkout run. */
        CheckoutSteps NONE = new CheckoutSteps()
        {
        };

        /**
         * Called under {@link BranchBindingLock}, right before the checkout is scheduled - the point from which the
         * working tree may be rewritten.
         *
         * @return {@code false} to abandon the checkout: nothing is scheduled ({@link CheckoutOutcome#abandoned()})
         */
        default boolean beforeCheckout()
        {
            return true;
        }

        /** Called when the checkout ended with a branch-changing status, before the workspace refresh. */
        default void refreshing()
        {
            // Nothing by default.
        }
    }

    /**
     * Runs {@code new BranchOperation(repo, fullRef).execute(monitor)} on a bounded
     * background {@link Job} and joins it - exactly what {@code SwitchGitBranchTool}
     * did inline before this extraction. On a successful
     * ({@link CheckoutResult.Status#OK}) checkout, a SEPARATE bounded Job
     * ({@link #REFRESH_TIMEOUT_SECONDS}) unconditionally refreshes {@code project} and every
     * other project checked out with the repository's work tree ({@link GitCheckoutRefresh#projectsToRefresh},
     * {@link WorkTreeProjects#checkedOutWith}, {@link org.eclipse.core.resources.IResource#DEPTH_INFINITE}), after those
     * projects are registered as reloading ({@link CheckoutReloads}); a refresh failure, or a
     * refresh that outlives its wait, is surfaced via {@link CheckoutOutcome#refreshWarning()}
     * rather than failing the already-successful checkout.
     *
     * <p>
     * Runs under {@link BranchBindingLock} (see the class javadoc), taken before anything is built and released
     * when the join returns: a Job that outlived {@link #CHECKOUT_TIMEOUT_SECONDS} (or whose wait was
     * interrupted) may still be finishing after that, and is recorded as running until it ends
     * ({@link #awaitCheckout}).
     *
     * @param project the project to refresh after a successful checkout
     * @param repo the repository to check out in
     * @param fullRef the full ref to check out (e.g. {@code refs/heads/feature/x})
     * @param steps what the caller runs at the checkout's steps; the lock is released on this thread whatever they do
     * @return the bounded outcome (never {@code null})
     */
    public static CheckoutOutcome checkout(IProject project, Repository repo, String fullRef, CheckoutSteps steps)
    {
        if (!BranchBindingLock.tryLock())
        {
            boolean interrupted = Thread.currentThread().isInterrupted();
            return new CheckoutOutcome(null, null, false, interrupted, null, !interrupted);
        }
        try
        {
            if (!steps.beforeCheckout())
            {
                return CheckoutOutcome.abandonedOutcome();
            }
            return checkoutLocked(project, repo, fullRef, steps);
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

    /** {@link #checkout} under {@link BranchBindingLock}, once the caller let the checkout run. */
    static CheckoutOutcome checkoutLocked(IProject project, Repository repo, String fullRef, CheckoutSteps steps)
    {
        EGitCheckoutJob checkout = new EGitCheckoutJob(project, repo, fullRef);
        // Registered BEFORE the checkout starts (#922): metadata writers do not take BranchBindingLock, so a write that
        // arrived between the checkout's end and a later registration would land in the previous branch's model.
        BranchChange change = BranchChange.begin(
            projectsToRefresh(project, WorkTreeProjects.checkedOutWith(repo.getWorkTree())));
        return change.run(() -> checkoutRegistered(checkout, project, repo, change.projects(),
            change.registration(), steps));
    }

    /**
     * A branch change this server makes in a work tree - a checkout of {@code switch_git_branch} /
     * {@code create_git_branch}, or a branch-changing command of the {@code git} tool - with the reload lifecycle of
     * #922: the projects checked out with the work tree are registered BEFORE the change runs
     * ({@link CheckoutReloads#begin}), and every path ends with one verdict - the post-change refresh concludes it
     * ({@link #refresh}), or it is pinned when no refresh followed or the change threw. The one entry point both
     * callers use, so the lifecycle has no second copy.
     */
    public static final class BranchChange
    {
        private final List<IProject> projects;

        private final CheckoutReloads.Registration reload;

        private final AtomicBoolean refreshed = new AtomicBoolean();

        private BranchChange(List<IProject> projects, CheckoutReloads.Registration reload)
        {
            this.projects = projects;
            this.reload = reload;
        }

        /**
         * Registers the projects a branch change is about to rewrite - the ones its refresh covers afterwards.
         *
         * @param projects the projects of the work tree, in refresh order
         * @return the change
         */
        public static BranchChange begin(List<IProject> projects)
        {
            List<IProject> registered = projects == null ? List.of() : List.copyOf(projects);
            return new BranchChange(registered, CheckoutReloads.begin(WorkTreeProjects.names(registered)));
        }

        /** @return the projects registered and refreshed, the addressed one first */
        public List<IProject> projects()
        {
            return projects;
        }

        /** @return the reload registration */
        public CheckoutReloads.Registration registration()
        {
            return reload;
        }

        /**
         * Runs the change; a body that throws pins the registration first ({@link GitCheckoutSupport#pinOnFailure}).
         *
         * @param body the change
         * @return what the body returned
         */
        public <T> T run(Supplier<T> body)
        {
            return pinOnFailure(reload, body);
        }

        /**
         * Refreshes the projects after the change and waits at most {@code timeoutMillis} for it; the refresh's end
         * concludes the registration ({@link GitCheckoutRefresh#concludeRefresh}).
         *
         * @param timeoutMillis how long to wait for the refresh
         * @return a note when the refresh failed or outlived the wait, otherwise {@code null}
         */
        public String refresh(long timeoutMillis)
        {
            String note = refreshAfterCheckout(projects, timeoutMillis, reload);
            // Only once it is scheduled: a refresh that could not even start leaves the change to concludeWithoutRefresh.
            refreshed.set(true);
            return note;
        }

        /**
         * Ends a change whose caller ran no {@link #refresh}: nothing told EDT about the files it may have rewritten,
         * so the projects stay held until the expiry.
         */
        public void concludeWithoutRefresh()
        {
            if (!refreshed.get())
            {
                reload.pin();
            }
        }
    }

    /**
     * Runs {@code body}; when it throws, pins {@code reload} first: whatever the checkout did before it threw is
     * unknown, so the projects are held until the expiry rather than left with a registration no verdict will ever
     * reach (#922). Package-visible for tests.
     */
    static <T> T pinOnFailure(CheckoutReloads.Registration reload, Supplier<T> body)
    {
        try
        {
            return body.get();
        }
        catch (RuntimeException | Error e) // NOSONAR pin the reload verdict, then rethrow the same failure
        {
            reload.pin();
            throw e;
        }
    }

    /** {@link #checkoutLocked} once its projects are registered; every path ends with one verdict on {@code reload}. */
    static CheckoutOutcome checkoutRegistered(EGitCheckoutJob checkoutJob, IProject project,
        Repository repo, List<IProject> projects, CheckoutReloads.Registration reload, CheckoutSteps steps)
    {
        // A checkout that outlives the wait is concluded when it ends, by the same verdict the wait would have given
        // it - a late success is refreshed, so the model does not stay on the previous branch (#922).
        LateConclusion late = new LateConclusion(() -> concludeLateCheckout(checkoutJob.entered(), checkoutJob.failure(),
            checkoutJob.lateStatus(), projects, reload));
        checkoutJob.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                late.jobEnded();
            }
        });
        McpJobs.schedule(checkoutJob);

        CheckoutOutcome unfinished = awaitCheckoutOrHandOff(checkoutJob,
            TimeUnit.SECONDS.toMillis(CHECKOUT_TIMEOUT_SECONDS), () -> affectedProjects(project, repo), late);
        if (unfinished != null)
        {
            return unfinished;
        }

        CheckoutResult result = checkoutJob.checkoutResult();
        CheckoutResult.Status status = result == null ? null : result.getStatus();
        if (!refreshNeeded(checkoutJob.entered(), checkoutJob.failure(), status, reload))
        {
            return checkoutJob.failure() != null ? new CheckoutOutcome(null, null, false, false, checkoutJob.failure(), false)
                : new CheckoutOutcome(result, null, false, false, null, false);
        }
        // Unconditional refresh (see class javadoc): on the EGit-mapped path BranchOperation already refreshed the
        // projects it maps, so this is a cheap near no-op; on the discovery-fallback path it is the ONLY thing that
        // keeps the EDT model from going stale. It runs in its OWN bounded Job after the checkout Job has ended
        // (#922): a slow refresh must not turn a checkout that already succeeded into a timed-out one. A refresh that
        // fails or outlives its wait is a note on the successful outcome, never a failure of it.
        steps.refreshing();
        String refreshWarning = refreshAfterCheckout(projects,
            TimeUnit.SECONDS.toMillis(REFRESH_TIMEOUT_SECONDS), reload);
        return new CheckoutOutcome(result, refreshWarning, false, false, null, false)
            .withRefreshedProjects(projects);
    }

    /**
     * {@link #awaitCheckout}; a checkout that outlives the wait is handed to {@code late}, so its own end concludes it
     * (#922): the projects stay registered (and held) until then, and one that never ends is held until the expiry.
     * Package-visible for tests.
     *
     * @return {@code null} when the Job ended or its start was ruled out, otherwise the timed-out or interrupted outcome
     */
    static CheckoutOutcome awaitCheckoutOrHandOff(Job checkoutJob, long timeoutMillis,
        Supplier<? extends Collection<String>> affected, LateConclusion late)
    {
        CheckoutOutcome unfinished = awaitCheckout(checkoutJob, timeoutMillis, affected);
        if (checkoutJob instanceof EGitCheckoutJob checkout && checkout.stopBeforeEntry())
        {
            // Nothing can run now. The caller releases the registration, even if the Job is still unwinding.
            return null;
        }
        if (unfinished != null)
        {
            late.handOff();
        }
        return unfinished;
    }

    /**
     * Joins the scheduled checkout Job for at most {@code timeoutMillis}, under {@link BranchBindingLock}. A Job that
     * has not ended by then is asked to cancel - cooperatively: it may go on running - and a Job whose wait was
     * interrupted is left running; either way it is recorded as still running for {@code affected} until it ends
     * ({@link BranchBindingLock#awaitOrTrack}), before the caller releases the lock.
     *
     * @param affected names the projects whose branch the checkout moves
     * @return {@code null} when the Job ended within the wait, otherwise the timed-out or interrupted outcome
     */
    static CheckoutOutcome awaitCheckout(Job checkoutJob, long timeoutMillis,
        Supplier<? extends Collection<String>> affected)
    {
        try
        {
            if (BranchBindingLock.awaitOrTrack(checkoutJob, timeoutMillis, affected))
            {
                return null;
            }
            checkoutJob.cancel();
            return new CheckoutOutcome(null, null, true, false, null, false);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return new CheckoutOutcome(null, null, false, true, null, false);
        }
    }

    /**
     * The projects a checkout in {@code repo} moves to another branch: {@code project} and every workspace project in
     * the repository's work tree.
     */
    private static List<String> affectedProjects(IProject project, Repository repo)
    {
        List<String> names = new ArrayList<>();
        names.add(project.getName());
        names.addAll(WorkTreeProjects.names(WorkTreeProjects.inside(repo.getWorkTree())));
        return names;
    }

    /**
     * Hands a checkout Job's conclusion to whichever side comes last: the waiter that gave up on it
     * ({@link #handOff}) or the Job's own end ({@link #jobEnded}). The conclusion runs at most once, and only when the
     * waiter gave up - a Job that ended within the wait is concluded by the waiter itself. Package-visible for tests.
     */
    static final class LateConclusion
    {
        private static final int WAITING = 0;

        private static final int HANDED_OFF = 1;

        private static final int ENDED = 2;

        private static final int CONCLUDED = 3;

        private final java.util.concurrent.atomic.AtomicInteger state =
            new java.util.concurrent.atomic.AtomicInteger(WAITING);

        private final Runnable conclusion;

        LateConclusion(Runnable conclusion)
        {
            this.conclusion = conclusion;
        }

        /** The Job ended. */
        void jobEnded()
        {
            if (state.compareAndSet(WAITING, ENDED))
            {
                return;
            }
            if (state.compareAndSet(HANDED_OFF, CONCLUDED))
            {
                conclusion.run();
            }
        }

        /** The waiter gave up on the Job. */
        void handOff()
        {
            if (state.compareAndSet(WAITING, HANDED_OFF))
            {
                return;
            }
            if (state.compareAndSet(ENDED, CONCLUDED))
            {
                conclusion.run();
            }
        }
    }

    /**
     * Whether a JGit checkout status means HEAD moved to the new branch: {@code OK}, and {@code NONDELETED} (switched,
     * but some paths could not be removed). Package-visible for tests.
     *
     * @param status the status, or {@code null}
     * @return {@code true} for a branch-changing outcome
     */
    public static boolean changesBranch(CheckoutResult.Status status)
    {
        return status == CheckoutResult.Status.OK || status == CheckoutResult.Status.NONDELETED;
    }

    /**
     * Whether the repository has moved away from {@code fullRef} - read again after the unlocked reload wait, during
     * which another branch change of this server may have checked out something else (#922).
     *
     * @param repo the repository
     * @param fullRef the ref the checkout put the repository on
     * @return {@code null} when it is still checked out, {@link #UNREADABLE} when the state cannot be read (never taken
     *         for "still checked out"), otherwise what is checked out now: a short branch name, or the commit of a
     *         detached HEAD
     */
    public static String movedAwayFrom(Repository repo, String fullRef)
    {
        String now;
        try
        {
            now = repo.getFullBranch();
        }
        catch (java.io.IOException | RuntimeException e)
        {
            return UNREADABLE;
        }
        if (now == null)
        {
            return UNREADABLE;
        }
        if (now.equals(fullRef))
        {
            return null;
        }
        return now.startsWith("refs/heads/") ? now.substring("refs/heads/".length()) : now; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
