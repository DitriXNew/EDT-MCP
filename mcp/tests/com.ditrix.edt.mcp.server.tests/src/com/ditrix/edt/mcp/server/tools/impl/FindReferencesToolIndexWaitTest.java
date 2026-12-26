/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BackgroundJobs;

/** The search waits for the build that indexes a module written just before it, or says that it did not end. */
public class FindReferencesToolIndexWaitTest
{
    private final BackgroundJobs jobs = new BackgroundJobs(4, 1);
    /** Written by the worker of the search, read after its answer. */
    private final List<String> events = Collections.synchronizedList(new ArrayList<>());
    private final AtomicLong clock = new AtomicLong();

    @After
    public void closeJobs()
    {
        jobs.close();
    }

    private String run(boolean drained, String scope)
    {
        FindReferencesTool tool = new FindReferencesTool((name, budget) -> {
            events.add("build:" + name + ':' + budget); //$NON-NLS-1$
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(4_000));
            return drained;
        }, (name, budget) -> {
            events.add("settle:" + budget); //$NON-NLS-1$
            return null;
        }, (name, fqn, bound, searched, pending, progress) -> {
            events.add("search"); //$NON-NLS-1$
            return "pending=" + pending; //$NON-NLS-1$
        }, () -> jobs, clock::get);
        Map<String, String> params = new HashMap<>(Map.of("projectName", "P", "objectFqn", "Catalog.X")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        params.put("scope", scope); //$NON-NLS-1$
        return tool.execute(params);
    }

    @Test
    public void theBuildIsAwaitedFirstAndTheReadinessWaitGetsTheRestOfTheBudget()
    {
        assertEquals("pending=false", run(true, null)); //$NON-NLS-1$
        assertEquals(List.of("build:P:10000", "settle:6000", "search"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void anUnfinishedBuildReachesTheReport()
    {
        assertEquals("pending=true", run(false, "code")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aMetadataSearchReadsNoCodeIndexAndDoesNotWaitForIt()
    {
        assertEquals("pending=false", run(false, "metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("settle:10000", "search"), events); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void thePublicConstructorWaitsForARealPendingBuildOfAnExistingProjectOnly() throws Exception
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("FindIndexWait1617"); //$NON-NLS-1$
        project.create(null);
        Job build = new Job("test #1617 auto-build stand-in") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object family)
            {
                return family == ResourcesPlugin.FAMILY_AUTO_BUILD;
            }
        };
        build.setSystem(true);
        try
        {
            FindReferencesTool.IndexBuildWaiter waiter = new FindReferencesTool().indexBuildWaiter();
            build.schedule(60_000);
            assertTrue("an unknown project must not wait", waiter.await("NoSuchProject1617", 30_000)); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("a build that cannot end in time is not a current index", false, //$NON-NLS-1$
                waiter.await(project.getName(), 200));
            build.wakeUp();
            assertTrue(waiter.await(project.getName(), 30_000));
            assertEquals(Status.OK_STATUS, build.getResult());
        }
        finally
        {
            build.cancel();
            project.delete(true, null);
        }
    }
}
