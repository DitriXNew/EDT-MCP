// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.junit.After;
import org.junit.Test;

/** Work that outlives an operation keeps what the operation holds until it ends (#1080). */
public class WorkHoldTest
{
    private final AtomicInteger released = new AtomicInteger();
    private final CountDownLatch end = new CountDownLatch(1);

    @After
    public void endJobs()
    {
        end.countDown();
    }

    /** A job that ignores its cancellation, as a native EDT operation does. */
    private Job untilTheEnd(Runnable last)
    {
        return Job.createSystem("work hold", (ICoreRunnable)monitor -> { //$NON-NLS-1$
            await(end);
            last.run();
        });
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    private static void pause(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitReleased() throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (released.get() == 0 && System.nanoTime() < deadline)
        {
            Thread.sleep(5);
        }
        assertEquals("given back exactly once", 1, released.get()); //$NON-NLS-1$
    }

    @Test
    public void aJobThatOutlivesItsWaitKeepsTheHoldUntilItEnds() throws Exception
    {
        Job job = untilTheEnd(() -> { });
        try (WorkHold hold = WorkHold.enter(released::incrementAndGet))
        {
            McpJobs.schedule(job);
            job.join(50, null);
            job.cancel();
        }
        assertEquals("the operation returned, its job runs", 0, released.get()); //$NON-NLS-1$
        end.countDown();
        awaitReleased();
        assertNull("nothing is left on the thread", WorkHold.current()); //$NON-NLS-1$
    }

    @Test
    public void whatAnOutlivingJobStartsKeepsTheHoldToo() throws Exception
    {
        CountDownLatch childStarted = new CountDownLatch(1);
        CountDownLatch childEnd = new CountDownLatch(1);
        assertTheFollowUpAloneKeepsTheHold(untilTheEnd(() -> McpJobs.schedule(child(childStarted, childEnd))),
            childStarted, childEnd);
    }

    @Test
    public void whatTheEndOfAnOutlivingJobStartsKeepsTheHoldToo() throws Exception
    {
        CountDownLatch childStarted = new CountDownLatch(1);
        CountDownLatch childEnd = new CountDownLatch(1);
        Job job = untilTheEnd(() -> { });
        // The late conclusion of a job starts its follow-up from the job's end.
        job.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                McpJobs.schedule(child(childStarted, childEnd));
            }
        });
        assertTheFollowUpAloneKeepsTheHold(job, childStarted, childEnd);
    }

    private void assertTheFollowUpAloneKeepsTheHold(Job parent, CountDownLatch childStarted, CountDownLatch childEnd)
        throws Exception
    {
        WorkHold operation;
        try (WorkHold hold = WorkHold.enter(released::incrementAndGet))
        {
            operation = hold;
            McpJobs.schedule(parent);
        }
        end.countDown();
        try
        {
            await(childStarted);
            awaitEndReported(operation, parent);
            assertEquals("the follow-up runs", 0, released.get()); //$NON-NLS-1$
        }
        finally
        {
            childEnd.countDown();
        }
        awaitReleased();
    }

    /** The parent has given its part back once the hold no longer tracks it: a join returns before that. */
    private static void awaitEndReported(WorkHold hold, Job job) throws Exception
    {
        Field tracked = WorkHold.class.getDeclaredField("jobs"); //$NON-NLS-1$
        tracked.setAccessible(true);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        for (;;)
        {
            synchronized (hold)
            {
                if (!((Set<?>)tracked.get(hold)).contains(job))
                {
                    return;
                }
            }
            assertTrue("the end of the parent was never reported", System.nanoTime() < deadline); //$NON-NLS-1$
            Thread.sleep(5);
        }
    }

    private static Job child(CountDownLatch started, CountDownLatch end)
    {
        return Job.createSystem("work hold child", (ICoreRunnable)monitor -> { //$NON-NLS-1$
            started.countDown();
            await(end);
        });
    }

    @Test
    public void aJobThatEndedInTimeKeepsNothingPastTheOperation()
    {
        Job job = Job.createSystem("work hold", (ICoreRunnable)monitor -> { }); //$NON-NLS-1$
        // The job counts as ended while its listeners are still being told.
        job.addJobChangeListener(new JobChangeAdapter()
        {
            @Override
            public void done(IJobChangeEvent event)
            {
                pause(100);
            }
        });
        try (WorkHold hold = WorkHold.enter(released::incrementAndGet))
        {
            McpJobs.schedule(job);
            while (job.getState() != Job.NONE)
            {
                pause(1);
            }
        }
        assertEquals("given back with the answer", 1, released.get()); //$NON-NLS-1$
    }

    @Test
    public void aWaitThatOnlyWatchesEdtKeepsNothing() throws Exception
    {
        try (WorkHold hold = WorkHold.enter(released::incrementAndGet))
        {
            BoundedJob.Result wait = WorkHold.observing(() -> BoundedJob.run("stuck wait", 50, monitor -> await(end))); //$NON-NLS-1$
            assertEquals(BoundedJob.Outcome.TIMED_OUT, wait.getOutcome());
            assertEquals("the operation goes on", hold, WorkHold.current()); //$NON-NLS-1$
        }
        assertEquals(1, released.get());
    }

    @Test
    public void workThatIsNoJobIsKeptByItsOwnPart() throws Exception
    {
        Runnable exited;
        try (WorkHold hold = WorkHold.enter(released::incrementAndGet))
        {
            exited = hold.retain();
        }
        assertEquals(0, released.get());
        exited.run();
        exited.run();
        awaitReleased();
    }
}
