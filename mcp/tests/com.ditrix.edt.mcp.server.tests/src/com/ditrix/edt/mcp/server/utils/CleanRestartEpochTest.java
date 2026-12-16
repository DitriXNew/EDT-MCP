/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CleanRestartTestJob.done;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import org.eclipse.core.resources.IProject;
import com._1c.g5.v8.dt.core.lifecycle.ProjectStartType;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.mockito.ArgumentCaptor;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;

import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

public class CleanRestartEpochTest
{
    @Test public void onlyTheBuildersEnqueueAndItsOwnTransferCanIssueAReceipt() throws Exception
    {
        Object lock = new Object();
        IDtProject root = mock(IDtProject.class), replacement = mock(IDtProject.class);
        when(root.getName()).thenReturn("Base");
        when(replacement.getName()).thenReturn("Base");
        Map<IDtProject, String> queue = new HashMap<>();
        Job transfer = Job.create("transfer", monitor -> {});
        for (String fault : new String[] {"none", "caller", "lock", "ended", "cause", "overwrite", "identity", "mixed"})
        {
            queue.clear();
            queue.put(root, fault.equals("cause") ? "external" : "UserStartedProjectCleanup");
            CleanRestartEpoch epoch = new CleanRestartEpoch("Base", lock, queue, queue::put)
            {
                @Override boolean builderWatchdog(Job job) { return job == transfer; }
            };
            Runnable enqueue = () -> {
                synchronized (lock) { epoch.scheduled(transfer); }
            };
            if (fault.equals("ended")) { epoch.endBuild(); }
            if (fault.equals("caller"))
            {
                Thread external = new Thread(enqueue);
                external.start();
                external.join();
            }
            else if (fault.equals("lock")) { epoch.scheduled(transfer); }
            else { enqueue.run(); }

            if (fault.equals("identity")) { queue.clear(); }
            if (fault.equals("identity") || fault.equals("mixed")) { queue.put(replacement, "another request"); }
            if (fault.equals("overwrite")) { queue.put(root, "UserStartedProjectCleanup"); }
            Job restart = new ProjectRestartJob(queue, null);
            epoch.transferred(restart, Map.copyOf(queue));
            assertFalse(fault, epoch.confirmed("Base"));
            epoch.finished(done(restart, Status.OK_STATUS));
            assertEquals(fault, fault.equals("none"), epoch.confirmed("Base"));
        }
    }

    /**
     * The post-build stamp lands on the target's still-queued native request whoever opened its batch; it never
     * lands on a changed, duplicated, transferred or already marked request, nor after cancellation.
     */
    @Test public void assistedSchedulingStampsOnlyTheStillQueuedNativeExtensionClean() throws Exception
    {
        IDtProject extension = mock(IDtProject.class);
        when(extension.getName()).thenReturn("Base.tests");
        IDtProject other = mock(IDtProject.class);
        when(other.getName()).thenReturn("Base.tests");
        Job watchdog = Job.create("watchdog", monitor -> {});
        Object lock = new Object();
        for (String fault : new String[] {"none", "foreign", "changed", "identity", "mixed", "transferred",
            "newBatch", "anotherToken", "overwrittenAfterStamp", "noJob", "noTransition", "canceled"})
        {
            var queue = new HashMap<>(Map.of(extension, "UserStartedProjectCleanup"));
            CleanRestartEpoch epoch = new CleanRestartEpoch("Base.tests", lock, queue, (project, reason) -> {
                assertTrue(Thread.holdsLock(lock));
                assertNotNull(queue.put(project, reason));
            })
            {
                @Override StackTraceElement[] builderStack(Thread issuingThread)
                {
                    return fault.equals("foreign") ? Thread.currentThread().getStackTrace() : enqueueStack(false);
                }
            };
            Thread worker = new Thread(() -> epoch.scheduled(watchdog));
            synchronized (lock)
            {
                worker.start();
                worker.join(2_000);
                assertFalse("a worker delivering scheduled must not take EDT's monitor", worker.isAlive());
            }
            if (fault.equals("transferred"))
            {
                epoch.transferred(watchdog, Map.copyOf(queue));
                queue.clear();
            }
            if (fault.equals("newBatch"))
            {
                // A batch opened after the build's own one was transferred: the job made from it still runs after
                // this build. The earlier, unmarked transfer is foreign evidence at the signal (I3).
                queue.clear();
                queue.put(extension, "UserStartedProjectCleanup");
            }
            if (fault.equals("changed")) { queue.put(extension, "CompatibilityModeChange"); }
            if (fault.equals("anotherToken")) { queue.put(extension, new String("UserStartedProjectCleanup")); }
            if (fault.equals("mixed")) { queue.put(other, "another request"); }
            var monitor = new NullProgressMonitor();
            monitor.setCanceled(fault.equals("canceled"));
            epoch.buildReturned(fault.equals("identity") ? other : extension, monitor);
            epoch.endBuild();
            if (fault.equals("overwrittenAfterStamp")) { queue.put(extension, "UserStartedProjectCleanup"); }
            Job job = new ProjectRestartJob(queue, null);
            if (!fault.equals("noJob")) { epoch.transferred(job, Map.copyOf(queue)); }
            if (!fault.equals("noTransition"))
            {
                epoch.observed("Base.tests", job, ServiceState.STOPPED);
            }
            epoch.observed("Base.tests", job, ServiceState.STARTED);
            assertFalse("events without done cannot confirm " + fault, epoch.confirmed("Base.tests"));
            epoch.finished(done(job, Status.OK_STATUS));
            assertEquals(fault, Set.of("none", "foreign", "newBatch").contains(fault), epoch.confirmed("Base.tests"));
        }
    }

