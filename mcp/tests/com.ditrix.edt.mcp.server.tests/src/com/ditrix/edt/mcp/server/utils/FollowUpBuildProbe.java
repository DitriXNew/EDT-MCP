/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

/** Counts the follow-up builds {@link BslIndexBuild} schedules while it is open. */
public final class FollowUpBuildProbe implements AutoCloseable
{
    private final AtomicInteger scheduled = new AtomicInteger();
    private final JobChangeAdapter listener = new JobChangeAdapter()
    {
        @Override
        public void scheduled(IJobChangeEvent event)
        {
            if (event.getJob() instanceof BslIndexBuild.FollowUpJob)
            {
                scheduled.incrementAndGet();
            }
        }
    };

    public FollowUpBuildProbe()
    {
        assertTrue("the test workspace builds automatically", BuildUtils.isAutoBuilding()); //$NON-NLS-1$
        // An earlier call's follow-up that is still pending would swallow the next one.
        until("an earlier follow-up build never ended", () -> !pending()); //$NON-NLS-1$
        Job.getJobManager().addJobChangeListener(listener);
    }

    private static boolean pending()
    {
        for (Job job : Job.getJobManager().find(ResourcesPlugin.FAMILY_MANUAL_BUILD))
        {
            if (job instanceof BslIndexBuild.FollowUpJob)
            {
                return true;
            }
        }
        return false;
    }

    /** Asserts that none was scheduled so far. */
    public void assertNone(String message)
    {
        assertEquals(message, 0, scheduled.get());
    }

    /** Waits for the one follow-up build of a call. */
    public void awaitOne()
    {
        until("no follow-up build was scheduled", () -> scheduled.get() > 0); //$NON-NLS-1$
        assertEquals(1, scheduled.get());
    }

    private static void until(String message, java.util.function.BooleanSupplier condition)
    {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
        while (!condition.getAsBoolean())
        {
            assertTrue(message, System.nanoTime() < end);
            assertTrue(InterruptiblePause.pause(10));
        }
    }

    @Override
    public void close()
    {
        Job.getJobManager().removeJobChangeListener(listener);
    }
}
