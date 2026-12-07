// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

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
                 java.time.Duration.ofMillis(30), java.time.Duration.ofSeconds(15), warnings::add);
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
                    org.osgi.framework.ServiceListener listener = event -> {
                        if (event.getType() == org.osgi.framework.ServiceEvent.REGISTERED) {
                            seen.set(activator.getSemanticSearchService());
                        }
                    };
                    context.addServiceListener(listener, "(objectClass=" + IEdtMcpBridge.class.getName() + ")");
                    try {
                        assertThrows(IllegalStateException.class, () -> activator.startSemanticBridge(context,
                            headless ? lifetime : null, () -> { throw new IllegalStateException("startup"); }, true));
                        assertSame(provider, seen.get());
                        assertNull(activator.getSemanticSearchService());
                    } finally { context.removeServiceListener(listener); }
                }
            }
        } finally { providerRegistration.unregister(); }
    }
}
