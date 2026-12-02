/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com._1c.g5.v8.dt.core.platform.IDtProject;

public class RestartJobFailureSignalTest
{
    private static Job job(IStatus status)
    {
        return new Job("marker")
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return status;
            }
        };
    }

    @Test
    public void testADoneRestartJobWithAnErrorStatusRaisesTheSignalWithItsCause() throws Exception
    {
        Job job = job(new Status(IStatus.ERROR, "test", "restart failed",
            new IllegalStateException("INITIALIZATION: Extension", new IllegalArgumentException("PROJECT.PMF missing"))));
        try (RestartJobFailureSignal failure = new RestartJobFailureSignal(Job.getJobManager(), job::equals))
        {
            job.schedule();
            assertTrue(failure.await(5_000));
            job.join();
            assertTrue(failure.hasFailed());
            assertTrue(failure.getFailure().contains("restart failed"));
            assertTrue(failure.getFailure().contains("INITIALIZATION: Extension"));
            assertTrue(failure.getFailure().contains("PROJECT.PMF missing"));
        }
    }

    @Test
    public void testOkAndUnrelatedFailedJobsDoNotRaiseTheSignal() throws Exception
    {
        Job ok = job(Status.OK_STATUS);
        Job unrelated = job(new Status(IStatus.ERROR, "test", "unrelated failure"));
        try (RestartJobFailureSignal failure = new RestartJobFailureSignal(Job.getJobManager(), ok::equals))
        {
            ok.schedule();
            unrelated.schedule();
            ok.join();
            unrelated.join();
            assertFalse(failure.hasFailed());
            assertNull(failure.getFailure());
        }
    }

    @Test
    public void testTheFirstFailureWinsAndCleanupUnregistersExactlyOnce()
    {
        IJobManager manager = mock(IJobManager.class);
        RestartJobFailureSignal failure = new RestartJobFailureSignal(manager, job -> true);
        ArgumentCaptor<IJobChangeListener> listener = ArgumentCaptor.forClass(IJobChangeListener.class);
        verify(manager).addJobChangeListener(listener.capture());
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getResult()).thenReturn(new Status(IStatus.ERROR, "test", "first"),
            new Status(IStatus.CANCEL, "test", "second"));
        listener.getValue().done(event);
        listener.getValue().done(event);
        assertEquals("first", failure.getFailure());
        failure.close();
        failure.close();
        verify(manager, times(1)).removeJobChangeListener(listener.getValue());
    }

    @Test
    public void testProductionClassificationUsesTheRestartJobClass()
    {
        assertTrue(RestartJobFailureSignal.isRestartJob(mock(ProjectRestartJob.class)));
        assertFalse(RestartJobFailureSignal.isRestartJob(job(Status.OK_STATUS)));
    }

    private static IDtProject dtProject(String name)
    {
        IDtProject project = mock(IDtProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    /** A real restart job of the given projects that does nothing but end with {@code result} when released. */
    private static ProjectRestartJob restartJobOf(IStatus result, java.util.concurrent.CountDownLatch release,
        IDtProject... projects)
    {
        java.util.Map<IDtProject, String> roots = new java.util.LinkedHashMap<>();
        for (IDtProject project : projects)
        {
            roots.put(project, "test");
        }
        return new ProjectRestartJob(roots, null)
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return result;
            }
        };
    }

    @Test
    public void testAJobOfTheBaseRestartsTheExtensionItTakesAlong()
    {
        // EDT's ProjectRestartJob lists only what it was asked to restart; WorkspaceOrchestrator.cleanRestartProjects
        // then stops and starts the dependent contexts of each listed project too. A job asked for the base alone
        // therefore restarts the extension - and its "projects" never name it.
        IDtProject base = dtProject("Base");
        ProjectRestartJob ofBase = restartJobOf(Status.OK_STATUS, new java.util.concurrent.CountDownLatch(0), base);
        java.util.Collection<IDtProject> roots = RestartJobFailureSignal.restartJobRoots(ofBase);
        assertEquals("the job lists the base only", java.util.List.of(base), roots);

        java.util.function.Function<IDtProject, java.util.Collection<String>> extensionDependsOnBase =
            root -> root == base ? java.util.List.of("Ext", "OtherExt") : java.util.List.of();
        java.util.function.Function<IDtProject, java.util.Collection<String>> nothingDepends = root -> java.util.List.of();
        java.util.List<String> noBases = java.util.List.of();

        assertTrue("restarted as a dependent of the base", RestartJobFailureSignal.restarts(ofBase, "Ext", noBases,
            RestartJobFailureSignal::restartJobRoots, extensionDependsOnBase));
        assertFalse("a base nothing of ours depends on", RestartJobFailureSignal.restarts(ofBase, "Ext", noBases,
            RestartJobFailureSignal::restartJobRoots, nothingDepends));
        assertFalse(RestartJobFailureSignal.restarts(ofBase, "Elsewhere", noBases,
            RestartJobFailureSignal::restartJobRoots, extensionDependsOnBase));
        // EDT registers the dependency when the context is initialized, so while the base is being changed the
        // registration lags the manifest: the bases the caller names count on their own
        assertTrue(RestartJobFailureSignal.restarts(ofBase, "Ext", java.util.List.of("Base", "NewBase"),
            RestartJobFailureSignal::restartJobRoots, nothingDepends));
        // the job lists the project itself
        ProjectRestartJob ofExtension = restartJobOf(Status.OK_STATUS, new java.util.concurrent.CountDownLatch(0),
            dtProject("Ext"));
        assertTrue(RestartJobFailureSignal.restarts(ofExtension, "Ext", noBases,
            RestartJobFailureSignal::restartJobRoots, nothingDepends));
        // what cannot be read is counted: a restart is waited for and reported, never skipped
        assertTrue(RestartJobFailureSignal.restarts(ofBase, "Ext", noBases, job -> null, nothingDepends));
        assertTrue(RestartJobFailureSignal.restarts(ofBase, "Ext", noBases, RestartJobFailureSignal::restartJobRoots,
            root -> null));
        // a mock never ran the constructor, so its map is unset and unreadable
        assertNull(RestartJobFailureSignal.restartJobRoots(mock(ProjectRestartJob.class)));
        // not a restart job at all
        assertFalse(RestartJobFailureSignal.restarts(job(Status.OK_STATUS), "Ext", java.util.List.of("Base"),
            job -> java.util.List.of(base), extensionDependsOnBase));
    }

    @Test
    public void testAFailedRestartOfTheBaseIsPendingAndThenAFailureForItsExtension() throws Exception
    {
        IDtProject base = dtProject("Base");
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ProjectRestartJob ofBase = restartJobOf(new Status(IStatus.ERROR, "test", "base restart failed"), release, base);
        ProjectRestartJob elsewhere = restartJobOf(new Status(IStatus.ERROR, "test", "unrelated restart failed"),
            new java.util.concurrent.CountDownLatch(0), dtProject("Elsewhere"));
        java.util.function.Function<IDtProject, java.util.Collection<String>> dependents =
            root -> root == base ? java.util.List.of("Ext") : java.util.List.of();
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(Job.getJobManager(),
            job -> RestartJobFailureSignal.restarts(job, "Ext", java.util.List.of(),
                RestartJobFailureSignal::restartJobRoots, dependents)))
        {
            elsewhere.schedule();
            elsewhere.join();
            assertFalse("another project's failed restart decides nothing here", signal.hasFailed());
            assertFalse(signal.hasPendingRestartJobs());

            ofBase.schedule();
            assertTrue("the base's restart job is a restart of the extension that has not ended",
                signal.hasPendingRestartJobs());
            release.countDown();
            assertTrue(signal.await(5_000));
            ofBase.join();
            assertTrue(signal.hasFailed());
            assertTrue(signal.getFailure(), signal.getFailure().contains("base restart failed"));
            assertFalse(signal.hasPendingRestartJobs());
        }
        finally
        {
            release.countDown();
        }
    }
}