    private static StackTraceElement frame(String type, String method)
    {
        return new StackTraceElement(type, method, null, -1);
    }

    private static StackTraceElement[] enqueueStack(boolean proxied)
    {
        String dt = "com._1c.g5.v8.dt.";
        var schedule = frame(Job.class.getName(), "schedule");
        var bootstrap = frame(dt + "internal.core.lifecycle.DtProjectResourceLifecycleBootstrap",
            "scheduleDtProjectRestart");
        var proxy = frame(dt + "core.lifecycle.IDtProjectResourceLifecycleBootstrap$pbryglu",
            "scheduleDtProjectRestart");
        var clean = frame(dt + "bm.xtext.CustomXtextBuilder", "clean");
        return proxied ? new StackTraceElement[] {schedule, bootstrap, proxy, clean}
            : new StackTraceElement[] {schedule, bootstrap, clean};
    }

    @Test public void theEdtServiceProxyForwardsOnlyTheBuildersRestartCall()
    {
        var stack = enqueueStack(true);
        assertTrue("EDT binds the bootstrap through Peaberry", CleanRestartEpoch.schedulingClean(stack));
        var nested = new StackTraceElement[stack.length + 2];
        System.arraycopy(stack, 0, nested, 2, stack.length);
        nested[0] = stack[0];
        nested[1] = frame("another.Listener", "scheduled");
        assertFalse("a nested foreign schedule still has the builder below it",
            CleanRestartEpoch.schedulingClean(nested));
        stack[2] = frame(stack[2].getClassName(), "anotherMethod");
        assertFalse(CleanRestartEpoch.schedulingClean(stack));
        stack[2] = frame("another.Service", "scheduleDtProjectRestart");
        assertFalse(CleanRestartEpoch.schedulingClean(stack));
    }

    private static final class Delivery
    {
        final Object lock = new Object();
        final IDtProject target = mock(IDtProject.class);
        final IDtProject other = mock(IDtProject.class);
        final Job own = Job.create("clean watchdog", monitor -> {});
        final Job foreign = Job.create("other watchdog", monitor -> {});
        final Job restart = Job.create("clean restart", monitor -> {});
        final Map<IDtProject, String> queue = new HashMap<>();
        StackTraceElement[] stack = {};
        final CleanRestartEpoch epoch = new CleanRestartEpoch("Ext", lock, queue, queue::put)
        {
            @Override StackTraceElement[] builderStack(Thread thread) { return stack; }
        };

        Delivery()
        {
            when(target.getName()).thenReturn("Ext");
            when(other.getName()).thenReturn("Elsewhere");
        }

        void deliver(ExecutorService worker, Job watchdog) throws Exception
        {
            // The builder still owns the bootstrap monitor when another worker drains the job's events.
            synchronized (lock)
            {
                worker.submit(() -> epoch.scheduled(watchdog)).get(2, TimeUnit.SECONDS);
            }
        }

