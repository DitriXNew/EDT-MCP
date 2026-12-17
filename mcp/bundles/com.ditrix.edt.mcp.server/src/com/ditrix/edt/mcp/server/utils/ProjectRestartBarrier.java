// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;

/**
 * Everything that can still restart one project, watched from before a change until the restarts it causes are
 * over. Prepared BEFORE the change, so that no event is missed.
 *
 * <p>EDT restarts a project in two steps, and only the second is a job:
 * <ol>
 * <li>a restart REQUEST is put into the queue of {@code DtProjectResourceLifecycleBootstrap}
 * ({@code scheduleDtProjectRestart}). Its watchdog turns the queue into a {@code ProjectRestartJob} only after
 * two seconds without a new request, and not at all while restarts are blocked - so a request can sit there for
 * any length of time with no restart job in sight;</li>
 * <li>the {@code ProjectRestartJob} stops and starts the listed projects and the contexts that depend on them.</li>
 * </ol>
 * Both are observed here ({@link #restartPending()}): the queue through EDT's own
 * {@code IDtProjectResourceLifecycleBootstrap.isDtProjectScheduledToRestart}, the jobs through the job manager
 * ({@link RestartJobFailureSignal#forProject}). The watchdog creates the job and empties the queue under the lock
 * that query takes, so a request is in the queue or its job is in the job manager at every moment, and asking
 * the queue FIRST can not miss the hand-over (the other order could: no job yet, then no request any more).
 *
 * <p>The same scope decides both: the project itself and the bases given - a request or a job for a base
 * restarts the project as its dependent.
 */
public final class ProjectRestartBarrier implements AutoCloseable
{
    private final RestartJobFailureSignal signal;
    private final ProjectRestartWaiter waiter;
    private final BooleanSupplier requestQueued;

    private ProjectRestartBarrier(RestartJobFailureSignal signal, ProjectRestartWaiter waiter,
        BooleanSupplier requestQueued)
    {
        this.signal = signal;
        this.waiter = waiter;
        this.requestQueued = requestQueued;
    }

    /**
     * Starts watching {@code project}. The project need not be registered with EDT at this moment: while its
     * context restarts EDT does not return it, and that is when a watch may have to begin (the wait for a
     * restart that a call did not see the end of).
     *
     * @param project the project whose restarts are watched
     * @param bases the names of the projects it depends on, before and after the change (may be empty)
     * @return the barrier, or {@code null} when EDT's project services are not available
     */
    public static ProjectRestartBarrier prepare(IProject project, Collection<String> bases)
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        if (activator == null || project == null)
        {
            return null;
        }
        IDtProjectManager manager = activator.getDtProjectManager();
        IDtProjectResourceLifecycleBootstrap bootstrap = activator.getDtProjectLifecycleBootstrap();
        if (manager == null || bootstrap == null)
        {
            return null;
        }
        String name = project.getName();
        Set<String> scope = new LinkedHashSet<>();
        scope.add(name);
        if (bases != null)
        {
            scope.addAll(bases);
        }
        // The queue is keyed by the IDtProject, compared by identity: the ones registered now are kept, because
        // while a project restarts the manager does not return it. One that is not registered now is asked for
        // again with every probe.
        List<IDtProject> registered = new ArrayList<>();
        for (String scoped : scope)
        {
            IDtProject known = dtProjectOf(manager, scoped);
            if (known != null)
            {
                registered.add(known);
            }
        }
        return assemble(() -> RestartJobFailureSignal.forProject(name, bases),
            () -> LifecycleWaiter.prepareForRestart(name),
            () -> anyQueued(bootstrap, manager, scope, registered));
    }

    /**
     * Puts the barrier together, leaving nothing registered when a part of it cannot be made: the failure signal
     * is a listener of the whole job manager, so a waiter that raises (or is not available) must not leave it
     * behind.
     *
     * @return the barrier, or {@code null} when the waiter is not available
     */
    static ProjectRestartBarrier assemble(Supplier<RestartJobFailureSignal> signalFactory,
        Supplier<ProjectRestartWaiter> waiterFactory, BooleanSupplier requestQueued)
    {
        RestartJobFailureSignal signal = signalFactory.get();
        ProjectRestartWaiter waiter;
        try
        {
            waiter = waiterFactory.get();
        }
        catch (RuntimeException | Error e) // NOSONAR release the barrier, then rethrow the same failure
        {
            closeQuietly(signal, e);
            throw e;
        }
        if (waiter == null)
        {
            signal.close();
            return null;
        }
        return new ProjectRestartBarrier(signal, waiter, requestQueued);
    }

    private static void closeQuietly(RestartJobFailureSignal signal, Throwable cause)
    {
        try
        {
            signal.close();
        }
        catch (RuntimeException e)
        {
            cause.addSuppressed(e);
        }
    }

    private static IDtProject dtProjectOf(IDtProjectManager manager, String name)
    {
        ProjectContext context = ProjectContext.of(name);
        return context.exists() ? manager.getDtProject(context.project()) : null;
    }

    /** Whether EDT's restart queue holds a request for any project of the scope. */
    private static boolean anyQueued(IDtProjectResourceLifecycleBootstrap bootstrap, IDtProjectManager manager,
        Set<String> scope, List<IDtProject> registered)
    {
        for (IDtProject project : registered)
        {
            if (bootstrap.isDtProjectScheduledToRestart(project))
            {
                return true;
            }
        }
        // A project that was not registered when the watch began, or was registered anew since.
        for (String name : scope)
        {
            IDtProject current = dtProjectOf(manager, name);
            if (current != null && !registered.contains(current) && bootstrap.isDtProjectScheduledToRestart(current))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Waits for STOPPED then STARTED of the project's context, or for a restart job of the scope to fail.
     *
     * @param timeoutMs the time left
     * @return true when the context stopped and started again in time
     */
    public boolean awaitRestart(long timeoutMs)
    {
        // One clock: the caller's remaining time becomes an absolute deadline here.
        return waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs)), signal);
    }

    /**
     * Waits until nothing has been about to restart the project for {@code quietMs} in a row.
     *
     * @param timeoutMs the time left
     * @param quietMs how long nothing may be pending
     * @return true when the quiet period elapsed in time
     */
    public boolean awaitQuiet(long timeoutMs, long quietMs)
    {
        return LifecycleWaiter.waitForQuiescence(this::restartPending, timeoutMs, quietMs);
    }

    /**
     * Whether something is about to restart the project right now: a request waiting in EDT's restart queue, or a
     * restart job that has not ended. The queue is asked first (see the class comment). What cannot be asked is
     * not known to be idle, so it counts as pending.
     */
    public boolean restartPending()
    {
        try
        {
            return requestQueued.getAsBoolean() || signal.hasPendingRestartJobs();
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not ask EDT for pending restarts: " + e); //$NON-NLS-1$
            return true;
        }
    }

    /**
     * How many lifecycle events of the project were seen since the barrier was prepared. Two equal readings mean
     * the context neither stopped nor started in between.
     */
    public long lifecycleEvents()
    {
        return waiter.lifecycleEvents();
    }

    /** Whether a restart job of the scope ended with a failure or was cancelled. */
    public boolean hasFailed()
    {
        return signal.hasFailed();
    }

    /** The failure of that restart job, or {@code null}. */
    public String failure()
    {
        return signal.getFailure();
    }

    @Override
    public void close()
    {
        try
        {
            waiter.cleanup();
        }
        finally
        {
            signal.close();
        }
    }
}
