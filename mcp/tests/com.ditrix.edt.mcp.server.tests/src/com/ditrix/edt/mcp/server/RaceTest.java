/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;

import org.junit.Test;

/** {@link Race} starts both steps of a round however busy the threads other tests use are. */
public class RaceTest
{
    @Test
    public void aRoundRunsWhileEveryThreadOfTheCommonPoolIsBlocked() throws Exception
    {
        int threads = ForkJoinPool.getCommonPoolParallelism();
        CountDownLatch blocked = new CountDownLatch(threads);
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            for (int i = 0; i < threads; i++)
            {
                ForkJoinPool.commonPool().execute(() -> {
                    blocked.countDown();
                    Poller.quietly(release);
                });
            }
            assertTrue("every thread of the common pool is blocked", Poller.quietly(blocked)); //$NON-NLS-1$
            assertEquals(new Race.Both<>(1, 2), Race.run(() -> 1, () -> 2));
        }
        finally
        {
            release.countDown();
        }
    }
}
