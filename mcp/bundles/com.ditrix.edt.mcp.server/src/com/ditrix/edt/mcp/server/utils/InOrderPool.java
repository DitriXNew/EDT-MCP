/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.runtime.OperationCanceledException;

/**
 * Runs per-item work (reading source files) on a small bounded pool and hands the results back on
 * the caller thread in INPUT order, so a parallel walk reports exactly what a serial one would.
 * <p>
 * Reading dominates a walk over a large configuration (one thread reads 30 000 modules in about
 * 40 s), and the read scales with threads. The pool is capped so that one request never takes
 * every core of the IDE, and at most two batches per thread are in flight, so the results held
 * at once stay bounded however many items there are.
 */
public final class InOrderPool
{
    /** Upper bound on threads per walk. */
    public static final int MAX_THREADS = 8;

    /** Items per task: large enough that scheduling is noise, small enough to balance. */
    static final int BATCH = 64;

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
     * Applies {@code work} to every item and passes each result to {@code sink} in input order.
     * {@code stop} is checked before each item; an item it reached first is not given to
     * {@code work} and reaches {@code sink} as {@code null}. A failure of {@code work} propagates
     * unchanged. An interrupt of the caller cancels the pool and throws
     * {@link OperationCanceledException}, with the interrupt flag kept.
     * <p>
     * However it ends, the call returns only once every pool thread has finished: after a failure or
     * a cancellation no further item is started, but an item already running is waited for. Work
     * that ignores interrupts (a runaway regex in {@code Matcher.find()}) therefore keeps holding
     * its caller, as it did when the caller ran it itself, so a bounded number of callers keeps the
     * number of such stuck items bounded instead of leaving orphan threads behind each one.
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
        ExecutorService pool = Executors.newFixedThreadPool(threads, DaemonThreads.named(threadName));
        AtomicBoolean abort = new AtomicBoolean();
        try
        {
            int window = threads * 2;
            ArrayDeque<Future<Object[]>> inFlight = new ArrayDeque<>();
            int next = 0;
            int delivered = 0;
            while (delivered < items.size())
            {
                while (next < items.size() && inFlight.size() < window)
                {
                    int first = next;
                    int end = Math.min(first + BATCH, items.size());
                    inFlight.add(pool.submit(() -> {
                        Object[] results = new Object[end - first];
                        for (int i = first; i < end; i++)
                        {
                            results[i - first] =
                                abort.get() || stop.getAsBoolean() ? null : work.apply(items.get(i));
                        }
                        return results;
                    }));
                    next = end;
                }
                Object[] results = await(inFlight.poll());
                for (Object result : results)
                {
                    @SuppressWarnings("unchecked")
                    R typed = (R)result;
                    sink.accept(delivered++, typed);
                }
            }
        }
        finally
        {
            abort.set(true);
            pool.shutdownNow();
            awaitTermination(pool);
        }
    }

    /** Waits for the pool threads to finish; an interrupt meanwhile is kept for after the wait. */
    private static void awaitTermination(ExecutorService pool)
    {
        boolean interrupted = false;
        while (!pool.isTerminated())
        {
            try
            {
                pool.awaitTermination(1, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                interrupted = true;
            }
        }
        if (interrupted)
        {
            Thread.currentThread().interrupt();
        }
    }

    private static Object[] await(Future<Object[]> batch)
    {
        // A completed batch is returned by get() without a look at the interrupt flag.
        if (Thread.currentThread().isInterrupted())
        {
            throw new OperationCanceledException();
        }
        try
        {
            return batch.get();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new OperationCanceledException();
        }
        catch (ExecutionException e)
        {
            if (e.getCause() instanceof RuntimeException runtime)
            {
                throw runtime;
            }
            if (e.getCause() instanceof Error error)
            {
                throw error;
            }
            throw new IllegalStateException(e.getCause());
        }
    }
}
