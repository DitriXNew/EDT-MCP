/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

/** {@link Runnables#onceAwaitable}: at most one run, and a second caller can wait, bounded, for a run in progress. */
public class RunnablesTest
{
    @Test
    public void aSecondCallerWaitsForTheRunAnotherThreadStarted() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        Runnables.Once once = Runnables.onceAwaitable(() -> {
            started.countDown();
            try
            {
                release.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            runs.incrementAndGet();
        });
        Thread first = new Thread(once);
        first.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));

        CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> once.runAndAwait(10_000L));
        Thread.sleep(200);
        assertFalse("the second caller must wait while the first run is in progress", second.isDone()); //$NON-NLS-1$
        release.countDown();
        assertTrue(second.get(5, TimeUnit.SECONDS));
        assertEquals(1, runs.get());
        first.join(5_000L);
    }

    @Test
    public void theWaitIsBoundedSoARunThatNeverEndsCannotHoldTheCaller() throws Exception
    {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        Runnables.Once once = Runnables.onceAwaitable(() -> {
            started.countDown();
            try
            {
                never.await(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        });
        Thread first = new Thread(once);
        first.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        long start = System.nanoTime();
        assertFalse(once.runAndAwait(100L));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5_000L);
        never.countDown();
        first.join(5_000L);
    }

    @Test
    public void aCallerThatClaimsFirstRunsTheActionItselfAndOthersDoNotRunItAgain() throws Exception
    {
        Thread caller = Thread.currentThread();
        AtomicInteger runs = new AtomicInteger();
        AtomicInteger onCaller = new AtomicInteger();
        Runnables.Once once = Runnables.onceAwaitable(() -> {
            runs.incrementAndGet();
            if (Thread.currentThread() == caller) onCaller.incrementAndGet();
        });
        assertTrue(once.runAndAwait(0L));
        Thread other = new Thread(once);
        other.start();
        other.join(5_000L);
        assertEquals(1, runs.get());
        assertEquals(1, onCaller.get());
    }

    @Test
    public void theActionRunsOnceAndAnEndedRunNeedsNoWait()
    {
        AtomicInteger runs = new AtomicInteger();
        Runnables.Once once = Runnables.onceAwaitable(runs::incrementAndGet);
        assertTrue(once.runAndAwait(0L));
        once.run();
        assertTrue(once.runAndAwait(0L));
        assertEquals(1, runs.get());
    }
}