        void enqueue(ExecutorService worker, boolean proxied) throws Exception
        {
            queue.put(target, "UserStartedProjectCleanup");
            stack = enqueueStack(proxied);
            deliver(worker, own);
            stack = new StackTraceElement[0];
        }

        void stamp()
        {
            epoch.buildReturned(target, new NullProgressMonitor());
            assertNotNull(queue.get(target));
            assertNotSame("the healthy native request must be stamped", "UserStartedProjectCleanup", queue.get(target));
            epoch.endBuild();
        }

        void complete()
        {
            epoch.transferred(restart, Map.copyOf(queue));
            epoch.observed("Ext", restart, ServiceState.STOPPED);
            epoch.observed("Ext", restart, ServiceState.STARTED);
            assertFalse(epoch.confirmed("Ext"));
            var event = done(restart, Status.OK_STATUS);
            epoch.finished(event);
            epoch.finished(event);
            assertTrue(epoch.confirmed("Ext"));
        }
    }

    @Test public void foreignWatchdogBeforeTheBuildersOwnOffThreadScheduleCannotSpendItsReceipt() throws Exception
    {
        var worker = Executors.newSingleThreadExecutor();
        try
        {
            Delivery call = new Delivery();
            call.deliver(worker, call.foreign);
            call.enqueue(worker, false);
            call.stamp();
            call.complete();
        }
        finally
        {
            worker.shutdownNow();
        }
    }

    @Test public void foreignCallbacksAndReplaysAtEveryHandoffPreserveOnlyTheNativeReceipt() throws Exception
    {
        var worker = Executors.newSingleThreadExecutor();
        try
        {
            // Put each independent notification before the native enqueue, before its stamp, or after the stamp.
            for (int watchdog = 0; watchdog < 3; watchdog++)
            {
                for (int transfer = 0; transfer < 3; transfer++)
                {
                    for (int replay = 0; replay < 3; replay++)
                    {
                        Delivery call = new Delivery();
                        for (int phase = 0; phase < 3; phase++)
                        {
                            if (phase == watchdog) { call.deliver(worker, call.foreign); }
                            if (phase == transfer)
                            {
                                call.epoch.transferred(call.foreign, Map.of(call.other, "UserStartedProjectCleanup"));
                                call.epoch.finished(done(call.foreign, Status.OK_STATUS));
                            }
                            if (phase == replay) { call.deliver(worker, call.own); }
                            if (phase == 0) { call.enqueue(worker, true); }
                            if (phase == 1) { call.stamp(); }
                        }
                        call.complete();
                    }
                }
            }
        }
        finally
        {
            worker.shutdownNow();
        }
    }

    @Test public void anUnrelatedRequestMayJoinBeforeOrAfterTheAssistedStamp() throws Exception
    {
        var worker = Executors.newSingleThreadExecutor();
        try
        {
            for (boolean beforeStamp : new boolean[] {true, false})
            {
                Delivery call = new Delivery();
                call.enqueue(worker, true);
                String otherReason = "UserStartedProjectCleanup";
                if (beforeStamp) { call.queue.put(call.other, otherReason); }
                call.stamp();
                if (!beforeStamp) { call.queue.put(call.other, otherReason); }
                assertSame("only the target entry may be marked", otherReason, call.queue.get(call.other));
                call.complete();
            }
        }
        finally
        {
            worker.shutdownNow();
        }
    }

    @Test public void aSharedRestartKeepsTheDirectReceiptAndRejectsACopiedToken()
    {
        for (boolean copiedToken : new boolean[] {false, true})
        {
            var call = new Delivery();
            var epoch = new CleanRestartEpoch("Ext", call.lock, call.queue, call.queue::put)
            {
                @Override boolean builderWatchdog(Job job) { return job == call.own; }
            };
            call.queue.put(call.target, "UserStartedProjectCleanup");
            synchronized (call.lock) { epoch.scheduled(call.own); }
            epoch.endBuild();
            call.queue.put(call.other, copiedToken ? call.queue.get(call.target) : "UserStartedProjectCleanup");
            epoch.transferred(call.restart, Map.copyOf(call.queue));
            epoch.finished(done(call.restart, Status.OK_STATUS));
            assertEquals(!copiedToken, epoch.confirmed("Ext"));
            assertFalse(epoch.confirmed("Elsewhere"));
        }
    }

