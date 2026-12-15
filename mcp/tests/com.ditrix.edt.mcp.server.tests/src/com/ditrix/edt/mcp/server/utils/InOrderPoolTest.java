/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.After;
import org.junit.Test;

/**
 * Tests for {@link InOrderPool}. Every interleaving is pinned by latches, flags and thread states, not by timing:
 * a wait has a ceiling only so that a broken pool fails the test instead of hanging the suite.
 */
public class InOrderPoolTest
{
    private static final int BATCH = InOrderPool.BATCH;

    /** The ceiling of every wait in these tests, in s: reached only when the pool under test is broken. */
    private static final long CEILING_SECONDS = 10;

    @After
    public void clearInterrupt()
    {
        InOrderPool.AFTER_INTERRUPT_CHECK.set(null);
        Thread.interrupted();
    }

    @Test
    public void resultsReachTheSinkInInputOrderOnTheCallerThread()
    {
        List<Integer> items = range(1000);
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
        InOrderPool.forEachInOrder(range(200), i -> "done", //$NON-NLS-1$
            () -> checks.incrementAndGet() > 50, 1, "test-pool", (index, result) -> results.add(result)); //$NON-NLS-1$
        assertEquals(200, results.size());
        assertEquals("done", results.get(49)); //$NON-NLS-1$
        assertNull(results.get(50));
        assertNull(results.get(199));
    }

    @Test
    public void withSeveralThreadsExactlyTheItemsTheStopReachedFirstArriveAsNullInOrder()
    {
        int items = 10 * BATCH;
        AtomicBoolean stop = new AtomicBoolean();
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        List<Integer> indices = new ArrayList<>();
        List<Integer> results = new ArrayList<>();
        InOrderPool.forEachInOrder(range(items), i -> {
            started.add(i);
            if (i == 10)
            {
                stop.set(true);
            }
            return i;
        }, stop::get, 4, "test-pool", (index, result) -> { //$NON-NLS-1$
            indices.add(index);
            results.add(result);
        });
        assertEquals(range(items), indices);
        for (int i = 0; i < items; i++)
        {
            assertEquals("item " + i, started.contains(i) ? Integer.valueOf(i) : null, results.get(i)); //$NON-NLS-1$
        }
        assertNull("the last batch is handed out only after item 10 was delivered", results.get(items - 1)); //$NON-NLS-1$
    }

