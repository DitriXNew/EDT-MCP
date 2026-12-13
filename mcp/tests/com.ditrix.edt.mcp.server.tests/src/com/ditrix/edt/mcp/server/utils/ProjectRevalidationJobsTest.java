// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.AbstractSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.time.Duration;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs.Submission;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;

/** Terminal status is pollable before the owner releases its slot; admission must wait for both. */
public class ProjectRevalidationJobsTest
{
    @Test
    public void ownerTimeoutBeforeCommitHasApplicableRecoveryAndKeepsLiveClaim() throws Exception
    {
        for (boolean queued : new boolean[] {false, true})
        {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch finish = new CountDownLatch(1);
            AtomicBoolean handedOver = new AtomicBoolean();
            try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
            {
                if (queued)
                {
                    jobs.start("blocker", 60_000, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                        entered.countDown();
                        await(finish);
                        return null;
                    });
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                }
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs, 1_800_000);
                Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                    entered.countDown();
                    boolean released = false;
                    while (!released)
                    {
                        try { released = finish.await(5, TimeUnit.SECONDS); }
                        catch (InterruptedException expected) { /* Delayed read-only resolution. */ }
                    }
                    handedOver.set(progress.tryCommit());
                    return null;
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                // Execute the actual installed deadline callback; no wall-clock race or shortened budget.
                Object record = record(jobs, first.job().getId());
                Field deadline = record.getClass().getDeclaredField("deadlineFuture"); //$NON-NLS-1$
                deadline.setAccessible(true);
                ((Runnable)deadline.get(record)).run();
                JobSnapshot timedOut = jobs.get(first.job().getId());
                assertEquals(Status.FAILED, timedOut.getStatus());
                String message = timedOut.getErrorMessage();
                assertTrue(message, message.contains("EDT did not start revalidate_objects")); //$NON-NLS-1$
                assertTrue(message, message.contains("1800000 ms")); //$NON-NLS-1$
                assertTrue(message, message.contains("list_projects")); //$NON-NLS-1$
                assertFalse(message, message.contains("timeoutSeconds")); //$NON-NLS-1$
                assertFalse(message, message.contains("Workmate")); //$NON-NLS-1$
                assertFalse(handedOver.get());
                if (!queued)
                {
                    assertTrue(timedOut.isSlotHeld());
                    assertFalse(admission.start("Test", progress -> null).admitted()); //$NON-NLS-1$
                }
                finish.countDown();
                JobSnapshot barrier = jobs.start("barrier", 60_000, "", progress -> null); //$NON-NLS-1$ //$NON-NLS-2$
                worker(jobs, barrier.getId()).get(5, TimeUnit.SECONDS);
                assertFalse(handedOver.get());
                assertFalse(jobs.get(first.job().getId()).isClaimed());
                assertFalse(jobs.get(first.job().getId()).isSlotHeld());
                Submission retry = admission.start("Test", progress -> "retried"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                worker(jobs, retry.job().getId()).get(5, TimeUnit.SECONDS);
                assertEquals(0, inFlight(jobs));
            }
            finally
            {
                finish.countDown();
            }
        }
    }

    @Test
    public void ownerTimeoutAfterCommitChangesOnlyProgressAndNeverInterrupts() throws Exception
    {
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(10, 1))
        {
            ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs, 1_800_000);
            Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                assertTrue(progress.tryCommit());
                committed.countDown();
                await(finish);
                return "settled"; //$NON-NLS-1$
            });
            assertTrue(committed.await(5, TimeUnit.SECONDS));
            Object record = record(jobs, first.job().getId());
            Field deadline = record.getClass().getDeclaredField("deadlineFuture"); //$NON-NLS-1$
            deadline.setAccessible(true);
            ((Runnable)deadline.get(record)).run();
            JobSnapshot running = jobs.get(first.job().getId());
            assertEquals(Status.RUNNING, running.getStatus());
            String rendered = BackgroundJobRenderer.render(running);
            assertTrue(rendered, rendered.contains("revalidation owner budget")); //$NON-NLS-1$
            assertFalse(rendered, rendered.contains("Workmate")); //$NON-NLS-1$
            assertFalse(rendered, rendered.contains("timeoutSeconds")); //$NON-NLS-1$
            assertFalse(admission.start("Test", progress -> null).admitted()); //$NON-NLS-1$
            finish.countDown();
            worker(jobs, first.job().getId()).get(5, TimeUnit.SECONDS);
            assertEquals("settled", jobs.get(first.job().getId()).getResult()); //$NON-NLS-1$
            assertEquals(0, inFlight(jobs));
        }
        finally
        {
            finish.countDown();
        }
    }

    @Test
    public void deadlineMonitorUsesRemainingBudgetAndLatchesCancellation()
    {
        java.util.concurrent.atomic.AtomicLong budget = new java.util.concurrent.atomic.AtomicLong(123);
        var monitor = ProjectRevalidationJobs.deadlineMonitor(new BackgroundJobs.ProgressReporter()
        {
            @Override public void add(String message) { }
            @Override public long remainingMillis() { return budget.get(); }
        });
        assertFalse(monitor.isCanceled());
        budget.set(0);
        assertTrue(monitor.isCanceled());
        budget.set(123);
        assertTrue(monitor.isCanceled());
        var interrupted = ProjectRevalidationJobs.deadlineMonitor(message -> { });
        try
        {
            Thread.currentThread().interrupt();
            assertTrue(interrupted.isCanceled());
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    private static boolean onLeaseReleasePath()
    {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
            frame.getClassName().startsWith(HeadlessLifetime.class.getName() + "$")
                && frame.getMethodName().equals("close")));
    }

    @Test
    public void failingDrainDoesNotStrandDoneOrFailedOwners() throws Exception
    {
        for (boolean failWork : new boolean[] {false, true})
        {
            CountDownLatch finish = new CountDownLatch(1);
            AtomicInteger drains = new AtomicInteger();
            CountDownLatch drainCalled = new CountDownLatch(1);
            AtomicBoolean leaseReleasePath = new AtomicBoolean();
            try (BackgroundJobs jobs = new BackgroundJobs(1, 1);
                HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { }))
            {
                Field plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
                plugin.setAccessible(true);
                Object previous = plugin.get(null);
                Activator activator = mock(Activator.class);
                when(activator.getHeadlessLifetime()).thenReturn(lifetime);
                try
                {
                    plugin.set(null, activator);
                    ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                    Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                        await(finish);
                        if (failWork) { throw new IllegalStateException("work failed"); } //$NON-NLS-1$
                        return "work result"; //$NON-NLS-1$
                    });
                    Future<?> worker = worker(jobs, first.job().getId());
                    lifetime.requestShutdown(() -> {
                        drains.incrementAndGet();
                        leaseReleasePath.set(onLeaseReleasePath());
                        drainCalled.countDown();
                        throw new IllegalStateException("drain failed"); //$NON-NLS-1$
                    });
                    assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
                    assertEquals(1, drainCalled.getCount());
                    finish.countDown();
                    worker.get(5, TimeUnit.SECONDS);
                    JobSnapshot terminal = jobs.get(first.job().getId());
                    assertEquals(failWork ? Status.FAILED : Status.DONE, terminal.getStatus());
                    assertEquals(failWork ? "work failed" : "work result", //$NON-NLS-1$ //$NON-NLS-2$
                        failWork ? terminal.getErrorMessage() : terminal.getResult());
                    assertFalse(terminal.isSlotHeld());
                    assertFalse(terminal.isClaimed());
                    assertEquals(0, inFlight(jobs));
                    Object record = record(jobs, terminal.getId());
                    var release = record.getClass().getDeclaredMethod("releaseSlot"); //$NON-NLS-1$
                    release.setAccessible(true);
                    release.invoke(record);
                    assertTrue(drainCalled.await(5, TimeUnit.SECONDS));
                    assertTrue("drained ran during lease release", leaseReleasePath.get());
                    assertEquals(1, drains.get());
                    assertEquals(0, inFlight(jobs));

                    // A stopped headless host refuses new leases; restore the ordinary windowed context.
                    plugin.set(null, previous);
                    Submission retry = admission.start("Test", progress -> "retry"); //$NON-NLS-1$ //$NON-NLS-2$
                    assertTrue(retry.admitted());
                    worker(jobs, retry.job().getId()).get(5, TimeUnit.SECONDS);
                    assertNull(jobs.get(terminal.getId()));
                    assertEquals("retry", jobs.get(retry.job().getId()).getResult()); //$NON-NLS-1$
                }
                finally
                {
                    finish.countDown();
                    plugin.set(null, previous);
                }
            }
        }
    }

    @Test
    public void failingDrainStillFinalizesQueuedCancellation() throws Exception
    {
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        AtomicInteger drains = new AtomicInteger();
        CountDownLatch drainCalled = new CountDownLatch(1);
        AtomicBoolean leaseReleasePath = new AtomicBoolean();
        AtomicBoolean ran = new AtomicBoolean();
        try (BackgroundJobs jobs = new BackgroundJobs(2, 1);
            HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { }))
        {
            JobSnapshot blocker = jobs.start("other", 60_000, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                occupied.countDown();
                await(finish);
                return null;
            });
            assertTrue(occupied.await(5, TimeUnit.SECONDS));
            Field plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
            plugin.setAccessible(true);
            Object previous = plugin.get(null);
            Activator activator = mock(Activator.class);
            when(activator.getHeadlessLifetime()).thenReturn(lifetime);
            try
            {
                plugin.set(null, activator);
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { ran.set(true); return null; }); //$NON-NLS-1$
                lifetime.requestShutdown(() -> {
                    drains.incrementAndGet();
                    leaseReleasePath.set(onLeaseReleasePath());
                    drainCalled.countDown();
                    throw new IllegalStateException("queued drain failed"); //$NON-NLS-1$
                });
                assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
                assertEquals(1, drainCalled.getCount());
                assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED,
                    jobs.cancel(first.job().getId()).getOutcome());
                JobSnapshot cancelled = jobs.await(first.job().getId(), 1000);
                assertEquals(Status.CANCELLED, cancelled.getStatus());
                assertFalse(cancelled.isClaimed());
                assertFalse(cancelled.isSlotHeld());
                assertEquals(1, inFlight(jobs));
                assertTrue(drainCalled.await(5, TimeUnit.SECONDS));
                assertTrue("drained ran during lease release", leaseReleasePath.get());
                assertEquals(1, drains.get());
                assertFalse(ran.get());
                plugin.set(null, previous);
                finish.countDown();
                worker(jobs, blocker.getId()).get(5, TimeUnit.SECONDS);
                Submission retry = admission.start("Test", progress -> "retry"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                worker(jobs, retry.job().getId()).get(5, TimeUnit.SECONDS);
                // Millisecond completion ties may evict the blocker first; fill the second slot as well.
                JobSnapshot other = jobs.start("other", 60_000, "accepted", progress -> null); //$NON-NLS-1$ //$NON-NLS-2$
                worker(jobs, other.getId()).get(5, TimeUnit.SECONDS);
                assertNull(jobs.get(cancelled.getId()));
                assertEquals(0, inFlight(jobs));
            }
            finally
            {
                finish.countDown();
                plugin.set(null, previous);
            }
        }
    }

    @Test
    public void failingDrainStillFinalizesRunningCancellation() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        AtomicInteger drains = new AtomicInteger();
        CountDownLatch drainCalled = new CountDownLatch(1);
        AtomicBoolean leaseReleasePath = new AtomicBoolean();
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1);
            HeadlessLifetime lifetime = new HeadlessLifetime(Duration.ZERO, () -> { }))
        {
            Field plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
            plugin.setAccessible(true);
            Object previous = plugin.get(null);
            Activator activator = mock(Activator.class);
            when(activator.getHeadlessLifetime()).thenReturn(lifetime);
            try
            {
                plugin.set(null, activator);
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                    entered.countDown();
                    boolean released = false;
                    while (!released)
                    {
                        try
                        {
                            assertTrue(finish.await(5, TimeUnit.SECONDS));
                            released = true;
                        }
                        catch (InterruptedException expected)
                        {
                            // Keep the started worker parked until the test proves admission is still held.
                        }
                    }
                    return null;
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                lifetime.requestShutdown(() -> {
                    drains.incrementAndGet();
                    leaseReleasePath.set(onLeaseReleasePath());
                    drainCalled.countDown();
                    throw new IllegalStateException("running drain failed"); //$NON-NLS-1$
                });
                assertTrue(lifetime.awaitPreDrain(Duration.ofSeconds(5)));
                assertEquals(1, drainCalled.getCount());
                assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED,
                    jobs.cancel(first.job().getId()).getOutcome());
                assertTrue(jobs.get(first.job().getId()).isClaimed());
                assertTrue(jobs.get(first.job().getId()).isSlotHeld());
                finish.countDown();
                JobSnapshot cancelled = jobs.await(first.job().getId(), 5000);
                assertEquals(Status.CANCELLED, cancelled.getStatus());
                assertFalse(cancelled.isClaimed());
                // Cancellation publication does not prove that resource-release callbacks have returned.
                com.ditrix.edt.mcp.server.Poller.waitUntil("the cancelled owner's slot is returned", //$NON-NLS-1$
                    () -> !jobs.get(first.job().getId()).isSlotHeld());
                assertFalse(jobs.get(first.job().getId()).isSlotHeld());
                assertTrue(drainCalled.await(5, TimeUnit.SECONDS));
                assertTrue("drained ran during lease release", leaseReleasePath.get());
                assertEquals(1, drains.get());
                assertEquals(0, inFlight(jobs));
                plugin.set(null, previous);
                Submission retry = admission.start("Test", progress -> null); //$NON-NLS-1$
                assertTrue(retry.admitted());
                worker(jobs, retry.job().getId()).get(5, TimeUnit.SECONDS);
                assertNull(jobs.get(cancelled.getId()));
            }
            finally
            {
                finish.countDown();
                plugin.set(null, previous);
            }
        }
    }

    @Test
    public void fatalSlotCallbackStillReleasesAdmissionBeforeRethrowing() throws Exception
    {
        CountDownLatch finish = new CountDownLatch(1);
        AssertionError failure = new AssertionError("fatal slot callback"); //$NON-NLS-1$
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            try
            {
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { await(finish); return "retained"; }); //$NON-NLS-1$ //$NON-NLS-2$
                Object record = record(jobs, first.job().getId());
                Field callback = record.getClass().getDeclaredField("slotRelease"); //$NON-NLS-1$
                callback.setAccessible(true);
                synchronized (record)
                {
                    Runnable realRelease = (Runnable)callback.get(record);
                    callback.set(record, (Runnable)() -> { realRelease.run(); throw failure; });
                }
                Future<?> worker = worker(jobs, first.job().getId());
                finish.countDown();
                ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> worker.get(5, TimeUnit.SECONDS));
                assertTrue(thrown.getCause() == failure);
                JobSnapshot terminal = jobs.get(first.job().getId());
                assertEquals(Status.DONE, terminal.getStatus());
                assertEquals("retained", terminal.getResult()); //$NON-NLS-1$
                assertFalse(terminal.isSlotHeld());
                assertFalse(terminal.isClaimed());
                assertEquals(0, inFlight(jobs));
                Submission retry = admission.start("Test", progress -> null); //$NON-NLS-1$
                assertTrue(retry.admitted());
                worker(jobs, retry.job().getId()).get(5, TimeUnit.SECONDS);
                assertNull(jobs.get(terminal.getId()));
            }
            finally
            {
                finish.countDown();
            }
        }
    }

    @Test
    public void doneOwnerKeepsProjectAndRecordUntilSlotRelease() throws Exception
    {
        assertAdmissionUntilSlotRelease(false, false);
    }

    @Test
    public void failedOwnerKeepsProjectAndRecordUntilSlotRelease() throws Exception
    {
        assertAdmissionUntilSlotRelease(true, false);
    }

    @Test
    public void doneOwnerKeepsProjectAndRecordDuringSlotCallback() throws Exception
    {
        assertAdmissionUntilSlotRelease(false, true);
    }

    @Test
    public void failedOwnerKeepsProjectAndRecordDuringSlotCallback() throws Exception
    {
        assertAdmissionUntilSlotRelease(true, true);
    }

    @Test
    public void shutdownAfterPublicationReleasesSlotBeforeWorkerInstallation() throws Exception
    {
        CountDownLatch published = new CountDownLatch(1);
        CountDownLatch finishInsertion = new CountDownLatch(1);
        AtomicReference<Object> publishedRecord = new AtomicReference<>();
        AtomicBoolean workRan = new AtomicBoolean();
        Thread caller = null;
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            try
            {
                Field records = BackgroundJobs.class.getDeclaredField("jobs"); //$NON-NLS-1$
                records.setAccessible(true);
                records.set(jobs, new LinkedHashMap<String, Object>()
                {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public Object put(String id, Object record)
                    {
                        Object previous = super.put(id, record);
                        publishedRecord.set(record);
                        published.countDown();
                        await(finishInsertion);
                        return previous;
                    }
                });
                Field registryLock = BackgroundJobs.class.getDeclaredField("jobsLock"); //$NON-NLS-1$
                registryLock.setAccessible(true);
                FutureTask<JobSnapshot> start = new FutureTask<>(() -> jobs.start(
                    "revalidate_objects", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                        workRan.set(true);
                        return "must not run"; //$NON-NLS-1$
                    }));
                caller = new Thread(start, "revalidation-shutdown-test"); //$NON-NLS-1$
                caller.setDaemon(true);
                caller.start();
                assertTrue(published.await(5, TimeUnit.SECONDS));
                synchronized (publishedRecord.get())
                {
                    finishInsertion.countDown();
                    // Let insertion leave the registry monitor; the caller then waits on this record.
                    synchronized (registryLock.get(jobs)) { }
                    jobs.close();
                }
                ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> start.get(5, TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof RejectedExecutionException);
                assertEquals("shutdown must return the published record's slot", 0, inFlight(jobs)); //$NON-NLS-1$
                assertFalse(workRan.get());
            }
            finally
            {
                finishInsertion.countDown();
                if (caller != null)
                {
                    caller.join(5000);
                    assertFalse(caller.isAlive());
                }
            }
        }
    }

    @Test
    public void duplicateKeepsObservedIdentityWhenRecordIsEvictedAfterAdmissionRead() throws Exception
    {
        CountDownLatch finishWork = new CountDownLatch(1);
        CountDownLatch inspected = new CountDownLatch(1);
        CountDownLatch returnAdmission = new CountDownLatch(1);
        AtomicBoolean duplicateRan = new AtomicBoolean();
        Thread caller = null;
        try (BackgroundJobs jobs = new BackgroundJobs(1, 2))
        {
            try
            {
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                    assertTrue(finishWork.await(5, TimeUnit.SECONDS));
                    return "first result"; //$NON-NLS-1$
                });
                String id = first.job().getId();
                Future<?> worker = worker(jobs, id);
                Field delegate = ProjectRevalidationJobs.class.getDeclaredField("admission"); //$NON-NLS-1$
                delegate.setAccessible(true);
                Field projects = BackgroundJobAdmission.class.getDeclaredField("running"); //$NON-NLS-1$
                projects.setAccessible(true);
                Object projectKey = ((Map<?, ?>)projects.get(delegate.get(admission))).keySet().iterator().next();
                projects.set(delegate.get(admission),
                    new AdmissionReadBarrier(projectKey, id, inspected, returnAdmission));
                FutureTask<Submission> duplicate = new FutureTask<>(() -> admission.start("Test", progress -> { //$NON-NLS-1$
                    duplicateRan.set(true);
                    return "must not run"; //$NON-NLS-1$
                }));
                caller = new Thread(duplicate, "revalidation-duplicate-test"); //$NON-NLS-1$
                caller.setDaemon(true);
                caller.start();
                assertTrue(inspected.await(5, TimeUnit.SECONDS));

                // The project decision saw a claimed job. Release and evict it before that decision returns.
                finishWork.countDown();
                worker.get(5, TimeUnit.SECONDS);
                assertFalse(jobs.get(id).isClaimed());
                JobSnapshot other = jobs.start("other_tool", Long.MAX_VALUE, "other", progress -> "other"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                worker(jobs, other.getId()).get(5, TimeUnit.SECONDS);
                assertNull("another tool must really have evicted the old record", jobs.get(id)); //$NON-NLS-1$

                returnAdmission.countDown();
                Submission refused = duplicate.get(5, TimeUnit.SECONDS);
                assertFalse(refused.admitted());
                assertNotNull("duplicate admission must retain its observed snapshot", refused.job()); //$NON-NLS-1$
                assertEquals(id, refused.job().getId());
                assertFalse(duplicateRan.get());

                // A later decision sees the eviction and admits a new identity instead of a null duplicate.
                Submission retry = admission.start("Test", progress -> "retry result"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                assertNotEquals(id, retry.job().getId());
                assertEquals("retry result", jobs.await(retry.job().getId(), 5000).getResult()); //$NON-NLS-1$
            }
            finally
            {
                finishWork.countDown();
                returnAdmission.countDown();
                if (caller != null)
                {
                    caller.join(5000);
                    assertFalse(caller.isAlive());
                }
            }
        }
    }

    private static void assertAdmissionUntilSlotRelease(boolean failWork, boolean holdCallback) throws Exception
    {
        CountDownLatch finishWork = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(1, 2))
        {
            try
            {
                ProjectRevalidationJobs admission = new ProjectRevalidationJobs(jobs);
                Submission first = admission.start("Test", progress -> { //$NON-NLS-1$
                    assertTrue(finishWork.await(5, TimeUnit.SECONDS));
                    if (failWork)
                    {
                        throw new IllegalStateException("retained failure"); //$NON-NLS-1$
                    }
                    return "retained result"; //$NON-NLS-1$
                });
                assertTrue(first.admitted());
                String id = first.job().getId();
                Future<?> worker = holdCallback ? holdSlotCallback(jobs, id, published, releaseWorker)
                    : holdAfterTerminalStatus(jobs, id, published, releaseWorker);
                finishWork.countDown();
                assertTrue(published.await(5, TimeUnit.SECONDS));

                JobSnapshot terminal = jobs.get(id);
                assertEquals(failWork ? Status.FAILED : Status.DONE, terminal.getStatus());
                assertFalse(worker.isDone());
                assertFalse("terminal work keeps the original unclaimed contract", terminal.isClaimed()); //$NON-NLS-1$
                assertTrue("revalidation retains admission until the slot callback returns", terminal.isSlotHeld()); //$NON-NLS-1$
                if (holdCallback)
                {
                    // A second release attempt cannot take the callback already running on the worker.
                    Object record = record(jobs, id);
                    var release = record.getClass().getDeclaredMethod("releaseSlot"); //$NON-NLS-1$
                    release.setAccessible(true);
                    release.invoke(record);
                    assertNull(jobs.start("other_tool", Long.MAX_VALUE, 1, "must not run", progress -> null)); //$NON-NLS-1$ //$NON-NLS-2$
                }
                Submission duplicate = admission.start("Test", progress -> "must not run"); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse("terminal status must not release the project", duplicate.admitted()); //$NON-NLS-1$
                assertEquals(id, duplicate.job().getId());
                assertTrue(terminal.isSlotHeld());
                assertThrows("a claimed terminal record must not be evicted", RejectedExecutionException.class, //$NON-NLS-1$
                    () -> admission.start("Other", progress -> "must not run")); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(id, jobs.get(id).getId());
                if (failWork)
                {
                    assertEquals("retained failure", terminal.getErrorMessage()); //$NON-NLS-1$
                }
                else
                {
                    assertEquals("retained result", terminal.getResult()); //$NON-NLS-1$
                }

                releaseWorker.countDown();
                // Future completion follows the callable's slot-release finally, unlike status publication.
                worker.get(5, TimeUnit.SECONDS);
                assertFalse(jobs.get(id).isClaimed());
                assertFalse(jobs.get(id).isSlotHeld());
                assertEquals("the callback must return exactly one slot", 0, inFlight(jobs)); //$NON-NLS-1$
                Submission retry = admission.start("Test", progress -> "retry result"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                assertNotEquals(id, retry.job().getId());
                JobSnapshot done = jobs.await(retry.job().getId(), 5000);
                assertEquals(Status.DONE, done.getStatus());
                assertEquals("retry result", done.getResult()); //$NON-NLS-1$
            }
            finally
            {
                finishWork.countDown();
                releaseWorker.countDown();
            }
        }
    }

    private static Future<?> holdAfterTerminalStatus(BackgroundJobs jobs, String id,
        CountDownLatch published, CountDownLatch releaseWorker) throws Exception
    {
        // Intercept the existing deadline cancellation, after DONE/FAILED but before runWork returns.
        // Inspect the hidden record only in tests; no production delay or lifecycle hook is needed.
        Object record = record(jobs, id);
        Field deadlineField = record.getClass().getDeclaredField("deadlineFuture"); //$NON-NLS-1$
        deadlineField.setAccessible(true);
        synchronized (record)
        {
            ScheduledFuture<?> realDeadline = (ScheduledFuture<?>)deadlineField.get(record);
            ScheduledFuture<?> heldDeadline = mock(ScheduledFuture.class);
            doAnswer(invocation -> {
                boolean cancelled = realDeadline.cancel(false);
                published.countDown();
                assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                return cancelled;
            }).when(heldDeadline).cancel(false);
            deadlineField.set(record, heldDeadline);
            return worker(jobs, id);
        }
    }

    private static Future<?> holdSlotCallback(BackgroundJobs jobs, String id,
        CountDownLatch entered, CountDownLatch returnCallback) throws Exception
    {
        Object record = record(jobs, id);
        Field callback = record.getClass().getDeclaredField("slotRelease"); //$NON-NLS-1$
        callback.setAccessible(true);
        AtomicInteger calls = new AtomicInteger();
        synchronized (record)
        {
            Runnable realCallback = (Runnable)callback.get(record);
            callback.set(record, (Runnable)() -> {
                assertEquals("the release callback must be taken only once", 1, calls.incrementAndGet()); //$NON-NLS-1$
                entered.countDown();
                await(returnCallback);
                realCallback.run();
            });
        }
        return worker(jobs, id);
    }

    private static Object record(BackgroundJobs jobs, String id) throws Exception
    {
        Field records = BackgroundJobs.class.getDeclaredField("jobs"); //$NON-NLS-1$
        records.setAccessible(true);
        return ((Map<?, ?>)records.get(jobs)).get(id);
    }

    private static Future<?> worker(BackgroundJobs jobs, String id) throws Exception
    {
        Object record = record(jobs, id);
        Field worker = record.getClass().getDeclaredField("workFuture"); //$NON-NLS-1$
        worker.setAccessible(true);
        return (Future<?>)worker.get(record);
    }

    private static int inFlight(BackgroundJobs jobs) throws Exception
    {
        Field inFlight = BackgroundJobs.class.getDeclaredField("inFlight"); //$NON-NLS-1$
        inFlight.setAccessible(true);
        return ((AtomicInteger)inFlight.get(jobs)).get();
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** Pauses after the claim read in both the old two-lookup and the single-pass implementations. */
    private static final class AdmissionReadBarrier extends HashMap<Object, String>
    {
        private static final long serialVersionUID = 1L;
        private final CountDownLatch inspected;
        private final CountDownLatch returnAdmission;
        private final AtomicBoolean armed = new AtomicBoolean(true);

        AdmissionReadBarrier(Object key, String id, CountDownLatch inspected, CountDownLatch returnAdmission)
        {
            put(key, id);
            this.inspected = inspected;
            this.returnAdmission = returnAdmission;
        }

        @Override
        public String get(Object key)
        {
            afterRead();
            return super.get(key);
        }

        @Override
        public Set<Map.Entry<Object, String>> entrySet()
        {
            Set<Map.Entry<Object, String>> entries = super.entrySet();
            return new AbstractSet<>()
            {
                @Override
                public int size() { return entries.size(); }

                @Override
                public Iterator<Map.Entry<Object, String>> iterator()
                {
                    Iterator<Map.Entry<Object, String>> iterator = entries.iterator();
                    return new Iterator<>()
                    {
                        @Override
                        public boolean hasNext()
                        {
                            boolean more = iterator.hasNext();
                            if (!more) { afterRead(); }
                            return more;
                        }

                        @Override
                        public Map.Entry<Object, String> next() { return iterator.next(); }

                        @Override
                        public void remove() { iterator.remove(); }
                    };
                }
            };
        }

        private void afterRead()
        {
            if (armed.compareAndSet(true, false))
            {
                inspected.countDown();
                await(returnAdmission);
            }
        }
    }
}
