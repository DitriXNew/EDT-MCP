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
        int blockAt = 17;
        java.util.function.IntConsumer onLoad = n -> {};
        boolean failLoad;
        boolean failEnumeration, fatal, fingerprints, separateOther;
        boolean scopeFixture;
        boolean blockEnumeration;
        boolean closedExtension;
        volatile String customSource;
        volatile String failPath;
        volatile int methodModules = 20;
        volatile String baseLanguage = "English";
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
            if (closedExtension && p.equals("ext")) { throw new IllegalStateException("Extension closed"); }
            if (p.equals("slow")) {
                resolving.countDown();
                try { if (!resolve.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return separateOther && p.equals("other") ? List.of("other") : family;
        }
        public String codeLanguage(String p) { return p.equals("base") ? baseLanguage : "Russian"; }
        public ProjectModules enumerateModules(String p) {
            if (failEnumeration) { throw new IllegalStateException("enumeration failed"); }
            if (blockEnumeration) {
                blocked.countDown();
                try { if (!resume.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            if (scopeFixture) {
                return new ProjectModules(p.equals("base") ? baseLanguage : "Russian", false,
                    List.of("CommonModules/M/Module.bsl", "Catalogs/X/ManagerModule.bsl", "Catalogs/X/Forms/F/Module.bsl"));
            }
            return new ProjectModules(p.equals("base") ? baseLanguage : "Russian", false,
                IntStream.range(0, methodModules).mapToObj(i -> "CommonModules/M" + i + "/Module.bsl").toList());
        }
        public Module loadModule(String p, String path) {
            if (fatal) { throw new StackOverflowError("synthetic fatal"); }
            if (failLoad || path.equals(failPath)) { throw new NullPointerException("Synthetic load failure"); }
            if (scopeFixture) {
                return (Module) parser.parse(new StringReader("Procedure FindProduct() Export\nEndProcedure\n"
                    + "Procedure PrivateProduct()\nEndProcedure\n")).getRootASTElement();
            }
            int loaded = modules.incrementAndGet();
            onLoad.accept(loaded);
            if (loaded == blockAt && block) {
                blocked.countDown();
                try { if (!resume.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return (Module) parser.parse(new StringReader(customSource == null
                ? "Procedure FindProduct() Export\nEndProcedure\n" : customSource)).getRootASTElement();
        }
        public ModuleFingerprint moduleFingerprint(String p, String path) {
            if (!fingerprints) { return null; }
            String source = customSource == null ? "Procedure FindProduct() Export\nEndProcedure\n" : customSource;
            String hash = MethodExtractor.hash(source);
            return new ModuleFingerprint(hash, hash, "");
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

    @Test public void vectorRoutingReconciliationAndFallback() throws Exception
    {
        var host = new Host(false);
        host.family = List.of("base");
        host.baseLanguage = "Russian";
        host.methodModules = 2;
        host.customSource = "Процедура НайтиТовар() Экспорт\nКонецПроцедуры\n";
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var job = service.await(service.start("base"), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var russian = new SearchRequest("base", "поиск товара", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0);
            var english = new SearchRequest("base", "find product", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0);
            assertTrue(service.search(russian).coverage().message(), service.search(russian).coverage().message().contains("Hybrid (RRF)"));
            assertTrue(service.search(english).coverage().message(), service.search(english).coverage().message().contains("Dense (KNN)"));
            assertEquals(2, service.search(english).total());
            var exact = new SearchRequest("base", "НайтиТовар", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0);
            assertTrue(service.search(exact).hits().get(0).text().contains("exact-name match"));
            int before = (int) provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count();
            host.customSource = "Процедура НайтиТовар() Экспорт\n  X = 1;\nКонецПроцедуры\n";
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertEquals(before, provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count());
            host.customSource = "#Region Internal\nПроцедура НайтиТовар() Экспорт\n  X = 1;\nКонецПроцедуры\n#EndRegion\n";
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertEquals(before, provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count());
            assertEquals(Long.valueOf(0), service.status("base").coverage().vectorProgress().embeddedDocuments());
            assertEquals(Long.valueOf(2), service.status("base").coverage().vectorProgress().cacheHits());
            host.methodModules = 1;
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertEquals(1, service.search(exact).total());
            assertEquals(before, provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count());
            provider.failure = true;
            var fallback = service.search(exact);
            assertEquals(1, fallback.total());
            assertTrue(fallback.coverage().message(), fallback.coverage().message().contains("Keyword-only"));
            assertTrue(fallback.coverage().message().contains("Offline"));
        }
    }

    @Test public void remoteDirtyCapRequiresExplicitStart() throws Exception
    {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var provider = new VectorLayerTest.Provider() {
            @Override public boolean remote() { return true; }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
            "EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP", "1"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertNull(service.autoRefresh("base"));
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            host.customSource = "Procedure ChangedProduct() Export\nEndProcedure\n";
            int count = provider.observed.size();
            var paused = service.await(service.autoRefresh("base"), 30000);
            assertEquals(State.CANCELLED, paused.state());
            assertTrue(paused.result().contains("2 dirty documents"));
            assertTrue(paused.result().contains("approximately"));
            assertTrue(provider.observed.subList(count, provider.observed.size()).stream().noneMatch(t -> t.contains("ChangedProduct")));
            assertNull(service.autoRefresh("base"));
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertTrue(provider.observed.stream().anyMatch(t -> t.contains("ChangedProduct")));
        }
    }

    @Test public void laterGenerationSwitchesAtomicallyAndOldProviderCannotEmbed() throws Exception
    {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var oldHost = new Host(false);
        var oldProvider = new VectorLayerTest.Provider();
        String oldMessage;
        try (var service = new KeywordSearchService(oldHost, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(oldProvider, ""))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            oldMessage = service.status("base").coverage().message();
        }
        var host = new Host(true);
        host.customSource = "Procedure ChangedProduct() Export\nEndProcedure\n";
        var provider = new VectorLayerTest.Provider() {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("new", "q:", "d:", "mean", 3, 2, "r", "");
            }
        };
        try (var service = new KeywordSearchService(host, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var result = service.search(request());
                assertEquals(40, result.total());
                assertTrue(result.coverage().message(), result.coverage().message().contains("Keyword-only"));
                assertTrue(result.coverage().message().contains("another embedding identity"));
                assertTrue(result.coverage().message().contains(oldMessage.substring(oldMessage.indexOf("Generation "), oldMessage.indexOf("; 100%"))));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            var newResult = service.search(new SearchRequest("base", "ChangedProduct", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 50, 0));
            assertEquals(40, newResult.total());
            assertTrue(newResult.coverage().message().contains("Hybrid"));
            assertFalse(newResult.coverage().message().contains(oldMessage.substring(oldMessage.indexOf("Generation "), oldMessage.indexOf("; 100%"))));
        }
    }

    @Test public void firstVectorGenerationPublishesPartialCheckpoint() throws Exception
    {
        var host = new Host(true);
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new VectorLayerTest.Provider();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            clock::get, new ProviderFactory.Selection(provider, ""))) {
            var id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var result = service.search(request());
                assertTrue(result.coverage().message(), result.coverage().message().contains("40%"));
                assertTrue(result.coverage().message().contains("Hybrid"));
                assertEquals(16, result.total());
                clock.set(30_000);
                var progress = service.status("base").coverage();
                assertEquals(16.0 / 30, progress.keywordProgress().documentsPerSecond(), 0.001);
                assertEquals(16.0 / 30, progress.vectorProgress().documentsPerSecond(), 0.001);
                assertEquals(Long.valueOf(45), progress.vectorProgress().etaSeconds());
                assertEquals(Long.valueOf(16), progress.vectorProgress().embeddedDocuments());
                assertEquals(Long.valueOf(0), progress.vectorProgress().cacheHits());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
        }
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
                assertTrue(service.status("base").coverage().vectorProgress().state().contains("not installed"));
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
            assertEquals(Readiness.notIndexed, status.coverage().readiness());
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
        assertEquals(SemanticSettings.Scope.DEFAULT, SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "unknown")).scope());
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

    @Test public void badModulesAreSkippedAndReady() throws Exception
    {
        var host = new Host(false);
        host.failLoad = true;
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            String id = service.start("base");
            var failed = service.await(id, 30000);
            assertEquals(State.DONE, failed.state());
            assertTrue(failed.progress().stream().anyMatch(p -> p.message().contains("Synthetic load failure")));
            assertEquals(0, host.leases.get());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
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
            host.closedExtension = true;
            assertEquals(State.DONE, service.await(service.autoRefresh("ext"), 30000).state());
            assertEquals(Readiness.ready, service.search(request).coverage().readiness());
            assertEquals(20, service.search(request).total());
        }
    }
    @Test public void fatalErrorDoesNotReportDoneAndFailedEnumerationKeepsReady() throws Exception
    {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            host.failEnumeration = true;
            assertEquals(State.FAILED, service.await(service.start("base"), 30000).state());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
            assertEquals(40, service.search(request()).total());
            host.failEnumeration = false;
            host.fatal = true;
            var failed = service.await(service.start("base"), 30000);
            assertEquals(State.FAILED, failed.state());
            assertEquals("synthetic fatal", failed.errorMessage());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
            assertEquals(40, service.search(request()).total());
        }
    }

    @Test public void resumesFingerprintMatchedCheckpointAfterRestart() throws Exception
    {
        var host = new Host(true);
        host.fingerprints = true;
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            var id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertTrue(assertThrows(IllegalStateException.class, () -> service.clearIndex("base")).getMessage().contains(id));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(17, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            var job = service.await(service.start("base"), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(40, host.modules.get());
            assertEquals(40, service.search(request()).total());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
        }
    }

    @Test public void invalidSettingsFallBackAndAreVisible() throws Exception
    {
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_ENABLED", "maybe",
            "EDT_MCP_SEMANTIC_MAX_RUN_MINUTES", "-1", "EDT_MCP_SEMANTIC_SCOPES", "invalid",
            "EDT_MCP_SEMANTIC_BATCH_SIZE", "999", "EDT_MCP_SEMANTIC_PROVIDER", "unknown"));
        assertTrue(settings.enabled());
        assertEquals(Duration.ofHours(6), settings.maximumRun());
        assertEquals(64, settings.embeddingBatchSize());
        try (var service = new KeywordSearchService(new Host(false), temp.getRoot().toPath(), settings)) {
            String status = service.status("base").coverage().message();
            for (String bad : List.of("maybe", "-1", "invalid", "999", "unknown")) {
                assertTrue(status, status.contains(bad));
            }
        }
    }

    @Test public void writerLockFailureNamesRetryAndClearRecoversCorruptIndex() throws Exception
    {
        var root = temp.getRoot().toPath();
        var index = new KeywordIndex(root, "base");
        try (var service = new KeywordSearchService(new Host(false), root, SemanticSettings.from(Map.of()))) {
            try (var lock = index.new Build()) {
                var failed = service.await(service.start("base"), 30000);
                assertEquals(State.FAILED, failed.state());
                assertTrue(failed.errorMessage().contains("retry later"));
            }
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            var dir = root.resolve(MethodExtractor.hash("base"));
            try (var files = java.nio.file.Files.list(dir)) {
                for (var file : files.filter(f -> f.getFileName().toString().startsWith("segments_")).toList()) {
                    java.nio.file.Files.writeString(file, "corrupt");
                }
            }
            assertTrue(assertThrows(IllegalStateException.class, () -> service.status("base")).getMessage().contains("action=clearIndex"));
            assertTrue(assertThrows(IllegalStateException.class, () -> service.search(request())).getMessage().contains("action=clearIndex"));
            assertEquals(State.DONE, service.await(service.clearIndex("base"), 30000).state());
            assertEquals(Readiness.notIndexed, service.status("base").coverage().readiness());
        }
    }
    @Test public void rebuildSkipsOneBrokenModuleButPublishesOtherModulesReady() throws Exception
    {
        var host = new Host(false);
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            host.failPath = "CommonModules/M3/Module.bsl";
            var job = service.await(service.start("base"), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(38, service.search(request()).total());
            var coverage = service.status("base").coverage();
            assertEquals(Readiness.ready, coverage.readiness());
            assertEquals(2, coverage.sources().get(0).skipped());
            assertTrue(coverage.sources().get(0).detail().contains("Synthetic load failure"));
        }
    }

    @Test public void cancelledRebuildResumesStagingWithoutChangingReadyGeneration() throws Exception
    {
        var root = temp.getRoot().toPath();
        var initial = new Host(false);
        try (var service = new KeywordSearchService(initial, root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
        }
        var host = new Host(true);
        host.fingerprints = true;
        host.customSource = "Procedure ChangedProduct() Export\nEndProcedure\n";
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            var job = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertEquals(Readiness.ready, service.status("base").coverage().readiness());
                assertEquals(40, service.search(request()).total());
                service.cancel(job);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(job, 30000).state());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
            assertEquals(40, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
            assertEquals(40, host.modules.get());
            var changed = new SearchRequest("base", "ChangedProduct", Set.of(), Visibility.exported,
                true, Set.of(Source.methods), 50, 0);
            assertEquals(40, service.search(changed).total());
            assertTrue(service.search(changed).hits().get(0).text().contains("exact-name match"));
        }
    }

    @Test public void cancelledQueuedJobDoesNotChangeReadyIndex() throws Exception
    {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, SemanticSettings.from(Map.of()))) {
            assertEquals(State.DONE, service.await(service.start("base"), 30000).state());
        }
        var host = new Host(true);
        host.separateOther = true;
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()))) {
            var other = service.start("other");
            String queued;
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                queued = service.start("base");
                service.cancel(queued);
                assertEquals(Readiness.ready, service.status("base").coverage().readiness());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(other, 30000).state());
            assertEquals(State.CANCELLED, service.await(queued, 30000).state());
            assertEquals(Readiness.ready, service.status("base").coverage().readiness());
            assertEquals(40, service.search(request()).total());
        }
    }

    @Test public void closeWaitsForWorkerToReleaseLeaseAndWriter() throws Exception
    {
        var host = new Host(true);
        var root = temp.getRoot().toPath();
        var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()));
        String job = service.start("base");
        var close = new java.util.concurrent.FutureTask<Void>(() -> { service.close(); return null; });
        var closer = new Thread(close);
        try {
            assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
            closer.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (service.await(job, 0).progress().stream().noneMatch(p -> p.message().contains("Host is shutting down"))
                && System.nanoTime() < deadline) { Thread.yield(); }
            assertTrue(service.await(job, 0).progress().stream().anyMatch(p -> p.message().contains("Host is shutting down")));
            assertFalse(close.isDone());
        } finally {
            host.resume.countDown();
            closer.join(30000);
            service.close();
        }
        close.get(0, TimeUnit.MILLISECONDS);
        assertEquals(0, host.leases.get());
        try (var lock = new KeywordIndex(root, "base").new ProjectLock()) { }
    }
    @Test public void firstCheckpointIsSmallButSubsequentCheckpointsAreTimeOrCountBounded() throws Exception
    {
        for (boolean clockAdvanced : new boolean[]{false, true}) {
            var host = new Host(true);
            host.blockAt = 33;
            var clock = new java.util.concurrent.atomic.AtomicLong();
            if (clockAdvanced) { host.onLoad = n -> { if (n == 32) { clock.set(30_000); } }; }
            try (var service = new KeywordSearchService(host, temp.newFolder().toPath(),
                SemanticSettings.from(Map.of()), clock::get)) {
                String id = service.start("base");
                try {
                    assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                    assertEquals(clockAdvanced ? 32 : 16, service.search(request()).total());
                } finally { host.resume.countDown(); }
                assertEquals(State.DONE, service.await(id, 30000).state());
                assertEquals(40, service.search(request()).total());
            }
        }
    }
    @Test public void vectorResumeNeverTreatsUnembeddedCancelledBatchAsComplete() throws Exception
    {
        var host = new Host(true);
        host.fingerprints = true;
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new VectorLayerTest.Provider();
        var selection = new ProviderFactory.Selection(provider, "");
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis, selection)) {
            String id = service.start("base");
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(16, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis, selection)) {
            var job = service.await(service.start("base"), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(41, host.modules.get());
            assertEquals(40, service.search(request()).total());
            assertTrue(service.status("base").coverage().message().contains("40/40 methods have vectors"));
        }
    }
}