    @Test public void onlyTargetEventsCountForAFailedSharedRestart()
    {
        for (String stopped : new String[] {"Ext", "Elsewhere"})
        {
            for (String started : new String[] {"Ext", "Elsewhere"})
            {
                var call = new Delivery();
                call.queue.put(call.target, "UserStartedProjectCleanup");
                synchronized (call.lock) { assertTrue(call.epoch.claimRequest(null)); }
                call.queue.put(call.other, "UserStartedProjectCleanup");
                call.epoch.endBuild();
                call.epoch.transferred(call.restart, Map.copyOf(call.queue));
                call.epoch.observed(stopped, call.restart, ServiceState.STOPPED);
                call.epoch.observed(started, call.restart, ServiceState.STARTED);
                call.epoch.finished(done(call.restart, Status.CANCEL_STATUS));
                assertTrue(call.epoch.recorded());
                assertEquals(stopped.equals("Ext") && started.equals("Ext"), call.epoch.confirmed("Ext"));
            }
        }
    }

    @Test public void anUnreadableCoalescedRootCannotProveTheTargetUnique()
    {
        var call = new Delivery();
        call.queue.put(call.target, "UserStartedProjectCleanup");
        when(call.other.getName()).thenThrow(new IllegalStateException("registration disposed"));
        synchronized (call.lock)
        {
            call.queue.put(call.other, "another request");
            assertFalse(call.epoch.claimRequest(null));
            call.queue.remove(call.other);
            assertTrue(call.epoch.claimRequest(null));
        }
        call.queue.put(call.other, "another request");
        call.epoch.transferred(call.restart, Map.copyOf(call.queue));
        call.epoch.finished(done(call.restart, Status.OK_STATUS));
        assertFalse(call.epoch.recorded());
    }

    @Test public void aReplacementBatchIsStampedAndTheEarlierUnmarkedTransferIsNotOurs() throws Exception
    {
        var worker = Executors.newSingleThreadExecutor();
        try
        {
            Delivery call = new Delivery();
            call.queue.put(call.target, "UserStartedProjectCleanup");
            call.stack = enqueueStack(true);
            call.deliver(worker, call.foreign);
            call.stack = new StackTraceElement[0];
            Job early = Job.create("the build's own batch, transferred before the build returned", m -> {});
            assertNull("an unmarked transfer binds nothing", call.epoch.transferred(early, Map.copyOf(call.queue)));
            call.queue.clear();
            call.queue.put(call.target, "UserStartedProjectCleanup");
            call.epoch.buildReturned(call.target, new NullProgressMonitor());
            assertNotSame("the still-queued request runs after this build", "UserStartedProjectCleanup",
                call.queue.get(call.target));
            call.epoch.endBuild();
            call.complete();
        }
        finally
        {
            worker.shutdownNow();
        }
    }

    @Test public void duplicateDirectWatchdogCannotInvalidateTheStampedRequest()
    {
        Object lock = new Object();
        IDtProject root = mock(IDtProject.class);
        when(root.getName()).thenReturn("Ext");
        var queue = new HashMap<>(Map.of(root, "UserStartedProjectCleanup"));
        Job watchdog = Job.create("watchdog", m -> {});
        var epoch = new CleanRestartEpoch("Ext", lock, queue, queue::put)
        {
            @Override boolean builderWatchdog(Job job) { return job == watchdog; }
        };
        synchronized (lock)
        {
            epoch.scheduled(watchdog);
            epoch.scheduled(watchdog);
        }
        epoch.endBuild();
        Job job = new ProjectRestartJob(queue, null);
        epoch.transferred(job, Map.copyOf(queue));
        epoch.finished(done(job, Status.OK_STATUS));
        assertTrue(epoch.confirmed("Ext"));
    }

