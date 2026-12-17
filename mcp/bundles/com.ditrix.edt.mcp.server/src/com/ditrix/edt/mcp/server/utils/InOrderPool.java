/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.host.DaemonThreads;

/**
 * Runs per-item work (reading source files) on a small bounded pool and hands the results back on
 * the caller thread in INPUT order, so a parallel walk reports exactly what a serial one would.
 * <p>
 * Reading dominates a walk over a large configuration (one thread reads 30 000 modules in about
 * 40 s), and the read scales with threads. The pool is capped so that one request never takes
 * every core of the IDE, and at most two batches per thread are handed to it ahead of the item the
 * caller delivers next, so the results held at once stay bounded in number however many items there are.
 */
public final class InOrderPool
{
    /** Upper bound on threads per walk. */
    public static final int MAX_THREADS = 8;

    /** Items per task: large enough that scheduling is noise, small enough to balance. */
    static final int BATCH = 64;

    /** The longest the caller parks before it looks at its item again, in ns; a pool thread wakes it sooner. */
    private static final long PARK_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    /** The slot of an item {@code stop} reached first. */
    private static final Object STOPPED = new Object();

    /** The slot of an item that did not start because the call was given up, or that the caller's stop broke. */
    private static final Object ABORTED = new Object();

    /**
     * Test hook run on the caller after its interrupt check, before it reads an item's slot and again before it asks
     * whether the item's batch has ended; {@code null} in production.
     */
    static final AtomicReference<Runnable> AFTER_INTERRUPT_CHECK = new AtomicReference<>();

    /** The slot of an item whose work failed. */
    private record Failed(Throwable failure)
    {
    }

    /** Receives one result; called on the caller thread, in input order. */
    @FunctionalInterface
    public interface Sink<R>
    {
        /**
         * @param index the item's position in the input list
         * @param result what the work returned, or {@code null} when {@code stop} reached the item first
         */
        void accept(int index, R result);
    }

    private InOrderPool()
    {
    }

