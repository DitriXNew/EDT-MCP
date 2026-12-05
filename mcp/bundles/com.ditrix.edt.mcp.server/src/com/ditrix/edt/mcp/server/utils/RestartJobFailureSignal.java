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
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.Activator;

/** Observes the first non-OK EDT restart completion while a clean is in flight. */
public class RestartJobFailureSignal implements AutoCloseable
{
    /** Past this many recorded completions a failure is kept without its reach, which always counts. */
    private static final int MAX_SCOPED_FAILURES = 256;

    /** A non-OK completion and the projects its job restarted; a null reach is unreadable and always counts. */
    private record Failure(IStatus status, Collection<String> reach)
    {
    }

    private final List<Failure> failures = new CopyOnWriteArrayList<>();
    private final CountDownLatch failed = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final IJobManager manager;
    private final Predicate<Job> isRestartJob;
    /** Null for a signal whose job predicate alone decides; otherwise the projects a job restarts. */
    private final Function<Job, Collection<String>> reach;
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
            job -> reach(job, RestartJobFailureSignal::restartJobRoots, RestartJobFailureSignal::dependentsOf),
            scope);
    }

    /**
     * The names of the projects {@code job} restarts: the ones it lists and the ones registered as depending on
     * them ({@code WorkspaceOrchestrator.cleanRestartProjects} restarts those along); null when unreadable.
     *
     * @param rootsOf the projects the job lists; null = unreadable
     * @param dependentsOf the names of the projects EDT restarts together with a listed one; null = unreadable
     */
    static Collection<String> reach(Job job, Function<Job, Collection<IDtProject>> rootsOf,
        Function<IDtProject, Collection<String>> dependentsOf)
    {
        Collection<IDtProject> roots = rootsOf.apply(job);
        if (roots == null)
        {
            return null;
        }
        Set<String> names = new LinkedHashSet<>();
        for (IDtProject root : roots)
        {
            Collection<String> dependents = root == null ? null : dependentsOf.apply(root);
            if (dependents == null)
            {
                return null;
            }
            names.add(root.getName());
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
        for (IDtProject root : roots)
        {
            String name = root == null ? null : root.getName();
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
        try
        {
            java.lang.reflect.Field field = ProjectRestartJob.class.getDeclaredField("projects"); //$NON-NLS-1$
            field.setAccessible(true);
            Object value = field.get(job);
            if (!(value instanceof Map))
            {
                return null;
            }
            List<IDtProject> roots = new ArrayList<>();
            for (Object key : ((Map<?, ?>)value).keySet())
            {
                if (!(key instanceof IDtProject))
                {
                    return null;
                }
                roots.add((IDtProject)key);
            }
            return roots;
        }
        catch (ReflectiveOperationException | RuntimeException e)
        {
            return null;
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
            Activator activator = Activator.getDefault();
            IDtProjectManager manager = activator == null ? null : activator.getDtProjectManager();
            if (manager == null)
            {
                return null;
            }
            List<String> names = new ArrayList<>();
            for (IDtProject dependent : manager.getDependentProjects(root))
            {
                names.add(dependent.getName());
            }
            return names;
        }
        catch (RuntimeException e)
        {
            return null;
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
     * @param reach the names of the projects a restart job restarts (null result = unreadable); null when the
     *     job predicate alone decides
     * @param scope the caller's live project names; null when the job predicate alone decides
     */
    RestartJobFailureSignal(IJobManager manager, Predicate<Job> isRestartJob,
        Function<Job, Collection<String>> reach, Supplier<Collection<String>> scope)
    {
        this.manager = manager;
        this.isRestartJob = isRestartJob;
        this.reach = reach;
        this.scope = scope;
        listener = new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                IStatus result = event.getResult();
                if (result != null && !result.isOK() && isRestartJob.test(event.getJob()))
                {
                    record(event.getJob(), result);
                }
            }
        };
        manager.addJobChangeListener(listener);
    }

    private void record(Job job, IStatus result)
    {
        if (scope == null && !failures.isEmpty())
        {
            return; // Unscoped: the first failure is the answer and nothing can make a later one count instead.
        }
        Failure recorded = new Failure(result,
            failures.size() >= MAX_SCOPED_FAILURES ? null : reachOf(job));
        failures.add(recorded);
        if (relevant(recorded.reach()))
        {
            failed.countDown();
            String outcome = result.getSeverity() == IStatus.CANCEL ? "was cancelled" //$NON-NLS-1$
                : result.getSeverity() == IStatus.ERROR ? "failed" : "did not complete"; //$NON-NLS-1$ //$NON-NLS-2$
            Activator.logWarning("EDT project services restart " + outcome //$NON-NLS-1$
                + ": " + describe(result)); //$NON-NLS-1$
        }
    }

    /** The projects {@code job} restarts; null (always relevant) when unscoped or unreadable. */
    private Collection<String> reachOf(Job job)
    {
        if (reach == null)
        {
            return null;
        }
        try
        {
            return reach.apply(job);
        }
        catch (RuntimeException e)
        {
            return null;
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

    /** Uses exactly the classification used by the failure listener, including restart subclasses. */
    public boolean hasPendingRestartJobs()
    {
        return hasPendingRestartJobs(manager, job -> isRestartJob.test(job) && relevant(reachOf(job)));
    }

    /**
     * Non-blocking workspace-wide snapshot; does not identify which project's context is restarting
     * and does not install a failure listener.
     */
    public static boolean anyRestartJobPending()
    {
        return hasPendingRestartJobs(Job.getJobManager(), RestartJobFailureSignal::isRestartJob);
    }

    private static boolean hasPendingRestartJobs(IJobManager manager, Predicate<Job> isRestartJob)
    {
        for (Job job : manager.find(null))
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
