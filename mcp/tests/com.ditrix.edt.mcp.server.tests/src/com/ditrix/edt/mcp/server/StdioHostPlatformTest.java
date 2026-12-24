// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

/** The wait for EDT's own project start jobs before the headless host stops the projects. */
public class StdioHostPlatformTest
{
    private final Object family = new Object();

    private Job job(Runnable body)
    {
        Job job = new Job("headless stop test")
        {
            @Override protected IStatus run(IProgressMonitor monitor)
            {
                body.run();
                return Status.OK_STATUS;
            }

            @Override public boolean belongsTo(Object asked) { return asked == family; }
        };
        job.setSystem(true);
        return job;
    }

    @Test
    public void noJobOfTheFamilyIsNoWait() throws Exception
    {
        assertTrue(StdioHostPlatform.awaitJobs(family, Duration.ZERO));
    }

    @Test
    public void aJobStillWaitingToRunAndTheOneItSchedulesAreBothAwaited() throws Exception
    {
        AtomicInteger finished = new AtomicInteger();
        Job second = job(finished::incrementAndGet);
        Job first = job(() -> {
            second.schedule();
            finished.incrementAndGet();
        });
        first.schedule(200);
        assertTrue(StdioHostPlatform.awaitJobs(family, Duration.ofSeconds(30)));
        assertEquals(2, finished.get());
    }

    @Test
    public void aJobThatDoesNotEndIsLeftAfterTheLimit() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        Job stuck = job(() -> {
            try { release.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        stuck.schedule();
        try
        {
            assertFalse(StdioHostPlatform.awaitJobs(family, Duration.ofMillis(100)));
        }
        finally
        {
            release.countDown();
            stuck.join();
        }
    }
}
