// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;

import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.Orchestrator;

/**
 * Every start/stop/add/remove/replace/fail path of the listener owner, driven through the real
 * ServiceTracker over a synthetic registry; no UI plugin, OSGi host or EDT is started.
 */
public class RestartEvidenceSourceTest
{
    // ---- normal lifetime ------------------------------------------------------------------

    @Test
    public void journalIsPublishedOnlyBetweenStartAndClose() throws Exception
    {
        var registry = new Registry();
        assertNull(registry.source.current());
        registry.start();
        var journal = registry.source.current();
        assertNotNull(journal);
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
        registry.source.close();
        assertNull(registry.source.current());
    }

    @Test
    public void servicePublishedAfterStartupIsRegisteredAndRemovedAtStop() throws Exception
    {
        var registry = Registry.started();
        var orchestrator = new Orchestrator();
        var reference = registry.publish(orchestrator);
        orchestrator.listener();
        registry.assertNotReleased(reference);
        registry.source.close();
        orchestrator.assertRemovedOnce();
        registry.assertReleased(reference);
        assertEquals(1, registry.removedListeners.get());
        registry.source.close();
        orchestrator.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void serviceReplacementDetachesOldListenerAndRegistersNewListener() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        var journal = registry.source.current();
        var oldReference = registry.publish(oldService);
        registry.remove(oldReference);
        oldService.assertRemovedOnce();
        registry.assertReleased(oldReference);
        var newReference = registry.publish(newService);
        newService.listener();
        assertSame(journal, registry.source.current());
        registry.source.close();
        newService.assertRemovedOnce();
        registry.assertReleased(newReference);
    }

    @Test
    public void overlapGapAndRemovalOrderKeepOneJournalAndItsEventAges() throws Exception
    {
        var now = new AtomicLong(1_000L);
        var registry = new Registry(new ProjectRestartEvidence(now::get));
        registry.start();
        var journal = registry.source.current();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        var oldReference = registry.publish(oldService);
        oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        now.addAndGet(7L);
        var newReference = registry.publish(newService);
        registry.remove(oldReference);
        assertSame(journal, registry.source.current());
        assertTrue(journal.evidence("Base").contains("STARTED 7 ms ago")); //$NON-NLS-1$ //$NON-NLS-2$
        newService.listener().contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
        registry.remove(newReference);
        // Gap: no service at all, the events and their original ages remain.
        assertSame(journal, registry.source.current());
        assertNotNull(journal.evidence("Ext")); //$NON-NLS-1$
        var third = new Orchestrator();
        registry.publish(third);
        now.set(16_001L);
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
        assertNotNull(journal.evidence("Ext")); //$NON-NLS-1$
        registry.source.close();
        assertNull(journal.evidence("Ext")); //$NON-NLS-1$
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
        third.assertRemovedOnce();
    }

