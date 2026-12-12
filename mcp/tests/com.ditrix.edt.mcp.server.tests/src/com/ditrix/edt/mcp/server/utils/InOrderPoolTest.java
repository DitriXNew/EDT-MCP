/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.After;
import org.junit.Test;

public class InOrderPoolTest
{
    @After
    public void clearInterrupt()
    {
        Thread.interrupted();
    }

    @Test
    public void resultsReachTheSinkInInputOrderOnTheCallerThread()
    {
        List<Integer> items = IntStream.range(0, 1000).boxed().toList();
        List<Integer> seen = new ArrayList<>();
        Thread caller = Thread.currentThread();
        InOrderPool.forEachInOrder(items, i -> {
            if (i % 7 == 0)
            {
                Thread.onSpinWait();
            }
            return i * 2;
        }, () -> false, 4, "test-pool", (index, result) -> { //$NON-NLS-1$
            assertTrue(Thread.currentThread() == caller);
            assertEquals(Integer.valueOf(items.get(index) * 2), result);
            seen.add(index);
        });
        assertEquals(items, seen);
    }

    @Test
    public void itemsTheStopSignalReachedFirstArriveAsNull()
    {
        AtomicInteger checks = new AtomicInteger();
        List<String> results = new ArrayList<>();
        InOrderPool.forEachInOrder(IntStream.range(0, 200).boxed().toList(), i -> "done", //$NON-NLS-1$
            () -> checks.incrementAndGet() > 50, 1, "test-pool", (index, result) -> results.add(result)); //$NON-NLS-1$
        assertEquals(200, results.size());
        assertEquals("done", results.get(49)); //$NON-NLS-1$
        assertNull(results.get(50));
        assertNull(results.get(199));
    }

    @Test
    public void onlyTwoBatchesPerThreadAreInFlightBeforeTheFirstResultIsTaken()
    {
        AtomicInteger started = new AtomicInteger();
        List<Integer> startedAtFirstDelivery = new ArrayList<>();
        InOrderPool.forEachInOrder(IntStream.range(0, 2000).boxed().toList(), i -> {
            if (i == 0)
            {
                // The first batch lags: an unbounded pool would run every other item meanwhile.
                try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return started.incrementAndGet();
        }, () -> false, 2, "test-pool", (index, result) -> { //$NON-NLS-1$
                if (index == 0)
                {
                    startedAtFirstDelivery.add(started.get());
                }
            });
        assertTrue(startedAtFirstDelivery.toString(),
            startedAtFirstDelivery.get(0) <= 2 * 2 * InOrderPool.BATCH);
    }

    @Test
    public void aWorkFailurePropagatesUnchanged()
    {
        var failure = assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            IntStream.range(0, 300).boxed().toList(), i -> {
                if (i == 150)
                {
                    throw new IllegalStateException("reader failed"); //$NON-NLS-1$
                }
                return i;
            }, () -> false, 3, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertEquals("reader failed", failure.getMessage()); //$NON-NLS-1$
    }

    @Test
    public void afterAWorkFailureNoFurtherItemIsStarted() throws InterruptedException
    {
        AtomicInteger started = new AtomicInteger();
        CountDownLatch otherBatchRuns = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            IntStream.range(0, 2 * InOrderPool.BATCH).boxed().toList(), i -> {
                started.incrementAndGet();
                if (i == 0)
                {
                    awaitQuietly(otherBatchRuns);
                    throw new IllegalStateException("reader failed"); //$NON-NLS-1$
                }
                if (i == InOrderPool.BATCH)
                {
                    // Held until the pool is shut down after the failure, so no timing decides the count.
                    otherBatchRuns.countDown();
                    awaitQuietly(never);
                }
                return i;
            }, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        int atReturn = started.get();
        Thread.sleep(100);
        assertEquals("no item starts after the call returned", atReturn, started.get()); //$NON-NLS-1$
        assertEquals("only the failing item and the held one ever started", 2, atReturn); //$NON-NLS-1$
    }

    @Test
    public void aFailureDoesNotReturnWhileAStartedItemIsStillRunning()
    {
        AtomicBoolean finished = new AtomicBoolean();
        CountDownLatch running = new CountDownLatch(1);
        assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            IntStream.range(0, 2 * InOrderPool.BATCH).boxed().toList(), i -> {
                if (i == 0)
                {
                    awaitQuietly(running);
                    throw new IllegalStateException("reader failed"); //$NON-NLS-1$
                }
                if (i == InOrderPool.BATCH)
                {
                    running.countDown();
                    spin(300);
                    finished.set(true);
                }
                return i;
            }, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertTrue("an item that ignores interrupts is waited for", finished.get()); //$NON-NLS-1$
    }

    @Test
    public void anInterruptedCallerCancelsAndKeepsTheFlag()
    {
        Thread.currentThread().interrupt();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(
            List.of(1, 2, 3), i -> i, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void aCallerInterruptedWhileTheNextBatchIsAlreadyDoneIsCancelled()
    {
        int items = 2 * InOrderPool.BATCH;
        AtomicInteger done = new AtomicInteger();
        AtomicReference<Thread> worker = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(
            IntStream.range(0, items).boxed().toList(), i -> {
                worker.set(Thread.currentThread());
                done.incrementAndGet();
                return i;
            }, () -> false, 1, "test-pool", (index, result) -> { //$NON-NLS-1$
                if (index == 0)
                {
                    // One pool thread: once it has run every item and parked, the second batch is complete.
                    while (done.get() < items || worker.get().getState() != Thread.State.WAITING)
                    {
                        Thread.onSpinWait();
                    }
                    Thread.currentThread().interrupt();
                }
                delivered.add(index);
            }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals("the completed second batch is not delivered", InOrderPool.BATCH, delivered.size()); //$NON-NLS-1$
    }

    private static void awaitQuietly(CountDownLatch latch)
    {
        try
        {
            latch.await(10, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** Busy work that, like a runaway regex, does not notice an interrupt. */
    private static void spin(long millis)
    {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < end)
        {
            Thread.onSpinWait();
        }
    }
}
