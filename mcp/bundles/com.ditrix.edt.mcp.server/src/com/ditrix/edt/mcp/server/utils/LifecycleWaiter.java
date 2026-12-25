/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStopType;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ILifecycleContext;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/**
 * Utility class for waiting on project lifecycle events.
 * Uses IServicesOrchestrator listener to properly wait for project context state changes.
 * 
 * <p>Usage for clean build (to avoid race condition):
 * <pre>
 * ProjectRestartWaiter waiter = LifecycleWaiter.prepareForRestart(dtProject);
 * if (waiter != null) {
 *     project.build(CLEAN_BUILD, monitor);  // Trigger the clean build
 *     waiter.await(timeoutMs);              // Wait for restart to complete
 * }
 * </pre>
 */
public final class LifecycleWaiter
{
    private static final String I_SERVICES_ORCHESTRATOR_NOT_AVAILABLE = "IServicesOrchestrator not available, skipping lifecycle wait"; //$NON-NLS-1$

    /** How often {@link #waitForProjectStarted(IDtProject, long)} asks again whether the project started. */
    private static final long REPROBE_MS = 1_000L;

    private LifecycleWaiter()
    {
        // Utility class
    }
    
    /**
     * Prepares to wait for project context restart by registering listener BEFORE the operation.
     * This avoids the race condition where the STOPPED event could be missed.
     * 
     * @param dtProject the DT project to wait for
     * @return ProjectRestartWaiter instance or null if services not available
     */
    public static ProjectRestartWaiter prepareForRestart(IDtProject dtProject)
    {
        if (dtProject == null)
        {
            Log.info("No DtProject provided for lifecycle wait"); //$NON-NLS-1$
            return null;
        }
        
        IServicesOrchestrator orchestrator = EdtAccess.projects().getServicesOrchestrator();
        if (orchestrator == null)
        {
            Log.info(I_SERVICES_ORCHESTRATOR_NOT_AVAILABLE);
            return null;
        }
        
        String projectName = dtProject.getName();
        Log.info("Preparing lifecycle listener for project restart: " + projectName); //$NON-NLS-1$
        
        return new ProjectRestartWaiter(orchestrator, projectName);
    }
    