    @Test public void theRealJobManagerDeliversTheStampedJobToTheWaiterAndRecordsItsOutcome() throws Exception
    {
        Object lock = new Object();
        IDtProject root = mock(IDtProject.class);
        when(root.getName()).thenReturn("Base");
        var queue = new HashMap<>(Map.of(root, "UserStartedProjectCleanup"));
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        var waiter = new LifecycleWaiter.ProjectRestartWaiter(services, "Base");
        var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(listener.capture());
        try (var signal = new RestartJobFailureSignal(Job.getJobManager(), job -> job instanceof ProjectRestartJob))
        {
            waiter.observeClean(signal::lifecycleEvent);
            CleanRestartEpoch epoch = signal.beginClean("Base", lock, queue, (project, reason) -> {
                assertTrue(Thread.holdsLock(lock));
                assertNotNull("a tag must only replace an existing request", queue.put(project, reason));
                assertEquals(1, queue.size());
            });
            synchronized (lock) { epoch.claimRequest(null); }
            epoch.endBuild();
            Job restart = new ProjectRestartJob(queue, null)
            {
                @Override protected IStatus run(IProgressMonitor monitor)
                {
                    ProjectContext context = new ProjectContext(root);
                    var phases = new CleanRestartLifecycle();
                    phases.disposing(context);
                    phases.loaded(context);
                    Job delivery = Job.create("lifecycle dispatcher", unused -> {
                        listener.getValue().contextStateChanged(context, ServiceState.STOPPED);
                        listener.getValue().contextStateChanged(context, ServiceState.STARTED);
                    });
                    delivery.schedule();
                    try
                    {
                        delivery.join();
                    }
                    catch (InterruptedException ex)
                    {
                        Thread.currentThread().interrupt();
                        return Status.CANCEL_STATUS;
                    }
                    return Status.CANCEL_STATUS;
                }
            };
            queue.clear();
            restart.schedule();
            try
            {
                assertTrue(signal.await(5_000));
                assertTrue(epoch.confirmed("Base"));
                assertFalse(signal.hasForeignCompletion());
                assertEquals(2, waiter.lifecycleEvents());
            }
            finally
            {
                restart.cancel();
                restart.join();
            }
        }
        finally
        {
            waiter.cleanup();
        }
    }

    @Test public void recoveryStartedByAnotherEclipseJobReachesTheProductionWaiter() throws Exception
    {
        IDtProject extension = mock(IDtProject.class);
        when(extension.getName()).thenReturn("Extension");
        var queue = new HashMap<>(Map.of(extension, "UserStartedProjectCleanup"));
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        var waiter = new LifecycleWaiter.ProjectRestartWaiter(services, "Extension");
        var registered = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(registered.capture());
        try (var signal = new RestartJobFailureSignal(Job.getJobManager(), job -> job instanceof ProjectRestartJob))
        {
            waiter.observeClean(signal::lifecycleEvent);
            var epoch = signal.beginClean("Extension", new Object(), queue, queue::put);
            assertTrue(epoch.claimRequest(null));
            epoch.endBuild();
            Job restart = new ProjectRestartJob(queue, null)
            {
                @Override protected IStatus run(IProgressMonitor monitor)
                {
                    ProjectContext context = new ProjectContext(extension);
                    new CleanRestartLifecycle().disposing(context);
                    registered.getValue().contextStateChanged(context, ServiceState.STOPPED);
                    return Status.CANCEL_STATUS;
                }
            };
            restart.schedule();
            restart.join();
            assertTrue(signal.await(5000));
            assertTrue(epoch.stranded("Extension"));

            var request = new WorkspaceProjectStartRequest(mock(IProject.class), ProjectStartType.CLEAN_IMPORT);
            var waitEntered = new CountDownLatch(1);
            var observed = new AtomicBoolean();
            Job recovery = Job.create("recovery", monitor -> {
                var attempt = epoch.beginRecovery("Extension", request);
                try
                {
                    waitEntered.countDown();
                    observed.set(LifecycleWaiter.waitForProjectStarted(5000, attempt));
                }
                finally
                {
                    epoch.endRecovery(attempt, observed.get());
                }
            });
            Job emitter = Job.create("asynchronous starter", monitor -> {
                registered.getValue().contextStateChanged(CleanRestartTestJob.startContext(extension, request),
                    ServiceState.STARTED);
            });
            recovery.schedule();
            try
            {
                assertTrue(waitEntered.await(5, TimeUnit.SECONDS));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                Thread worker = recovery.getThread();
                while (!blockedInStartWait(worker) && System.nanoTime() < deadline)
                {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                }
                assertTrue("the recovery worker must already be waiting for STARTED", blockedInStartWait(worker));
                emitter.schedule();
                emitter.join();
                recovery.join();
                assertTrue("the production waiter received STARTED", observed.get());
                assertTrue(epoch.confirmed("Extension"));
                assertFalse(signal.hasForeignCompletion());
            }
            finally
            {
                recovery.cancel();
                recovery.join();
            }
        }
        finally
        {
            waiter.cleanup();
        }
    }

