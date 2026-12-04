// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;

import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;

/** Listener ownership regressions without constructing a UI plugin or starting EDT. */
public class ActivatorRestartEvidenceTest
{
    @Test
    public void stopBetweenRegistrationAndPublicationRemovesTheListener() throws Exception
    {
        var orchestrator = mock(IServicesOrchestrator.class);
        var owner = new Activator.RestartEvidenceOwner();
        var registered = new CountDownLatch(1);
        var publish = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var start = executor.submit(() -> owner.start(() -> {
                var journal = new ProjectRestartEvidence(orchestrator);
                registered.countDown();
                try
                {
                    assertTrue(publish.await(5, TimeUnit.SECONDS));
                }
                catch (InterruptedException e)
                {
                    journal.close();
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                catch (AssertionError e)
                {
                    journal.close();
                    throw e;
                }
                return journal;
            }));
            assertTrue(registered.await(5, TimeUnit.SECONDS));
            owner.close();
            publish.countDown();
            start.get(5, TimeUnit.SECONDS);
            owner.close();
            var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
            verify(orchestrator).addListener(listener.capture());
            verify(orchestrator, times(1)).removeListener(listener.getValue());
        }
        finally
        {
            publish.countDown();
            owner.close();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void stopAfterPublicationRemovesTheListenerOnce()
    {
        var orchestrator = mock(IServicesOrchestrator.class);
        try (var owner = new Activator.RestartEvidenceOwner())
        {
            owner.start(() -> new ProjectRestartEvidence(orchestrator));
        }
        var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(orchestrator).addListener(listener.capture());
        verify(orchestrator, times(1)).removeListener(listener.getValue());
    }

    @Test
    public void servicePublishedAfterStartupIsRegisteredAndRemovedAtStop() throws Exception
    {
        var registry = new Registry();
        var orchestrator = mock(IServicesOrchestrator.class);
        try (var owner = registry.owner)
        {
            assertNull(owner.current());
            var reference = registry.publish(orchestrator);
            assertNotNull(owner.current());
            var listener = registeredListener(orchestrator);
            owner.close();
            assertNull(owner.current());
            verify(orchestrator, times(1)).removeListener(listener);
            verify(registry.context, times(1)).ungetService(reference);
            verify(registry.context).removeServiceListener(registry.listener);
        }
    }

    @Test
    public void serviceReplacementDetachesOldListenerAndRegistersNewListener() throws Exception
    {
        var registry = new Registry();
        var oldService = mock(IServicesOrchestrator.class);
        var newService = mock(IServicesOrchestrator.class);
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            var oldListener = registeredListener(oldService);
            registry.remove(oldReference);
            assertNull(owner.current());
            verify(oldService, times(1)).removeListener(oldListener);
            verify(registry.context, times(1)).ungetService(oldReference);
            var newReference = registry.publish(newService);
            assertNotNull(owner.current());
            var newListener = registeredListener(newService);
            owner.close();
            verify(newService, times(1)).removeListener(newListener);
            verify(registry.context, times(1)).ungetService(newReference);
        }
    }

    @Test
    public void removingOldServiceAfterReplacementKeepsNewJournal() throws Exception
    {
        var registry = new Registry();
        var oldService = mock(IServicesOrchestrator.class);
        var newService = mock(IServicesOrchestrator.class);
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            var newReference = registry.publish(newService);
            var replacement = owner.current();
            registry.remove(oldReference);
            assertSame(replacement, owner.current());
            registry.remove(newReference);
            assertNull(owner.current());
        }
        var oldListener = registeredListener(oldService);
        var newListener = registeredListener(newService);
        verify(oldService, times(1)).removeListener(oldListener);
        verify(newService, times(1)).removeListener(newListener);
    }

    @Test
    public void removingNewestServiceFallsBackToStillRegisteredJournal() throws Exception
    {
        var registry = new Registry();
        var oldService = mock(IServicesOrchestrator.class);
        var newService = mock(IServicesOrchestrator.class);
        try (var owner = registry.owner)
        {
            registry.publish(oldService);
            var original = owner.current();
            var newReference = registry.publish(newService);
            registry.remove(newReference);
            assertSame(original, owner.current());
        }
        var oldListener = registeredListener(oldService);
        var newListener = registeredListener(newService);
        verify(oldService, times(1)).removeListener(oldListener);
        verify(newService, times(1)).removeListener(newListener);
    }

    @Test
    public void stopDuringLateServiceRegistrationRemovesListenerAndReleasesService() throws Exception
    {
        var registry = new Registry();
        var orchestrator = mock(IServicesOrchestrator.class);
        var registered = new CountDownLatch(1);
        var publish = new CountDownLatch(1);
        var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        doAnswer(invocation -> {
            registered.countDown();
            assertTrue(publish.await(5, TimeUnit.SECONDS));
            return null;
        }).when(orchestrator).addListener(listener.capture());
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var registration = executor.submit(() -> registry.publish(orchestrator));
            assertTrue(registered.await(5, TimeUnit.SECONDS));
            registry.owner.close();
            publish.countDown();
            var reference = registration.get(5, TimeUnit.SECONDS);
            assertNull(registry.owner.current());
            verify(orchestrator, times(1)).removeListener(listener.getValue());
            verify(registry.context, times(1)).ungetService(reference);
        }
        finally
        {
            publish.countDown();
            registry.owner.close();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static IServiceContextLifecycleListener registeredListener(IServicesOrchestrator service)
    {
        var listener = ArgumentCaptor.forClass(IServiceContextLifecycleListener.class);
        verify(service).addListener(listener.capture());
        return listener.getValue();
    }

    /** The real ServiceTracker observes synthetic registry events; no OSGi host or EDT is started. */
    private static final class Registry
    {
        final BundleContext context = mock(BundleContext.class);
        final Activator.RestartEvidenceOwner owner = new Activator.RestartEvidenceOwner();
        final ServiceListener listener;

        Registry() throws Exception
        {
            when(context.createFilter(anyString())).thenAnswer(invocation ->
                FrameworkUtil.createFilter(invocation.getArgument(0)));
            owner.start(context);
            var capture = ArgumentCaptor.forClass(ServiceListener.class);
            verify(context).addServiceListener(capture.capture(), anyString());
            listener = capture.getValue();
        }

        @SuppressWarnings("unchecked") //$NON-NLS-1$
        ServiceReference<IServicesOrchestrator> publish(IServicesOrchestrator service)
        {
            var reference = (ServiceReference<IServicesOrchestrator>)mock(ServiceReference.class);
            when(context.getService(reference)).thenReturn(service);
            listener.serviceChanged(new ServiceEvent(ServiceEvent.REGISTERED, reference));
            return reference;
        }

        void remove(ServiceReference<IServicesOrchestrator> reference)
        {
            listener.serviceChanged(new ServiceEvent(ServiceEvent.UNREGISTERING, reference));
        }
    }
}
