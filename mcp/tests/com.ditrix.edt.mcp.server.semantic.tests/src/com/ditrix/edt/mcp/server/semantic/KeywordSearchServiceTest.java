// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.StringReader;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.xtext.parser.IParser;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class KeywordSearchServiceTest
{
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static IParser parser;
    @BeforeClass public static void setup()
    {
        parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    }

    private static final class Host implements SemanticHost
    {
        final AtomicInteger leases = new AtomicInteger();
        final AtomicInteger modules = new AtomicInteger();
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final CountDownLatch resolving = new CountDownLatch(1);
        final CountDownLatch resolve = new CountDownLatch(1);
        final boolean block;
        boolean failLoad;
        boolean scopeFixture;
        boolean blockEnumeration;
        volatile List<String> family = List.of("base", "ext");
        volatile SemanticJobSource source;
        volatile Runnable drain;
        volatile Runnable expiry;
        volatile Thread leaseOwner;
        volatile Thread leaseCloser;

        Host(boolean block) { this.block = block; }
        public <T> T readBatch(String p, String n, BiFunction<IBmTransaction,IProgressMonitor,T> f) {
            throw new UnsupportedOperationException();
        }
        public List<String> configurationProjects(String p) {
            if (p.equals("slow")) {
                resolving.countDown();
                try { if (!resolve.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return family;
        }
        public String codeLanguage(String p) { return p.equals("base") ? "English" : "Russian"; }
        public ProjectModules enumerateModules(String p) {
            if (blockEnumeration) {
                blocked.countDown();
                try { if (!resume.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            if (scopeFixture) {
                return new ProjectModules(p.equals("base") ? "English" : "Russian", false,
                    List.of("CommonModules/M/Module.bsl", "Catalogs/X/ManagerModule.bsl", "Catalogs/X/Forms/F/Module.bsl"));
            }
            return new ProjectModules(p.equals("base") ? "English" : "Russian", false,
                IntStream.range(0, 20).mapToObj(i -> "CommonModules/M" + i + "/Module.bsl").toList());
        }
        public Module loadModule(String p, String path) {
            if (failLoad) { throw new IllegalStateException("Synthetic load failure"); }
            if (scopeFixture) {
                return (Module) parser.parse(new StringReader("Procedure FindProduct() Export\nEndProcedure\n"
                    + "Procedure PrivateProduct()\nEndProcedure\n")).getRootASTElement();
            }
            if (modules.incrementAndGet() == 17 && block) {
                blocked.countDown();
                try { if (!resume.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return (Module) parser.parse(new StringReader("Procedure FindProduct() Export\nEndProcedure\n")).getRootASTElement();
        }
        public Kind kind() { return Kind.HEADLESS; }
        public Registration registerJobSource(SemanticJobSource s) { source = s; return () -> source = null; }
        public Registration acquireLease(Duration d, Runnable r) {
            expiry = r;
            leaseOwner = Thread.currentThread();
            leases.incrementAndGet();
            return () -> {
                leaseCloser = Thread.currentThread();
                leases.decrementAndGet();
            };
        }
        public Registration registerPreDrain(Runnable r) { drain = r; return () -> drain = null; }
    }

    private static SearchRequest request()
    {
        return new SearchRequest("ext", "FindProduct", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0);
    }

    @Test public void fullBuildAndClear() throws Exception
    {
        var host = new Host(false);
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(Readiness.notIndexed, service.status("base").coverage().readiness());
            assertEquals(Map.of("base", "English", "ext", "Russian"), service.status("base").coverage().codeLanguages());
            String id = service.start("ext");
            var job = host.source.await(id, 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(id, job.jobId());
            assertEquals("semantic_index", job.owningTool());
            assertTrue(job.completedAtMs() >= job.startedAtMs());
            assertTrue(job.progress().stream().anyMatch(p -> p.message().contains("Checkpoint: 40/40")));
            assertEquals(SemanticJobSource.Outcome.ALREADY_TERMINAL, host.source.cancel(id).outcome());
            assertNull(host.source.cancel("unknown"));
            assertEquals(0, host.leases.get());
            var hits = service.search(request());
            assertEquals(40, hits.total());
            assertEquals(Readiness.ready, hits.coverage().readiness());
            assertEquals(Map.of("base", "English", "ext", "Russian"), hits.coverage().codeLanguages());
            assertEquals(State.DONE, service.await(service.clearIndex("ext"), 30000).state());
            assertEquals(Readiness.notIndexed, service.status("base").coverage().readiness());
            assertEquals(Map.of("base", "English", "ext", "Russian"), service.status("base").coverage().codeLanguages());
        }
        assertNull(host.source);
        assertNull(host.drain);
    }

    @Test public void cancellationPublishesCheckpointAndReleasesLease() throws Exception
    {
        var host = new Host(true);
        var root = temp.getRoot().toPath();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()), clock::get)) {
            String id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertEquals(1, host.leases.get());
                assertEquals(id, service.status("ext").jobId());
                assertEquals(Readiness.indexing, service.status("base").coverage().readiness());
                assertEquals(16, service.search(request()).total());
                assertEquals("Warming up", service.status("base").coverage().keywordProgress().state());
                assertEquals("Not supported", service.status("base").coverage().vectorProgress().state());
                assertTrue(host.source.await(id, 0).progress().stream().anyMatch(p -> p.message().contains("Keyword: Warming up")));
                clock.set(30_000);
                var keyword = service.status("base").coverage().keywordProgress();
                assertEquals(16.0 / 30, keyword.documentsPerSecond(), 0.001);
                assertEquals(Long.valueOf(24), keyword.estimatedRemainingDocuments());
                assertEquals(Long.valueOf(45), keyword.etaSeconds());
                assertTrue(host.source.await(id, 0).progress().stream().anyMatch(p ->
                    p.message().contains("Keyword: " + keyword.describe())));
                clock.set(90_000);
                assertNull(service.status("base").coverage().keywordProgress().etaSeconds());
                assertEquals(State.RUNNING, host.source.await(id, 0).state());
                assertNull(host.source.await("unknown", 0));
                assertEquals(SemanticJobSource.Outcome.TERMINATION_REQUESTED, host.source.cancel(id).outcome());
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            assertSame("Only the worker confirms the stopped lease", host.leaseOwner, host.leaseCloser);
            assertEquals(Readiness.stopped, service.status("ext").coverage().readiness());
            assertEquals(17, service.search(request()).total());
        }
        try (var reopened = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(17, reopened.search(request()).total());
        }
    }

    @Test public void leaseExpiryStopsAtCheckpoint() throws Exception
    {
        var host = new Host(true);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            String id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var expiry = new Thread(host.expiry);
                expiry.start();
                expiry.join(1000);
                assertFalse("Expiry must signal without waiting for the worker", expiry.isAlive());
                assertEquals(1, host.leases.get());
                assertEquals(State.RUNNING, service.await(id, 0).state());
                assertTrue(service.await(id, 0).progress().stream().anyMatch(p -> p.message().startsWith("Maximum run")));
                assertEquals(16, service.search(request()).total());
            } finally { host.resume.countDown(); }
            var stopped = service.await(id, 30000);
            assertEquals(State.CANCELLED, stopped.state());
            assertTrue(stopped.result().contains("Maximum run time reached"));
            assertEquals(0, host.leases.get());
            assertSame(host.leaseOwner, host.leaseCloser);
            assertEquals(17, service.search(request()).total());
            assertTrue(service.status("base").coverage().message().contains("Maximum run time reached"));
        }
    }

    @Test public void preDrainStopsAndRejectsNewJobs() throws Exception
    {
        var host = new Host(true);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            String id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var drain = new Thread(host.drain);
                drain.start();
                drain.join(1000);
                assertFalse("Pre-drain must signal without waiting for the worker", drain.isAlive());
                assertEquals(1, host.leases.get());
                assertEquals(State.RUNNING, service.await(id, 0).state());
                assertTrue(service.await(id, 0).progress().stream().anyMatch(p -> p.message().startsWith("Host is shutting")));
                assertEquals(16, service.search(request()).total());
                assertThrows(IllegalStateException.class, () -> service.start("base"));
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            assertSame(host.leaseOwner, host.leaseCloser);
            assertThrows(IllegalStateException.class, () -> service.start("base"));
            assertEquals(17, service.search(request()).total());
        }
    }

    @Test public void expiryBeforeFirstCheckpointStillReportsWhyIndexingStopped() throws Exception
    {
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            String id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                host.expiry.run();
                assertEquals(1, host.leases.get());
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            var status = service.status("base");
            assertNull(status.jobId());
            assertEquals(Readiness.stopped, status.coverage().readiness());
            assertTrue(status.coverage().message().contains("Maximum run time reached"));
            assertEquals(0, service.search(request()).total());
        }
    }

    @Test public void preDrainDoesNotWaitForProjectResolution() throws Exception
    {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Thread submitting = new Thread(() -> {
                try { service.start("slow"); }
                catch (Throwable e) { failure.set(e); }
            });
            submitting.start();
            try {
                assertTrue(host.resolving.await(10, TimeUnit.SECONDS));
                Thread draining = new Thread(host.drain);
                draining.start();
                draining.join(1000);
                assertFalse("Pre-drain must not wait for project resolution", draining.isAlive());
            } finally {
                host.resolve.countDown();
                submitting.join(10000);
            }
            assertFalse(submitting.isAlive());
            assertTrue(failure.get() instanceof IllegalStateException);
            assertEquals(0, host.leases.get());
            assertEquals(0, host.modules.get());
        }
    }

    @Test public void headlessSettings()
    {
        var defaults = SemanticSettings.from(Map.of());
        assertTrue(defaults.enabled());
        assertFalse(defaults.scope().includes(ModuleKind.form));
        assertEquals(Duration.ofHours(6), defaults.maximumRun());
        var custom = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_ENABLED", "false",
            "EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_MAX_RUN_MINUTES", "2"));
        assertFalse(custom.enabled());
        assertTrue(custom.scope().includes(ModuleKind.form));
        assertEquals(Duration.ofMinutes(2), custom.maximumRun());
        assertThrows(IllegalArgumentException.class,
            () -> SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "unknown")));
    }

    @Test public void disabledFeatureDoesNotStartJobsOrSearchSavedIndex() throws Exception
    {
        var host = new Host(false);
        var root = temp.getRoot().toPath();
        try (var enabled = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, enabled.await(enabled.start("base"), 30000).state());
        }
        try (var disabled = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_ENABLED", "false")))) {
            assertThrows(IllegalStateException.class, () -> disabled.start("base"));
            assertThrows(IllegalStateException.class, () -> disabled.reindex("base"));
            assertEquals(Readiness.stopped, disabled.status("base").coverage().readiness());
            assertNull(disabled.status("base").jobId());
            assertEquals(0, disabled.search(request()).total());
            assertEquals(0, host.leases.get());
        }
    }

    @Test public void optionalBundleBindsHostService() throws Exception
    {
        var bundle = org.osgi.framework.FrameworkUtil.getBundle(KeywordSearchService.class);
        bundle.start(); // The optional feature marks this bundle started at installation.
        var context = bundle.getBundleContext();
        var host = new Host(false);
        var registration = context.registerService(SemanticHost.class, host, null);
        org.osgi.framework.ServiceReference<com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService> reference = null;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            do {
                reference = context.getServiceReference(com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.class);
                if (reference != null) { break; }
                try { Thread.sleep(20); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); fail("Interrupted"); }
            } while (System.nanoTime() < deadline);
            assertNotNull("DS must activate the optional service when the host is available", reference);
            assertNotNull(context.getService(reference));
            assertNotNull(host.source);
        } finally {
            if (reference != null) { context.ungetService(reference); }
            registration.unregister();
        }
    }

    @Test public void failedJobReleasesLeaseAndLeavesCommittedManifest() throws Exception
    {
        var host = new Host(false);
        host.failLoad = true;
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            String id = service.start("base");
            var failed = service.await(id, 30000);
            assertEquals(State.FAILED, failed.state());
            assertEquals("Synthetic load failure", failed.errorMessage());
            assertEquals(0, host.leases.get());
            assertEquals(Readiness.stopped, service.status("base").coverage().readiness());
            assertEquals(0, service.search(request()).total());
        }
    }

    @Test public void defaultScopeExcludesFormsAndPrivateMethods() throws Exception
    {
        var host = new Host(false);
        host.scopeFixture = true;
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertEquals(4, service.search(request()).total());
            var forms = service.search(new SearchRequest("base", "product", Set.of(ModuleKind.form), Visibility.all,
                true, Set.of(Source.methods), 50, 0));
            assertEquals(0, forms.total());
            assertTrue(forms.coverage().sources().get(0).detail().contains("outside the indexed scope"));
        }
        try (var service = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all")))) {
            assertEquals(State.DONE, service.await(service.reindex("base"), 30000).state());
            assertEquals(12, service.search(new SearchRequest("base", "product", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 50, 0)).total());
            assertEquals(4, service.search(new SearchRequest("base", "product", Set.of(ModuleKind.form), Visibility.all,
                true, Set.of(Source.methods), 50, 0)).total());
        }
    }

    @Test public void removedExtensionsAreNotSearchedUntilRebuilt() throws Exception
    {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            host.family = List.of("base");
            var request = new SearchRequest("base", "FindProduct", Set.of(), Visibility.exported,
                true, Set.of(Source.methods), 50, 0);
            var result = service.search(request);
            assertEquals(20, result.total());
            assertTrue(result.hits().stream().allMatch(hit -> hit.location().projectName().equals("base")));
            assertEquals(Readiness.stopped, result.coverage().readiness());
            assertEquals(Map.of("base", "English"), result.coverage().codeLanguages());
            assertTrue(result.coverage().sources().get(0).detail().contains("membership changed"));
        }
    }
}

