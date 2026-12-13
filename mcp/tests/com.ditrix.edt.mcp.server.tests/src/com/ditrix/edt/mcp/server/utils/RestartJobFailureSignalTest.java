/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import com._1c.g5.v8.dt.lifecycle.ServiceState;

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

    @Test
    public void testAnUnreadableJobQueueCannotProveQuiescence()
    {
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(null);
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, job -> true))
        {
            assertTrue("unknown queue is pending, not idle", signal.hasPendingRestartJobs());
            when(manager.find(null)).thenReturn(new Job[0]);
            assertFalse("an observed empty queue proves idle", signal.hasPendingRestartJobs());
        }
    }

    @Test
    public void testAScopedUnreadableJobQueueRemainsAnError()
    {
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(null);
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, job -> true,
            (job, excluded) -> List.of("Target"), () -> List.of("Target")))
        {
            assertThrows(IllegalStateException.class, signal::hasPendingRestartJobs);
            when(manager.find(null)).thenReturn(new Job[0]);
            assertFalse(signal.hasPendingRestartJobs());
        }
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

    /** A scoped signal over a mocked job manager whose jobs restart exactly the projects given per job. */
    private static final class Scoped implements AutoCloseable
    {
        final IJobManager manager = mock(IJobManager.class);
        final java.util.Map<Job, java.util.Collection<String>> reach = new java.util.HashMap<>();
        final java.util.Set<String> scope = new java.util.LinkedHashSet<>();
        final RestartJobFailureSignal signal;
        final IJobChangeListener listener;

        Scoped(String... names)
        {
            scope.addAll(java.util.List.of(names));
            signal = new RestartJobFailureSignal(manager, reach::containsKey,
                (job, excluded) -> reach.get(job), () -> scope);
            ArgumentCaptor<IJobChangeListener> captured = ArgumentCaptor.forClass(IJobChangeListener.class);
            verify(manager).addJobChangeListener(captured.capture());
            listener = captured.getValue();
            when(manager.find(null)).thenAnswer(call -> reach.keySet().toArray(new Job[0]));
        }

        /** A sleeping restart job of the given projects; {@code null} names = its projects cannot be read. */
        Job restart(String... names)
        {
            Job job = job(Status.OK_STATUS);
            job.setSystem(true);
            job.schedule(600_000); // Job.getState() is final: a real delayed job is the SLEEPING one.
            reach.put(job, names == null ? null : java.util.List.of(names));
            return job;
        }

        void fail(Job job, String message)
        {
            job.cancel();
            IJobChangeEvent event = mock(IJobChangeEvent.class);
            when(event.getJob()).thenReturn(job);
            when(event.getResult()).thenReturn(new Status(IStatus.ERROR, "test", message));
            listener.done(event);
        }

        @Override
        public void close()
        {
            reach.keySet().forEach(Job::cancel);
        }
    }

    @Test
    public void testARestartJobOutsideTheScopeIsNeitherPendingNorAFailure()
    {
        try (Scoped scoped = new Scoped("Target", "Dependent", "Base"))
        {
            Job unrelated = scoped.restart("Elsewhere", "ElsewhereExtension");
            assertEquals(Job.SLEEPING, unrelated.getState());
            assertFalse("another project's delayed restart does not make this scope pending",
                scoped.signal.hasPendingRestartJobs());
            scoped.fail(unrelated, "unrelated failure");
            assertFalse("another project's failed restart proves nothing about this scope",
                scoped.signal.hasFailed());
            assertNull(scoped.signal.getFailure());
            assertEquals(IStatus.OK, scoped.signal.getSeverity());
        }
    }

    @Test
    public void testARestartJobOfATargetADependentOrABaseCounts()
    {
        for (String member : java.util.List.of("Target", "Dependent", "Base"))
        {
            try (Scoped scoped = new Scoped("Target", "Dependent", "Base"))
            {
                Job related = scoped.restart("Elsewhere", member);
                assertTrue(member, scoped.signal.hasPendingRestartJobs());
                scoped.fail(related, "failed for " + member);
                assertFalse(scoped.signal.hasPendingRestartJobs());
                assertEquals("failed for " + member, scoped.signal.getFailure());
            }
        }
    }

    @Test
    public void testAFailureRecordedBeforeTheScopeGrewCountsOnceItsProjectJoins()
    {
        try (Scoped scoped = new Scoped("Target"))
        {
            Job pending = scoped.restart("NewBase");
            scoped.fail(scoped.restart("Elsewhere"), "unrelated failure");
            scoped.fail(scoped.restart("NewBase"), "the new base failed to restart");
            assertFalse(scoped.signal.hasFailed());
            assertFalse(scoped.signal.hasPendingRestartJobs());
            scoped.scope.add("NewBase"); // CLEAN_BUILD imported the target under another base.
            assertTrue("the scope is asked when the signal is read, not when the job ended",
                scoped.signal.hasFailed());
            assertEquals("the new base failed to restart", scoped.signal.getFailure());
            assertTrue(scoped.signal.hasPendingRestartJobs());
            assertEquals(Job.SLEEPING, pending.getState());
        }
    }

    @Test
    public void testWhatCannotBeReadCountsForAScopedSignal()
    {
        try (Scoped unreadableJob = new Scoped("Target"))
        {
            Job job = unreadableJob.restart((String[])null);
            assertTrue(unreadableJob.signal.hasPendingRestartJobs());
            unreadableJob.fail(job, "unreadable job failed");
            assertEquals("unreadable job failed", unreadableJob.signal.getFailure());
        }
        try (Scoped elsewhere = new Scoped("Target"))
        {
            elsewhere.restart("Elsewhere");
            assertFalse(elsewhere.signal.hasPendingRestartJobs());
            try (RestartJobFailureSignal unreadableScope = new RestartJobFailureSignal(elsewhere.manager,
                elsewhere.reach::containsKey, (job, excluded) -> elsewhere.reach.get(job),
                () -> { throw new IllegalStateException("scope unavailable"); }))
            {
                assertTrue(unreadableScope.hasPendingRestartJobs());
            }
        }
    }

    @Test
    public void testTheReachOfARestartJobIsItsProjectsAndTheirDependents()
    {
        IDtProject base = dtProject("Base"), other = dtProject("Other");
        Job job = job(Status.OK_STATUS);
        assertEquals(java.util.List.of("Base", "Extension", "Other"), java.util.List.copyOf(
            RestartJobFailureSignal.reach(job, any -> java.util.List.of(base, other),
                root -> root == base ? java.util.List.of("Extension") : java.util.List.of(), Set.of())));
        assertNull("unreadable roots",
            RestartJobFailureSignal.reach(job, any -> null, root -> java.util.List.of(), Set.of()));
        assertNull("unreadable dependents",
            RestartJobFailureSignal.reach(job, any -> java.util.List.of(base), root -> null, Set.of()));
    }

    /** I9 at the reach boundary and both callers: unknown names count; readable unrelated roots do not. */
    @Test
    public void anUnnamedRestartRootHasAnUnreadableReachAndCannotBeExcluded()
    {
        for (String name : new String[] {null, "Target", "Elsewhere"})
        {
            IDtProject root = dtProject(name);
            Job restart = restartJobOf(Status.OK_STATUS, new java.util.concurrent.CountDownLatch(0), root);
            java.util.Collection<String> reach = RestartJobFailureSignal.reach(restart,
                any -> List.of(root), any -> List.of(), Set.of());
            if (name == null)
            {
                assertNull("an unnamed root is unreadable, not a set containing null", reach);
            }
            else
            {
                assertEquals(List.of(name), List.copyOf(reach));
            }
            assertEquals(name == null || name.equals("Target"),
                RestartJobFailureSignal.restarts(restart, "Target", List.of(),
                    any -> List.of(root), any -> List.of()));

            IJobManager manager = mock(IJobManager.class);
            when(manager.find(null)).thenReturn(new Job[] {restart});
            try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager,
                job -> job == restart, (job, excluded) -> RestartJobFailureSignal.reach(job,
                    any -> List.of(root), any -> List.of(), excluded), () -> List.of("Target")))
            {
                restart.schedule(600_000);
                boolean relevant = name == null || name.equals("Target");
                assertEquals("pending root " + name, relevant, signal.hasPendingRestartJobs());
                restart.cancel();
                listenerOf(manager).done(event(restart, new Status(IStatus.ERROR, "test", "failed")));
                assertEquals("failed root " + name, relevant, signal.hasFailed());
            }
            finally
            {
                restart.cancel();
            }
        }
    }

    private static IJobChangeEvent event(Job job, IStatus result)
    {
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getJob()).thenReturn(job);
        when(event.getResult()).thenReturn(result);
        return event;
    }

    private static IJobChangeListener listenerOf(IJobManager manager)
    {
        ArgumentCaptor<IJobChangeListener> captured = ArgumentCaptor.forClass(IJobChangeListener.class);
        verify(manager).addJobChangeListener(captured.capture());
        return captured.getValue();
    }

    @Test
    public void testAJobThatLeftTheQueueIsPendingUntilItsEndIsNotified()
    {
        // The job manager takes a job out of its queue before it notifies its end: in between the queue is empty
        // and the failure is not on record. "No pending job and no failure" must not be readable then.
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(new Job[0]);
        Job job = job(Status.OK_STATUS);
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, job::equals))
        {
            IJobChangeListener listener = listenerOf(manager);
            assertFalse(signal.hasPendingRestartJobs());
            listener.scheduled(event(job, null));
            listener.aboutToRun(event(job, null));
            listener.running(event(job, null));
            assertTrue("gone from the queue, its end not notified yet", signal.hasPendingRestartJobs());
            assertFalse(signal.hasFailed());
            listener.done(event(job, new Status(IStatus.ERROR, "test", "failed before STOPPED")));
            assertFalse(signal.hasPendingRestartJobs());
            assertTrue("no longer pending only with its outcome on record", signal.hasFailed());
            assertEquals("failed before STOPPED", signal.getFailure());
        }
    }

    @Test
    public void testEveryNotificationBeforeTheEndTracksTheJob()
    {
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(new Job[0]);
        Job restart = job(Status.OK_STATUS), other = job(Status.OK_STATUS);
        try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, restart::equals))
        {
            IJobChangeListener listener = listenerOf(manager);
            java.util.List<java.util.function.Consumer<IJobChangeEvent>> notifications = java.util.List.of(
                listener::scheduled, listener::awake, listener::sleeping, listener::aboutToRun, listener::running);
            for (java.util.function.Consumer<IJobChangeEvent> notification : notifications)
            {
                notification.accept(event(other, null));
                assertFalse("another job is not tracked", signal.hasPendingRestartJobs());
                notification.accept(event(restart, null));
                assertTrue(signal.hasPendingRestartJobs());
                listener.done(event(restart, Status.OK_STATUS));
                assertFalse(signal.hasPendingRestartJobs());
                assertFalse(signal.hasFailed());
            }
        }
    }

    @Test
    public void testAJobInTheQueueWhenTheSignalOpensIsPendingUntilItsEndIsNotified() throws Exception
    {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Job running = new Job("marker")
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                entered.countDown();
                try
                {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return Status.OK_STATUS;
            }
        };
        running.setSystem(true);
        running.schedule();
        try
        {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            IJobManager manager = mock(IJobManager.class);
            // In the queue when the signal opens, gone from it at every later look.
            when(manager.find(null)).thenReturn(new Job[] {running}, new Job[0]);
            try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, running::equals))
            {
                assertTrue("nothing was notified about it, yet its end is still to come",
                    signal.hasPendingRestartJobs());
                listenerOf(manager).done(event(running, new Status(IStatus.CANCEL, "test", "cancelled")));
                assertFalse(signal.hasPendingRestartJobs());
                assertEquals(IStatus.CANCEL, signal.getSeverity());
            }
        }
        finally
        {
            release.countDown();
            running.join();
        }
    }

    @Test
    public void testAJobThatEndedWhileTheSignalWasOpeningIsNotTracked() throws Exception
    {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Job job = new Job("marker")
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
                return Status.OK_STATUS;
            }
        };
        job.setSystem(true);
        job.schedule();
        try
        {
            IJobManager manager = mock(IJobManager.class);
            java.util.concurrent.atomic.AtomicReference<IJobChangeListener> listener =
                new java.util.concurrent.atomic.AtomicReference<>();
            doAnswer(call -> {
                listener.set(call.getArgument(0));
                return null;
            }).when(manager).addJobChangeListener(any());
            java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
            when(manager.find(null)).thenAnswer(call -> {
                if (first.getAndSet(false))
                {
                    // The queue is read with the job in it; its end is notified before the reading is used.
                    listener.get().done(event(job, new Status(IStatus.ERROR, "test", "ended while opening")));
                    return new Job[] {job};
                }
                return new Job[0];
            });
            try (RestartJobFailureSignal signal = new RestartJobFailureSignal(manager, job::equals))
            {
                assertFalse("its end was notified: it is finished, not pending for ever",
                    signal.hasPendingRestartJobs());
                assertEquals("ended while opening", signal.getFailure());
            }
        }
        finally
        {
            release.countDown();
            job.join();
        }
    }

    @Test
    public void testATrackedJobOutsideTheScopeIsNotPending()
    {
        try (Scoped scoped = new Scoped("Target"))
        {
            Job elsewhere = job(Status.OK_STATUS), ours = job(Status.OK_STATUS);
            // Neither is in the queue (never scheduled): only the notifications say they have not ended.
            scoped.reach.put(elsewhere, java.util.List.of("Elsewhere"));
            scoped.listener.scheduled(event(elsewhere, null));
            assertFalse(scoped.signal.hasPendingRestartJobs());
            scoped.reach.put(ours, java.util.List.of("Base", "Target"));
            scoped.listener.running(event(ours, null));
            assertTrue(scoped.signal.hasPendingRestartJobs());
            scoped.listener.done(event(ours, Status.OK_STATUS));
            assertFalse(scoped.signal.hasPendingRestartJobs());
            assertFalse(scoped.signal.hasFailed());
        }
    }
    @Test public void doneRetiresAJobEvenIfItsProjectFilterChangedWhileRunning()
    {
        var included = new java.util.concurrent.atomic.AtomicBoolean(true);
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(new Job[0]);
        Job job = job(Status.OK_STATUS);
        try (var signal = new RestartJobFailureSignal(manager, candidate -> included.get()))
        {
            var listener = listenerOf(manager);
            listener.scheduled(event(job, null));
            included.set(false);
            listener.done(event(job, Status.OK_STATUS));
            included.set(true);
            assertFalse(signal.hasPendingRestartJobs());
        }
    }

    @Test public void aForeignCompletionCountsAfterItsProjectJoinsEvenWhenItSucceeded()
    {
        try (Scoped scoped = new Scoped())
        {
            scoped.signal.beginClean("Target", null, null, (project, reason) -> fail());
            Job other = scoped.restart("Other");
            scoped.listener.done(event(other, Status.OK_STATUS));
            assertFalse(scoped.signal.hasForeignCompletion());
            scoped.scope.add("Other");
            assertTrue(scoped.signal.hasForeignCompletion());
        }
    }

    @Test public void everyStampedEpochReceivesTheSharedJobsLifecycleAndCompletion()
    {
        var manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(new Job[0]);
        var first = dtProject("First");
        var second = dtProject("Second");
        var queue = new HashMap<>(Map.of(first, "UserStartedProjectCleanup", second, "UserStartedProjectCleanup"));
        Object lock = new Object();
        try (var signal = new RestartJobFailureSignal(manager, RestartJobFailureSignal::isRestartJob))
        {
            var firstEpoch = signal.beginClean("First", lock, queue, queue::put);
            var secondEpoch = signal.beginClean("Second", lock, queue, queue::put);
            synchronized (lock)
            {
                assertTrue(firstEpoch.claimRequest(first));
                assertTrue(secondEpoch.claimRequest(second));
            }
            firstEpoch.endBuild();
            secondEpoch.endBuild();
            var job = new ProjectRestartJob(queue, null);
            for (var project : List.of(first, second))
            {
                signal.lifecycleEvent(project.getName(), job, ServiceState.STOPPED);
                signal.lifecycleEvent(project.getName(), job, ServiceState.STARTED);
            }
            listenerOf(manager).done(event(job, Status.CANCEL_STATUS));
            assertTrue(firstEpoch.confirmed("First"));
            assertTrue(secondEpoch.confirmed("Second"));
            assertFalse(signal.hasForeignCompletion());
        }
    }

    @Test public void aCoalescedForeignRootStillCountsIfItsDependentsJoinTheCleanScope()
    {
        IJobManager manager = mock(IJobManager.class);
        when(manager.find(null)).thenReturn(new Job[0]);
        var target = dtProject("Target");
        var other = dtProject("Other");
        var scope = new HashSet<>(Set.of("Target"));
        var queue = new HashMap<>(Map.of(target, "UserStartedProjectCleanup"));
        try (var signal = new RestartJobFailureSignal(manager, RestartJobFailureSignal::isRestartJob,
            (job, excluded) -> RestartJobFailureSignal.reach(job, RestartJobFailureSignal::restartJobRoots,
                root -> root == other ? List.of("Extension") : List.of(), excluded), () -> scope))
        {
            Object lock = new Object();
            var epoch = signal.beginClean("Target", lock, queue, queue::put);
            synchronized (lock) { assertTrue(epoch.claimRequest(null)); }
            epoch.endBuild();
            queue.put(other, "UserStartedProjectCleanup");
            var job = new ProjectRestartJob(queue, null);
            listenerOf(manager).done(event(job, Status.OK_STATUS));
            assertTrue(epoch.confirmed("Target"));
            assertFalse("the second request is outside the current scope", signal.hasForeignCompletion());
            scope.add("Extension");
            assertTrue("the other root reached a newly discovered dependent", signal.hasForeignCompletion());
        }
    }

    @Test public void unrelatedCompletionsCannotExhaustTheScopeHistory()
    {
        try (Scoped scoped = new Scoped("Target"))
        {
            scoped.signal.beginClean("Target", null, null, (project, reason) -> fail());
            Job other = scoped.restart("Other");
            var first = event(other, new Status(IStatus.ERROR, "test", "first"));
            scoped.listener.done(first);
            var later = event(other, Status.CANCEL_STATUS);
            for (int i = 0; i < 300; i++)
            {
                scoped.listener.done(later);
            }
            assertFalse(scoped.signal.hasFailed());
            assertFalse(scoped.signal.hasForeignCompletion());
            scoped.scope.add("Other");
            assertTrue(scoped.signal.hasForeignCompletion());
            assertEquals("first", scoped.signal.getFailure());
        }
    }

    @Test public void aLifecycleEventWithNoSourceCannotBeCreditedToTheOpenClean()
    {
        try (Scoped scoped = new Scoped())
        {
            scoped.signal.beginClean("Target", null, null, (project, reason) -> fail());
            scoped.signal.lifecycleEvent("Target", null, com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            assertTrue(scoped.signal.hasForeignCompletion());
        }
    }

}
