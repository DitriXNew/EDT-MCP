/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;

/** A restart can fail before it stops every member of its scope. */
public class LifecycleWaiterRestartFailureTest
{
    @Test
    public void anInterruptedCallerCannotConfirmAFreshStartedState()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "InterruptedFreshState");
        Thread.currentThread().interrupt();
        try
        {
            assertFalse(waiter.awaitUntil(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), null, () -> {
                throw new AssertionError("must not probe after interruption");
            }));
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
            waiter.cleanup();
        }
    }

    @Test
    public void interruptionWhileReadingFreshStateCannotConfirmCompletion()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "InterruptedFreshProbe");
        try
        {
            assertFalse(waiter.awaitUntil(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), null, () -> {
                Thread.currentThread().interrupt();
                return true;
            }));
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
            waiter.cleanup();
        }
    }

    @Test
    public void testAFailedRestartAbortsTheStoppedPhaseWithoutSpendingTheBudget()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "NeverStopped");
        RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        when(failure.hasFailed()).thenReturn(true);
        try
        {
            long start = System.nanoTime();
            assertFalse(waiter.await(1_200, failure));
            assertTrue("a known failure before STOPPED must abort immediately",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 600);
        }
        finally
        {
            waiter.cleanup();
        }
        ArgumentCaptor<IServiceContextLifecycleListener> listener =
            ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(listener.capture());
        verify(services, times(1)).removeListener(listener.getValue());
    }
    @Test
    public void testFreshStateConfirmsAMissedEventWithoutConsumingTheBudget()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "MissedEvent");
        try
        {
            long start = System.nanoTime();
            assertTrue(waiter.awaitUntil(start + TimeUnit.SECONDS.toNanos(2), null, () -> true));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 500);
        }
        finally
        {
            waiter.cleanup();
        }
        verify(services).removeListener(any());
    }

    @Test
    public void testLateStateConfirmsAMissedEventAndInterruptedWaitKeepsItsFlag()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "LateState");
        java.util.concurrent.atomic.AtomicInteger probes = new java.util.concurrent.atomic.AtomicInteger();
        try
        {
            assertTrue(waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50), null,
                () -> probes.incrementAndGet() >= 2));
            Thread.currentThread().interrupt();
            assertFalse(waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50), null, () -> false));
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
            waiter.cleanup();
        }
        verify(services).removeListener(any());
    }

    @Test
    public void testRestartEvidenceRequiresStoppedThenStartedForTheObservedProject()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "Target");
        ArgumentCaptor<IServiceContextLifecycleListener> capture =
            ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(capture.capture());
        IDtProject target = mock(IDtProject.class), other = mock(IDtProject.class);
        when(target.getName()).thenReturn("Target");
        when(other.getName()).thenReturn("Other");
        IServiceContextLifecycleListener listener = capture.getValue();
        try
        {
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertFalse("an existing STARTED context is not a restart", waiter.restartObserved());
            listener.contextStateChanged(new ProjectContext(other), ServiceState.STOPPED);
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertFalse("another project cannot prove this restart", waiter.restartObserved());
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STOPPED);
            assertFalse(waiter.restartObserved());
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertTrue(waiter.restartObserved());
        }
        finally
        {
            waiter.cleanup();
        }
        verify(services).removeListener(listener);
    }

    @Test
    public void testRearmForgetsARestartSeenBeforeTheOperationBegan()
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "Target");
        ArgumentCaptor<IServiceContextLifecycleListener> capture =
            ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(capture.capture());
        IDtProject target = mock(IDtProject.class);
        when(target.getName()).thenReturn("Target");
        IServiceContextLifecycleListener listener = capture.getValue();
        try
        {
            // The restart of another project's clean stops and starts this one before its own clean.
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STOPPED);
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertTrue(waiter.restartObserved());
            long events = waiter.lifecycleEvents();

            waiter.rearm();
            assertFalse("a restart from before the operation is no evidence for it", waiter.restartObserved());
            assertEquals("the generation counter is not reset", events, waiter.lifecycleEvents());
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertFalse("STARTED needs a STOPPED seen after the rearm", waiter.restartObserved());
            assertFalse("the waits take the new latches",
                waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(20), null));
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STOPPED);
            listener.contextStateChanged(new ProjectContext(target), ServiceState.STARTED);
            assertTrue(waiter.restartObserved());
            assertTrue(waiter.awaitUntil(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(20), null));
        }
        finally
        {
            waiter.cleanup();
        }
    }

    @Test
    public void testAStoppedCallbackFromBeforeRearmCannotStartTheNewRestart() throws Exception
    {
        assertOldCallbackStaysInItsEpoch(ServiceState.STOPPED);
    }

    @Test
    public void testAStartedCallbackFromBeforeRearmCannotFinishTheNewRestart() throws Exception
    {
        assertOldCallbackStaysInItsEpoch(ServiceState.STARTED);
    }

    private static void assertOldCallbackStaysInItsEpoch(ServiceState delayedState) throws Exception
    {
        IServicesOrchestrator services = mock(IServicesOrchestrator.class);
        CountDownLatch capturedEpoch = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean pauseNext = new AtomicBoolean();
        ProjectRestartWaiter waiter = new ProjectRestartWaiter(services, "Target")
        {
            @Override void beforeRecordState(ServiceState state)
            {
                if (state == delayedState && pauseNext.compareAndSet(true, false))
                {
                    capturedEpoch.countDown();
                    try
                    {
                        if (!resume.await(5, TimeUnit.SECONDS))
                        {
                            throw new AssertionError("the test did not release the old callback");
                        }
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
            }
        };
        ArgumentCaptor<IServiceContextLifecycleListener> capture =
            ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(services).addListener(capture.capture());
        IServiceContextLifecycleListener listener = capture.getValue();
        IDtProject target = mock(IDtProject.class);
        when(target.getName()).thenReturn("Target");
        ProjectContext context = new ProjectContext(target);
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        Thread callback = new Thread(() -> {
            try
            {
                listener.contextStateChanged(context, delayedState);
            }
            catch (Throwable e)
            {
                callbackFailure.set(e);
            }
        }, "restart-event-before-rearm");
        try
        {
            if (delayedState == ServiceState.STARTED)
            {
                listener.contextStateChanged(context, ServiceState.STOPPED);
            }
            long events = waiter.lifecycleEvents();
            pauseNext.set(true);
            callback.start();
            assertTrue("the callback must capture the old epoch", capturedEpoch.await(5, TimeUnit.SECONDS));
            assertEquals("recording has not begun", events, waiter.lifecycleEvents());
            waiter.rearm();
            if (delayedState == ServiceState.STARTED)
            {
                // A fresh STOPPED must not pair with the delayed STARTED of the earlier clean.
                listener.contextStateChanged(context, ServiceState.STOPPED);
                events++;
            }
            resume.countDown();
            callback.join(5_000);
            assertFalse("the callback must finish", callback.isAlive());
            assertNull(callbackFailure.get());
            assertEquals("old callbacks still advance the lifetime generation", events + 1, waiter.lifecycleEvents());
            assertFalse("an old STARTED cannot satisfy the new latch", waiter.restartObserved());
            if (delayedState == ServiceState.STOPPED)
            {
                listener.contextStateChanged(context, ServiceState.STARTED);
                assertFalse("an old STOPPED cannot arm the new latch", waiter.restartObserved());
                listener.contextStateChanged(context, ServiceState.STOPPED);
            }
            listener.contextStateChanged(context, ServiceState.STARTED);
            assertTrue("fresh STOPPED then STARTED still confirms the new restart", waiter.restartObserved());
        }
        finally
        {
            resume.countDown();
            callback.join(5_000);
            waiter.cleanup();
        }
        verify(services).removeListener(listener);
    }
}
