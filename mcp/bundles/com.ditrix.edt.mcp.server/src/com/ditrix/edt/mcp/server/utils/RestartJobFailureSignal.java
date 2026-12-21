/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;

/**
 * Observes the EDT restart jobs while a clean is in flight: which of them have not ended yet, and the non-OK
 * completions.
 *
 * <p><b>A job is pending until its outcome is on record.</b> The job manager takes a job out of its queue BEFORE it
 * notifies the listeners of the job's end (the same interval {@link BuildUtils#watchWorkspaceBuild} covers for
 * builds): for a moment the queue no longer holds the job and its failure is not recorded yet. The signal therefore
 * tracks every restart job from the first notification about it (scheduled, about to run, running, awake, sleeping)
 * - or from the queue as it was when the signal was opened - until the notification of its end, and records the
 * outcome and stops tracking the job in ONE step. So {@link #hasPendingRestartJobs()} answering {@code false} means
 * that every restart job the signal has seen has its outcome recorded: read it first, {@link #hasFailed()} after.
 */
public class RestartJobFailureSignal implements AutoCloseable
{
    /** A non-OK completion and the projects its job restarted; a null reach is unreadable and always counts. */
    private record Failure(IStatus status, Collection<String> reach)
    {
    }

    private final List<CleanRestartEpoch> cleans = new CopyOnWriteArrayList<>();
    /** Roots and dependents reached by completed foreign requests, including those in an owned job. */
    private final Set<String> foreignProjects = new LinkedHashSet<>();
    private boolean unknownCompletion;

    /** Arms request attribution on the bounded build worker before the builder runs. */
    public CleanRestartEpoch beginClean(String target, Object queueLock, Map<?, ?> queue,
        BiConsumer<IDtProject, String> enqueue)
    {
        return attach(new CleanRestartEpoch(target, queueLock, queue, enqueue));
    }

    /** Registers an epoch for the job and lifecycle notifications; package-visible for tests. */
    CleanRestartEpoch attach(CleanRestartEpoch epoch)
    {
        cleans.add(epoch);
        return epoch;
    }

    /** Only watched projects arrive here. A recovery request and a native phase each carry their own origin. */
    public void lifecycleEvent(ProjectContext context, ServiceState state)
    {
        if (cleans.isEmpty() || state != ServiceState.STARTED && state != ServiceState.STOPPED)
        {
            return;
        }
        if (CleanRestartEpoch.recoveryRequest(context) == null)
        {
            lifecycleEvent(context.getProject().getName(), CleanRestartLifecycle.origin(context, state), state);
            return;
        }
        boolean owned = false;
        for (CleanRestartEpoch epoch : cleans)
        {
            owned |= epoch.recoveryEvent(context, state);
        }
        if (!owned)
        {
            unownedEvent();
        }
    }

    void lifecycleEvent(String project, Job producer, ServiceState state)
    {
        if (producer != null)
        {
            bindRequest(producer, null);
        }
        boolean owned = false;
        for (CleanRestartEpoch epoch : cleans)
        {
            owned |= epoch.observed(project, producer, state);
        }
        if (!owned)
        {
            unownedEvent();
        }
    }

    private synchronized void unownedEvent()
    {
        unknownCompletion = true;
    }

    /** A completed foreign job cannot supply evidence or authorize recovery, even if the graph grew later. */
    public boolean hasForeignCompletion()
    {
        Set<String> projects;
        synchronized (this)
        {
            if (unknownCompletion)
            {
                return true;
            }
            if (foreignProjects.isEmpty())
            {
                return false;
            }
            projects = Set.copyOf(foreignProjects);
        }
        return relevant(projects);
    }