    private static boolean blockedInStartWait(Thread worker)
    {
        return worker != null && worker.getState() == Thread.State.TIMED_WAITING
            && java.util.Arrays.stream(worker.getStackTrace()).anyMatch(frame ->
                frame.getClassName().equals(LifecycleWaiter.class.getName())
                    && frame.getMethodName().equals("waitForProjectStarted"));
    }

    @Test public void lateRegistrationAcceptsOnlyTheDirectNativeDispatch()
    {
        String services = "com._1c.g5.v8.dt.internal.lifecycle.ServicesOrchestrator";
        String workspace = "com._1c.g5.v8.dt.internal.core.platform.WorkspaceOrchestrator";
        for (ServiceState state : new ServiceState[] {ServiceState.STOPPED, ServiceState.STARTED})
        {
            String operation = state == ServiceState.STARTED ? "start" : "stop";
            var stack = new StackTraceElement[] {
                frame("listener", "contextStateChanged"), frame(services, "notifyContextListenersIfRequired"),
                frame(services, "performPhase"), frame(services, operation + "Context"),
                frame(services, operation + "Services"), frame(workspace, operation + "Context"),
                frame(workspace, "cleanRestartProjects"), frame(ProjectRestartJob.class.getName(), "doRestart")
            };
            assertTrue(CleanRestartLifecycle.inlineRestart(stack, state));
            var nested = new java.util.ArrayList<>(java.util.Arrays.asList(stack));
            nested.add(5, frame("com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator$pbryglu", operation + "Services"));
            assertTrue(CleanRestartLifecycle.inlineRestart(nested.toArray(StackTraceElement[]::new), state));
            nested.add(0, frame("listener", "contextStateChanged"));
            assertFalse(CleanRestartLifecycle.inlineRestart(nested.toArray(StackTraceElement[]::new), state));
            stack[6] = frame(workspace, "startWorkspaceProjects");
            assertFalse(CleanRestartLifecycle.inlineRestart(stack, state));
        }
    }

    @Test public void nativePhaseEvidenceIsSpecificToTheContextAndTheOperation() throws Exception
    {
        IDtProject project = mock(IDtProject.class);
        var context = new ProjectContext(project);
        var sameProject = new ProjectContext(project);
        var phases = new CleanRestartLifecycle();
        var job = new ProjectRestartJob(Map.of(project, "test"), null)
        {
            @Override protected IStatus run(IProgressMonitor monitor)
            {
                phases.disposing(context);
                return Status.OK_STATUS;
            }
        };
        job.schedule();
        job.join();
        assertSame(job, CleanRestartLifecycle.origin(context, ServiceState.STOPPED));
        assertNull(CleanRestartLifecycle.origin(context, ServiceState.STARTED));
        assertNull(CleanRestartLifecycle.origin(sameProject, ServiceState.STOPPED));
        phases.disposing(context); // A later operation on the context has a different origin.
        assertNull(CleanRestartLifecycle.origin(context, ServiceState.STOPPED));
    }

    /** The context is EDT's object: our entries are written and read without waiting on its monitor (java:S2445). */
    @Test public void contextEntriesDoNotWaitOnTheEdtContextMonitor() throws Exception
    {
        IDtProject project = mock(IDtProject.class);
        var context = new ProjectContext(project);
        ExecutorService other = Executors.newSingleThreadExecutor();
        try
        {
            synchronized (context)
            {
                var entries = other.submit(() -> {
                    new CleanRestartLifecycle().disposing(context); // Outside a restart job: recorded as foreign.
                    assertNull(CleanRestartLifecycle.origin(context, ServiceState.STOPPED));
                    return CleanRestartEpoch.recoveryRequest(context);
                });
                assertNull(entries.get(10, TimeUnit.SECONDS));
            }
        }
        finally
        {
            other.shutdownNow();
        }
    }

