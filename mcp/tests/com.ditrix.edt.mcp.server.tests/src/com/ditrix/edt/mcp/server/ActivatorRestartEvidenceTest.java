// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import static com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context;
import static com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.evidence;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;

import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;
import com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.Orchestrator;

/** Listener ownership regressions without constructing a UI plugin or starting EDT. */
public class ActivatorRestartEvidenceTest
{
    @Test
    public void stopBetweenRegistrationAndPublicationRemovesTheListener() throws Exception
    {
        stopBetweenRegistrationAndPublication(0);
    }

    @Test
    public void lateFactoryRemovalFailureRemainsOwnedAfterStop() throws Exception
    {
        stopBetweenRegistrationAndPublication(1);
    }

    private void stopBetweenRegistrationAndPublication(int removalFailures) throws Exception
    {
        var orchestrator = new Orchestrator();
        orchestrator.removeFailures.set(removalFailures);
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
            orchestrator.assertRemovedOnce();
            assertEquals(removalFailures + 1, orchestrator.removeAttempts.get());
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
        var orchestrator = new Orchestrator();
        try (var owner = new Activator.RestartEvidenceOwner())
        {
            owner.start(() -> new ProjectRestartEvidence(orchestrator));
        }
        orchestrator.assertRemovedOnce();
    }

    @Test
    public void servicePublishedAfterStartupIsRegisteredAndRemovedAtStop() throws Exception
    {
        var registry = new Registry();
        var orchestrator = new Orchestrator();
        try (var owner = registry.owner)
        {
            assertNotNull(owner.current());
            assertNull(evidence(owner.current(), "Base")); //$NON-NLS-1$
            var reference = registry.publish(orchestrator);
            assertNotNull(owner.current());
            orchestrator.listener();
            owner.close();
            assertNull(owner.current());
            orchestrator.assertRemovedOnce();
            registry.assertReleased(reference);
            assertEquals(1, registry.removedListeners.get());
        }
    }

