/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;

import org.junit.Test;

/**
 * {@link Race} starts both steps of a round however busy the threads other tests use are. With a common pool of one
 * thread (two CPUs or fewer) {@code CompletableFuture} never ran its steps there, so on such a machine this cannot fail.
 */
public class RaceTest
{
    @Test
    public void aRoundRunsWhileNoThreadOfTheCommonPoolIsFree() throws Exception
    {
        ForkJoinPool common = ForkJoinPool.commonPool();
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            // One more than its threads, whatever other tests left running there: one of them waits in its queue.
            for (int i = 0; i <= ForkJoinPool.getCommonPoolParallelism(); i++)
            {
                common.execute(() -> Poller.quietly(release));
            }
            Poller.waitUntil("a task waits in the queue of the common pool: none of its threads is free", //$NON-NLS-1$
                () -> common.getQueuedSubmissionCount() > 0);
            assertEquals(new Race.Both<>(1, 2), Race.run(() -> 1, () -> 2));
        }
        finally
        {
            release.countDown();
        }
    }
}