    /** @return the default pool size: one core is left to the IDE, at most {@link #MAX_THREADS} */
    public static int defaultThreads()
    {
        return Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors() - 1));
    }

    /**
     * Applies {@code work} to every item on a pool of {@code threads} threads and passes each result to
     * {@code sink} on the caller thread, in input order.
     * <ul>
     * <li>What reaches {@code sink} is always a prefix of the items in input order, and each result is the one
     * {@code work} gave for that item. An item is delivered as soon as it and every item before it are done.</li>
     * <li>{@code stop} is checked before each item; an item it reached first is not given to {@code work} and
     * reaches {@code sink} as {@code null}.</li>
     * <li>An interrupt of the caller cancels the call. Only the caller reads it - on entry, while it waits for an
     * item, before each delivery and once more after the last one - and from the moment it does, nothing more
     * reaches {@code sink} and {@link OperationCanceledException} is thrown with the interrupt flag kept. Its first
     * act is to let no further item start: an item whose pool thread checked an instant earlier may still start,
     * and is waited for (below). Items done ahead of the caller are not delivered once it has noticed the interrupt,
     * even those done before the interrupt arrived: what reaches {@code sink} is the prefix delivered before the
     * caller noticed it, as with a serial walk cancelled at that point. Nor is an item delivered that ended after the
     * caller was interrupted, even one the caller takes before it has noticed the interrupt.</li>
     * <li>A failure of {@code work}, an {@link Error} included, is rethrown on the caller as it is once the items
     * before it in input order have been delivered. Of the failures that happened, the one of the earliest item
     * wins, not the first in time; an earlier item that would have failed but did not start because of a later
     * failure does not count. What an item throws after the caller has begun stopping the pool is not reported:
     * the stop interrupts the item, so it is taken for the stop's doing. A {@code null} result is a programming error and
     * fails with {@link NullPointerException}. A failure of {@code sink} propagates as it is. From the moment a
     * failure is recorded no further item starts, apart from one whose pool thread checked an instant earlier.
     * Should a pool thread leave an item without any outcome, the caller fails with {@link IllegalStateException}
     * instead of waiting for it.</li>
     * <li>However it ends, the call returns only once every pool thread has finished: an item already running is
     * waited for, so no pool thread outlives the call.</li>
     * </ul>
     *
     * @param items the items in visit order
     * @param work the per-item work; runs on pool threads, must be thread-safe and return non-null
     * @param stop the cooperative stop signal
     * @param threads the pool size
     * @param threadName the name of the pool threads
     * @param sink receives the results
     */
    public static <T, R> void forEachInOrder(List<T> items, Function<T, R> work, BooleanSupplier stop,
        int threads, String threadName, Sink<R> sink)
    {
        if (items.isEmpty())
        {
            return;
        }
        new Walk<>(items, work, stop).run(threads, threadName, sink);
    }

    /**
     * One call. Each item has a slot, empty until a pool thread fills it with the result, {@link #STOPPED},
     * {@link #ABORTED} or {@link Failed}; the caller delivers the slots in input order.
     */
    private static final class Walk<T, R>
    {
        private final List<T> items;
        private final Function<T, R> work;
        private final BooleanSupplier stop;
        private final Thread caller = Thread.currentThread();
        private final AtomicReferenceArray<Object> slots;

        /** Per batch, set once its pool thread has left it, however it left. */
        private final AtomicIntegerArray left;

        /** Set by a failing item, or by the caller when it gives up: no item starts after it. */
        private volatile boolean abort;

        /** Set by the caller before it interrupts the pool threads to stop them. */
        private volatile boolean stopping;

        /** How many batches the caller has handed to the pool. */
        private int submitted;

        Walk(List<T> items, Function<T, R> work, BooleanSupplier stop)
        {
            this.items = items;
            this.work = work;
            this.stop = stop;
            this.slots = new AtomicReferenceArray<>(items.size());
            this.left = new AtomicIntegerArray((items.size() + BATCH - 1) / BATCH);
        }

        void run(int threads, String threadName, Sink<R> sink)
        {
            ThreadPoolExecutor pool = DaemonThreads.pool(threads, new LinkedBlockingQueue<>(),
                DaemonThreads.IDLE_THREAD_SECONDS, DaemonThreads.named(threadName));
            try
            {
                for (int index = 0; index < items.size(); index++)
                {
                    deliver(index, take(index, pool, threads * 2), pool, sink);
                }
                if (caller.isInterrupted())
                {
                    throw cancel();
                }
            }
            finally
            {
                stopWorkers(pool);
            }
        }

        /** Waits for the slot of {@code index} and empties it; the caller's interrupt cancels the wait. */
        private Object take(int index, ThreadPoolExecutor pool, int window)
        {
            int batch = index / BATCH;
            while (true)
            {
                // Read before anything is handed out or delivered, and never cleared: the flag stays the caller's.
                if (caller.isInterrupted())
                {
                    throw cancel();
                }
                for (int end = Math.min(left.length(), batch + window); !abort && submitted < end; submitted++)
                {
                    int next = submitted;
                    pool.execute(() -> runBatch(next));
                }
                runHook();
                Object slot = slots.getAndSet(index, null);
                if (slot != null)
                {
                    return taken(slot);
                }
                if (batch >= submitted)
                {
                    // Not handed out because an item failed: that failure is what propagates.
                    return ABORTED;
                }
                runHook();
                if (left.get(batch) != 0)
                {
                    slot = slots.getAndSet(index, null);
                    if (slot == null)
                    {
                        throw new IllegalStateException("A pool thread left item " + index + " without a result"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    return taken(slot);
                }
                LockSupport.parkNanos(this, PARK_NANOS);
            }
        }

        private static void runHook()
        {
            Runnable hook = AFTER_INTERRUPT_CHECK.get();
            if (hook != null)
            {
                hook.run();
            }
        }

        /**
         * Returns a slot the caller has just emptied, unless the caller is interrupted by now: an interrupt that came
         * before the slot was filled is always seen here, so an item that ended after it is not delivered, whatever it
         * holds.
         */
        private Object taken(Object slot)
        {
            if (caller.isInterrupted())
            {
                throw cancel();
            }
            return slot;
        }

        /** The caller gives up on its interrupt: before anything else, no further item may start. */
        private OperationCanceledException cancel()
        {
            abort = true;
            return new OperationCanceledException();
        }

        @SuppressWarnings("unchecked")
        private void deliver(int index, Object slot, ThreadPoolExecutor pool, Sink<R> sink)
        {
            if (slot instanceof Failed failed)
            {
                stopWorkers(pool);
                throw unchecked(failed.failure());
            }
            if (slot == ABORTED)
            {
                throw failureAfter(index, pool);
            }
            sink.accept(index, slot == STOPPED ? null : (R)slot);
        }

        /**
         * Stops the pool and returns the failure of the earliest failed item after {@code index}, which the
         * failure kept from starting: the one a serial walk would have met first.
         */
        private RuntimeException failureAfter(int index, ThreadPoolExecutor pool)
        {
            stopWorkers(pool);
            for (int i = index + 1; i < items.size(); i++)
            {
                if (slots.get(i) instanceof Failed failed)
                {
                    return unchecked(failed.failure());
                }
            }
            return new IllegalStateException("The pool gave up without a failure"); //$NON-NLS-1$
        }

        /** Pool side: runs one batch, waking the caller after every item. */
        private void runBatch(int batch)
        {
            try
            {
                for (int i = batch * BATCH, end = Math.min(i + BATCH, items.size()); i < end; i++)
                {
                    slots.set(i, runItem(i));
                    LockSupport.unpark(caller);
                }
            }
            finally
            {
                left.set(batch, 1);
                LockSupport.unpark(caller);
            }
        }

        private Object runItem(int i)
        {
            try
            {
                if (abort)
                {
                    return ABORTED;
                }
                if (stop.getAsBoolean())
                {
                    return STOPPED;
                }
                return Objects.requireNonNull(work.apply(items.get(i)), "The work returned null"); //$NON-NLS-1$
            }
            catch (Throwable e) // NOSONAR an Error too: the caller rethrows it instead of waiting for this item
            {
                if (stopping)
                {
                    // Checked before abort is set, so a failure that sets abort is always recorded.
                    return ABORTED;
                }
                abort = true;
                return new Failed(e);
            }
        }

        /** Lets no further item start and waits for the pool threads to finish. */
        private void stopWorkers(ThreadPoolExecutor pool)
        {
            abort = true;
            stopping = true;
            pool.shutdownNow();
            awaitTermination(pool);
        }

        /** @return {@code failure} to throw as it is, or wrapped when it is checked; an {@link Error} is thrown here */
        private static RuntimeException unchecked(Throwable failure)
        {
            if (failure instanceof Error error)
            {
                throw error;
            }
            return failure instanceof RuntimeException runtime ? runtime : new IllegalStateException(failure);
        }

        /** Waits for the pool threads to finish; an interrupt meanwhile is kept for after the wait. */
        private static void awaitTermination(ThreadPoolExecutor pool)
        {
            boolean interrupted = false;
            try
            {
                boolean terminated = false;
                while (!terminated)
                {
                    try
                    {
                        terminated = pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                    }
                    catch (InterruptedException e)
                    {
                        interrupted = true;
                    }
                }
            }
            finally
            {
                if (interrupted)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
