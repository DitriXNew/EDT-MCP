/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.Map;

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
            epoch.finished(restart, Status.OK_STATUS);
            assertEquals(fault, fault.equals("none"), epoch.confirmed("Base"));
        }
    }

    @Test public void assistedSchedulingStampsOnlyTheStillQueuedNativeExtensionClean() throws Exception
    {
        String dt = "com._1c.g5.v8.dt.";
        StackTraceElement[] enqueue = {
            new StackTraceElement(Job.class.getName(), "schedule", null, -1),
            new StackTraceElement(dt + "internal.core.lifecycle.DtProjectResourceLifecycleBootstrap",
                "scheduleDtProjectRestart", null, -1),
            new StackTraceElement(dt + "bm.xtext.CustomXtextBuilder", "clean", null, -1)
        };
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
                    return fault.equals("foreign") ? Thread.currentThread().getStackTrace() : enqueue;
                }
            };
            Thread worker = new Thread(() -> epoch.scheduled(watchdog));
            synchronized (lock)
            {
                worker.start();
                worker.join(2_000);
                assertFalse("a worker delivering scheduled must not take EDT's monitor", worker.isAlive());
            }
            if (fault.equals("transferred")) { epoch.transferred(watchdog, Map.copyOf(queue)); }
            if (fault.equals("newBatch")) { epoch.scheduled(watchdog); }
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
            epoch.finished(job, Status.OK_STATUS);
            assertEquals(fault, fault.equals("none"), epoch.confirmed("Base.tests"));
        }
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
            waiter.observeClean((producer, state) -> signal.lifecycleEvent("Base", producer, state));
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
                    listener.getValue().contextStateChanged(new ProjectContext(root), ServiceState.STOPPED);
                    listener.getValue().contextStateChanged(new ProjectContext(root), ServiceState.STARTED);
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
                clean.epoch.finished(other.job, Status.OK_STATUS);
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
        for (boolean sameWorker : new boolean[] {false, true})
        {
            for (boolean returned : new boolean[] {false, true})
            {
                CleanRestartTestJob clean = new CleanRestartTestJob("Base");
                clean.stopped("Extension");
                clean.finish(true);
                assertTrue(clean.epoch.stranded("Extension"));
                clean.epoch.beginRecovery("Extension", clean.watchdog);
                assertFalse(clean.epoch.observed("Other", clean.watchdog, ServiceState.STARTED));
                clean.epoch.observed("Extension", sameWorker ? clean.watchdog : clean.job, ServiceState.STARTED);
                assertFalse(clean.epoch.confirmed("Extension"));
                clean.epoch.endRecovery(returned);
                assertEquals(sameWorker && returned, clean.epoch.confirmed("Extension"));
                assertFalse(clean.epoch.confirmed("Base"));
            }
        }
    }

    @Test public void ambiguousTransfersAndMissingStatusesRemainUnknown()
    {
        CleanRestartTestJob clean = new CleanRestartTestJob("Base");
        clean.epoch.finished(clean.job, null);
        clean.finish(false);
        assertFalse(clean.epoch.recorded());
        clean = new CleanRestartTestJob("Base");
        clean.epoch.transferred(clean.watchdog, Map.copyOf(clean.queue));
        clean.finish(false);
        assertFalse(clean.epoch.recorded());
    }
}
