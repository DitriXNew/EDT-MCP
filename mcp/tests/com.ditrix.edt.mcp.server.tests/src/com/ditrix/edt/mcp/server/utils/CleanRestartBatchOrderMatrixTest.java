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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;

/**
 * P1 of stand/work/1106/MODEL.md (section 9) as a matrix: whether this clean's request is stamped must not depend
 * on who opened the bootstrap queue's batch. Every order of a foreign request (none; queued before the clean;
 * queued during the build before the builder's own enqueue; joining the builder's batch; queued after the stamp)
 * is crossed with the foreign watchdog's notification (none, before or after the builder's enqueue), the builder's
 * own watchdog notification when its request opened the queue (inline on the builder, on another thread, lost),
 * an early transfer of the builder's batch before the build returned, and the foreign root (an unrelated project,
 * or a second registration of the target).
 *
 * <p>Driven through the production receipt path: the epoch is registered with a real {@link RestartJobFailureSignal}
 * on the Eclipse job manager, the restart jobs are real {@link ProjectRestartJob}s run to {@code done}, and their
 * lifecycle phases are recorded by {@link CleanRestartLifecycle}. Both sides are asserted: the clean is proven
 * exactly when the job that restarts the target carries its token and no unmarked job or event reaches the scope.
 */
public class CleanRestartBatchOrderMatrixTest
{
    private static final long WAIT_MS = 5_000;
    private static final String REASON = "UserStartedProjectCleanup";

    enum Foreign
    {
        NONE, BEFORE_CLEAN, DURING_BUILD, JOINS_OWN_BATCH, AFTER_STAMP
    }

    enum ForeignNotice
    {
        NONE, BEFORE_ENQUEUE, AFTER_ENQUEUE
    }

    enum OwnNotice
    {
        /** The builder's request joined an open batch: EDT schedules no watchdog. */
        JOINED,
        DIRECT, OFF_THREAD, LOST
    }

    enum ForeignRoot
    {
        UNRELATED, TARGET_AGAIN
    }