    @Test
    public void onlyTwoBatchesPerThreadAreInFlightBeforeTheFirstResultIsTaken()
    {
        AtomicInteger started = new AtomicInteger();
        AtomicReference<Thread> other = new AtomicReference<>();
        int[] startedWhileTheFirstLagged = new int[1];
        InOrderPool.forEachInOrder(range(2000), i -> {
            started.incrementAndGet();
            if (i == BATCH)
            {
                other.set(Thread.currentThread());
            }
            if (i == 0)
            {
                // The first batch lags until the window has started and the other thread has run out of work.
                // The other thread may finish its first batch before the caller hands out the rest, so idle alone
                // is not the end of the window; an unbounded pool would have handed it every item by then.
                spinUntil(() -> started.get() >= 1 + 3 * BATCH && idle(other.get()));
                startedWhileTheFirstLagged[0] = started.get();
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { }); //$NON-NLS-1$
        assertEquals("the lagging item and the three other batches of the window", 1 + 3 * BATCH, //$NON-NLS-1$
            startedWhileTheFirstLagged[0]);
    }

    @Test
    public void aSinkThatInterruptsTheCallerStopsTheDeliveries()
    {
        for (int last : new int[] { 3, 9 })
        {
            List<Integer> delivered = new ArrayList<>();
            assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(
                range(10), i -> i, () -> false, 2, "test-pool", (index, result) -> { //$NON-NLS-1$
                    delivered.add(index);
                    if (index == last)
                    {
                        Thread.currentThread().interrupt();
                    }
                }));
            assertTrue(Thread.interrupted());
            assertEquals(IntStream.rangeClosed(0, last).boxed().toList(), delivered);
        }
    }

    @Test
    public void aSinkThatInterruptsOnTheLastItemOfABatchGetsNothingOfTheNextBatch()
    {
        CountDownLatch nextBatchRuns = new CountDownLatch(1);
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(range(3 * BATCH), i -> {
            if (i == BATCH)
            {
                nextBatchRuns.countDown();
                holdUntilInterrupted();
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { //$NON-NLS-1$
            delivered.add(index);
            if (index == BATCH - 1)
            {
                await(nextBatchRuns);
                Thread.currentThread().interrupt();
            }
        }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals("nothing after the interrupting item, the item the pool stopped neither", range(BATCH), //$NON-NLS-1$
            delivered);
    }

    @Test
    public void anInterruptWhileWaitingForAnItemDeliversNothingFromThatItemOn()
    {
        Thread caller = Thread.currentThread();
        AtomicBoolean firstBatchDelivered = new AtomicBoolean();
        AtomicInteger lastBatchDone = new AtomicInteger();
        AtomicReference<Thread> lastBatchThread = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(range(3 * BATCH), i -> {
            if (i == BATCH)
            {
                // The caller has taken the first batch and waits for this item; the batch after it is done.
                spinUntil(() -> firstBatchDelivered.get() && lastBatchDone.get() == BATCH
                    && idle(lastBatchThread.get()) && parked(caller));
                caller.interrupt();
                holdUntilInterrupted();
            }
            if (i >= 2 * BATCH)
            {
                lastBatchThread.set(Thread.currentThread());
                lastBatchDone.incrementAndGet();
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { //$NON-NLS-1$
            delivered.add(index);
            firstBatchDelivered.set(index == BATCH - 1);
        }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(range(BATCH), delivered);
    }

    @Test
    public void anItemDoneBeforeTheInterruptIsDeliveredWhileTheNextOneStillRuns()
    {
        Thread caller = Thread.currentThread();
        CountDownLatch firstDelivered = new CountDownLatch(1);
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(range(BATCH), i -> {
            if (i == 1)
            {
                // Item 0 reaches the caller while this one runs; the interrupt comes before this one ends.
                await(firstDelivered);
                caller.interrupt();
            }
            return i;
        }, () -> false, 1, "test-pool", (index, result) -> { //$NON-NLS-1$
            delivered.add(index);
            firstDelivered.countDown();
        }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(List.of(0), delivered);
    }

    @Test
    public void anItemThatEndsAfterTheCallersInterruptCheckButInterruptsTheCallerIsNotDelivered()
    {
        // Slot read at once: the caller has passed its interrupt check when item 0 interrupts it and ends.
        assertAnItemEndingAfterTheInterruptCheckIsNotDelivered(1);
    }

    @Test
    public void anItemWhoseBatchEndsAfterTheCallerFoundItsSlotEmptyIsNotDeliveredAfterAnInterrupt()
    {
        // Slot read again: item 0 interrupts the caller and ends after the caller found its slot empty.
        assertAnItemEndingAfterTheInterruptCheckIsNotDelivered(2);
    }

    private static void assertAnItemEndingAfterTheInterruptCheckIsNotDelivered(int releaseAtHookCall)
    {
        Thread caller = Thread.currentThread();
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicBoolean ended = new AtomicBoolean();
        AtomicInteger hookCalls = new AtomicInteger();
        InOrderPool.AFTER_INTERRUPT_CHECK.set(() -> {
            if (hookCalls.incrementAndGet() == releaseAtHookCall)
            {
                release.countDown();
                spinUntil(() -> ended.get() && idle(worker.get()));
            }
        });
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(List.of(0), i -> {
            worker.set(Thread.currentThread());
            await(release);
            caller.interrupt();
            ended.set(true);
            return i;
        }, () -> false, 1, "test-pool", (index, result) -> delivered.add(index))); //$NON-NLS-1$
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(List.of(), delivered);
        assertEquals(releaseAtHookCall, hookCalls.get());
    }

    @Test
    public void noItemStartsAfterTheCallerHasTakenTheInterrupt()
    {
        int held = BATCH + 5;
        CountDownLatch holding = new CountDownLatch(1);
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(range(3 * BATCH), i -> {
            started.add(i);
            if (i == held)
            {
                holding.countDown();
                holdUntilInterrupted();
            }
            return i;
        }, () -> false, 1, "test-pool", (index, result) -> { //$NON-NLS-1$
            if (index == 0)
            {
                await(holding);
                Thread.currentThread().interrupt();
            }
        }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals("the item running when the caller took the interrupt ends; nothing starts after it", //$NON-NLS-1$
            IntStream.rangeClosed(0, held).boxed().collect(Collectors.toSet()), started);
    }

    @Test
    public void anInterruptTheCallerTakesBackItselfStopsNothing()
    {
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> worker = new AtomicReference<>();
        List<Integer> results = new ArrayList<>();
        InOrderPool.forEachInOrder(range(2 * BATCH), i -> {
            worker.set(Thread.currentThread());
            if (i == 1)
            {
                // The items after this one start while the caller's flag is up.
                spinUntil(caller::isInterrupted);
            }
            return i;
        }, () -> false, 1, "test-pool", (index, result) -> { //$NON-NLS-1$
            if (index == 0)
            {
                // Only the caller turns its interrupt into a cancellation: the pool runs on while the flag is up.
                Thread.currentThread().interrupt();
                spinUntil(() -> idle(worker.get()));
                assertTrue(Thread.interrupted());
            }
            results.add(result);
        });
        assertEquals(range(2 * BATCH), results);
    }

    @Test
    public void aWorkFailureStopsTheOtherThreadsAtOnce()
    {
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        AtomicReference<Thread> failed = new AtomicReference<>();
        CountDownLatch firstStarted = new CountDownLatch(1);
        List<Integer> delivered = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(range(3 * BATCH), i -> {
            started.add(i);
            if (i == 0)
            {
                firstStarted.countDown();
                // Held until the failed thread is idle: by then it has started the third batch or not.
                spinUntil(() -> idle(failed.get()));
            }
            if (i == BATCH)
            {
                await(firstStarted);
                failed.set(Thread.currentThread());
                throw new IllegalStateException("reader failed"); //$NON-NLS-1$
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> delivered.add(index))); //$NON-NLS-1$
        assertEquals("nothing starts after the failure", Set.of(0, BATCH), started); //$NON-NLS-1$
        assertEquals("the items the failure kept from starting are not delivered", List.of(0), delivered); //$NON-NLS-1$
    }

    @Test
    public void aWorkFailurePropagatesUnchanged()
    {
        IllegalStateException failure = new IllegalStateException("reader failed"); //$NON-NLS-1$
        assertSame(failure, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(range(300),
            i -> {
                if (i == 150)
                {
                    throw failure;
                }
                return i;
            }, () -> false, 3, "test-pool", (index, result) -> { }))); //$NON-NLS-1$
    }

    @Test
    public void aWorkFailureComesAfterTheItemsDoneBeforeIt()
    {
        int failing = BATCH + 5;
        AtomicInteger firstBatchStarted = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("reader failed"); //$NON-NLS-1$
        List<Integer> delivered = new ArrayList<>();
        assertSame(failure, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            range(2 * BATCH), i -> {
                if (i < BATCH)
                {
                    firstBatchStarted.incrementAndGet();
                }
                if (i == failing)
                {
                    spinUntil(() -> firstBatchStarted.get() == BATCH);
                    throw failure;
                }
                return i;
            }, () -> false, 2, "test-pool", (index, result) -> delivered.add(index)))); //$NON-NLS-1$
        assertEquals("what a serial walk delivers before the failing item", range(failing), delivered); //$NON-NLS-1$
    }

    @Test
    public void ofTwoFailuresTheEarlierItemWins()
    {
        IllegalStateException earlier = new IllegalStateException("earlier item"); //$NON-NLS-1$
        IllegalStateException later = new IllegalStateException("later item, failed first"); //$NON-NLS-1$
        CountDownLatch earlierStarted = new CountDownLatch(1);
        CountDownLatch laterFailing = new CountDownLatch(1);
        AtomicReference<Thread> laterThread = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertSame(earlier, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            range(2 * BATCH), i -> {
                if (i == 5)
                {
                    earlierStarted.countDown();
                    await(laterFailing);
                    spinUntil(() -> idle(laterThread.get()));
                    throw earlier;
                }
                if (i == BATCH + 5)
                {
                    await(earlierStarted);
                    laterThread.set(Thread.currentThread());
                    laterFailing.countDown();
                    throw later;
                }
                return i;
            }, () -> false, 2, "test-pool", (index, result) -> delivered.add(index)))); //$NON-NLS-1$
        assertEquals(range(5), delivered);
    }

    @Test
    public void ofTwoFailuresAfterTheItemTheCallerWaitsForTheEarlierItemWinsNotTheFirstInTime()
    {
        int earlier = BATCH + 5;
        int later = 2 * BATCH + 5;
        IllegalStateException earlierFailure = new IllegalStateException("earlier item, failed second"); //$NON-NLS-1$
        IllegalStateException laterFailure = new IllegalStateException("later item, failed first"); //$NON-NLS-1$
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch earlierStarted = new CountDownLatch(1);
        AtomicReference<Thread> earlierThread = new AtomicReference<>();
        AtomicReference<Thread> laterThread = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertSame(earlierFailure, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            range(3 * BATCH), i -> {
                if (i == 0)
                {
                    // Held until both failures are recorded: item 1 then does not start, and the caller finds
                    // both failures after it.
                    firstStarted.countDown();
                    spinUntil(() -> idle(earlierThread.get()) && idle(laterThread.get()));
                }
                if (i == earlier)
                {
                    earlierStarted.countDown();
                    spinUntil(() -> idle(laterThread.get()));
                    earlierThread.set(Thread.currentThread());
                    throw earlierFailure;
                }
                if (i == later)
                {
                    // Item 0 must have started before any failure, or it would not start at all.
                    await(firstStarted);
                    await(earlierStarted);
                    laterThread.set(Thread.currentThread());
                    throw laterFailure;
                }
                return i;
            }, () -> false, 3, "test-pool", (index, result) -> delivered.add(index)))); //$NON-NLS-1$
        assertEquals(List.of(0), delivered);
    }

    @Test
    public void aFailureTheStopCausesInARunningEarlierItemDoesNotReplaceTheFailureThatStoppedIt()
    {
        int waitedFor = 6;
        int running = BATCH + 5;
        int failing = 2 * BATCH + 5;
        IllegalStateException failure = new IllegalStateException("reader failed"); //$NON-NLS-1$
        CountDownLatch heldStarted = new CountDownLatch(1);
        CountDownLatch runningStarted = new CountDownLatch(1);
        AtomicReference<Thread> failedThread = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertSame(failure, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            range(3 * BATCH), i -> {
                if (i == waitedFor - 1)
                {
                    // Held until the failure is recorded: the item the caller waits for next does not start.
                    heldStarted.countDown();
                    spinUntil(() -> idle(failedThread.get()));
                }
                if (i == running)
                {
                    // Runs until the stop interrupts it, and then fails as interrupted work does.
                    runningStarted.countDown();
                    try
                    {
                        holdForTheCeiling();
                    }
                    catch (InterruptedException e)
                    {
                        throw new OperationCanceledException();
                    }
                }
                if (i == failing)
                {
                    // The items before the held one must have started before the failure, or they would not.
                    await(heldStarted);
                    await(runningStarted);
                    failedThread.set(Thread.currentThread());
                    throw failure;
                }
                return i;
            }, () -> false, 3, "test-pool", (index, result) -> delivered.add(index)))); //$NON-NLS-1$
        assertFalse(Thread.currentThread().isInterrupted());
        assertEquals(range(waitedFor), delivered);
    }