    @Test
    public void serviceReplacementDetachesOldListenerAndRegistersNewListener() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            oldService.listener();
            registry.remove(oldReference);
            assertNotNull(owner.current());
            oldService.assertRemovedOnce();
            registry.assertReleased(oldReference);
            var newReference = registry.publish(newService);
            assertNotNull(owner.current());
            newService.listener();
            owner.close();
            newService.assertRemovedOnce();
            registry.assertReleased(newReference);
        }
    }

    @Test
    public void removingOldServiceAfterReplacementKeepsSharedJournal() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            var newReference = registry.publish(newService);
            var replacement = owner.current();
            registry.remove(oldReference);
            assertSame(replacement, owner.current());
            registry.remove(newReference);
            assertSame(replacement, owner.current());
        }
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
    }

    @Test
    public void removingNewestServiceKeepsSharedJournal() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            registry.publish(oldService);
            var original = owner.current();
            var newReference = registry.publish(newService);
            registry.remove(newReference);
            assertSame(original, owner.current());
        }
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
    }

    @Test
    public void replacementAndRemovingOldServicePreserveRecordedEvents() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            var journal = owner.current();
            var newReference = registry.publish(newService);
            assertNotNull(evidence(owner.current(), "Base")); //$NON-NLS-1$
            assertSame(journal, owner.current());
            registry.remove(oldReference);
            assertNotNull(evidence(owner.current(), "Base")); //$NON-NLS-1$
            newService.listener().contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
            assertNotNull(evidence(journal, "Ext")); //$NON-NLS-1$
            registry.remove(newReference);
            assertNotNull(evidence(owner.current(), "Base")); //$NON-NLS-1$
            registry.assertReleased(oldReference);
            registry.assertReleased(newReference);
        }
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
    }

    @Test
    public void serviceGapAndReplacementPreserveRecordedEvents() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            var reference = registry.publish(oldService);
            oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            var journal = owner.current();
            registry.remove(reference);
            assertSame(journal, owner.current());
            assertNotNull(evidence(journal, "Base")); //$NON-NLS-1$
            registry.publish(newService);
            assertSame(journal, owner.current());
            assertNotNull(evidence(journal, "Base")); //$NON-NLS-1$
        }
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
    }

    @Test
    public void stopWithOverlappingServicesRemovesAllListenersAndClearsEvidence() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        try (var owner = registry.owner)
        {
            var oldReference = registry.publish(oldService);
            var newReference = registry.publish(newService);
            var journal = owner.current();
            oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
            newService.listener().contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
            owner.close();
            assertNull(owner.current());
            assertNull(evidence(journal, "Base")); //$NON-NLS-1$
            assertNull(evidence(journal, "Ext")); //$NON-NLS-1$
            registry.assertReleased(oldReference);
            registry.assertReleased(newReference);
        }
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
    }

    @Test
    public void replacementRemovalFailureIsRetriedAtOwnerStop() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var replacement = new Orchestrator();
        try (var owner = registry.owner)
        {
            var reference = registry.publish(oldService);
            registry.publish(replacement);
            oldService.removeFailures.set(1);
            registry.remove(reference);
            registry.assertReleased(reference);
            owner.close();
            oldService.assertRemovedOnce();
            replacement.assertRemovedOnce();
        }
    }

    @Test
    public void repeatedOwnerStopRetriesPendingJournalRemoval() throws Exception
    {
        var registry = new Registry();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        service.removeFailures.set(2);
        registry.owner.close();
        assertNull(registry.owner.current());
        registry.assertReleased(reference);
        assertEquals(2, service.removeAttempts.get());
        registry.owner.close();
        service.assertRemovedOnce();
        assertEquals(3, service.removeAttempts.get());
    }

    @Test
    public void failedAddAndRollbackDuringTrackingAreRetriedAtStop() throws Exception
    {
        var registry = new Registry();
        var broken = new Orchestrator(() -> { throw new IllegalStateException(); });
        broken.removeFailures.set(1);
        var reference = registry.publish(broken);
        registry.owner.close();
        broken.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void failedServiceLookupDoesNotPreventTrackingTheNextService() throws Exception
    {
        var registry = new Registry();
        registry.lookupFailures.set(1);
        registry.publish(new Orchestrator());
        var service = new Orchestrator();
        var reference = registry.publish(service);
        registry.owner.close();
        service.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void failedServiceReleaseDoesNotAbortOtherCleanupAndCanBeRetried() throws Exception
    {
        var registry = new Registry();
        var oldService = new Orchestrator();
        var replacement = new Orchestrator();
        var oldReference = registry.publish(oldService);
        var newReference = registry.publish(replacement);
        registry.releaseFailures.put(oldReference, new AtomicInteger(3));
        registry.remove(oldReference);
        registry.owner.close();
        replacement.assertRemovedOnce();
        registry.assertReleased(newReference);
        registry.owner.close();
        registry.owner.close();
        registry.assertReleased(oldReference);
        oldService.assertRemovedOnce();
    }

    @Test
    public void ownerStopVisitsAllServicesWhenListenerAndReleaseBothFail() throws Exception
    {
        var registry = new Registry();
        var broken = new Orchestrator();
        var healthy = new Orchestrator();
        var brokenReference = registry.publish(broken);
        var healthyReference = registry.publish(healthy);
        broken.removeFailures.set(3);
        registry.releaseFailures.put(brokenReference, new AtomicInteger(2));
        registry.owner.close();
        assertNull(registry.owner.current());
        healthy.assertRemovedOnce();
        registry.assertReleased(healthyReference);
        registry.owner.close();
        broken.assertRemovedOnce();
        registry.assertReleased(brokenReference);
    }

    @Test
    public void stopDuringLateServiceRegistrationRemovesListenerAndReleasesService() throws Exception
    {
        stopDuringLateServiceRegistration(0);
    }

    @Test
    public void lateServiceRemovalFailuresRemainOwnedForRepeatedStop() throws Exception
    {
        stopDuringLateServiceRegistration(3);
    }

    private void stopDuringLateServiceRegistration(int removalFailures) throws Exception
    {
        var registry = new Registry();
        var registered = new CountDownLatch(1);
        var publish = new CountDownLatch(1);
        var orchestrator = new Orchestrator(() -> {
            registered.countDown();
            try
            {
                assertTrue(publish.await(5, TimeUnit.SECONDS));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });
        orchestrator.removeFailures.set(removalFailures);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var registration = executor.submit(() -> registry.publish(orchestrator));
            assertTrue(registered.await(5, TimeUnit.SECONDS));
            registry.owner.close();
            publish.countDown();
            var reference = registration.get(5, TimeUnit.SECONDS);
            assertNull(registry.owner.current());
            registry.owner.close();
            orchestrator.assertRemovedOnce();
            assertEquals(removalFailures + 1, orchestrator.removeAttempts.get());
            registry.assertReleased(reference);
        }
        finally
        {
            publish.countDown();
            registry.owner.close();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler)
    {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
            (instance, method, args) -> {
                if (method.getDeclaringClass() == Object.class)
                {
                    return switch (method.getName())
                    {
                        case "equals" -> instance == args[0]; //$NON-NLS-1$
                        case "hashCode" -> System.identityHashCode(instance); //$NON-NLS-1$
                        case "toString" -> type.getSimpleName(); //$NON-NLS-1$
                        default -> throw new AssertionError(method);
                    };
                }
                return handler.invoke(instance, method, args);
            }));
    }

    /** The real ServiceTracker observes synthetic registry events; no OSGi host or EDT is started. */
    private static final class Registry
    {
        private final Map<ServiceReference<?>, IServicesOrchestrator> services = new ConcurrentHashMap<>();
        private final Map<ServiceReference<?>, AtomicInteger> releases = new ConcurrentHashMap<>();
        final Map<ServiceReference<?>, AtomicInteger> releaseFailures = new ConcurrentHashMap<>();
        final AtomicInteger lookupFailures = new AtomicInteger();
        final AtomicInteger removedListeners = new AtomicInteger();
        final BundleContext context = proxy(BundleContext.class, this::invoke);
        final Activator.RestartEvidenceOwner owner = new Activator.RestartEvidenceOwner();
        private ServiceListener listener;

        Registry() throws Exception
        {
            owner.start(context);
            assertNotNull(listener);
        }

        private Object invoke(Object instance, Method method, Object[] args) throws Exception
        {
            return switch (method.getName())
            {
                case "createFilter" -> FrameworkUtil.createFilter((String)args[0]); //$NON-NLS-1$
                case "addServiceListener" -> { //$NON-NLS-1$
                    assertNull(listener);
                    listener = (ServiceListener)args[0];
                    yield null;
                }
                case "removeServiceListener" -> { //$NON-NLS-1$
                    assertSame(listener, args[0]);
                    removedListeners.incrementAndGet();
                    yield null;
                }
                case "getServiceReferences" -> null; //$NON-NLS-1$
                case "getService" -> { //$NON-NLS-1$
                    if (lookupFailures.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
                    {
                        throw new IllegalStateException("service lookup failed"); //$NON-NLS-1$
                    }
                    yield services.get(args[0]);
                }
                case "ungetService" -> { //$NON-NLS-1$
                    var remaining = releaseFailures.get(args[0]);
                    if (remaining != null && remaining.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
                    {
                        throw new IllegalStateException("service release failed"); //$NON-NLS-1$
                    }
                    releases.computeIfAbsent((ServiceReference<?>)args[0], key -> new AtomicInteger())
                        .incrementAndGet();
                    yield true;
                }
                default -> throw new AssertionError(method);
            };
        }

        @SuppressWarnings("unchecked") //$NON-NLS-1$
        ServiceReference<IServicesOrchestrator> publish(IServicesOrchestrator service)
        {
            var reference = (ServiceReference<IServicesOrchestrator>)proxy(ServiceReference.class,
                (instance, method, args) -> { throw new AssertionError(method); });
            services.put(reference, service);
            listener.serviceChanged(new ServiceEvent(ServiceEvent.REGISTERED, reference));
            return reference;
        }

        void remove(ServiceReference<IServicesOrchestrator> reference)
        {
            listener.serviceChanged(new ServiceEvent(ServiceEvent.UNREGISTERING, reference));
        }

        void assertReleased(ServiceReference<IServicesOrchestrator> reference)
        {
            assertNotNull(releases.get(reference));
            assertEquals(1, releases.get(reference).get());
        }
    }
}
