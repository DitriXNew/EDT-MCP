/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The phase outcome is a function of (entered, mutation begun, prior mutation), decided by one atomic admission;
 * a worker-held resource is released by the last holder. Virtual clock, latches, no sleeps.
 */
public class ToolWaitBudgetTest
{
    /** ASnRm: actual completed exceptions never claim that the deadline elapsed or the worker is unfinished. */
    @Test
    public void completedFailuresNeverUseDeadlineWording()
    {
        for (boolean mutating : new boolean[] {false, true})
            for (boolean prior : new boolean[] {false, true})
                for (boolean cancelled : new boolean[] {false, true})
                {
                    AtomicInteger ended = new AtomicInteger();
                    RuntimeException failure = cancelled ? new OperationCanceledException("lookup cancelled") //$NON-NLS-1$
                        : new IllegalStateException("application lookup failed"); //$NON-NLS-1$
                    String text = ToolWaitBudget.call("preflight", 60_000L, () -> { //$NON-NLS-1$
                        if (mutating) ToolWaitBudget.beginMutation();
                        throw failure;
                    }, prior, new BoundedJob.Deadline(60_000L, () -> 0L), ended::incrementAndGet);
                    JsonObject json = JsonParser.parseString(text).getAsJsonObject();
                    assertTrue(text, json.get(ToolResult.KEY_ERROR).getAsString().contains(failure.getMessage()));
                    assertFalse(text, text.contains("did not finish within")); //$NON-NLS-1$
                    assertFalse(text, text.contains(McpConstants.ENDS_THE_WAIT));
                    assertFalse(text, text.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                    assertEquals(mutating || prior, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
                    assertEquals(mutating || prior, text.contains(McpConstants.OUTCOME_UNKNOWN));
                    assertEquals("completed work releases its hold immediately", 1, ended.get()); //$NON-NLS-1$
                }
    }

    /** ASnRn: opaque-delete evidence is present before the capped caller applies its admission classifier. */
    @Test
    public void returnedPremarkedErrorsGetCanonicalWordingOnceAndRetainTheirDetails()
    {
        for (boolean admitted : new boolean[] {false, true})
            for (boolean committed : new boolean[] {false, true})
            {
                String answer = ToolWaitBudget.call("post delete", 60_000L, () -> { //$NON-NLS-1$
                    if (admitted) ToolWaitBudget.beginMutation();
                    ToolResult error = ToolResult.errorWithUnknownMutationOutcome("refactoring failed") //$NON-NLS-1$
                        .put("detail", "kept"); //$NON-NLS-1$ //$NON-NLS-2$
                    if (committed) error.put(ToolResult.KEY_MUTATION_COMMITTED, true);
                    return error.toJson();
                }, false);
                JsonObject json = JsonParser.parseString(answer).getAsJsonObject();
                assertEquals("kept", json.get("detail").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(!committed, json.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
                assertEquals(committed, json.has(ToolResult.KEY_MUTATION_COMMITTED));
                assertEquals(!committed, answer.contains(McpConstants.OUTCOME_UNKNOWN));
                assertEquals(answer, MutationMarkers.markErrorAfterAdmittedMutation(answer, admitted));
            }
    }

    /** AO1fw: a deadline that closes before the work is admitted proves nothing ran, even for a mutating phase. */
    @Test
    public void closedBeforeEntryIsNotStartedEvenForMutatingWork()
    {
        for (boolean prior : new boolean[] {false, true})
        {
            AtomicLong nanos = new AtomicLong();
            BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
            nanos.set(TimeUnit.SECONDS.toNanos(10));
            AtomicBoolean ran = new AtomicBoolean();
            AtomicInteger ended = new AtomicInteger();
            String text = ToolWaitBudget.call("debug step", 10_000L, () -> { //$NON-NLS-1$
                ran.set(true);
                ToolWaitBudget.beginMutation();
                return "stepped"; //$NON-NLS-1$
            }, prior, deadline, ended::incrementAndGet);
            JsonObject json = JsonParser.parseString(text).getAsJsonObject();
            assertFalse(ran.get());
            assertEquals(prior, json.has("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertEquals(!prior, text.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
            assertEquals("released at once: the work can never touch the resource", 1, ended.get()); //$NON-NLS-1$
        }
    }

    /** Matrix over the exit point: expiry while reading, after the mutation began, or before it was admitted. */
    @Test
    public void expiryPointDecidesTheOutcome() throws Exception
    {
        for (Exit exit : Exit.values())
            for (boolean prior : new boolean[] {false, true})
                expire(exit, prior);
    }

    private enum Exit
    {
        READING, AFTER_MUTATION_BEGAN, BEFORE_MUTATION_ADMITTED
    }

    private void expire(Exit exit, boolean prior) throws Exception
    {
        AtomicLong nanos = new AtomicLong();
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch workDone = new CountDownLatch(1);
        AtomicBoolean mutated = new AtomicBoolean();
        AtomicInteger ended = new AtomicInteger();
        CompletableFuture<String> answer = CompletableFuture.supplyAsync(() ->
            ToolWaitBudget.call("phase", 10_000L, () -> { //$NON-NLS-1$
                try
                {
                    if (exit == Exit.AFTER_MUTATION_BEGAN) ToolWaitBudget.beginMutation();
                    entered.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    if (exit == Exit.BEFORE_MUTATION_ADMITTED)
                    {
                        ToolWaitBudget.beginMutation();
                        mutated.set(true);
                    }
                    return "done"; //$NON-NLS-1$
                }
                catch (InterruptedException e)
                {
                    throw new AssertionError(e);
                }
                finally
                {
                    workDone.countDown();
                }
            }, prior, deadline, ended::incrementAndGet));
        String where = exit + " prior=" + prior; //$NON-NLS-1$
        try
        {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            nanos.set(TimeUnit.SECONDS.toNanos(10));
            assertEquals(0L, deadline.remainingMs()); // observing expiry wakes the waiting caller
            String text = answer.get(5, TimeUnit.SECONDS);
            JsonObject json = JsonParser.parseString(text).getAsJsonObject();
            boolean unknown = prior || exit == Exit.AFTER_MUTATION_BEGAN;
            assertEquals(where, unknown, json.has("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(where, text.contains(McpConstants.ENDS_THE_WAIT));
            assertFalse(where, text.contains(McpConstants.NOTHING_RAN));
            assertEquals(where + ": the worker still runs, so its hold is kept", 0, ended.get()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(workDone.await(5, TimeUnit.SECONDS));
        }
        assertFalse(where + ": a closed phase admits no mutation", mutated.get()); //$NON-NLS-1$
        awaitCount(ended, 1);
        ToolWaitBudget.checkActive(); // no leaked binding
    }

    @Test
    public void successReturnsTheAnswerAndReleasesAtOnce()
    {
        AtomicInteger ended = new AtomicInteger();
        Runnable workEnded = () -> { ended.incrementAndGet(); };
        assertEquals("ok", ToolWaitBudget.call("phase", 10_000L, () -> "ok", false, workEnded)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(1, ended.get());
    }

    /**
     * The Job's terminal notification may come before or after the caller wakes; whichever comes first, a finished or
     * failed work is released by the caller, so the release has ended when the answer is returned.
     */
    @Test
    public void conclusiveOutcomesAreReleasedByTheCallerBeforeItReturns()
    {
        assertReleasedByTheCaller(() -> "ok"); //$NON-NLS-1$
        assertReleasedByTheCaller(() -> {
            throw new IllegalStateException("work failed"); //$NON-NLS-1$
        });
    }

    /**
     * Holds the Job named {@code jobName} asleep before it starts and records, from a listener added after the
     * completion listener, how many releases had happened when the Job's done notification arrived, and on which
     * thread it arrived.
     */
    public static final class NotificationProbe extends org.eclipse.core.runtime.jobs.JobChangeAdapter
    {
        private final String jobName;
        private final java.util.function.IntSupplier releases;
        public final AtomicBoolean held = new AtomicBoolean();
        public final CountDownLatch asleep = new CountDownLatch(1);
        public final AtomicInteger releasesAtNotification = new AtomicInteger(-1);
        public volatile Thread notifiedOn;
        private final org.eclipse.core.runtime.jobs.JobChangeAdapter last = new org.eclipse.core.runtime.jobs.JobChangeAdapter()
        {
            @Override
            public void done(org.eclipse.core.runtime.jobs.IJobChangeEvent event)
            {
                releasesAtNotification.set(releases.getAsInt());
                notifiedOn = Thread.currentThread();
            }
        };

        public NotificationProbe(String jobName, java.util.function.IntSupplier releases)
        {
            this.jobName = jobName;
            this.releases = releases;
        }

        @Override
        public void scheduled(org.eclipse.core.runtime.jobs.IJobChangeEvent event)
        {
            if (jobName.equals(event.getJob().getName()))
            {
                event.getJob().addJobChangeListener(last);
            }
        }

        @Override
        public void aboutToRun(org.eclipse.core.runtime.jobs.IJobChangeEvent event)
        {
            if (jobName.equals(event.getJob().getName()))
            {
                held.set(event.getJob().sleep());
                if (held.get())
                {
                    asleep.countDown();
                }
            }
        }
    }

    /** Once the probed Job is asleep, moves {@code nanos} past {@code timeoutMs} and lets {@code expire} observe it. */
    public static Thread expireWhenAsleep(NotificationProbe probe, AtomicLong nanos, long timeoutMs, Runnable expire)
    {
        Thread clock = new Thread(() -> {
            try
            {
                probe.asleep.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(timeoutMs) + 1L);
            expire.run();
        }, "expireWhenAsleep"); //$NON-NLS-1$
        clock.setDaemon(true);
        clock.start();
        return clock;
    }

    /**
     * Notification first: work that never started is cancelled at its deadline, its Job's done notification comes
     * before the caller's release and does not release; the caller does, once.
     */
    @Test
    public void workCancelledBeforeItStartsIsReleasedByTheCallerAfterItsNotification()
    {
        String name = "ToolWaitBudgetTest.neverStarted" + System.nanoTime(); //$NON-NLS-1$
        AtomicInteger releases = new AtomicInteger();
        AtomicReference<Thread> releasedOn = new AtomicReference<>();
        AtomicBoolean ran = new AtomicBoolean();
        NotificationProbe probe = new NotificationProbe(name, releases::get);
        // The clock stands still until the Job is asleep, so the deadline cannot pass before it.
        AtomicLong nanos = new AtomicLong();
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(1_000L, nanos::get);
        org.eclipse.core.runtime.jobs.Job.getJobManager().addJobChangeListener(probe);
        try
        {
            expireWhenAsleep(probe, nanos, 1_000L, deadline::remainingMs);
            ToolWaitBudget.call(name, 1_000L, () -> {
                ran.set(true);
                return "done"; //$NON-NLS-1$
            }, false, deadline, () -> {
                releasedOn.set(Thread.currentThread());
                releases.incrementAndGet();
            });
        }
        finally
        {
            org.eclipse.core.runtime.jobs.Job.getJobManager().removeJobChangeListener(probe);
        }
        assertTrue("this test must be the reason the work was held", probe.held.get()); //$NON-NLS-1$
        assertFalse(ran.get());
        assertSame("the notification came first, inside the caller's cancel", Thread.currentThread(), probe.notifiedOn); //$NON-NLS-1$
        assertEquals("the notification alone does not release", 0, probe.releasesAtNotification.get()); //$NON-NLS-1$
        assertEquals(1, releases.get());
        assertSame(Thread.currentThread(), releasedOn.get());
    }

    /** An Error of the work reaches the caller after its Job ended, and the caller releases on the way out. */
    @Test
    public void aWorkErrorIsReleasedByTheCallerOnItsWayOut()
    {
        AtomicReference<Thread> releasedOn = new AtomicReference<>();
        AtomicInteger ended = new AtomicInteger();
        WorkError thrown = new WorkError();
        try
        {
            ToolWaitBudget.call("phase", 10_000L, () -> { //$NON-NLS-1$
                throw thrown;
            }, false, () -> {
                releasedOn.compareAndSet(null, Thread.currentThread());
                ended.incrementAndGet();
            });
            fail("the work's Error must reach the caller"); //$NON-NLS-1$
        }
        catch (WorkError e)
        {
            assertSame(thrown, e);
        }
        assertEquals(1, ended.get());
        assertSame(Thread.currentThread(), releasedOn.get());
    }

    private static final class WorkError extends Error
    {
        private static final long serialVersionUID = 1L;
    }

    private static void assertReleasedByTheCaller(Supplier<String> work)
    {
        AtomicReference<Thread> releasedOn = new AtomicReference<>();
        AtomicInteger ended = new AtomicInteger();
        ToolWaitBudget.call("phase", 10_000L, work, false, () -> { //$NON-NLS-1$
            releasedOn.compareAndSet(null, Thread.currentThread());
            ended.incrementAndGet();
        });
        assertEquals(1, ended.get());
        assertSame(Thread.currentThread(), releasedOn.get());
    }

    @Test
    public void serializationIsInsideTheBudgetAndCannotPublishALateSuccess()
    {
        AtomicLong nanos = new AtomicLong();
        String result = ToolWaitBudget.call("snapshot serialization", 10_000L, () -> { //$NON-NLS-1$
            nanos.set(TimeUnit.SECONDS.toNanos(10));
            return "late success"; //$NON-NLS-1$
        }, false, nanos::get);
        assertTrue(result, JsonParser.parseString(result).getAsJsonObject().has("error")); //$NON-NLS-1$
    }

    /** AO1fv class: an inner wait never takes the phase's slack, whatever earlier steps spent. */
    @Test
    public void innerWaitsLeaveThePhaseSlackAtEveryElapsedPoint() throws InterruptedException
    {
        assertEquals(1234L, ToolWaitBudget.innerWaitMs(1234L));
        for (long elapsed : new long[] {0L, 1_000L, 7_999L, 8_000L, 9_000L, 10_000L})
        {
            AtomicLong nanos = new AtomicLong();
            BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
            List<Long> seen = new ArrayList<>();
            CountDownLatch workDone = new CountDownLatch(1);
            ToolWaitBudget.call("phase", 10_000L, () -> { //$NON-NLS-1$
                try
                {
                    nanos.set(TimeUnit.MILLISECONDS.toNanos(elapsed));
                    seen.add(ToolWaitBudget.innerWaitMs(5_000L));
                    seen.add(ToolWaitBudget.innerWaitMs(60_000L));
                    return "ok"; //$NON-NLS-1$
                }
                finally
                {
                    workDone.countDown();
                }
            }, false, deadline, null);
            // At elapsed == 10_000 the clock jump also expires the phase, so call() may return its timeout answer
            // before the worker records both waits; the observed waits are only valid once the worker is done.
            assertTrue("elapsed " + elapsed, workDone.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            long left = Math.max(0L, 10_000L - elapsed - ToolWaitBudget.PHASE_SLACK_MS);
            assertEquals("elapsed " + elapsed, List.of(Math.min(5_000L, left), left), seen); //$NON-NLS-1$
            assertTrue(seen.get(1) + elapsed + ToolWaitBudget.PHASE_SLACK_MS <= 10_000L || seen.get(1) == 0L);
        }
    }

    @Test
    public void mutationAdmissionOutsideAPhaseIsANoOp()
    {
        ToolWaitBudget.beginMutation();
        ToolWaitBudget.checkActive();
    }

    @Test(expected = OperationCanceledException.class)
    public void expiredPhaseRefusesALaterAction()
    {
        AtomicLong nanos = new AtomicLong();
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
        nanos.set(TimeUnit.SECONDS.toNanos(11));
        synchronized (deadline)
        {
            if (!deadline.admit()) throw new OperationCanceledException();
        }
    }

    private static void awaitCount(AtomicInteger counter, int expected) throws InterruptedException
    {
        // The Job manager's done notification follows the work's return on another thread.
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        synchronized (counter)
        {
            while (counter.get() != expected && System.nanoTime() < until)
            {
                counter.wait(10L);
            }
        }
        assertEquals(expected, counter.get());
    }
}