    @Test(timeout = CEILING_SECONDS * 1000)
    public void aPoolThreadThatLeavesItsBatchWithoutAResultFailsTheCallInsteadOfHangingIt()
    {
        Thread caller = Thread.currentThread();
        // Its size fails on a pool thread, outside the per-item handling: the batch ends before any item has a slot.
        List<Integer> items = new AbstractList<>()
        {
            @Override
            public Integer get(int index)
            {
                return index;
            }

            @Override
            public int size()
            {
                if (Thread.currentThread() != caller)
                {
                    throw new IllegalStateException("size read on a pool thread"); //$NON-NLS-1$
                }
                return 2 * BATCH;
            }
        };
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            items, i -> i, () -> false, 1, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertEquals("A pool thread left item 0 without a result", thrown.getMessage()); //$NON-NLS-1$
    }

    @Test(timeout = CEILING_SECONDS * 1000)
    public void anErrorOfTheWorkPropagatesUnchanged()
    {
        Error error = new LinkageError("reader died"); //$NON-NLS-1$
        assertSame(error, assertThrows(LinkageError.class, () -> InOrderPool.forEachInOrder(range(2 * BATCH), i -> {
            if (i == BATCH + 3)
            {
                throw error;
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { }))); //$NON-NLS-1$
    }

    @Test
    public void aNullResultFailsAsAProgrammingErrorNotAsACancellation()
    {
        assertThrows(NullPointerException.class, () -> InOrderPool.forEachInOrder(range(2 * BATCH),
            i -> i == BATCH + 3 ? null : i, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    public void afterAWorkFailureNoFurtherItemIsStarted()
    {
        AtomicInteger started = new AtomicInteger();
        CountDownLatch otherBatchRuns = new CountDownLatch(1);
        assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(range(2 * BATCH), i -> {
            started.incrementAndGet();
            if (i == 0)
            {
                await(otherBatchRuns);
                throw new IllegalStateException("reader failed"); //$NON-NLS-1$
            }
            if (i == BATCH)
            {
                // Held until the pool is shut down after the failure, so no timing decides the count.
                otherBatchRuns.countDown();
                holdUntilInterrupted();
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        assertEquals("only the failing item and the held one ever started", 2, started.get()); //$NON-NLS-1$
    }

    @Test
    public void aFailureDoesNotReturnWhileAStartedItemIsStillRunning()
    {
        Thread caller = Thread.currentThread();
        AtomicBoolean returned = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        CountDownLatch running = new CountDownLatch(1);
        assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(range(2 * BATCH), i -> {
            if (i == 0)
            {
                await(running);
                throw new IllegalStateException("reader failed"); //$NON-NLS-1$
            }
            if (i == BATCH)
            {
                running.countDown();
                runPastTheInterrupt(caller, returned);
                finished.set(true);
            }
            return i;
        }, () -> false, 2, "test-pool", (index, result) -> { })); //$NON-NLS-1$
        boolean finishedBeforeReturn = finished.get();
        returned.set(true);
        assertTrue("an item that ignores interrupts is waited for", finishedBeforeReturn); //$NON-NLS-1$
    }

    @Test
    public void aSinkFailurePropagatesOnceTheStartedItemsHaveFinished()
    {
        Thread caller = Thread.currentThread();
        AtomicBoolean returned = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        CountDownLatch running = new CountDownLatch(1);
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        IllegalStateException failure = new IllegalStateException("sink failed"); //$NON-NLS-1$
        assertSame(failure, assertThrows(IllegalStateException.class, () -> InOrderPool.forEachInOrder(
            range(2 * BATCH), i -> {
                started.add(i);
                if (i == BATCH)
                {
                    running.countDown();
                    runPastTheInterrupt(caller, returned);
                    finished.set(true);
                }
                return i;
            }, () -> false, 2, "test-pool", (index, result) -> { //$NON-NLS-1$
                if (index == 3)
                {
                    await(running);
                    throw failure;
                }
            })));
        boolean finishedBeforeReturn = finished.get();
        returned.set(true);
        assertTrue("the running item is waited for", finishedBeforeReturn); //$NON-NLS-1$
        assertFalse("nothing starts after the sink failed", started.contains(BATCH + 1)); //$NON-NLS-1$
    }

    @Test
    public void anInterruptedCallerCancelsAndKeepsTheFlag()
    {
        AtomicInteger started = new AtomicInteger();
        Thread.currentThread().interrupt();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(
            range(2000), i -> started.incrementAndGet(), () -> false, 8, "test-pool", //$NON-NLS-1$
            (index, result) -> { }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals("no item starts for a caller interrupted on entry", 0, started.get()); //$NON-NLS-1$
    }

    @Test
    public void aCallerInterruptedWhileTheNextBatchIsAlreadyDoneIsCancelled()
    {
        int items = 2 * BATCH;
        AtomicInteger done = new AtomicInteger();
        AtomicReference<Thread> worker = new AtomicReference<>();
        List<Integer> delivered = new ArrayList<>();
        assertThrows(OperationCanceledException.class, () -> InOrderPool.forEachInOrder(range(items), i -> {
            worker.set(Thread.currentThread());
            done.incrementAndGet();
            return i;
        }, () -> false, 1, "test-pool", (index, result) -> { //$NON-NLS-1$
            if (index == 0)
            {
                // One pool thread: once it has run every item and gone idle, the second batch is complete.
                spinUntil(() -> done.get() == items && idle(worker.get()));
                Thread.currentThread().interrupt();
            }
            delivered.add(index);
        }));
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals("nothing after the interrupt is delivered, the completed second batch neither", 1, //$NON-NLS-1$
            delivered.size());
    }

    private static List<Integer> range(int size)
    {
        return IntStream.range(0, size).boxed().toList();
    }

    /** Whether a thread waits: for a pool thread, that it has no item to run. */
    private static boolean parked(Thread thread)
    {
        Thread.State state = thread.getState();
        return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING;
    }

    /** Whether a pool thread has run out of items (an idle thread may also have ended). */
    private static boolean idle(Thread thread)
    {
        return thread != null && (parked(thread) || thread.getState() == Thread.State.TERMINATED);
    }

    private static void spinUntil(BooleanSupplier condition)
    {
        long ceiling = System.nanoTime() + TimeUnit.SECONDS.toNanos(CEILING_SECONDS);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() - ceiling > 0)
            {
                throw new AssertionError("the awaited state was never reached"); //$NON-NLS-1$
            }
            Thread.onSpinWait();
        }
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            if (!latch.await(CEILING_SECONDS, TimeUnit.SECONDS))
            {
                throw new AssertionError("the latch was never released"); //$NON-NLS-1$
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for the latch", e); //$NON-NLS-1$
        }
    }

    /** Holds a pool thread until the pool interrupts it on its way out. */
    private static void holdUntilInterrupted()
    {
        try
        {
            holdForTheCeiling();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** Waits for an interrupt; reaching the ceiling instead fails the test. */
    private static void holdForTheCeiling() throws InterruptedException
    {
        if (!new CountDownLatch(1).await(CEILING_SECONDS, TimeUnit.SECONDS))
        {
            throw new AssertionError("the pool never interrupted its thread"); //$NON-NLS-1$
        }
    }

    /**
     * Like a runaway regex, does not stop on an interrupt: runs until the pool has interrupted it and its caller
     * waits on a condition (for the pool to end, not for a lock it shares with the pool threads), or until the
     * call has returned without waiting for it.
     */
    private static void runPastTheInterrupt(Thread caller, AtomicBoolean returned)
    {
        spinUntil(() -> returned.get() || Thread.currentThread().isInterrupted() && parked(caller)
            && LockSupport.getBlocker(caller) instanceof Condition);
    }
}
