// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class LifecycleWaiterQuiescenceTest
{
    @Test
    public void anAlreadyInterruptedCallerDoesNotProbeEvenAnIdleQueue()
    {
        Thread.currentThread().interrupt();
        try
        {
            assertFalse(LifecycleWaiter.awaitQuiescence(() -> {
                throw new AssertionError("must not probe after interruption");
            }, 5_000, 0, 1));
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void interruptionDuringTheProbeCannotPassEvenAZeroQuietWindow()
    {
        AtomicInteger probes = new AtomicInteger();
        try
        {
            assertFalse(LifecycleWaiter.awaitQuiescence(() -> {
                probes.incrementAndGet();
                Thread.currentThread().interrupt();
                return false;
            }, 5_000, 0, 1));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(probes.get() == 1);
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void idleForTheQuietPeriodCompletes()
    {
        long start = System.nanoTime();
        assertTrue(LifecycleWaiter.awaitQuiescence(() -> false, 5_000, 150, 10));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("must wait the whole quiet period, waited " + elapsedMs, elapsedMs >= 140);
    }

    @Test
    public void aJobScheduledLateRestartsTheQuietPeriod()
    {
        // idle at first, a follow-up restart job appears 100 ms in and lasts 200 ms
        long start = System.nanoTime();
        assertTrue(LifecycleWaiter.awaitQuiescence(() -> {
            long ms = (System.nanoTime() - start) / 1_000_000L;
            return ms >= 100 && ms < 300;
        }, 5_000, 250, 10));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("must outwait the late job and a full quiet period, waited " + elapsedMs, elapsedMs >= 540);
    }

    @Test
    public void aJobThatNeverEndsTimesOut()
    {
        AtomicInteger probes = new AtomicInteger();
        assertFalse(LifecycleWaiter.awaitQuiescence(() -> {
            probes.incrementAndGet();
            return true;
        }, 120, 50, 10));
        assertTrue(probes.get() > 1);
    }

    @Test
    public void zeroBudgetStillProbesOnceAndFailsWhenBusy()
    {
        assertFalse(LifecycleWaiter.awaitQuiescence(() -> true, 0, 50, 10));
    }

    @Test
    public void aProbeThatRaisesIsNotQuiet()
    {
        // what could not be asked has not been shown idle: it must not let the quiet period pass
        AtomicInteger probes = new AtomicInteger();
        assertFalse(LifecycleWaiter.awaitQuiescence(() -> {
            probes.incrementAndGet();
            throw new IllegalStateException("service gone");
        }, 120, 30, 10));
        assertTrue(probes.get() > 1);

        // and one that recovers starts its quiet period from the first good answer
        long start = System.nanoTime();
        assertTrue(LifecycleWaiter.awaitQuiescence(() -> {
            if ((System.nanoTime() - start) / 1_000_000L < 100)
            {
                throw new IllegalStateException("service not ready");
            }
            return false;
        }, 5_000, 100, 10));
        assertTrue((System.nanoTime() - start) / 1_000_000L >= 190);
    }

    @Test
    public void thePublicWaitProbesOftenEnoughToSeeAShortRequest()
    {
        // three probes per quiet period at least: something pending for longer than a third of it is seen
        long start = System.nanoTime();
        AtomicInteger probes = new AtomicInteger();
        assertTrue(LifecycleWaiter.waitForQuiescence(() -> {
            probes.incrementAndGet();
            return false;
        }, 5_000, 150));
        assertTrue("probed " + probes.get() + " times", probes.get() >= 3);
        assertTrue((System.nanoTime() - start) / 1_000_000L >= 140);
    }
}