    @Test
    public void removingTheNewestOfTwoServicesKeepsTheOlderListenerRecording() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        registry.publish(oldService);
        var newReference = registry.publish(newService);
        registry.remove(newReference);
        newService.assertRemovedOnce();
        oldService.assertNotRemoved();
        oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNotNull(registry.source.current().evidence("Base")); //$NON-NLS-1$
        registry.source.close();
        oldService.assertRemovedOnce();
    }

    @Test
    public void stopWithOverlappingServicesRemovesAllListenersAndClearsEvidence() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var newService = new Orchestrator();
        var oldReference = registry.publish(oldService);
        var newReference = registry.publish(newService);
        var journal = registry.source.current();
        oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        newService.listener().contextStateChanged(context("Ext"), ServiceState.STOPPED); //$NON-NLS-1$
        registry.source.close();
        assertNull(registry.source.current());
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
        assertNull(journal.evidence("Ext")); //$NON-NLS-1$
        registry.assertReleased(oldReference);
        registry.assertReleased(newReference);
        oldService.assertRemovedOnce();
        newService.assertRemovedOnce();
        // A callback already in flight cannot repopulate the closed journal.
        oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNull(journal.evidence("Base")); //$NON-NLS-1$
    }

    @Test
    public void propertyChangeOfATrackedServiceKeepsItsSingleListener() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        registry.modify(reference);
        assertEquals(1, service.addAttempts());
        service.assertNotRemoved();
        registry.source.close();
        service.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    // ---- removal failures: the service use follows the listener ----------------------------

    @Test
    public void serviceUseIsHeldUntilListenerRemovalSucceeds() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var reference = registry.publish(oldService);
        oldService.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        oldService.removeFailures.set(1);
        registry.remove(reference);
        // The listener is still attached, so the instance must not be given back yet.
        oldService.assertNotRemoved();
        registry.assertNotReleased(reference);
        // It records nothing more, and what it recorded before stays.
        oldService.listener().contextStateChanged(context("Ext"), ServiceState.STARTED); //$NON-NLS-1$
        assertNotNull(registry.source.current().evidence("Base")); //$NON-NLS-1$
        assertNull(registry.source.current().evidence("Ext")); //$NON-NLS-1$
        registry.source.close();
        oldService.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void pendingRemovalIsRetriedWhenTheNextServiceArrives() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var replacement = new Orchestrator();
        var reference = registry.publish(oldService);
        oldService.removeFailures.set(1);
        registry.remove(reference);
        registry.assertNotReleased(reference);
        var replacementReference = registry.publish(replacement);
        oldService.assertRemovedOnce();
        registry.assertReleased(reference);
        replacement.listener();
        registry.source.close();
        replacement.assertRemovedOnce();
        registry.assertReleased(replacementReference);
        assertEquals(2, oldService.removeAttempts.get());
    }

    @Test
    public void repeatedCloseRetriesPendingRemovalAndReleasesOnlyAfterSuccess() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        // close() tries twice: the tracker's removal callback, then the sweep of what is still owned.
        service.removeFailures.set(3);
        registry.source.close();
        assertNull(registry.source.current());
        assertEquals(2, service.removeAttempts.get());
        registry.assertNotReleased(reference);
        registry.source.close();
        assertEquals(3, service.removeAttempts.get());
        registry.assertNotReleased(reference);
        registry.source.close();
        service.assertRemovedOnce();
        registry.assertReleased(reference);
        registry.source.close();
        assertEquals(4, service.removeAttempts.get());
        registry.assertReleased(reference);
    }

    @Test
    public void closeVisitsEveryServiceWhenTheFirstRemovalFails() throws Exception
    {
        var registry = Registry.started();
        var broken = new Orchestrator();
        var healthy = new Orchestrator();
        var brokenReference = registry.publish(broken);
        var healthyReference = registry.publish(healthy);
        broken.removeFailures.set(2);
        registry.source.close();
        healthy.assertRemovedOnce();
        registry.assertReleased(healthyReference);
        broken.assertNotRemoved();
        registry.assertNotReleased(brokenReference);
        registry.source.close();
        broken.assertRemovedOnce();
        registry.assertReleased(brokenReference);
    }

    @Test
    public void failedServiceReleaseIsRetriedWithoutRemovingTheListenerTwice() throws Exception
    {
        var registry = Registry.started();
        var oldService = new Orchestrator();
        var replacement = new Orchestrator();
        var oldReference = registry.publish(oldService);
        var newReference = registry.publish(replacement);
        registry.releaseFailures.put(oldReference, new AtomicInteger(2));
        registry.remove(oldReference);
        oldService.assertRemovedOnce();
        registry.assertNotReleased(oldReference);
        // No longer tracked, so close() reaches it once, through its sweep: the release fails again.
        registry.source.close();
        replacement.assertRemovedOnce();
        registry.assertReleased(newReference);
        registry.assertNotReleased(oldReference);
        registry.source.close();
        registry.assertReleased(oldReference);
        oldService.assertRemovedOnce();
        assertEquals(1, oldService.removeAttempts.get());
    }

    @Test
    public void listenerAndReleaseFailuresOnOneServiceAreRetriedInOrder() throws Exception
    {
        var registry = Registry.started();
        var broken = new Orchestrator();
        var reference = registry.publish(broken);
        broken.removeFailures.set(1);
        registry.releaseFailures.put(reference, new AtomicInteger(1));
        // Callback: removal fails. Sweep: removal succeeds, release fails.
        registry.source.close();
        broken.assertRemovedOnce();
        registry.assertNotReleased(reference);
        registry.source.close();
        registry.assertReleased(reference);
        assertEquals(2, broken.removeAttempts.get());
    }

    @Test
    public void retirementRequestedDuringAFailingRemovalIsRetriedByThatThread() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        var removing = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        service.removeFailures.set(1);
        service.onRemove = () -> {
            if (service.removeAttempts.get() == 1)
            {
                removing.countDown();
                await(proceed);
            }
        };
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var removal = executor.submit(() -> registry.remove(reference));
            assertTrue(removing.await(5, TimeUnit.SECONDS));
            // The in-flight removal is about to fail; close() must not wait for it or lose it.
            registry.source.close();
            assertEquals(1, service.removeAttempts.get());
            registry.assertNotReleased(reference);
            proceed.countDown();
            removal.get(5, TimeUnit.SECONDS);
            service.assertRemovedOnce();
            assertEquals(2, service.removeAttempts.get());
            registry.assertReleased(reference);
        }
        finally
        {
            proceed.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    // ---- add failures: rolled back means not tracked ---------------------------------------

    @Test
    public void failedAddWithCompletedRollbackReleasesTheServiceAndIsNotTracked() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        service.addFailures.set(1);
        var reference = registry.publish(service);
        // The possibly registered callback is removed and the use is released at once.
        service.assertRemovedOnce();
        registry.assertReleased(reference);
        // Not tracked: shutdown has nothing left to do for this service.
        registry.source.close();
        assertEquals(1, service.removeAttempts.get());
        registry.assertReleased(reference);
    }

    @Test
    public void nextServiceEventRetriesTheAddAfterACompletedRollback() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        service.addFailures.set(1);
        var reference = registry.publish(service);
        registry.assertReleased(reference);
        registry.modify(reference);
        assertEquals(2, service.addAttempts());
        service.lastListener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNotNull(registry.source.current().evidence("Base")); //$NON-NLS-1$
        registry.source.close();
        service.assertEachRemovedOnce();
        assertEquals(2, registry.releases(reference));
    }

    @Test
    public void failedAddWithFailedRollbackStaysOwnedMutedAndUntracked() throws Exception
    {
        var registry = Registry.started();
        var broken = new Orchestrator();
        broken.addFailures.set(1);
        broken.removeFailures.set(1);
        var reference = registry.publish(broken);
        broken.assertNotRemoved();
        registry.assertNotReleased(reference);
        broken.listener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNull(registry.source.current().evidence("Base")); //$NON-NLS-1$
        // The untracked service still attaches a fresh listener on its next event, and that
        // arrival retries the pending rollback first.
        registry.modify(reference);
        assertEquals(2, broken.addAttempts());
        broken.lastListener().contextStateChanged(context("Base"), ServiceState.STARTED); //$NON-NLS-1$
        assertNotNull(registry.source.current().evidence("Base")); //$NON-NLS-1$
        registry.source.close();
        broken.assertEachRemovedOnce();
        assertEquals(2, registry.releases(reference));
    }

    @Test
    public void failedAddAndFailedRollbackAreRetriedAtClose() throws Exception
    {
        var registry = Registry.started();
        var broken = new Orchestrator();
        broken.addFailures.set(1);
        broken.removeFailures.set(1);
        var reference = registry.publish(broken);
        registry.assertNotReleased(reference);
        registry.source.close();
        broken.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void failedServiceLookupDoesNotPreventTrackingTheNextService() throws Exception
    {
        var registry = Registry.started();
        registry.lookupFailures.set(1);
        var unavailable = new Orchestrator();
        registry.publish(unavailable);
        unavailable.assertNeverAdded();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        registry.source.close();
        service.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    // ---- shutdown racing registration -------------------------------------------------------

    @Test
    public void closeDuringAnInFlightAddRemovesTheListenerAndReleasesTheService() throws Exception
    {
        closeDuringInFlightAdd(0);
    }

    @Test
    public void closeDuringAnInFlightAddKeepsAFailedRemovalForTheNextClose() throws Exception
    {
        closeDuringInFlightAdd(1);
    }

    private void closeDuringInFlightAdd(int removalFailures) throws Exception
    {
        var registry = Registry.started();
        var registered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var orchestrator = new Orchestrator(() -> {
            registered.countDown();
            await(proceed);
        });
        orchestrator.removeFailures.set(removalFailures);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try
        {
            var registration = executor.submit(() -> registry.publish(orchestrator));
            assertTrue(registered.await(5, TimeUnit.SECONDS));
            // Never waits for the add; the adding thread cleans up when it returns.
            registry.source.close();
            assertEquals(0, orchestrator.removeAttempts.get());
            proceed.countDown();
            var reference = registration.get(5, TimeUnit.SECONDS);
            assertNull(registry.source.current());
            assertEquals(1, orchestrator.removeAttempts.get());
            if (removalFailures > 0) { registry.assertNotReleased(reference); }
            registry.source.close();
            orchestrator.assertRemovedOnce();
            assertEquals(removalFailures + 1, orchestrator.removeAttempts.get());
            registry.assertReleased(reference);
        }
        finally
        {
            proceed.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void serviceArrivingAfterCloseIsNeverOfferedAListener() throws Exception
    {
        var registry = Registry.started();
        var serviceListener = registry.listener;
        registry.source.close();
        var late = new Orchestrator();
        // A service event that was already dispatched when the tracker closed.
        @SuppressWarnings("unchecked") //$NON-NLS-1$
        var reference = (ServiceReference<IServicesOrchestrator>)Registry.reference();
        registry.services.put(reference, late);
        serviceListener.serviceChanged(new ServiceEvent(ServiceEvent.REGISTERED, reference));
        late.assertNeverAdded();
        assertEquals(0, late.removeAttempts.get());
    }

    @Test
    public void startAfterCloseAndSecondStartDoNotOpenAnotherTracker() throws Exception
    {
        var registry = Registry.started();
        registry.source.start(registry.context);
        assertEquals(1, registry.addedListeners.get());
        registry.source.close();
        registry.source.start(registry.context);
        assertEquals(1, registry.addedListeners.get());
        assertNull(registry.source.current());

        var neverStarted = new Registry();
        neverStarted.source.close();
        neverStarted.source.start(neverStarted.context);
        assertEquals(0, neverStarted.addedListeners.get());
        assertNull(neverStarted.source.current());
    }

    // ---- activation rollback and guaranteed shutdown -----------------------------------------

    @Test
    public void failedActivationAfterStartRollsBackListenersAndKeepsTheFailure() throws Exception
    {
        var registry = new Registry();
        var existing = new Orchestrator();
        var reference = registry.preregister(existing);
        var failure = new IllegalStateException("bridge publication failed"); //$NON-NLS-1$
        try
        {
            registry.source.startThen(registry.context, () -> {
                // The listener is attached by now, as in a real activation.
                existing.listener();
                assertNotNull(registry.source.current());
                throw failure;
            });
            fail("activation failure must propagate"); //$NON-NLS-1$
        }
        catch (IllegalStateException thrown)
        {
            assertSame(failure, thrown);
        }
        assertNull(registry.source.current());
        existing.assertRemovedOnce();
        registry.assertReleased(reference);
        assertEquals(1, registry.removedListeners.get());
    }

    @Test
    public void failedActivationRollbackSurvivesAFailingRemovalAndStaysRetryable() throws Exception
    {
        var registry = new Registry();
        var existing = new Orchestrator();
        var reference = registry.preregister(existing);
        existing.removeFailures.set(2);
        var failure = new Exception("startup orchestration failed"); //$NON-NLS-1$
        try
        {
            registry.source.startThen(registry.context, () -> { throw failure; });
            fail("activation failure must propagate"); //$NON-NLS-1$
        }
        catch (Exception thrown)
        {
            // The original failure, not the cleanup failure.
            assertSame(failure, thrown);
            assertEquals(0, thrown.getSuppressed().length);
        }
        registry.assertNotReleased(reference);
        registry.source.close();
        existing.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void successfulActivationKeepsTheSourceRunning() throws Exception
    {
        var registry = new Registry();
        var existing = new Orchestrator();
        registry.preregister(existing);
        int[] ran = {0};
        registry.source.startThen(registry.context, () -> ran[0]++);
        assertEquals(1, ran[0]);
        assertNotNull(registry.source.current());
        existing.assertNotRemoved();
        registry.source.close();
        existing.assertRemovedOnce();
    }

    @Test
    public void failureToOpenTheTrackerIsRolledBackAndPropagates() throws Exception
    {
        var registry = new Registry();
        var failure = new IllegalStateException("invalid bundle context"); //$NON-NLS-1$
        registry.listenerRegistrationFailure = failure;
        boolean[] ran = {false};
        try
        {
            registry.source.startThen(registry.context, () -> ran[0] = true);
            fail("tracker failure must propagate"); //$NON-NLS-1$
        }
        catch (IllegalStateException thrown)
        {
            assertSame(failure, thrown);
        }
        assertFalse(ran[0]);
        assertNull(registry.source.current());
    }

    @Test
    public void closeRunsAfterAFailingEarlierShutdownStepAndKeepsItsFailure() throws Exception
    {
        var registry = Registry.started();
        var healthy = new Orchestrator();
        var broken = new Orchestrator();
        var healthyReference = registry.publish(healthy);
        var brokenReference = registry.publish(broken);
        broken.removeFailures.set(2);
        var failure = new Exception("server shutdown failed"); //$NON-NLS-1$
        try
        {
            registry.source.closeAfter(() -> { throw failure; });
            fail("shutdown failure must propagate"); //$NON-NLS-1$
        }
        catch (Exception thrown)
        {
            assertSame(failure, thrown);
            assertEquals(0, thrown.getSuppressed().length);
        }
        assertNull(registry.source.current());
        assertEquals(1, registry.removedListeners.get());
        healthy.assertRemovedOnce();
        registry.assertReleased(healthyReference);
        registry.assertNotReleased(brokenReference);
        registry.source.close();
        broken.assertRemovedOnce();
        registry.assertReleased(brokenReference);
    }

    @Test
    public void closeRunsAfterASuccessfulEarlierShutdownStep() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        boolean[] heldDuringEarlierSteps = {false};
        registry.source.closeAfter(() -> heldDuringEarlierSteps[0] = registry.releases(reference) == 0);
        assertTrue(heldDuringEarlierSteps[0]);
        service.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    @Test
    public void closeSurvivesAFailingTrackerCloseAndStillRetiresEveryAttachment() throws Exception
    {
        var registry = Registry.started();
        var service = new Orchestrator();
        var reference = registry.publish(service);
        // ServiceTracker.close() itself tolerates IllegalStateException; anything else aborts it
        // before it untracks, and the source must then retire the attachment on its own.
        registry.listenerRemovalFailure = new UnsupportedOperationException("tracker close failed"); //$NON-NLS-1$
        registry.source.close();
        service.assertRemovedOnce();
        registry.assertReleased(reference);
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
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
        final Map<ServiceReference<?>, IServicesOrchestrator> services = new ConcurrentHashMap<>();
        private final Map<ServiceReference<?>, AtomicInteger> releases = new ConcurrentHashMap<>();
        private final Map<ServiceReference<?>, IServicesOrchestrator> initial = new ConcurrentHashMap<>();
        final Map<ServiceReference<?>, AtomicInteger> releaseFailures = new ConcurrentHashMap<>();
        final AtomicInteger lookupFailures = new AtomicInteger();
        final AtomicInteger addedListeners = new AtomicInteger();
        final AtomicInteger removedListeners = new AtomicInteger();
        final BundleContext context = proxy(BundleContext.class, this::invoke);
        final RestartEvidenceSource source;
        volatile RuntimeException listenerRegistrationFailure;
        volatile RuntimeException listenerRemovalFailure;
        volatile ServiceListener listener;

        Registry()
        {
            this(new ProjectRestartEvidence());
        }

        Registry(ProjectRestartEvidence journal)
        {
            source = new RestartEvidenceSource(journal);
        }

        static Registry started()
        {
            var registry = new Registry();
            registry.start();
            return registry;
        }

        void start()
        {
            source.start(context);
            assertNotNull(listener);
        }

        private Object invoke(Object instance, Method method, Object[] args) throws Exception
        {
            return switch (method.getName())
            {
                case "createFilter" -> FrameworkUtil.createFilter((String)args[0]); //$NON-NLS-1$
                case "addServiceListener" -> { //$NON-NLS-1$
                    if (listenerRegistrationFailure != null) { throw listenerRegistrationFailure; }
                    assertNull(listener);
                    listener = (ServiceListener)args[0];
                    addedListeners.incrementAndGet();
                    yield null;
                }
                case "removeServiceListener" -> { //$NON-NLS-1$
                    assertSame(listener, args[0]);
                    removedListeners.incrementAndGet();
                    if (listenerRemovalFailure != null) { throw listenerRemovalFailure; }
                    yield null;
                }
                case "getServiceReferences" -> //$NON-NLS-1$
                    initial.isEmpty() ? null : initial.keySet().toArray(ServiceReference<?>[]::new);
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

        static ServiceReference<?> reference()
        {
            return proxy(ServiceReference.class, (instance, method, args) -> { throw new AssertionError(method); });
        }

        /** A service that is already registered when the tracker opens. */
        @SuppressWarnings("unchecked") //$NON-NLS-1$
        ServiceReference<IServicesOrchestrator> preregister(IServicesOrchestrator service)
        {
            var reference = (ServiceReference<IServicesOrchestrator>)reference();
            services.put(reference, service);
            initial.put(reference, service);
            return reference;
        }

        @SuppressWarnings("unchecked") //$NON-NLS-1$
        ServiceReference<IServicesOrchestrator> publish(IServicesOrchestrator service)
        {
            var reference = (ServiceReference<IServicesOrchestrator>)reference();
            services.put(reference, service);
            listener.serviceChanged(new ServiceEvent(ServiceEvent.REGISTERED, reference));
            return reference;
        }

        void modify(ServiceReference<IServicesOrchestrator> reference)
        {
            listener.serviceChanged(new ServiceEvent(ServiceEvent.MODIFIED, reference));
        }

        void remove(ServiceReference<IServicesOrchestrator> reference)
        {
            listener.serviceChanged(new ServiceEvent(ServiceEvent.UNREGISTERING, reference));
        }

        int releases(ServiceReference<IServicesOrchestrator> reference)
        {
            var count = releases.get(reference);
            return count == null ? 0 : count.get();
        }

        void assertNotReleased(ServiceReference<IServicesOrchestrator> reference)
        {
            assertEquals(0, releases(reference));
        }

        void assertReleased(ServiceReference<IServicesOrchestrator> reference)
        {
            assertEquals(1, releases(reference));
        }
    }
}
