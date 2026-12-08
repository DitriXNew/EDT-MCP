// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.platform.IDtProject;

/**
 * #1106: the production {@code restartPending} logic through its seams - the queue before the jobs, the base's
 * queue entry, the reach rule of a restart job (listed, its base listed, a dependent of a listed project) and an
 * unreadable job project list counting as reaching it.
 */
public class ProjectLifecycleRestartPendingTest
{
    private static final IProject EXT = project("Ext");
    private static final IProject BASE = project("Base");

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    private static IDtProject dt(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    /** Fixed answers; records the order of the reads. */
    private static class Reads implements ProjectLifecycle.RestartReads
    {
        final List<String> calls = new ArrayList<>();
        Set<IProject> queued = Set.of();
        IProject base;
        Job[] jobs = new Job[0];
        Set<Job> ended = Set.of();
        Map<Job, Collection<IDtProject>> roots = Map.of();
        Map<IDtProject, Collection<String>> dependents = Map.of();

        @Override
        public boolean queued(IProject project)
        {
            calls.add("queued:" + project.getName()); //$NON-NLS-1$
            return queued.contains(project);
        }

        @Override
        public IProject baseOf(IProject project)
        {
            calls.add("base"); //$NON-NLS-1$
            return base;
        }

        @Override
        public Job[] jobs()
        {
            calls.add("jobs"); //$NON-NLS-1$
            return jobs;
        }

        @Override
        public boolean notEnded(Job job)
        {
            return !ended.contains(job);
        }

        @Override
        public Collection<IDtProject> rootsOf(Job job)
        {
            return roots.get(job);
        }

        @Override
        public Collection<String> dependentsOf(IDtProject root)
        {
            return dependents.getOrDefault(root, List.of());
        }
    }

    @Test
    public void theOwnQueueEntryIsAskedFirstAndEndsTheRead()
    {
        Reads reads = new Reads();
        reads.queued = Set.of(EXT);
        assertEquals(Boolean.TRUE, ProjectLifecycle.restartPending(EXT, reads));
        assertEquals(List.of("queued:Ext"), reads.calls); //$NON-NLS-1$
    }

    @Test
    public void aQueuedRequestForTheBaseIsPendingAndTheJobsAreNotScanned()
    {
        Reads reads = new Reads();
        reads.base = BASE;
        reads.queued = Set.of(BASE);
        assertEquals(Boolean.TRUE, ProjectLifecycle.restartPending(EXT, reads));
        assertEquals(List.of("queued:Ext", "base", "queued:Base"), reads.calls); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void theQueueIsAskedBeforeTheJobs()
    {
        Reads reads = new Reads();
        reads.base = BASE;
        assertEquals(Boolean.FALSE, ProjectLifecycle.restartPending(EXT, reads));
        assertEquals(List.of("queued:Ext", "base", "queued:Base", "jobs"), reads.calls); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void aRestartJobReachesTheProjectByListingItItsBaseOrAProjectItDependsOn()
    {
        ProjectRestartJob job = mock(ProjectRestartJob.class);
        IDtProject other = dt("Other");
        Reads reads = new Reads();
        reads.jobs = new Job[] { mock(Job.class), job };

        reads.roots = Map.of(job, List.of(dt("Ext")));
        assertEquals("lists the project", Boolean.TRUE, ProjectLifecycle.restartPending(EXT, reads)); //$NON-NLS-1$

        reads.base = BASE;
        reads.roots = Map.of(job, List.of(dt("Base")));
        assertEquals("lists its base", Boolean.TRUE, ProjectLifecycle.restartPending(EXT, reads)); //$NON-NLS-1$

        reads.base = null;
        reads.roots = Map.of(job, List.of(other));
        reads.dependents = Map.of(other, List.of("Ext")); //$NON-NLS-1$
        assertEquals("a dependent of a listed project", Boolean.TRUE, //$NON-NLS-1$
            ProjectLifecycle.restartPending(EXT, reads));

        reads.dependents = Map.of(other, List.of("Elsewhere")); //$NON-NLS-1$
        assertEquals("reaches only others", Boolean.FALSE, ProjectLifecycle.restartPending(EXT, reads)); //$NON-NLS-1$

        reads.roots = Map.of(job, List.of(dt("Ext")));
        reads.ended = Set.of(job);
        assertEquals("an ended job is not pending", Boolean.FALSE, ProjectLifecycle.restartPending(EXT, reads)); //$NON-NLS-1$
    }

    @Test
    public void aJobWhoseProjectListCannotBeReadCountsAsReachingIt()
    {
        ProjectRestartJob job = mock(ProjectRestartJob.class);
        Reads reads = new Reads();
        reads.jobs = new Job[] { job };
        reads.roots = Map.of(); // rootsOf answers null = unreadable
        assertEquals(Boolean.TRUE, ProjectLifecycle.restartPending(EXT, reads));

        IDtProject root = dt("Other");
        Reads unreadableDependents = new Reads()
        {
            @Override
            public Collection<String> dependentsOf(IDtProject candidate)
            {
                return null;
            }
        };
        unreadableDependents.jobs = reads.jobs;
        unreadableDependents.roots = Map.of(job, List.of(root));
        assertEquals(Boolean.TRUE, ProjectLifecycle.restartPending(EXT, unreadableDependents));
    }

    @Test
    public void anUnknownJobListOrAFailedReadIsUnknownNeverFalse()
    {
        Reads reads = new Reads();
        reads.jobs = null;
        assertNull(ProjectLifecycle.restartPending(EXT, reads));

        Reads failing = new Reads()
        {
            @Override
            public IProject baseOf(IProject project)
            {
                throw new IllegalStateException("V8 project manager gone"); //$NON-NLS-1$
            }
        };
        assertNull(ProjectLifecycle.restartPending(EXT, failing));
    }
}
