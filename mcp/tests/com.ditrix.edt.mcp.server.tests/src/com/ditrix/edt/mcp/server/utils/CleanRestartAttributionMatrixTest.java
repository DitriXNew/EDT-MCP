/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStartType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/**
 * The attribution model of stand/work/1106/MODEL.md as a matrix, driven through the production path: EDT phase
 * participant ({@link CleanRestartLifecycle}) -> lifecycle listener ({@link LifecycleWaiter.ProjectRestartWaiter})
 * -> {@link RestartJobFailureSignal} -> {@link CleanRestartEpoch}, with the real Eclipse job manager.
 *
 * <p>Invariant under test: an event is evidence for this clean exactly when the mark EDT carried into the context
 * names this clean's request (the native phase ran on the restart job our token was transferred to, or the start
 * context carries our current recovery attempt), and - for the native transition - it arrived within that job's
 * run. The thread or job that DELIVERS the event never matters. Every event that is not ours makes the call
 * unprovable (never a success), so neither a false success nor a false refusal depends on the delivery path.
 */
public class CleanRestartAttributionMatrixTest
{
    private static final long WAIT_MS = 5_000;

    /** The job in which EDT performed the lifecycle phase. */
    enum Producer
    {
        /** The ProjectRestartJob that received this clean's token. */
        OWN_RESTART,
        /** Another ProjectRestartJob (another request, same project). */
        FOREIGN_RESTART,
        /** Any other Eclipse job, e.g. a workspace start. */
        OTHER_JOB,
        /** No job at all. */
        NO_JOB
    }

    /** Who calls the lifecycle listener after the phase. */
    enum Delivery
    {
        INLINE, ANOTHER_JOB, ANOTHER_THREAD
    }

    /** Native events of the dependent: both halves, or only the STOPPED of a job that then fails. */
    enum Events
    {
        STOPPED_THEN_STARTED, STOPPED_ONLY
    }

