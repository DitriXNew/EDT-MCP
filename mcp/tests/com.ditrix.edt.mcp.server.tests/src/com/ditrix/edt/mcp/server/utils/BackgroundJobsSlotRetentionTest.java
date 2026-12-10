// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** Child jobs keep admission and polling identity after the bounded owner returns. */
public class BackgroundJobsSlotRetentionTest
{
    @Test(timeout = 15_000)
    public void cancelledOwnerPublishesBeforeItsRetainedChildFinishes() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseOwner = new CountDownLatch(1);
        AtomicReference<Runnable> child = new AtomicReference<>();
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                child.set(progress.retainSlot());
                entered.countDown();
                awaitIgnoringInterrupts(releaseOwner);
                return "must not replace cancellation"; //$NON-NLS-1$
            }).getId();
            try
            {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
                assertEquals(BackgroundJobs.Status.RUNNING, jobs.get(id).getStatus());
                assertTrue(jobs.get(id).isClaimed());
                releaseOwner.countDown();
                BackgroundJobs.JobSnapshot terminal = jobs.await(id, 5000);
                assertEquals(BackgroundJobs.Status.CANCELLED, terminal.getStatus());
                assertFalse(terminal.isClaimed());
                assertTrue(terminal.isSlotHeld());
                assertNull(terminal.getResult());
                assertTrue(jobs.running().isEmpty());
                assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_TERMINAL, jobs.cancel(id).getOutcome());
                assertNull(jobs.start("other", Long.MAX_VALUE, 1, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
                assertThrows(RejectedExecutionException.class,
                    () -> jobs.start("other", Long.MAX_VALUE, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
                assertNotNull(jobs.get(id));
            }
            finally
            {
                releaseOwner.countDown();
                if (child.get() != null) child.get().run();
            }
            com.ditrix.edt.mcp.server.Poller.waitUntil("the child returns the slot", //$NON-NLS-1$
                () -> !jobs.get(id).isSlotHeld());
            assertNotEquals(id, jobs.start("other", Long.MAX_VALUE, 1, "accepted", p -> null).getId()); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(jobs.get(id));
        }
    }

    @Test(timeout = 15_000)
    public void cancelledOwnerPublishesBeforeItsSlotReleaseCallbackReturns() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseOwner = new CountDownLatch(1);
        CountDownLatch inRelease = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                entered.countDown();
                releaseOwner.await();
                return null;
            }).getId();
            try
            {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                Object record = record(jobs, id);
                Field callback = record.getClass().getDeclaredField("slotRelease"); //$NON-NLS-1$
                callback.setAccessible(true);
                synchronized (record)
                {
                    Runnable original = (Runnable)callback.get(record);
                    callback.set(record, (Runnable)() -> {
                        inRelease.countDown();
                        awaitIgnoringInterrupts(releaseCallback);
                        original.run();
                    });
                }
                jobs.cancel(id);
                assertTrue(inRelease.await(5, TimeUnit.SECONDS));
                BackgroundJobs.JobSnapshot terminal = jobs.await(id, 100);
                assertEquals(BackgroundJobs.Status.CANCELLED, terminal.getStatus());
                assertFalse(terminal.isClaimed());
                assertTrue(terminal.isSlotHeld());
                assertNull(jobs.start("other", Long.MAX_VALUE, 1, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
                assertNotNull(jobs.get(id));
            }
            finally
            {
                releaseOwner.countDown();
                releaseCallback.countDown();
            }
        }
    }

    @Test(timeout = 15_000)
    public void committedCancellationOfExitedOwnerDoesNotWaitForItsChild() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseOwner = new CountDownLatch(1);
        CountDownLatch inHandler = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        AtomicReference<Runnable> child = new AtomicReference<>();
        AtomicReference<BackgroundJobs.CancellationResult> cancellation = new AtomicReference<>();
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            BackgroundJobs.CancellationCapability capability = BackgroundJobs.CancellationCapability.of(
                "Stop committed work", () -> { //$NON-NLS-1$
                    inHandler.countDown();
                    releaseHandler.await();
                    return BackgroundJobs.CommittedCancellation.stopped("stopped", "partial"); //$NON-NLS-1$ //$NON-NLS-2$
                });
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", capability, progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                child.set(progress.retainSlot());
                assertTrue(progress.tryCommit());
                entered.countDown();
                releaseOwner.await();
                return "superseded"; //$NON-NLS-1$
            }).getId();
            Thread canceller = new Thread(() -> cancellation.set(jobs.cancel(id)));
            canceller.setDaemon(true);
            try
            {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                canceller.start();
                assertTrue(inHandler.await(5, TimeUnit.SECONDS));
                Object record = record(jobs, id);
                Field future = record.getClass().getDeclaredField("workFuture"); //$NON-NLS-1$
                future.setAccessible(true);
                releaseOwner.countDown();
                ((Future<?>)future.get(record)).get(5, TimeUnit.SECONDS);
                assertEquals(BackgroundJobs.Status.RUNNING, jobs.get(id).getStatus());
                releaseHandler.countDown();
                canceller.join(5000);
                assertFalse(canceller.isAlive());
                assertNotNull(cancellation.get());
                assertEquals(BackgroundJobs.CancellationOutcome.TERMINATED, cancellation.get().getOutcome());
                BackgroundJobs.JobSnapshot terminal = jobs.await(id, 100);
                assertEquals(BackgroundJobs.Status.CANCELLED, terminal.getStatus());
                assertEquals("partial", terminal.getResult()); //$NON-NLS-1$
                assertFalse(terminal.isClaimed());
                assertTrue(terminal.isSlotHeld());
                assertNull(jobs.start("other", Long.MAX_VALUE, 1, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            finally
            {
                releaseOwner.countDown();
                releaseHandler.countDown();
                canceller.join(5000);
                if (child.get() != null) child.get().run();
            }
        }
    }

    /** An answer the owner produced is returned once its slot release has run, callback included (#1206). */
    @Test(timeout = 15_000)
    public void ownerResultIsAnsweredOnlyAfterItsSlotReleaseCallbackReturns() throws Exception
    {
        assertAnswerWaitsForTheOwnersRelease(() -> "done", BackgroundJobs.Status.DONE); //$NON-NLS-1$
    }

    /** The same holds for a failure the owner raised. */
    @Test(timeout = 15_000)
    public void ownerFailureIsAnsweredOnlyAfterItsSlotReleaseCallbackReturns() throws Exception
    {
        assertAnswerWaitsForTheOwnersRelease(() -> { throw new IllegalStateException("broken"); }, //$NON-NLS-1$
            BackgroundJobs.Status.FAILED);
    }

    /** A deadline failure is answered at once: the owner it could not stop keeps the slot. */
    @Test(timeout = 15_000)
    public void deadlineFailureIsAnsweredWithoutWaitingForTheOwner() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseOwner = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                entered.countDown();
                awaitIgnoringInterrupts(releaseOwner);
                return "late"; //$NON-NLS-1$
            }).getId();
            try
            {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                // The registry's own deadline path, fired once the owner is running.
                Object record = record(jobs, id);
                java.lang.reflect.Method timeOut = BackgroundJobs.class.getDeclaredMethod("timeOut", //$NON-NLS-1$
                    record.getClass(), long.class, BackgroundJobs.TimeoutMessages.class);
                timeOut.setAccessible(true);
                timeOut.invoke(null, record, 50L, null);
                long started = System.nanoTime();
                BackgroundJobs.JobSnapshot terminal = jobs.await(id, 10_000);
                assertEquals(BackgroundJobs.Status.FAILED, terminal.getStatus());
                assertTrue(terminal.isSlotHeld());
                assertTrue("a deadline failure must not wait for the owner",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000);
            }
            finally
            {
                releaseOwner.countDown();
            }
        }
    }

    private interface Outcome
    {
        Object produce() throws Exception;
    }

    /** Holds the owner's slot-release callback, then checks that a waiting caller is answered only after it. */
    private static void assertAnswerWaitsForTheOwnersRelease(Outcome outcome, BackgroundJobs.Status expected)
        throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseOwner = new CountDownLatch(1);
        CountDownLatch inRelease = new CountDownLatch(1);
        CountDownLatch releaseCallback = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                entered.countDown();
                awaitIgnoringInterrupts(releaseOwner);
                return outcome.produce();
            }).getId();
            try
            {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                Object record = record(jobs, id);
                Field callback = record.getClass().getDeclaredField("slotRelease"); //$NON-NLS-1$
                callback.setAccessible(true);
                synchronized (record)
                {
                    Runnable original = (Runnable)callback.get(record);
                    callback.set(record, (Runnable)() -> {
                        inRelease.countDown();
                        awaitIgnoringInterrupts(releaseCallback);
                        original.run();
                    });
                }
                releaseOwner.countDown();
                assertTrue(inRelease.await(5, TimeUnit.SECONDS));
                // The outcome is published and polling sees it; the owner's release has not returned.
                assertEquals(expected, jobs.get(id).getStatus());
                assertTrue(jobs.get(id).isSlotHeld());
                AtomicReference<BackgroundJobs.JobSnapshot> answered = new AtomicReference<>();
                Thread waiter = new Thread(() -> answered.set(jobs.await(id, 10_000)));
                waiter.start();
                // The waiter either parks inside await (the fix) or has already answered (no fix); never neither.
                com.ditrix.edt.mcp.server.Poller.waitUntil("the waiter parks in await or answers", //$NON-NLS-1$
                    () -> waiter.getState() == Thread.State.TIMED_WAITING || answered.get() != null);
                assertNull("the answer must wait for the owner's slot release", answered.get());
                assertEquals(Thread.State.TIMED_WAITING, waiter.getState());
                releaseCallback.countDown();
                waiter.join(5_000);
                BackgroundJobs.JobSnapshot terminal = answered.get();
                assertNotNull(terminal);
                assertEquals(expected, terminal.getStatus());
                assertFalse(terminal.isSlotHeld());
                assertNotNull(jobs.start("other", Long.MAX_VALUE, 1, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            finally
            {
                releaseOwner.countDown();
                releaseCallback.countDown();
            }
        }
    }

    private static Object record(BackgroundJobs jobs, String id) throws ReflectiveOperationException
    {
        Field records = BackgroundJobs.class.getDeclaredField("jobs"); //$NON-NLS-1$
        records.setAccessible(true);
        return ((Map<?, ?>)records.get(jobs)).get(id);
    }

    private static void awaitIgnoringInterrupts(CountDownLatch release)
    {
        while (release.getCount() > 0)
        {
            try { release.await(); }
            catch (InterruptedException e) { Thread.interrupted(); }
        }
    }

    @Test
    public void terminalOwnerIsNotEvictedUntilEveryChildReturnsItsSlot() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            AtomicReference<Runnable> first = new AtomicReference<>();
            AtomicReference<Runnable> second = new AtomicReference<>();
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                first.set(progress.retainSlot());
                second.set(progress.retainSlot());
                return "done"; //$NON-NLS-1$
            }).getId();
            assertEquals(BackgroundJobs.Status.DONE, jobs.await(id, 5000).getStatus());
            assertTrue(jobs.get(id).isSlotHeld());
            assertThrows(RejectedExecutionException.class,
                () -> jobs.start("other", Long.MAX_VALUE, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
            first.get().run();
            first.get().run();
            assertTrue(jobs.get(id).isSlotHeld());
            second.get().run();
            // The owner may still be returning from record.complete; wait for its own slot handoff.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
            {
                java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertFalse(jobs.get(id).isSlotHeld());
            assertNotEquals(id, jobs.start("other", Long.MAX_VALUE, "accepted", p -> null).getId()); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(jobs.get(id));
        }
    }
}