    @Test public void aFailedJobNeedsBothHalvesFromThatJobAndItsOwnDone()
    {
        for (boolean ownStop : new boolean[] {false, true})
        {
            for (boolean ownStart : new boolean[] {false, true})
            {
                CleanRestartTestJob clean = new CleanRestartTestJob("Base");
                CleanRestartTestJob other = new CleanRestartTestJob("Base");
                clean.epoch.observed("Base", ownStop ? clean.job : other.job, ServiceState.STOPPED);
                clean.epoch.observed("Base", ownStart ? clean.job : other.job, ServiceState.STARTED);
                clean.epoch.finished(done(other.job, Status.OK_STATUS));
                assertFalse(clean.epoch.confirmed("Base"));
                clean.finish(true);
                assertEquals(ownStop && ownStart, clean.epoch.confirmed("Base"));
                clean.restarted("Base");
                assertEquals("events after done cannot repair a failed receipt",
                    ownStop && ownStart, clean.epoch.confirmed("Base"));
            }
        }
    }

    @Test public void recoveryRequiresItsOwnStartAndReturnedRequest()
    {
        IDtProject extension = mock(IDtProject.class);
        when(extension.getName()).thenReturn("Extension");
        IDtProject other = mock(IDtProject.class);
        when(other.getName()).thenReturn("Other");
        for (boolean returned : new boolean[] {false, true})
        {
            var clean = new CleanRestartTestJob("Base");
            var resource = mock(IProject.class);
            var oldRequest = new WorkspaceProjectStartRequest(resource, ProjectStartType.CLEAN_IMPORT);
            assertNull(clean.epoch.beginRecovery("Extension", oldRequest));
            clean.stopped("Extension");
            clean.finish(true);
            var old = clean.epoch.beginRecovery("Extension", oldRequest);
            var stale = CleanRestartTestJob.startContext(extension, oldRequest);
            clean.epoch.endRecovery(old, false);
            var request = new WorkspaceProjectStartRequest(resource, ProjectStartType.CLEAN_IMPORT);
            var attempt = clean.epoch.beginRecovery("Extension", request);
            assertNotSame(old, attempt);
            // Every event of a start this epoch issued is its own; only the open attempt's STARTED proves it.
            assertTrue("an earlier attempt of ours is not foreign", clean.epoch.recoveryEvent(stale,
                ServiceState.STARTED));
            assertFalse("a request nobody issued is not ours",
                clean.epoch.recoveryEvent(new ProjectContext(extension), ServiceState.STARTED));
            var foreignRequest = new WorkspaceProjectStartRequest(resource, ProjectStartType.CLEAN_IMPORT);
            new CleanRestartTestJob("Base").epoch.beginRecovery("Extension", foreignRequest);
            assertFalse("another epoch's attempt is not ours", clean.epoch.recoveryEvent(
                CleanRestartTestJob.startContext(extension, foreignRequest), ServiceState.STARTED));
            var wrongProject = CleanRestartTestJob.startContext(other, request);
            assertTrue(clean.epoch.recoveryEvent(wrongProject, ServiceState.STARTED));
            var context = CleanRestartTestJob.startContext(extension, request);
            assertTrue("the STOPPED of our own failed start is ours",
                clean.epoch.recoveryEvent(context, ServiceState.STOPPED));
            assertEquals("none of these proves the attempt", 1, attempt.started.getCount());
            assertFalse(LifecycleWaiter.waitForProjectStarted(0, attempt));
            clean.epoch.endRecovery(old, true);
            assertTrue(clean.epoch.recoveryEvent(context, ServiceState.STARTED));
            assertEquals(0, attempt.started.getCount());
            assertTrue(clean.epoch.recoveryEvent(context, ServiceState.STARTED));
            assertFalse(clean.epoch.confirmed("Extension"));
            clean.epoch.endRecovery(attempt, returned);
            assertEquals(returned, clean.epoch.confirmed("Extension"));
            assertTrue("a late event of a retired attempt is still ours",
                clean.epoch.recoveryEvent(context, ServiceState.STARTED));
        }
    }

    @Test public void ambiguousTransfersAndMissingStatusesRemainUnknown()
    {
        CleanRestartTestJob clean = new CleanRestartTestJob("Base");
        clean.epoch.finished(done(clean.job, null));
        clean.finish(false);
        assertFalse(clean.epoch.recorded());
        clean = new CleanRestartTestJob("Base");
        clean.finish(false);
        clean.finish(false);
        assertFalse("distinct completions of a reused job are ambiguous", clean.epoch.recorded());
        clean = new CleanRestartTestJob("Base");
        clean.epoch.transferred(clean.watchdog, Map.copyOf(clean.queue));
        clean.finish(false);
        assertFalse(clean.epoch.recorded());
    }
}