    @Test public void nativeEvidenceDependsOnTheMarkedProducerAndItsRunNeverOnTheDeliverer() throws Exception
    {
        List<String> failures = new ArrayList<>();
        int cases = 0;
        for (Producer producer : Producer.values())
        {
            for (Delivery delivery : Delivery.values())
            {
                for (boolean withinRun : new boolean[] {true, false})
                {
                    for (Events events : Events.values())
                    {
                        for (boolean failed : new boolean[] {false, true})
                        {
                            cases++;
                            String label = producer + "/" + delivery + "/" + (withinRun ? "in-run" : "after-done")
                                + "/" + events + "/" + (failed ? "failed" : "ok");
                            Outcome outcome = runNative(producer, delivery, withinRun, events, failed);
                            boolean own = producer == Producer.OWN_RESTART;
                            boolean credited = own && withinRun;
                            check(failures, label, "recorded", true, outcome.recorded);
                            check(failures, label, "confirmed(Ext)",
                                credited && events == Events.STOPPED_THEN_STARTED, outcome.confirmed);
                            check(failures, label, "stranded(Ext)",
                                credited && events == Events.STOPPED_ONLY && failed, outcome.stranded);
                            check(failures, label, "foreign evidence", !own, outcome.foreign);
                            check(failures, label, "root confirmed by its own OK receipt", !failed,
                                outcome.rootConfirmed);
                        }
                    }
                }
            }
        }
        assertEquals(4 * 3 * 2 * 2 * 2, cases);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /** The recovery start's STARTED, marked or not, delivered by the recovery job itself or by anyone else. */
    enum Mark
    {
        CURRENT_ATTEMPT, EARLIER_ATTEMPT, NONE
    }

    @Test public void recoveryEvidenceDependsOnTheRequestMarkNeverOnTheDeliverer() throws Exception
    {
        List<String> failures = new ArrayList<>();
        int cases = 0;
        for (Delivery delivery : Delivery.values())
        {
            for (Mark mark : Mark.values())
            {
                for (ServiceState state : new ServiceState[] {ServiceState.STARTED, ServiceState.STOPPED})
                {
                    for (boolean returned : new boolean[] {true, false})
                    {
                        cases++;
                        String label = delivery + "/" + mark + "/" + state + "/"
                            + (returned ? "start-returned" : "start-failed");
                        Outcome outcome = runRecovery(delivery, mark, state, returned);
                        boolean proof = mark == Mark.CURRENT_ATTEMPT && state == ServiceState.STARTED;
                        check(failures, label, "wait released", proof, outcome.waited);
                        check(failures, label, "confirmed(Ext)", proof && returned, outcome.confirmed);
                        // Every event of a start we issued is ours, even the STOPPED of a failed one (b1106q):
                        // only an unmarked start of a watched project makes the call unprovable.
                        check(failures, label, "foreign evidence", mark == Mark.NONE, outcome.foreign);
                    }
                }
            }
        }
        assertEquals(3 * 3 * 2 * 2, cases);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /**
     * Ratchet on the same invariant: no code that judges a clean reads the identity of the thread or job that
     * DELIVERS an event. The current job is read only where EDT performs the phase (and, for a participant that
     * registered too late, together with the proof of an inline native call); the current thread only to recognise
     * the builder's own enqueue, to read its stack, or for interruption.
     */
    @Test public void noAttributionReadsTheDeliveringThreadOrJob() throws Exception
    {
        String root = "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/"; //$NON-NLS-1$
        List<String> violations = new ArrayList<>();
        int currentJobReads = 0;
        for (String file : List.of("utils/CleanRestartEpoch.java", "utils/CleanRestartLifecycle.java",
            "utils/RestartJobFailureSignal.java", "utils/LifecycleWaiter.java", "tools/impl/CleanProjectTool.java"))
        {
            java.io.File source = locate(root + file);
            assertNotNull("source not found: " + file, source);
            List<String> lines = java.nio.file.Files.readAllLines(source.toPath());
            for (int i = 0; i < lines.size(); i++)
            {
                String line = lines.get(i);
                String where = file + ":" + (i + 1) + ": " + line.trim();
                if (line.contains("currentJob()"))
                {
                    currentJobReads++;
                    if (!file.endsWith("CleanRestartLifecycle.java"))
                    {
                        violations.add(where);
                    }
                }
                String rest = line.replace("Thread.currentThread().isInterrupted()", "")
                    .replace("Thread.currentThread().interrupt()", "");
                if (rest.contains("Thread.currentThread()") && !(file.endsWith("CleanRestartEpoch.java")
                    && rest.contains("builder") || rest.contains("Thread.currentThread().getStackTrace()")))
                {
                    violations.add(where);
                }
            }
        }
        assertTrue(String.join("\n", violations), violations.isEmpty());
        assertEquals("the phase record and the inline-native proof", 2, currentJobReads);
    }

    private static java.io.File locate(String relative)
    {
        java.io.File dir = new java.io.File(System.getProperty("user.dir")); //$NON-NLS-1$
        for (int i = 0; i < 12 && dir != null; i++)
        {
            java.io.File candidate = new java.io.File(dir, relative);
            if (candidate.exists())
            {
                return candidate;
            }
            dir = dir.getParentFile();
        }
        return null;
    }

    private static void check(List<String> failures, String label, String what, boolean expected, boolean actual)
    {
        if (expected != actual)
        {
            failures.add(label + ": " + what + " expected " + expected + " but was " + actual);
        }
    }

    private static final class Outcome
    {
        boolean recorded;
        boolean confirmed;
        boolean stranded;
        boolean foreign;
        boolean rootConfirmed;
        boolean waited;
    }

    /** One clean of Base whose restart takes the dependent Ext along. */
    private static final class Fixture implements AutoCloseable
    {
        final IDtProject base = project("Base");
        final IDtProject ext = project("Ext");
        final Map<IDtProject, String> queue = new HashMap<>(Map.of(base, "UserStartedProjectCleanup"));
        final IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        final LifecycleWaiter.ProjectRestartWaiter waiter = new LifecycleWaiter.ProjectRestartWaiter(services, "Ext");
        final IServiceContextLifecycleListener listener;
        final RestartJobFailureSignal signal =
            new RestartJobFailureSignal(Job.getJobManager(), job -> job instanceof ProjectRestartJob);
        final CleanRestartEpoch epoch;

        Fixture()
        {
            var captured = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
            verify(services).addListener(captured.capture());
            listener = captured.getValue();
            waiter.observeClean(signal::lifecycleEvent);
            Object lock = new Object();
            epoch = signal.beginClean("Base", lock, queue, queue::put);
            synchronized (lock)
            {
                assertTrue(epoch.claimRequest(null));
            }
            epoch.endBuild();
        }

        @Override public void close()
        {
            waiter.cleanup();
            signal.close();
        }

        void deliver(Delivery delivery, ProjectContext context, ServiceState state) throws InterruptedException
        {
            Runnable call = () -> listener.contextStateChanged(context, state);
            switch (delivery)
            {
                case INLINE -> call.run();
                case ANOTHER_JOB -> {
                    Job dispatcher = Job.create("lifecycle dispatcher", (IProgressMonitor monitor) -> {
                        call.run();
                        return Status.OK_STATUS;
                    });
                    dispatcher.schedule();
                    dispatcher.join();
                }
                case ANOTHER_THREAD -> {
                    Thread thread = new Thread(call, "lifecycle dispatcher");
                    thread.start();
                    thread.join(WAIT_MS);
                    assertFalse(thread.isAlive());
                }
            }
        }

        /** Runs {@code job} and returns once every global job listener has been told of its end. */
        void runToDone(Job job) throws InterruptedException
        {
            CountDownLatch done = new CountDownLatch(1);
            // Eclipse notifies a job's own listeners after the global ones, the signal among them.
            job.addJobChangeListener(new JobChangeAdapter()
            {
                @Override public void done(IJobChangeEvent event)
                {
                    done.countDown();
                }
            });
            job.schedule();
            assertTrue(done.await(WAIT_MS, TimeUnit.MILLISECONDS));
        }
    }

    private static IDtProject project(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    /** A job body that may throw the checked exceptions of the deliverers. */
    private interface Body
    {
        void run() throws Exception;
    }

    private static Job job(String name, boolean restart, Map<IDtProject, String> requests, IStatus status, Body body,
        AtomicReference<Throwable> error)
    {
        if (restart)
        {
            return new ProjectRestartJob(requests, null)
            {
                @Override protected IStatus run(IProgressMonitor monitor)
                {
                    return guarded(body, error, status);
                }
            };
        }
        return new Job(name)
        {
            @Override protected IStatus run(IProgressMonitor monitor)
            {
                return guarded(body, error, status);
            }
        };
    }

    private static IStatus guarded(Body body, AtomicReference<Throwable> error, IStatus status)
    {
        try
        {
            body.run();
        }
        catch (Throwable e)
        {
            error.compareAndSet(null, e);
        }
        return status;
    }

    private static Outcome runNative(Producer producer, Delivery delivery, boolean withinRun, Events events,
        boolean failed) throws Exception
    {
        try (Fixture f = new Fixture())
        {
            AtomicReference<Throwable> error = new AtomicReference<>();
            List<ProjectContext> contexts = new ArrayList<>();
            // EDT performs the phase and only then notifies the listeners of that context.
            Body phases = () -> {
                var phase = new CleanRestartLifecycle();
                ProjectContext stopped = new ProjectContext(f.ext);
                phase.disposing(stopped);
                contexts.add(stopped);
                if (withinRun)
                {
                    f.deliver(delivery, stopped, ServiceState.STOPPED);
                }
                if (events == Events.STOPPED_THEN_STARTED)
                {
                    ProjectContext started = new ProjectContext(f.ext);
                    phase.loaded(started);
                    contexts.add(started);
                    if (withinRun)
                    {
                        f.deliver(delivery, started, ServiceState.STARTED);
                    }
                }
            };
            boolean own = producer == Producer.OWN_RESTART;
            IStatus status = failed ? Status.CANCEL_STATUS : Status.OK_STATUS;
            // EDT copies the queue, token included, into the job that the watchdog creates.
            Job restart = job("restart", true, Map.copyOf(f.queue), status, own ? phases : () -> {}, error);
            f.queue.clear();
            switch (producer)
            {
                case OWN_RESTART -> {
                    // The phases run inside the token-carrying job.
                }
                case FOREIGN_RESTART -> f.runToDone(job("foreign", true, Map.of(f.ext, "Other"),
                    Status.OK_STATUS, phases, error));
                case OTHER_JOB -> f.runToDone(job("workspace start", false, null, Status.OK_STATUS, phases, error));
                case NO_JOB -> phases.run();
            }
            f.runToDone(restart);
            if (!withinRun)
            {
                // A late delivery of the same contexts, after the job's end is on record.
                f.deliver(delivery, contexts.get(0), ServiceState.STOPPED);
                if (contexts.size() > 1)
                {
                    f.deliver(delivery, contexts.get(1), ServiceState.STARTED);
                }
            }
            if (error.get() != null)
            {
                throw new AssertionError(error.get());
            }
            Outcome outcome = new Outcome();
            outcome.recorded = f.epoch.recorded();
            outcome.confirmed = f.epoch.confirmed("Ext");
            outcome.stranded = f.epoch.stranded("Ext");
            outcome.foreign = f.signal.hasForeignCompletion();
            outcome.rootConfirmed = f.epoch.confirmed("Base");
            return outcome;
        }
    }

    private static Outcome runRecovery(Delivery delivery, Mark mark, ServiceState state, boolean returned)
        throws Exception
    {
        try (Fixture f = new Fixture())
        {
            AtomicReference<Throwable> error = new AtomicReference<>();
            // The clean's own failed job stranded Ext: the only state that admits a recovery.
            Job restart = job("restart", true, Map.copyOf(f.queue), Status.CANCEL_STATUS, () -> {
                ProjectContext stopped = new ProjectContext(f.ext);
                new CleanRestartLifecycle().disposing(stopped);
                f.listener.contextStateChanged(stopped, ServiceState.STOPPED);
            }, error);
            f.queue.clear();
            f.runToDone(restart);
            assertTrue(f.epoch.stranded("Ext"));

            IProject resource = mock(IProject.class);
            var earlier = new WorkspaceProjectStartRequest(resource, ProjectStartType.CLEAN_IMPORT);
            f.epoch.endRecovery(f.epoch.beginRecovery("Ext", earlier), false);
            var request = new WorkspaceProjectStartRequest(resource, ProjectStartType.CLEAN_IMPORT);
            Outcome outcome = new Outcome();
            Job recovery = job("recovery", false, null, Status.OK_STATUS, () -> {
                var attempt = f.epoch.beginRecovery("Ext", request);
                assertNotNull(attempt);
                boolean completed = false;
                try
                {
                    ProjectContext started = switch (mark)
                    {
                        case CURRENT_ATTEMPT -> CleanRestartTestJob.startContext(f.ext, request);
                        case EARLIER_ATTEMPT -> CleanRestartTestJob.startContext(f.ext, earlier);
                        case NONE -> new ProjectContext(f.ext);
                    };
                    // A workspace start performs its phases on its own job, not a restart job.
                    new CleanRestartLifecycle().loaded(started);
                    f.deliver(delivery, started, state);
                    outcome.waited = LifecycleWaiter.waitForProjectStarted(
                        mark == Mark.CURRENT_ATTEMPT && state == ServiceState.STARTED ? WAIT_MS : 50, attempt);
                    completed = returned && outcome.waited;
                }
                finally
                {
                    f.epoch.endRecovery(attempt, completed);
                }
            }, error);
            f.runToDone(recovery);
            if (error.get() != null)
            {
                throw new AssertionError(error.get());
            }
            outcome.confirmed = f.epoch.confirmed("Ext");
            outcome.foreign = f.signal.hasForeignCompletion();
            return outcome;
        }
    }
}