    @Test public void theStampDoesNotDependOnWhoOpenedTheBatch() throws Exception
    {
        List<String> failures = new ArrayList<>();
        int cases = 0;
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            for (Foreign foreign : Foreign.values())
            {
                boolean joined = foreign == Foreign.BEFORE_CLEAN || foreign == Foreign.DURING_BUILD;
                for (ForeignRoot root : foreign == Foreign.NONE ? new ForeignRoot[] {ForeignRoot.UNRELATED}
                    : ForeignRoot.values())
                {
                    for (ForeignNotice foreignNotice : ForeignNotice.values())
                    {
                        for (OwnNotice own : joined ? new OwnNotice[] {OwnNotice.JOINED}
                            : new OwnNotice[] {OwnNotice.DIRECT, OwnNotice.OFF_THREAD, OwnNotice.LOST})
                        {
                            for (boolean earlyTransfer : new boolean[] {false, true})
                            {
                                cases++;
                                String label = foreign + "/" + root + "/" + foreignNotice + "/" + own
                                    + (earlyTransfer ? "/early-transfer" : "");
                                boolean proven = run(worker, foreign, root, foreignNotice, own, earlyTransfer,
                                    label, failures);
                                // The only unprovable cases: a second registration of the target (P1 ambiguity)
                                // and a batch transferred before the builder could stamp it (an unmarked job).
                                boolean expected = (foreign == Foreign.NONE || root == ForeignRoot.UNRELATED)
                                    && (!earlyTransfer || own == OwnNotice.DIRECT);
                                if (expected != proven)
                                {
                                    failures.add(label + ": proven expected " + expected + " but was " + proven);
                                }
                            }
                        }
                    }
                }
            }
        }
        finally
        {
            worker.shutdownNow();
        }
        assertEquals((1 * 3 * 3 * 2) + 2 * (2 * 3 * 1 * 2) + 2 * (2 * 3 * 3 * 2), cases);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    private static boolean run(ExecutorService worker, Foreign foreign, ForeignRoot foreignRoot,
        ForeignNotice foreignNotice, OwnNotice own, boolean earlyTransfer, String label, List<String> failures)
        throws Exception
    {
        IDtProject base = project("Base");
        IDtProject other = project(foreignRoot == ForeignRoot.TARGET_AGAIN ? "Base" : "Elsewhere");
        Map<IDtProject, String> queue = new HashMap<>();
        Object lock = new Object();
        Job ownWatchdog = Job.create("clean watchdog", m -> {});
        Job foreignWatchdog = Job.create("foreign watchdog", m -> {});
        Thread builder = Thread.currentThread();
        if (foreign == Foreign.BEFORE_CLEAN)
        {
            synchronized (lock) { queue.put(other, REASON); }
        }
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(Job.getJobManager(),
            job -> job instanceof ProjectRestartJob,
            (job, excluded) -> RestartJobFailureSignal.reach(job, RestartJobFailureSignal::restartJobRoots,
                project -> List.of(), excluded),
            () -> List.of("Base")))
        {
            CleanRestartEpoch epoch = signal.attach(new CleanRestartEpoch("Base", lock, queue, queue::put)
            {
                // EDT's real watchdog class and builder frames are absent here: identify the builder's own one.
                @Override boolean builderWatchdog(Job job)
                {
                    return job == ownWatchdog && Thread.currentThread() == builder;
                }
            });
            if (foreignNotice == ForeignNotice.BEFORE_ENQUEUE)
            {
                notice(worker, lock, epoch, foreignWatchdog);
            }
            if (foreign == Foreign.DURING_BUILD)
            {
                synchronized (lock) { queue.put(other, REASON); }
            }
            // CustomXtextBuilder.clean -> scheduleDtProjectRestart, under EDT's queue monitor.
            synchronized (lock)
            {
                boolean opens = queue.isEmpty();
                assertEquals(label, own != OwnNotice.JOINED, opens);
                queue.put(base, REASON);
                if (own == OwnNotice.DIRECT)
                {
                    epoch.scheduled(ownWatchdog);
                }
            }
            if (own == OwnNotice.OFF_THREAD)
            {
                notice(worker, lock, epoch, ownWatchdog);
            }
            if (foreign == Foreign.JOINS_OWN_BATCH)
            {
                synchronized (lock) { queue.put(other, REASON); }
            }
            if (foreignNotice == ForeignNotice.AFTER_ENQUEUE)
            {
                notice(worker, lock, epoch, foreignWatchdog);
            }
            if (earlyTransfer)
            {
                restart(signal, queue, lock, base, failures, label);
            }
            epoch.buildReturned(base, new NullProgressMonitor());
            epoch.endBuild();
            if (foreign == Foreign.AFTER_STAMP)
            {
                synchronized (lock) { queue.put(other, REASON); }
            }
            restart(signal, queue, lock, base, failures, label);
            return epoch.recorded() && epoch.confirmed("Base") && !signal.hasForeignCompletion();
        }
    }

    /** A watchdog's scheduled notification delivered by another thread while the scheduler holds the monitor. */
    private static void notice(ExecutorService worker, Object lock, CleanRestartEpoch epoch, Job watchdog)
        throws Exception
    {
        synchronized (lock)
        {
            worker.submit(() -> epoch.scheduled(watchdog)).get(WAIT_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** The watchdog: copy the queue into one restart job and clear it; the job restarts each listed project. */
    private static void restart(RestartJobFailureSignal signal, Map<IDtProject, String> queue, Object lock,
        IDtProject base, List<String> failures, String label) throws InterruptedException
    {
        Map<IDtProject, String> requests;
        synchronized (lock)
        {
            if (queue.isEmpty())
            {
                return;
            }
            requests = Map.copyOf(queue);
            queue.clear();
        }
        AtomicReference<Throwable> error = new AtomicReference<>();
        Job job = new ProjectRestartJob(requests, null)
        {
            @Override protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    var phase = new CleanRestartLifecycle();
                    for (IDtProject project : requests.keySet())
                    {
                        if (!"Base".equals(project.getName()))
                        {
                            continue; // Unwatched: EDT notifies no listener of this call.
                        }
                        ProjectContext stopped = new ProjectContext(base);
                        phase.disposing(stopped);
                        signal.lifecycleEvent(stopped, ServiceState.STOPPED);
                        ProjectContext started = new ProjectContext(base);
                        phase.loaded(started);
                        signal.lifecycleEvent(started, ServiceState.STARTED);
                    }
                }
                catch (Throwable e)
                {
                    error.set(e);
                }
                return Status.OK_STATUS;
            }
        };
        CountDownLatch done = new CountDownLatch(1);
        job.addJobChangeListener(new JobChangeAdapter()
        {
            @Override public void done(IJobChangeEvent event)
            {
                done.countDown();
            }
        });
        job.schedule();
        assertTrue(label, done.await(WAIT_MS, TimeUnit.MILLISECONDS));
        if (error.get() != null)
        {
            failures.add(label + ": " + error.get());
        }
    }

    private static IDtProject project(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }
}
