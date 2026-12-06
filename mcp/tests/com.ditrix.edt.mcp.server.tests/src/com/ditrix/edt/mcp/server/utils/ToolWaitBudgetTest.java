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

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The phase outcome is a function of (entered, mutation begun, prior mutation), decided by one atomic admission;
 * a worker-held resource is released by the last holder. Virtual clock, latches, no sleeps.
 */
public class ToolWaitBudgetTest
{
    /** The whole outcome table, for every BoundedJob outcome that is not a success. */
    @Test
    public void outcomeTableCoversEveryNonSuccessOutcome()
    {
        for (BoundedJob.Outcome outcome : BoundedJob.Outcome.values())
            for (boolean entered : new boolean[] {false, true})
                for (boolean mutating : new boolean[] {false, true})
                    for (boolean prior : new boolean[] {false, true})
                    {
                        if (mutating && !entered) continue; // a mutation is admitted only inside entered work
                        String text = ToolWaitBudget.failure("phase", 10_000L, outcome, null, entered, mutating, prior) //$NON-NLS-1$
                            .toJson();
                        JsonObject json = JsonParser.parseString(text).getAsJsonObject();
                        String where = outcome + " entered=" + entered + " mutating=" + mutating + " prior=" + prior; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        boolean unknown = mutating || prior;
                        assertFalse(where, json.get("success").getAsBoolean()); //$NON-NLS-1$
                        assertEquals(where, unknown, json.has("mutationOutcomeUnknown")); //$NON-NLS-1$
                        assertEquals(where, unknown, text.contains(McpConstants.OUTCOME_UNKNOWN));
                        assertEquals(where, !entered && !unknown,
                            text.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                        assertEquals(where, !entered, text.contains("EDT did not start phase")); //$NON-NLS-1$
                        assertEquals(where, entered, text.contains(McpConstants.ENDS_THE_WAIT));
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
    public void innerWaitsLeaveThePhaseSlackAtEveryElapsedPoint()
    {
        assertEquals(1234L, ToolWaitBudget.innerWaitMs(1234L));
        for (long elapsed : new long[] {0L, 1_000L, 7_999L, 8_000L, 9_000L, 10_000L})
        {
            AtomicLong nanos = new AtomicLong();
            BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
            List<Long> seen = new ArrayList<>();
            ToolWaitBudget.call("phase", 10_000L, () -> { //$NON-NLS-1$
                nanos.set(TimeUnit.MILLISECONDS.toNanos(elapsed));
                seen.add(ToolWaitBudget.innerWaitMs(5_000L));
                seen.add(ToolWaitBudget.innerWaitMs(60_000L));
                return "ok"; //$NON-NLS-1$
            }, false, deadline, null);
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