    // Keep the first failure for each project, in completion order, even when the live scope grows later.
    private final Set<String> failedProjects = new LinkedHashSet<>();
    private boolean unscopedFailure;
    private final List<Failure> failures = new CopyOnWriteArrayList<>();
    /**
     * Guarded by this: the restart jobs that were in the queue when the signal was opened, or were notified as
     * scheduled, woken, put to sleep or started since, and whose end has not been notified yet.
     */
    private final Set<Job> unfinished = Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * Guarded by this: while the signal is being opened, the jobs whose end was notified since it started to
     * listen; {@code null} once {@link #trackQueued} is through.
     */
    private Set<Job> endedWhileOpening = Collections.newSetFromMap(new IdentityHashMap<>());
    private final CountDownLatch failed = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final IJobManager manager;
    private final Predicate<Job> isRestartJob;
    /** Null for a signal whose job predicate alone decides; otherwise the projects a job restarts. */
    private final BiFunction<Job, Set<IDtProject>, Collection<String>> reach;
    /** Null for a signal whose job predicate alone decides; otherwise the caller's live project scope. */
    private final Supplier<Collection<String>> scope;
    private final JobChangeAdapter listener;

    public RestartJobFailureSignal()
    {
        this(Job.getJobManager(), RestartJobFailureSignal::isRestartJob);
    }

    /**
     * A signal over the restart jobs that restart {@code projectName}: another project's restart (failed or
     * long-running) must not decide this call's outcome.
     *
     * <p>EDT restarts a project not only by a job that lists it. {@code WorkspaceOrchestrator.cleanRestartProjects}
     * stops and starts, with every project of the job, the contexts that depend on it
     * ({@code IDtProjectManager.getDependentProjects}), so a job that lists only a base restarts its extensions as
     * well. A job therefore counts when it lists the project itself, a project the project is registered as a
     * dependent of right now, or one of {@code bases} - the bases the caller knows the project to be moving
     * between: EDT registers a dependency when the context is initialized, so during a change of the base the
     * registration lags the manifest and either base can be the one whose restart takes the project along.
     *
     * <p>A job whose projects, or a project whose dependents, cannot be read is counted (the safe side: a restart
     * is waited for and its failure reported, never skipped).
     *
     * @param projectName the project whose restarts are watched
     * @param bases the names of the projects it depends on, before and after a change of its base (may be empty)
     */
    public static RestartJobFailureSignal forProject(String projectName, Collection<String> bases)
    {
        Collection<String> related = bases == null ? List.of() : List.copyOf(bases);
        return new RestartJobFailureSignal(Job.getJobManager(), job -> restarts(job, projectName, related,
            RestartJobFailureSignal::restartJobRoots, RestartJobFailureSignal::dependentsOf));
    }

    /**
     * A signal over the restart jobs that reach a LIVE set of projects: {@code scope} is asked again every time
     * the signal is read, never when a job ends. Every non-OK restart completion is kept together with the
     * projects its job restarted ({@link #reach}), so a job that ended before the caller learnt that one of its
     * projects belongs to the scope (a base that changed while the caller was working) still counts afterwards,
     * and a job that reaches none of the scope's projects never does - neither as pending nor as failed.
     *
     * <p>A job whose reach cannot be read, or a scope that cannot be asked, counts (the safe side).
     *
     * @param scope the names of the caller's projects right now: its targets, their dependents and their bases
     */
    public static RestartJobFailureSignal forScope(Supplier<Collection<String>> scope)
    {
        return new RestartJobFailureSignal(Job.getJobManager(), RestartJobFailureSignal::isRestartJob,
            (job, excluded) -> reach(job, RestartJobFailureSignal::restartJobRoots,
                RestartJobFailureSignal::dependentsOf, excluded),
            scope);
    }

    /**
     * The names of the projects {@code job} restarts: the ones it lists and the ones registered as depending on
     * them ({@code WorkspaceOrchestrator.cleanRestartProjects} restarts those along); null when unreadable.
     *
     * @param rootsOf the projects the job lists; null = unreadable
     * @param dependentsOf the names of the projects EDT restarts together with a listed one; null = unreadable
     * @param excluded exact root identities whose requests are already attributed to this clean
     */
    static Collection<String> reach(Job job, Function<Job, Collection<IDtProject>> rootsOf,
        Function<IDtProject, Collection<String>> dependentsOf, Set<IDtProject> excluded)
    {
        Collection<IDtProject> roots = rootsOf.apply(job);
        if (roots == null)
        {
            return null; // NOSONAR null = reach unreadable, callers count the job
        }
        Set<String> names = new LinkedHashSet<>();
        for (IDtProject root : roots)
        {
            if (root != null && excluded.contains(root))
            {
                continue;
            }
            Collection<String> dependents = root == null ? null : dependentsOf.apply(root);
            if (dependents == null)
            {
                return null; // NOSONAR null = reach unreadable, callers count the job
            }
            String name = root.getName();
            if (name == null)
            {
                return null; // NOSONAR null = reach unreadable, callers count the job
            }
            names.add(name);
            names.addAll(dependents);
        }
        return names;
    }

    /**
     * Whether {@code job} is a restart job that restarts {@code projectName} (see {@link #forProject}).
     *
     * @param rootsOf the projects the job lists; null = unreadable
     * @param dependentsOf the names of the projects EDT restarts together with a listed one; null = unreadable
     */
    static boolean restarts(Job job, String projectName, Collection<String> bases,
        Function<Job, Collection<IDtProject>> rootsOf, Function<IDtProject, Collection<String>> dependentsOf)
    {
        if (!isRestartJob(job))
        {
            return false;
        }
        Collection<IDtProject> roots = rootsOf.apply(job);
        if (roots == null)
        {
            return true;
        }
        return includesRestartedProject(projectName, bases, dependentsOf, roots);
    }

    private static boolean includesRestartedProject(String projectName, Collection<String> bases,
        Function<IDtProject, Collection<String>> dependentsOf, Collection<IDtProject> roots)
    {
        for (IDtProject root : roots)
        {
            String name = root == null ? null : root.getName();
            if (name == null)
            {
                return true;
            }
            if (projectName.equals(name) || bases.contains(name))
            {
                return true;
            }
            Collection<String> dependents = root == null ? null : dependentsOf.apply(root);
            if (dependents == null || dependents.contains(projectName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The projects a {@link ProjectRestartJob} was asked to restart (its protected {@code projects} map, read
     * reflectively because EDT has no accessor), or null when they cannot be read.
     */
    static Collection<IDtProject> restartJobRoots(Job job)
    {
        Map<?, ?> requests = restartJobRequests(job);
        if (requests == null)
        {
            return null;
        }
        List<IDtProject> roots = new ArrayList<>();
        for (Object key : requests.keySet())
        {
            if (!(key instanceof IDtProject project))
            {
                return null;
            }
            roots.add(project);
        }
        return roots;
    }

    private static Map<?, ?> restartJobRequests(Job job)
    {
        try
        {
            var field = ProjectRestartJob.class.getDeclaredField("projects"); //$NON-NLS-1$
            field.setAccessible(true); // NOSONAR EDT exposes no public API for the restart job's projects
            return field.get(job) instanceof Map<?, ?> requests ? requests : null;
        }
        catch (ReflectiveOperationException | RuntimeException e)
        {
            return null; // NOSONAR null = roots unreadable, callers count the job
        }
    }

    /**
     * The names of the projects EDT restarts together with {@code root}: the ones registered as depending on it,
     * asked the way {@code WorkspaceOrchestrator} asks; null when they cannot be read.
     */
    static Collection<String> dependentsOf(IDtProject root)
    {
        try
        {
            EdtAccess.Projects activator = EdtAccess.projects();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            if (manager == null)
            {
                return null; // NOSONAR null = dependents unreadable, callers count the job
            }
            List<String> names = new ArrayList<>();
            for (IDtProject dependent : manager.getDependentProjects(root))
            {
                String name = dependent == null ? null : dependent.getName();
                if (name == null)
                {
                    return null; // NOSONAR null = dependents unreadable, callers count the job
                }
                names.add(name);
            }
            return names;
        }
        catch (RuntimeException e)
        {
            return null; // NOSONAR unreadable: an unnamed graph entry may be any project of the scope
        }
    }

    /** Injectable classification avoids localized job names and permits real headless marker jobs. */
    public RestartJobFailureSignal(IJobManager manager, Predicate<Job> isRestartJob)
    {
        this(manager, isRestartJob, null, null);
    }

    /**
     * {@link #forScope} with its collaborators given; package-visible for tests.
     *
     * @param reach projects reached by the job after excluding the given roots (null result = unreadable),
     *     or null when the job predicate alone decides
     * @param scope the caller's live project names; null when the job predicate alone decides
     */
    RestartJobFailureSignal(IJobManager manager, Predicate<Job> isRestartJob,
        BiFunction<Job, Set<IDtProject>, Collection<String>> reach, Supplier<Collection<String>> scope)
    {
        this.manager = manager;
        this.isRestartJob = isRestartJob;
        this.reach = reach;
        this.scope = scope;
        listener = new JobChangeAdapter()
        {
            @Override
            public void scheduled(IJobChangeEvent event)
            {
                Job job = event.getJob();
                if (CleanRestartEpoch.isWatchdog(job))
                {
                    for (CleanRestartEpoch epoch : cleans)
                    {
                        epoch.scheduled(job);
                    }
                }
                track(job);
            }

            @Override
            public void awake(IJobChangeEvent event)
            {
                track(event.getJob());
            }

            @Override
            public void sleeping(IJobChangeEvent event)
            {
                track(event.getJob());
            }

            @Override
            public void aboutToRun(IJobChangeEvent event)
            {
                track(event.getJob());
            }

            @Override
            public void running(IJobChangeEvent event)
            {
                track(event.getJob());
            }

            @Override
            public void done(IJobChangeEvent event)
            {
                finished(event);
            }
        };
        // Listening first, then the jobs already in the queue: one that ends in between has its end notified to
        // the listener, which is how trackQueued tells it from one that is still to end.
        manager.addJobChangeListener(listener);
        try
        {
            trackQueued();
        }
        catch (RuntimeException | Error e) // NOSONAR clean up, then rethrow the same failure
        {
            // The caller never receives this signal and so cannot close it: unregister the listener here.
            manager.removeJobChangeListener(listener);
            throw e;
        }
    }

    /** Whether the signal's classification takes {@code job} for a restart job; what cannot be decided counts. */
    private boolean classified(Job job)
    {
        try
        {
            return isRestartJob.test(job);
        }
        catch (RuntimeException e)
        {
            return true;
        }
    }

    /**
     * Tracks the restart jobs that are already in the queue: nothing was notified of them to this signal, yet their
     * end is still to come, and until it is notified their outcome is unknown. A job whose end was notified before
     * it got here is left out - it is finished - unless it was scheduled again, and then the notification of that
     * has tracked it or will.
     */
    private void trackQueued()
    {
        List<Job> queued = new ArrayList<>();
        // Asked outside the lock: the job manager takes its own.
        Job[] jobs = manager.find(null);
        if (jobs != null)
        {
            for (Job job : jobs)
            {
                if (job.getState() != Job.NONE && classified(job))
                {
                    queued.add(job);
                }
            }
        }
        synchronized (this)
        {
            for (Job job : queued)
            {
                if (!endedWhileOpening.contains(job))
                {
                    unfinished.add(job);
                }
            }
            endedWhileOpening = null;
        }
    }

    private void bindRequest(Job job, Set<IDtProject> ownedRoots)
    {
        if (!cleans.isEmpty() && isRestartJob(job))
        {
            var requests = restartJobRequests(job);
            for (CleanRestartEpoch epoch : cleans)
            {
                IDtProject root = epoch.transferred(job, requests);
                if (ownedRoots != null && root != null)
                {
                    ownedRoots.add(root);
                }
            }
        }
    }

    private void track(Job job)
    {
        if (classified(job))
        {
            bindRequest(job, null);
            synchronized (this)
            {
                unfinished.add(job);
            }
        }
    }

    /**
     * The end of a job: its non-OK outcome goes on record and the job stops being unfinished in one step, so no
     * reader can find the job gone and its failure missing.
     */
    private void finished(IJobChangeEvent event)
    {
        Job job = event.getJob();
        IStatus result = event.getResult();
        boolean restart = classified(job);
        boolean observingClean = restart && !cleans.isEmpty();
        Set<IDtProject> ownedRoots = Collections.emptySet();
        if (observingClean)
        {
            ownedRoots = Collections.newSetFromMap(new IdentityHashMap<>());
            bindRequest(job, ownedRoots);
        }
        boolean failedRestart = restart && result != null && !result.isOK();
        Collection<String> projects = failedRestart || observingClean && ownedRoots.isEmpty()
            ? reachOf(job, Set.of()) : null;
        // A job may carry both our request and a competing root. Keep the latter's reach as of done.
        Collection<String> foreign = ownedRoots.isEmpty() ? projects : reachOf(job, ownedRoots);
        synchronized (this)
        {
            if (observingClean)
            {
                recordCleanCompletion(event, foreign);
            }
            if (failedRestart && !unscopedFailure)
            {
                recordFailure(result, projects);
            }
            unfinished.remove(job);
            if (endedWhileOpening != null)
            {
                endedWhileOpening.add(job);
            }
        }
        if (failedRestart && relevant(projects))
        {
            failed.countDown();
            String outcome = outcomeOf(result);
            Log.warning("EDT project services restart " + outcome //$NON-NLS-1$
                + ": " + describe(result)); //$NON-NLS-1$
        }
    }

    /** Hands a restart job's end to the observed cleans and records its foreign reach. Caller holds this monitor. */
    private void recordCleanCompletion(IJobChangeEvent event, Collection<String> foreign)
    {
        for (CleanRestartEpoch epoch : cleans)
        {
            epoch.finished(event);
        }
        if (foreign == null)
        {
            unknownCompletion = true;
        }
        else
        {
            foreignProjects.addAll(foreign);
        }
    }

    /** Records a failed restart once per newly failed project, or once unscoped. Caller holds this monitor. */
    private void recordFailure(IStatus result, Collection<String> projects)
    {
        if (projects == null)
        {
            unscopedFailure = true;
            failures.add(new Failure(result, null));
        }
        else
        {
            var firstFailures = new LinkedHashSet<>(projects);
            firstFailures.removeAll(failedProjects);
            if (!firstFailures.isEmpty() || failures.isEmpty())
            {
                failedProjects.addAll(firstFailures);
                failures.add(new Failure(result, firstFailures));
            }
        }
    }

    /** How a failed restart ended, for the log. */
    private static String outcomeOf(IStatus result)
    {
        if (result.getSeverity() == IStatus.CANCEL)
        {
            return "was cancelled"; //$NON-NLS-1$
        }
        if (result.getSeverity() == IStatus.ERROR)
        {
            return "failed"; //$NON-NLS-1$
        }
        return "did not complete"; //$NON-NLS-1$
    }

    /** The projects {@code job} restarts; null (always relevant) when unscoped or unreadable. */
    private Collection<String> reachOf(Job job, Set<IDtProject> excluded)
    {
        if (reach == null && excluded.isEmpty())
        {
            return null; // NOSONAR null = unscoped, the job is always relevant
        }
        try
        {
            Collection<String> projects = reach == null
                ? reach(job, RestartJobFailureSignal::restartJobRoots, RestartJobFailureSignal::dependentsOf, excluded)
                : reach.apply(job, excluded);
            return projects == null ? null : Set.copyOf(projects);
        }
        catch (RuntimeException e)
        {
            return null; // NOSONAR null = reach unreadable, the job is always relevant
        }
    }

    /** Whether a job with this reach concerns the scope as it is NOW; what cannot be decided counts. */
    private boolean relevant(Collection<String> jobReach)
    {
        if (scope == null || jobReach == null)
        {
            return true;
        }
        try
        {
            Collection<String> names = scope.get();
            return names == null || !Collections.disjoint(jobReach, names);
        }
        catch (RuntimeException e)
        {
            return true;
        }
    }

    /** The first recorded non-OK completion that concerns the scope as it is now, or null. */
    private IStatus current()
    {
        for (Failure recorded : failures)
        {
            if (relevant(recorded.reach()))
            {
                return recorded.status();
            }
        }
        return null;
    }

    static boolean isRestartJob(Job job)
    {
        return job instanceof ProjectRestartJob;
    }

    public boolean hasFailed()
    {
        return current() != null;
    }

    public String getFailure()
    {
        IStatus status = current();
        return status == null ? null : describe(status);
    }

    /** Severity and text belong to the same first non-OK completion, including cancellation. */
    public int getSeverity()
    {
        IStatus status = current();
        return status == null ? IStatus.OK : status.getSeverity();
    }

    /**
     * Whether a restart job that concerns the scope has not ended yet: it is in the job manager's queue, or it has
     * just left the queue and the notification of its end - which carries its outcome - is still on its way. Uses
     * exactly the classification used by the failure listener, including restart subclasses. While this answers
     * {@code true} a {@code false} from {@link #hasFailed()} proves nothing.
     */
    public boolean hasPendingRestartJobs()
    {
        Predicate<Job> counts = job -> isRestartJob.test(job) && relevant(reachOf(job, Set.of()));
        Job[] jobs = manager.find(null);
        if (scope != null && jobs == null)
        {
            throw new IllegalStateException("The restart job queue is unavailable"); //$NON-NLS-1$
        }
        if (hasPendingRestartJobs(jobs, counts))
        {
            return true;
        }
        List<Job> tracked;
        synchronized (this)
        {
            tracked = new ArrayList<>(unfinished);
        }
        for (Job job : tracked)
        {
            if (counts.test(job))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Non-blocking workspace-wide snapshot; does not identify which project's context is restarting
     * and does not install a failure listener.
     */
    public static boolean anyRestartJobPending()
    {
        return hasPendingRestartJobs(Job.getJobManager().find(null), RestartJobFailureSignal::isRestartJob);
    }

    private static boolean hasPendingRestartJobs(Job[] jobs, Predicate<Job> isRestartJob)
    {
        if (jobs == null)
        {
            return true; // An unreadable queue cannot prove that no restart is pending.
        }
        for (Job job : jobs)
        {
            if (isRestartJob.test(job) && job.getState() != Job.NONE)
            {
                // Delayed (SLEEPING) restart jobs also still own work that must not overlap recovery.
                return true;
            }
        }
        return false;
    }

    /**
     * Waits for a non-OK completion that concerned the scope when it was recorded. A scoped signal can come to
     * count an earlier completion later, as its scope grows: read {@link #hasFailed()} for the current answer.
     */
    public boolean await(long timeoutMs) throws InterruptedException
    {
        return failed.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
    }

    private static String describe(IStatus status)
    {
        StringBuilder text = new StringBuilder(status.getMessage());
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = status.getException(); cause != null && seen.add(cause); cause = cause.getCause())
        {
            String message = cause.getMessage();
            if (message != null && !message.isBlank() && text.indexOf(message) < 0)
            {
                text.append(": ").append(message); //$NON-NLS-1$
            }
        }
        return text.toString();
    }

    @Override
    public void close()
    {
        if (closed.compareAndSet(false, true))
        {
            try
            {
                manager.removeJobChangeListener(listener);
            }
            catch (RuntimeException e)
            {
                closed.set(false);
                throw e;
            }
        }
    }
}
