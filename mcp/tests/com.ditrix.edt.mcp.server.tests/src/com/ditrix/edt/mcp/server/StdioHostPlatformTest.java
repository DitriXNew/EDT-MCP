// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

/** The wait for EDT's own project start jobs before the headless host stops the projects. */
public class StdioHostPlatformTest
{
    private static final long PATIENCE_S = 60;

    private final Object family = new Object();
    private volatile Thread waiter;

    /** A job of the family that runs until it is released and notes when the waiter has found it. */
    private final class Held extends Job
    {
        final CountDownLatch found = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final Job next;

        Held(Job next)
        {
            super("headless stop test");
            this.next = next;
            setSystem(true);
        }

        @Override protected IStatus run(IProgressMonitor monitor)
        {
            try { release.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (next != null) { next.schedule(); }
            return Status.OK_STATUS;
        }

        @Override public boolean belongsTo(Object asked)
        {
            if (asked != family) { return false; }
            if (Thread.currentThread() == waiter) { found.countDown(); }
            return true;
        }
    }

    @Test
    public void noJobOfTheFamilyIsNoWait() throws Exception
    {
        assertTrue(StdioHostPlatform.awaitJobs(family, Duration.ZERO));
    }

    @Test
    public void theJobThatAnAwaitedJobSchedulesIsAwaitedToo() throws Exception
    {
        Held second = new Held(null);
        Held first = new Held(second);
        FutureTask<Boolean> wait = new FutureTask<>(() -> StdioHostPlatform.awaitJobs(family, Duration.ofHours(1)));
        waiter = new Thread(wait, "headless stop test waiter");
        first.schedule();
        try
        {
            waiter.start();
            assertTrue("the wait finds the first job", first.found.await(PATIENCE_S, TimeUnit.SECONDS));
            first.release.countDown();
            assertTrue("the wait asks again and finds the second job",
                second.found.await(PATIENCE_S, TimeUnit.SECONDS));
            assertFalse("the second job still runs", wait.isDone());
            second.release.countDown();
            assertTrue(wait.get(PATIENCE_S, TimeUnit.SECONDS));
        }
        finally
        {
            first.release.countDown();
            second.release.countDown();
            waiter.interrupt();
            first.join();
            second.join();
            waiter.join();
        }
    }

    @Test
    public void aJobThatDoesNotEndIsLeftAfterTheLimit() throws Exception
    {
        Held stuck = new Held(null);
        stuck.schedule();
        try
        {
            assertFalse(StdioHostPlatform.awaitJobs(family, Duration.ofMillis(100)));
        }
        finally
        {
            stuck.release.countDown();
            stuck.join();
        }
    }
}
