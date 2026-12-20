// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** EDT's update runs on its own thread; the caller learns whether it finished, failed, or is still running. */
public class AdoptedUpdateRunTest
{
    @Test
    public void testACompletedUpdateRanOnAnotherThread()
    {
        AtomicReference<Thread> ranOn = new AtomicReference<>();

        AdoptedUpdateRun.Result result = AdoptedUpdateRun.run(() -> ranOn.set(Thread.currentThread()), 10_000L);

        assertEquals(AdoptedUpdateRun.Outcome.COMPLETED, result.outcome());
        assertNull(result.failure());
        assertNotSame(Thread.currentThread(), ranOn.get());
        assertTrue(ranOn.get().isDaemon());
    }

    @Test
    public void testWhatTheUpdateThrowsReachesTheCaller()
    {
        IllegalStateException thrown = new IllegalStateException("merge failed"); //$NON-NLS-1$

        AdoptedUpdateRun.Result result = AdoptedUpdateRun.run(() -> {
            throw thrown;
        }, 10_000L);

        assertEquals(AdoptedUpdateRun.Outcome.COMPLETED, result.outcome());
        assertSame(thrown, result.failure());
    }

    @Test
    public void testAnUpdatePastTheDeadlineIsReportedAsStillRunning() throws InterruptedException
    {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try
        {
            AdoptedUpdateRun.Result result = AdoptedUpdateRun.run(() -> {
                release.await();
                finished.countDown();
            }, 50L);

            assertEquals(AdoptedUpdateRun.Outcome.TIMED_OUT, result.outcome());
            assertNull(result.failure());
            assertEquals("the update is still running when the caller answers", 1, finished.getCount()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
        assertTrue(finished.await(10, TimeUnit.SECONDS));
    }
}
