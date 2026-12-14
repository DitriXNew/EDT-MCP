/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.Test;

/**
 * Tests for {@link Runnables#once(Consumer)}: the guard that reports a failure the same for every module once.
 */
public class RunnablesTest
{
    @Test
    public void onceTakesTheFirstValueAndIgnoresTheLaterOnes()
    {
        List<String> seen = new CopyOnWriteArrayList<>();
        Consumer<String> guarded = Runnables.once(seen::add);

        guarded.accept("first"); //$NON-NLS-1$
        guarded.accept("second"); //$NON-NLS-1$
        guarded.accept("first"); //$NON-NLS-1$

        assertEquals(List.of("first"), seen); //$NON-NLS-1$
    }

    @Test
    public void onceRunsTheActionOnceForTwoThreadsThatRace() throws InterruptedException
    {
        List<String> seen = new CopyOnWriteArrayList<>();
        CountDownLatch firstInTheAction = new CountDownLatch(1);
        CountDownLatch secondReturned = new CountDownLatch(1);
        Consumer<String> guarded = Runnables.once(value -> {
            seen.add(value);
            if (seen.size() == 1)
            {
                // The first call is still in the action when the second one arrives.
                firstInTheAction.countDown();
                await(secondReturned);
            }
        });
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = new Thread(() -> guarded.accept("first"), "once-first"); //$NON-NLS-1$ //$NON-NLS-2$
        first.setUncaughtExceptionHandler((thread, e) -> failure.set(e));
        first.start();
        assertTrue("the action never ran", firstInTheAction.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        guarded.accept("second"); //$NON-NLS-1$
        secondReturned.countDown();
        first.join(TimeUnit.SECONDS.toMillis(10));

        assertFalse("the first call has returned", first.isAlive()); //$NON-NLS-1$
        assertNull(failure.get());
        assertEquals(List.of("first"), seen); //$NON-NLS-1$
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            if (!latch.await(10, TimeUnit.SECONDS))
            {
                throw new AssertionError("the second call never returned"); //$NON-NLS-1$
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
