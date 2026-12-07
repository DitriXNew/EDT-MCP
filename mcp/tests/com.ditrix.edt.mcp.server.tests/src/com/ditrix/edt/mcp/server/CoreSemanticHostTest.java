// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Proxy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import org.junit.Test;
import org.osgi.framework.FrameworkUtil;
import com.ditrix.edt.mcp.server.bridge.IEdtMcpBridge;

import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public class CoreSemanticHostTest
{
    @Test public void serviceIsPublishedAndProviderIsTrackedDynamically()
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var host = new CoreSemanticHost(context, null);
        try (host) {
            host.publish(context);
            var reference = context.getServiceReference(SemanticHost.class);
            assertNotNull(reference);
            assertSame(host, context.getService(reference));
            context.ungetService(reference);
            assertNull(host.searchService());

            var provider = mock(SemanticSearchService.class);
            var registration = context.registerService(SemanticSearchService.class, provider, null);
            try { assertSame(provider, host.searchService()); }
            finally { registration.unregister(); }
            assertNull(host.searchService());
        }
        assertNull(context.getServiceReference(SemanticHost.class));
    }
    @Test public void closeQuiescesBeforeUnregisterAndReleasesJobSourcesInBothHostKinds()
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        for (boolean headless : new boolean[] { false, true }) {
            try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { });
                 var host = new CoreSemanticHost(context, headless ? lifetime : null)) {
                host.publish(context);
                var source = mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
                var registration = host.registerJobSource(source);
                var lease = host.acquireLease(() -> fail("Unexpected expiry"));
                var calls = new java.util.concurrent.atomic.AtomicInteger();
                var callback = host.registerPreDrain(() -> {
                    assertNotNull(context.getServiceReference(SemanticHost.class));
                    calls.incrementAndGet();
                    lease.close();
                });
                host.close();
                assertEquals(1, calls.get());
                assertNull(context.getServiceReference(SemanticHost.class));
                com.ditrix.edt.mcp.server.utils.SemanticJobs.await("closed-source", 0);
                org.mockito.Mockito.verifyZeroInteractions(source);
                assertThrows(IllegalStateException.class, () -> host.acquireLease(() -> { }));
                assertThrows(IllegalStateException.class, () -> host.registerJobSource(source));
                assertThrows(IllegalStateException.class, () -> host.registerPreDrain(() -> { }));
                assertThrows(IllegalStateException.class, () -> host.readBatch("P", "read", (tx, monitor) -> null));
                assertThrows(IllegalStateException.class, () -> host.loadModule("P", "module"));
                assertThrows(IllegalStateException.class, () -> host.moduleFingerprint("P", "module"));
                assertThrows(IllegalStateException.class, host::kind);
                assertThrows(IllegalStateException.class, host::searchService);
                host.close(); callback.close(); callback.close(); registration.close(); registration.close();
                assertEquals(1, calls.get());
            }
        }
    }

    @Test public void closeWaitsForForceReleaseBeforeUnregistering() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var timers = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var warnings = new java.util.concurrent.CopyOnWriteArrayList<String>();
        HeadlessLifetime.Timer timer = (task, delay) -> { timers.add(task); return () -> { }; };
        try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, timer, () -> { }, true,
                 java.time.Duration.ofMillis(30), HeadlessLifetime.STOP_GRACE, warnings::add);
             var host = new CoreSemanticHost(context, lifetime)) {
            host.publish(context);
            var lease = host.acquireLease(() -> fail("Unexpected expiry"));
            assertNotNull(timers.poll());
            var callback = new java.util.concurrent.CountDownLatch(1);
            host.registerPreDrain(callback::countDown);
            var closed = new java.util.concurrent.CountDownLatch(1);
            var closer = new Thread(() -> { host.close(); closed.countDown(); });
            closer.start();
            try {
                assertTrue(callback.await(5, java.util.concurrent.TimeUnit.SECONDS));
                var grace = timers.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(grace);
                assertNotNull(context.getServiceReference(SemanticHost.class));
                assertEquals(1, closed.getCount());
                grace.run();
                assertTrue(closed.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertNull(context.getServiceReference(SemanticHost.class));
                assertEquals(1, warnings.size());
            } finally { lease.close(); closer.join(5000); }
        }
    }
    private static BundleContext registrationStub(
        java.util.concurrent.Callable<org.osgi.framework.ServiceRegistration<SemanticHost>> register)
    {
        return (BundleContext) Proxy.newProxyInstance(BundleContext.class.getClassLoader(),
            new Class<?>[] { BundleContext.class }, (proxy, method, args) -> {
                assertEquals("registerService", method.getName());
                assertEquals(SemanticHost.class, args[0]);
                return register.call();
            });
    }

    @Test public void publicationAllowsProviderActivationOnAnotherThread() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var check = new FutureTask<>(host::searchService);
                var thread = new Thread(check);
                thread.setDaemon(true);
                thread.start();
                check.get(5, TimeUnit.SECONDS);
                return context.registerService(SemanticHost.class, host, null);
            });
            host.publish(stub);
            assertNotNull(context.getServiceReference(SemanticHost.class));
        }
        assertNull(context.getServiceReference(SemanticHost.class));
    }

    @Test public void closeRacingPublicationUnregistersTheLateService() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var registration = context.registerService(SemanticHost.class, host, null);
                var close = new FutureTask<Void>(host::close, null);
                var thread = new Thread(close);
                thread.setDaemon(true);
                thread.start();
                try {
                    close.get(5, TimeUnit.SECONDS);
                    return registration;
                } catch (Exception e) {
                    registration.unregister();
                    throw e;
                }
            });
            host.publish(stub);
            assertNull(context.getServiceReference(SemanticHost.class));
        }
    }

    @Test public void lateRegistrationAlreadyWithdrawnByTheFrameworkDoesNotFailPublish() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var registration = context.registerService(SemanticHost.class, host, null);
                host.close();
                registration.unregister();
                return registration;
            });
            host.publish(stub);
            assertNull(context.getServiceReference(SemanticHost.class));
        }
    }

    @Test public void bothStartupEntryPointsUseTheSemanticBridgeOwner() throws Exception
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        String relative = "bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/Activator.java";
        while (root != null && !Files.isRegularFile(root.resolve(relative))) {
            root = root.getParent();
        }
        assertNotNull("Cannot locate Activator source", root);
        String source = Files.readString(root.resolve(relative));
        String gui = source.substring(source.indexOf("public void start(BundleContext context)"),
            source.indexOf("void startHeadlessCore("));
        String headless = source.substring(source.indexOf("void startHeadlessCore("),
            source.indexOf("public ProjectRestartEvidence getProjectRestartEvidence()"));
        assertTrue(gui.contains("startSemanticBridge(context, null, () -> orchestrator.start(headless), true)"));
        assertTrue(headless.contains("startSemanticBridge(context, lifetime, () -> orchestrator.start(true), true)"));
        assertTrue(headless.contains("rollbackSemanticBridge(e)"));
        assertFalse(gui.contains("publishBridge("));
        assertFalse(headless.contains("publishBridge("));
    }

    @Test public void bridgePublicationSeesTrackedProviderAndFailedStartupRollsBack() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var provider = mock(SemanticSearchService.class);
        var providerRegistration = context.registerService(SemanticSearchService.class, provider, null);
        try {
            for (boolean headless : new boolean[] { false, true }) {
                try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { })) {
                    var activator = new Activator();
                    var seen = new java.util.concurrent.atomic.AtomicReference<SemanticSearchService>();
                    var bridge = new java.util.concurrent.atomic.AtomicReference<ServiceReference<?>>();
                    org.osgi.framework.ServiceListener listener = event -> {
                        if (event.getType() == org.osgi.framework.ServiceEvent.REGISTERED) {
                            bridge.set(event.getServiceReference());
                            seen.set(activator.getSemanticSearchService());
                        }
                    };
                    context.addServiceListener(listener, "(objectClass=" + IEdtMcpBridge.class.getName() + ")");
                    try {
                        assertThrows(IllegalStateException.class, () -> activator.startSemanticBridge(context,
                            headless ? lifetime : null, () -> { throw new IllegalStateException("startup"); }, true));
                        assertSame(provider, seen.get());
                        assertNull(activator.getSemanticSearchService());
                        assertNotNull(bridge.get());
                        assertNull("Failed bridge must be unregistered", bridge.get().getBundle());
                        assertNull("Failed host must not be registered", context.getServiceReference(SemanticHost.class));
                    } finally { context.removeServiceListener(listener); }
                }
            }
        } finally { providerRegistration.unregister(); }
    }
}
