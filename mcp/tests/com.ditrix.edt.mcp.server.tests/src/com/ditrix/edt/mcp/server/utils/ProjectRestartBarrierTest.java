// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;

/** The restart watch of one project: EDT's restart queue, its restart jobs and the lifecycle of the context. */
public class ProjectRestartBarrierTest
{
    private static final String NAME = "Ext"; //$NON-NLS-1$

    /** A job manager with no jobs at all, and the listener the signal registered with it. */
    private static final class Jobs
    {
        final IJobManager manager = mock(IJobManager.class);
        final AtomicInteger asked = new AtomicInteger();
        volatile Runnable whenAsked = () -> { };
        volatile Job[] found = new Job[0];

        Jobs()
        {
            when(manager.find(null)).thenAnswer(call -> {
                asked.incrementAndGet();
                whenAsked.run();
                return found;
            });
        }

        RestartJobFailureSignal signal()
        {
            return new RestartJobFailureSignal(manager, job -> true);
        }

        IJobChangeListener listener()
        {
            ArgumentCaptor<IJobChangeListener> listener = ArgumentCaptor.forClass(IJobChangeListener.class);
            verify(manager).addJobChangeListener(listener.capture());
            return listener.getValue();
        }
    }

    /** The lifecycle events of EDT, delivered to whatever listener was registered. */
    private static final class Lifecycle
    {
        final IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        volatile IServiceContextLifecycleListener listener;

        Lifecycle()
        {
            doAnswer(call -> {
                listener = call.getArgument(0);
                return null;
            }).when(services).addListener(any());
        }

        void fire(String name, ServiceState state)
        {
            IDtProject project = mock(IDtProject.class);
            when(project.getName()).thenReturn(name);
            listener.contextStateChanged(new ProjectContext(project), state);
        }
    }

    @Test
    public void aRequestInEdtsQueueIsPendingWithNoRestartJobInSight()
    {
        // EDT's watchdog turns a queued request into a ProjectRestartJob only after two seconds without a new
        // one (and not while restarts are blocked): until then there is no job to see.
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        AtomicBoolean queued = new AtomicBoolean(true);
        try (ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), queued::get))
        {
            assertTrue(barrier.restartPending());
            assertFalse("a request that stays queued is never quiet, however long", barrier.awaitQuiet(150, 30));
            queued.set(false);
            assertFalse(barrier.restartPending());
            assertTrue(barrier.awaitQuiet(5_000, 30));
        }
    }

    @Test
    public void theQueueIsAskedBeforeTheJobManagerSoTheHandOverIsNotMissed()
    {
        // The watchdog creates the job and empties the queue in one step. Asked in the wrong order - jobs first
        // (none yet), queue second (empty already) - a restart that is about to run would read as "nothing".
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        AtomicBoolean queued = new AtomicBoolean(true);
        // the hand-over happens exactly when the job manager is asked while the request is still queued: the
        // job the watchdog made has, in this test, already ended by the time anyone could look at it
        try (ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), queued::get))
        {
            // The signal reads the job queue once when it is opened; the hand-over is a later look.
            jobs.asked.set(0);
            jobs.whenAsked = () -> queued.set(false);
            assertTrue(barrier.restartPending());
            assertEquals("a queued request needs no look at the jobs", 0, jobs.asked.get());
            assertTrue("and is still there", queued.get());
        }
    }

    @Test
    public void whatCannotBeAskedCountsAsPending()
    {
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        try (ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), () -> {
                throw new IllegalStateException("bootstrap gone"); //$NON-NLS-1$
            }))
        {
            assertTrue(barrier.restartPending());
            assertFalse(barrier.awaitQuiet(100, 20));
        }
    }

    @Test
    public void aWaiterThatCannotBeMadeLeavesNoJobListenerBehind()
    {
        // the failure signal listens to the whole job manager from the moment it exists; a waiter that raises
        // after that (the activator is gone while EDT shuts down) must not leave it registered
        Jobs jobs = new Jobs();
        IllegalStateException broken = new IllegalStateException("no orchestrator"); //$NON-NLS-1$
        try
        {
            ProjectRestartBarrier.assemble(jobs::signal, () -> {
                throw broken;
            }, () -> false);
            fail("the failure of the waiter must reach the caller"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertSame(broken, e);
        }
        // captured first: a verification must not be started inside the arguments of another one
        IJobChangeListener registered = jobs.listener();
        verify(jobs.manager, times(1)).removeJobChangeListener(registered);

        // a waiter EDT cannot provide: no barrier, and no listener either
        Jobs unavailable = new Jobs();
        assertNull(ProjectRestartBarrier.assemble(unavailable::signal, () -> null, () -> false));
        IJobChangeListener alsoRegistered = unavailable.listener();
        verify(unavailable.manager, times(1)).removeJobChangeListener(alsoRegistered);

        // a signal that cannot be made: nothing was registered, nothing to undo, the waiter is not asked for
        AtomicBoolean waiterAsked = new AtomicBoolean();
        try
        {
            ProjectRestartBarrier.assemble(() -> {
                throw new IllegalStateException("no job manager"); //$NON-NLS-1$
            }, () -> {
                waiterAsked.set(true);
                return null;
            }, () -> false);
            fail();
        }
        catch (IllegalStateException e)
        {
            assertFalse(waiterAsked.get());
        }
    }

    @Test
    public void closingRemovesBothListenersOnce()
    {
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), () -> false);
        verify(lifecycle.services, never()).removeListener(any());
        barrier.close();
        barrier.close();
        verify(lifecycle.services, times(1)).removeListener(lifecycle.listener);
        IJobChangeListener registered = jobs.listener();
        verify(jobs.manager, times(1)).removeJobChangeListener(registered);
    }

    @Test
    public void theLifecycleOfTheProjectIsCountedForAsLongAsTheBarrierLives()
    {
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        try (ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), () -> false))
        {
            assertEquals(0L, barrier.lifecycleEvents());
            lifecycle.fire("Other", ServiceState.STOPPED); //$NON-NLS-1$
            assertEquals("another project's lifecycle is not this one's", 0L, barrier.lifecycleEvents());
            lifecycle.fire(NAME, ServiceState.STOPPED);
            lifecycle.fire(NAME, ServiceState.STARTED);
            assertTrue(barrier.awaitRestart(5_000));
            assertEquals(2L, barrier.lifecycleEvents());
            // the first restart is over and the watch goes on: a second restart is still seen
            verify(lifecycle.services, never()).removeListener(any());
            lifecycle.fire(NAME, ServiceState.STOPPED);
            assertEquals(3L, barrier.lifecycleEvents());
            assertFalse(barrier.hasFailed());
            assertNull(barrier.failure());
        }
    }

    @Test
    public void aRestartThatDoesNotComeInTimeIsNotWaitedForLonger()
    {
        Jobs jobs = new Jobs();
        Lifecycle lifecycle = new Lifecycle();
        try (ProjectRestartBarrier barrier = ProjectRestartBarrier.assemble(jobs::signal,
            () -> new ProjectRestartWaiter(lifecycle.services, NAME), () -> false))
        {
            long start = System.nanoTime();
            assertFalse(barrier.awaitRestart(0));
            assertFalse(barrier.awaitRestart(-5));
            assertFalse(barrier.awaitRestart(60));
            assertTrue((System.nanoTime() - start) / 1_000_000L < 2_000);
        }
    }
}