    /**
     * {@link #prepareForRestart(IDtProject)} by the project's name, for a caller that has to start watching while
     * EDT does not return the project (it is unregistered from the moment its context stops until it is
     * initialized again, which is exactly when a restart is under way).
     *
     * @param projectName the name of the project to wait for
     * @return ProjectRestartWaiter instance or null if services not available
     */
    public static ProjectRestartWaiter prepareForRestart(String projectName)
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        IServicesOrchestrator orchestrator = activator == null ? null : activator.getServicesOrchestrator();
        if (projectName == null || orchestrator == null)
        {
            Log.info(I_SERVICES_ORCHESTRATOR_NOT_AVAILABLE);
            return null;
        }
        return new ProjectRestartWaiter(orchestrator, projectName);
    }

    /**
     * Waits for project context to reach STARTED state - or reports at once that it already has.
     * <p>
     * A project manager's {@code create()} starts the new project's context synchronously, so by the time a
     * caller begins to wait the STARTED event has usually fired already. A wait that only listened therefore
     * ran out its whole timeout after every create (issue #706). The listener is registered FIRST and EDT is
     * asked SECOND ({@link IWorkspaceOrchestrator#isStarted(IDtProject)}): a start that completes between
     * the two is seen by one or the other. The question is asked again every second while waiting, which
     * also covers an event that fired before the state it announces was readable.
     * <p>
     * Not for a RESTART: a project that is still started before it stops is reported started at once. Wait
     * for a restart with {@link #prepareForRestart(IDtProject)}.
     *
     * @param dtProject the DT project to wait for
     * @param timeoutMs timeout in milliseconds
     * @return true if STARTED state was reached, false if timeout occurred
     */
    public static boolean waitForProjectStarted(IDtProject dtProject, long timeoutMs)
    {
        if (dtProject == null)
        {
            Log.info("No DtProject provided for lifecycle wait"); //$NON-NLS-1$
            return false;
        }
        
        IServicesOrchestrator orchestrator = EdtAccess.projects().getServicesOrchestrator();
        if (orchestrator == null)
        {
            Log.info(I_SERVICES_ORCHESTRATOR_NOT_AVAILABLE);
            return false;
        }
        
        IWorkspaceOrchestrator workspaceOrchestrator = EdtAccess.projects().getWorkspaceOrchestrator();
        BooleanSupplier alreadyStarted =
            () -> workspaceOrchestrator != null && workspaceOrchestrator.isStarted(dtProject);
        return waitForProjectStarted(orchestrator, alreadyStarted, dtProject.getName(), timeoutMs, REPROBE_MS);
    }

    /**
     * {@link #waitForProjectStarted(IDtProject, long)} with its collaborators given; package-visible for tests.
     *
     * @param orchestrator the orchestrator whose lifecycle events are listened to
     * @param alreadyStarted asks whether the project's context is started now; a throw counts as "not yet"
     * @param projectName the project
     * @param timeoutMs timeout in milliseconds
     * @param reprobeMs how often {@code alreadyStarted} is asked again while waiting
     * @return true if STARTED state was reached, false if timeout occurred
     */
    static boolean waitForProjectStarted(IServicesOrchestrator orchestrator, BooleanSupplier alreadyStarted,
        String projectName, long timeoutMs, long reprobeMs)
    {
        StateWaiter waiter = new StateWaiter(orchestrator, projectName,
            (context, state) -> state == ServiceState.STARTED, alreadyStarted);
        return waiter.await(timeoutMs, reprobeMs);
    }

    /** The pre-registered clean listener signals only the context bearing this recovery request. */
    public static boolean waitForProjectStarted(long timeoutMs, CleanRestartEpoch.Recovery attempt)
    {
        return awaitState(attempt.started, () -> false, () -> false, attempt.project, timeoutMs, REPROBE_MS);
    }

    /** Registers before deletion, including for a project whose DT context is already absent. */
    public static ProjectReleaseWaiter prepareForRelease(IProject project, String projectName)
    {
        EdtAccess.Projects activator = EdtAccess.projects();
        return activator == null ? null : prepareForRelease(project, projectName,
            activator.getServicesOrchestrator(), activator.getDtProjectManager(),
            activator.getWorkspaceOrchestrator());
    }

    /** The production release predicate, with platform services supplied for headless tests. */
    static ProjectReleaseWaiter prepareForRelease(IProject project, String projectName,
        IServicesOrchestrator services, IDtProjectManager manager, IWorkspaceOrchestrator workspace)
    {
        if (services == null || manager == null || workspace == null)
        {
            return null;
        }
        return new ProjectReleaseWaiter(services, projectName,
            () -> manager.getDtProject(project) == null && !workspace.isStarted(project), REPROBE_MS);
    }

    /** Waits within the caller's remaining restart allowance before it probes or recovers the scope. */
    public static boolean waitForRestartJobs(RestartJobFailureSignal failureSignal, long timeoutMs)
    {
        return awaitState(new CountDownLatch(1), () -> !failureSignal.hasPendingRestartJobs(),
            () -> false, "EDT restart jobs", timeoutMs, REPROBE_MS); //$NON-NLS-1$
    }

    /**
     * Waits until {@code pending} has answered "nothing" for {@code quietMs} in a row, within {@code timeoutMs}. A
     * restart can be asked for a moment AFTER the previous one ended, so "nothing pending right now" is not enough;
     * anything pending restarts the quiet period. A probe that raises has not shown that nothing is pending, so it
     * counts as pending.
     *
     * <p>The probe is asked at least three times per quiet period and at least once a second.
     *
     * @return true when the quiet period elapsed, false on timeout or interruption
     */
    public static boolean waitForQuiescence(BooleanSupplier pending, long timeoutMs, long quietMs)
    {
        return waitForQuiescence(pending, timeoutMs, quietMs, () -> false);
    }

    /**
     * {@link #waitForQuiescence(BooleanSupplier, long, long)} that also ends - answering {@code false} - as soon as
     * {@code abort} says so (a cancelled background job, or one whose budget ran out - a deadline does not interrupt the worker).
     */
    public static boolean waitForQuiescence(BooleanSupplier pending, long timeoutMs, long quietMs,
        BooleanSupplier abort)
    {
        return waitForQuiescence(pending, timeoutMs, quietMs, abort, QuietClock.SYSTEM);
    }

    /** {@link #waitForQuiescence(BooleanSupplier, long, long, BooleanSupplier)} measured and paced on {@code clock}. */
    public static boolean waitForQuiescence(BooleanSupplier pending, long timeoutMs, long quietMs,
        BooleanSupplier abort, QuietClock clock)
    {
        return awaitQuiescence(pending, timeoutMs, quietMs, Math.min(REPROBE_MS, Math.max(1L, quietMs / 3)), abort,
            clock);
    }

    /** {@link #waitForQuiescence} with the poll interval given; package-visible for tests. */
    static boolean awaitQuiescence(BooleanSupplier pending, long timeoutMs, long quietMs, long pollMs)
    {
        return awaitQuiescence(pending, timeoutMs, quietMs, pollMs, () -> false, QuietClock.SYSTEM);
    }

    /** The time a quiescence wait is measured and paced on; a test steps it instead of sleeping. */
    public interface QuietClock
    {
        /** The monotonic system clock and a real sleep. */
        QuietClock SYSTEM = new QuietClock()
        {
            @Override
            public long nanoTime()
            {
                return System.nanoTime();
            }

            @Override
            public void sleep(long ms) throws InterruptedException
            {
                Thread.sleep(ms);
            }
        };

        /** @return a monotonic reading in nanoseconds */
        long nanoTime();

        /** Waits {@code ms} milliseconds between two probes. */
        void sleep(long ms) throws InterruptedException;
    }

    /** {@link #waitForQuiescence} with the poll interval, the abort and the clock given. */
    static boolean awaitQuiescence(BooleanSupplier pending, long timeoutMs, long quietMs, long pollMs,
        BooleanSupplier abort, QuietClock clock)
    {
        long deadline = clock.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        long quietNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, quietMs));
        long quietSince = -1L;
        try
        {
            while (true)
            {
                if (interruptedOrAborted(abort))
                {
                    return false;
                }
                boolean hasPending = pendingOrUnknown(pending);
                if (interruptedOrAborted(abort))
                {
                    return false;
                }
                long now = clock.nanoTime();
                quietSince = quietStart(hasPending, quietSince, now);
                if (!hasPending && now - quietSince >= quietNanos)
                {
                    return true;
                }
                if (deadline - now <= 0)
                {
                    Log.info("Timeout waiting for pending EDT work to end"); //$NON-NLS-1$
                    return false;
                }
                clock.sleep(Math.max(1L, Math.min(pollMs, TimeUnit.NANOSECONDS.toMillis(deadline - now) + 1)));
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Checks the interrupt flag first, then {@code abort}. */
    private static boolean interruptedOrAborted(BooleanSupplier abort)
    {
        return Thread.currentThread().isInterrupted() || abort.getAsBoolean();
    }

    /** When the current quiet period began: reset while something is pending, else kept or started at {@code now}. */
    private static long quietStart(boolean hasPending, long quietSince, long now)
    {
        if (hasPending)
        {
            return -1L;
        }
        return quietSince < 0 ? now : quietSince;
    }

    /** Whether something is pending; a probe that raises has proved nothing, which is not "nothing pending". */
    private static boolean pendingOrUnknown(BooleanSupplier pending)
    {
        try
        {
            return pending.getAsBoolean();
        }
        catch (RuntimeException e)
        {
            Log.info("Could not probe for pending restarts (" + e + "); counted as pending"); //$NON-NLS-1$ //$NON-NLS-2$
            return true;
        }
    }

    /** One bounded, periodically re-probed wait for started, released, and restart states. */
    private static boolean awaitState(CountDownLatch event, BooleanSupplier alreadyThere,
        BooleanSupplier abort, String projectName, long timeoutMs, long reprobeMs)
    {
        try
        {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
            while (true)
            {
                if (Thread.currentThread().isInterrupted())
                {
                    return false;
                }
                boolean reached = stateReached(event, alreadyThere, projectName);
                if (Thread.currentThread().isInterrupted())
                {
                    return false;
                }
                if (reached)
                {
                    return true;
                }
                if (abortedOrInterrupted(abort))
                {
                    return false;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0)
                {
                    Log.info("Timeout waiting for project lifecycle state: " + projectName); //$NON-NLS-1$
                    return false;
                }
                long slice = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(Math.max(1L, reprobeMs)));
                if (event.await(slice, TimeUnit.NANOSECONDS))
                {
                    return true;
                }
            }
        }
        catch (InterruptedException e)
        {
            try
            {
                Log.info("Lifecycle wait interrupted for: " + projectName); //$NON-NLS-1$
                return false;
            }
            finally
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Whether the event fired or, failing that, the probe already sees the state. */
    private static boolean stateReached(CountDownLatch event, BooleanSupplier alreadyThere, String projectName)
    {
        return event.getCount() == 0 || probe(alreadyThere, projectName);
    }

    /** Asks {@code abort} first, then checks the interrupt flag. */
    private static boolean abortedOrInterrupted(BooleanSupplier abort)
    {
        return abort.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    /** A throwing state probe means the state has not been verified yet. */
    private static boolean probe(BooleanSupplier condition, String projectName)
    {
        try
        {
            return condition.getAsBoolean();
        }
        catch (RuntimeException e)
        {
            Log.info("Could not probe lifecycle state of " + projectName + " (" + e //$NON-NLS-1$ //$NON-NLS-2$
                + "); waiting for its lifecycle event"); //$NON-NLS-1$
            return false;
        }
    }

    /** Registers the listener before any state probe or mutating operation can run. */
    private static final class StateWaiter
    {
        private final IServicesOrchestrator orchestrator;
        private final String projectName;
        private final BooleanSupplier alreadyThere;
        private final CountDownLatch event = new CountDownLatch(1);
        private final AtomicBoolean cleaned = new AtomicBoolean();
        private final IServiceContextLifecycleListener listener;

        StateWaiter(IServicesOrchestrator orchestrator, String projectName,
            BiPredicate<ProjectContext, ServiceState> matches, BooleanSupplier alreadyThere)
        {
            this.orchestrator = orchestrator;
            this.projectName = projectName;
            this.alreadyThere = alreadyThere;
            listener = (context, state) -> {
                if (context instanceof ProjectContext)
                {
                    ProjectContext projectContext = (ProjectContext)context;
                    IDtProject project = projectContext.getProject();
                    if (project != null && projectName.equals(project.getName())
                        && matches.test(projectContext, state))
                    {
                        event.countDown();
                    }
                }
            };
            orchestrator.addListener(listener);
        }

        boolean await(long timeoutMs, long reprobeMs)
        {
            try
            {
                return awaitState(event, alreadyThere, () -> false, projectName, timeoutMs, reprobeMs);
            }
            finally
            {
                cleanup();
            }
        }

        void cleanup()
        {
            if (cleaned.compareAndSet(false, true))
            {
                try
                {
                    orchestrator.removeListener(listener);
                }
                catch (RuntimeException e)
                {
                    cleaned.set(false);
                    Log.error("Error removing lifecycle listener", e); //$NON-NLS-1$
                }
            }
        }
    }

    /** A DELETE stop event or an absent DT registration and stopped workspace context proves release. */
    public static final class ProjectReleaseWaiter
    {
        private final StateWaiter waiter;
        private final long reprobeMs;

        ProjectReleaseWaiter(IServicesOrchestrator orchestrator, String projectName,
            BooleanSupplier released, long reprobeMs)
        {
            this.reprobeMs = reprobeMs;
            waiter = new StateWaiter(orchestrator, projectName,
                (context, state) -> state == ServiceState.STOPPED && context.getStopType() == ProjectStopType.DELETE,
                released);
        }

        public boolean await(long timeoutMs)
        {
            return waiter.await(timeoutMs, reprobeMs);
        }

        public void cleanup()
        {
            waiter.cleanup();
        }
    }

    /**
     * Helper class for waiting on project restart with pre-registered listener.
     * This allows registering the listener BEFORE triggering the operation
     * that causes the restart, avoiding race conditions.
     */
    public static class ProjectRestartWaiter
    {
        private final IServicesOrchestrator orchestrator;
        private final String projectName;
        private final CountDownLatch stoppedLatch = new CountDownLatch(1);
        private final CountDownLatch startedLatch = new CountDownLatch(1);
        private volatile boolean seenStopped;
        private final IServiceContextLifecycleListener listener;
        private final long registrationTime;
        private final AtomicReference<BiConsumer<ProjectContext, ServiceState>> cleanObserver = new AtomicReference<>();

        /**
         * Also deliver every event with its context to a clean. The clean attributes an event by the marks EDT
         * carries in the context (its phase origin, its start request), never by this waiter's latches or by the
         * thread that delivers it.
         */
        public void observeClean(BiConsumer<ProjectContext, ServiceState> observer)
        {
            cleanObserver.set(observer);
        }
        /** Every lifecycle event of the project seen since the listener was registered. */
        private final java.util.concurrent.atomic.AtomicLong lifecycleEvents = new java.util.concurrent.atomic.AtomicLong();
        /** Guards {@link #cleanup()} so abandoning a wait cannot double-remove the listener. */
        private final AtomicBoolean cleaned = new AtomicBoolean(false);
        
        ProjectRestartWaiter(IServicesOrchestrator orchestrator, String projectName)
        {
            this.orchestrator = orchestrator;
            this.projectName = projectName;
            this.registrationTime = System.currentTimeMillis();
            
            this.listener = new IServiceContextLifecycleListener()
            {
                @Override
                public void contextStateChanged(ILifecycleContext context, ServiceState state)
                {
                    if (context instanceof ProjectContext)
                    {
                        ProjectContext projectContext = (ProjectContext) context;
                        IDtProject contextProject = projectContext.getProject();
                        
                        if (contextProject != null && projectName.equals(contextProject.getName()))
                        {
                            Log.info("Lifecycle event for " + projectName + ": " + state); //$NON-NLS-1$ //$NON-NLS-2$
                            recordState(projectContext, state);
                        }
                    }
                }
            };
            
            // Register listener immediately in constructor
            orchestrator.addListener(listener);
            Log.info("Lifecycle listener registered for: " + projectName); //$NON-NLS-1$
        }
        
        private void recordState(ProjectContext context, ServiceState state)
        {
            lifecycleEvents.incrementAndGet();
            BiConsumer<ProjectContext, ServiceState> observer = cleanObserver.get();
            if (observer != null)
            {
                observer.accept(context, state);
            }
            if (state == ServiceState.STOPPED)
            {
                seenStopped = true;
                stoppedLatch.countDown();
            }
            else if (state == ServiceState.STARTED && seenStopped)
            {
                startedLatch.countDown();
            }
        }

        /**
         * Waits for the project restart to complete.
         * Call this AFTER triggering the operation that causes the restart.
         * 
         * @param timeoutMs timeout in milliseconds
         * @return true if restart completed, false on timeout
         */
        public boolean await(long timeoutMs)
        {
            return await(timeoutMs, null);
        }

        /** Stops either phase when a platform restart job failed, including before STOPPED. */
        public boolean await(long timeoutMs, RestartJobFailureSignal failureSignal)
        {
            try
            {
                long remaining = Math.max(0L, timeoutMs - (System.currentTimeMillis() - registrationTime));
                BooleanSupplier failed = () -> failureSignal != null && failureSignal.hasFailed();
                if (!awaitState(stoppedLatch, () -> false, failed, projectName, remaining, REPROBE_MS))
                {
                    return false;
                }
                remaining = Math.max(0L, timeoutMs - (System.currentTimeMillis() - registrationTime));
                return awaitState(startedLatch, () -> false, failed, projectName, remaining, REPROBE_MS);
            }
            finally
            {
                cleanup();
            }
        }

        /**
         * As {@link #await(long, RestartJobFailureSignal)}, but bounded by an absolute {@link System#nanoTime()}
         * deadline instead of a timeout counted from the registration, so a caller that already spent part of its
         * allowance (the change itself) is not charged for that time twice.
         *
         * <p>Unlike {@code await}, this does NOT remove the listener: a caller that goes on watching the project
         * ({@link #lifecycleEvents()}) after its first restart calls {@link #cleanup()} itself when it is done.
         */
        public boolean awaitUntil(long deadlineNanos, RestartJobFailureSignal failureSignal)
        {
            BooleanSupplier failed = () -> failureSignal != null && failureSignal.hasFailed();
            if (!awaitState(stoppedLatch, () -> false, failed, projectName, remainingMs(deadlineNanos), REPROBE_MS))
            {
                return false;
            }
            return awaitState(startedLatch, () -> false, failed, projectName, remainingMs(deadlineNanos),
                REPROBE_MS);
        }

        /**
         * Waits for STOPPED then STARTED, or for a caller's fresh state probe to confirm completion.
         * A missed event must not consume the budget still needed for derived data. The caller must
         * recheck current state after this wait: a latched event can belong to an earlier restart.
         * This overload keeps the listener registered until the caller invokes {@link #cleanup()}.
         *
         * @param deadlineNanos the caller's absolute deadline
         * @param failureSignal the observed restart-job failure, or null
         * @param completed fresh completion predicate, including pending restart requests/jobs
         * @return whether the restart event or state was observed before the wait ended
         */
        public boolean awaitUntil(long deadlineNanos, RestartJobFailureSignal failureSignal,
            BooleanSupplier completed)
        {
            return awaitState(startedLatch, completed, () -> failureSignal != null && failureSignal.hasFailed(),
                projectName, remainingMs(deadlineNanos), REPROBE_MS);
        }

        /**
         * How many lifecycle events of the project (any state) were seen since the listener was registered, until
         * {@link #cleanup()}. Two equal readings mean its context neither stopped nor started in between: whatever
         * was observed between them belongs to one generation of the context.
         */
        public long lifecycleEvents()
        {
            return lifecycleEvents.get();
        }

        private static long remainingMs(long deadlineNanos)
        {
            return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
        }

        /**
         * Cleanup resources. Called automatically by await(), but can be called
         * manually if await() is not going to be called.
         */
        public void cleanup()
        {
            // Idempotent: a caller that abandons the wait (clean timeout, early error) cleans up in
            // a finally, which may run after await() already cleaned up on the normal path.
            if (!cleaned.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                orchestrator.removeListener(listener);
                Log.info("Lifecycle listener removed for: " + projectName); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                // Removal did NOT happen, so the listener is still registered: release the guard so
                // the caller's fallback cleanup can try again. Keeping it set would retire a still
                // -live listener for the rest of the session.
                cleaned.set(false);
                Log.error("Error removing lifecycle listener", e); //$NON-NLS-1$
            }
        }
    }
}
