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
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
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
        boolean failEnumeration, fatal, fingerprints;
        boolean scopeFixture;
        boolean blockEnumeration;
        volatile String customSource;
        final Map<String, String> sourceOverrides = new java.util.concurrent.ConcurrentHashMap<>();
        String sourceFor(String project, String path) {
            return sourceOverrides.getOrDefault(project + "/" + path, customSource == null
                ? "Procedure FindProduct() Export\nEndProcedure\n" : customSource);
        }
        volatile String failPath;
        volatile String unavailablePath;
        volatile int methodModules = 20;
        volatile String baseLanguage = "English";
        volatile List<String> family = List.of("base", "ext");
        volatile SemanticJobSource source;
        volatile Runnable drain;
        volatile Runnable expiry;
        volatile Thread leaseOwner;
        volatile Thread leaseCloser;

        java.nio.file.Path projectRoot;
        public java.nio.file.Path projectRoot(String p) { return projectRoot == null ? null : projectRoot.resolve(p); }

        Host(boolean block) { this.block = block; }
        public <T> T readBatch(String p, String n, BiFunction<IBmTransaction,IProgressMonitor,T> f) {
            throw new UnsupportedOperationException();
        }
        volatile boolean loading, blockResolution;
        final Set<Thread> projectCallers = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final AtomicInteger leased = new AtomicInteger();
        public List<String> workspaceProjects() {
            projectCallers.add(Thread.currentThread());
            if (loading) { throw new IllegalStateException("retry later"); }
            if (blockResolution) {
                resolving.countDown();
                try { if (!resolve.await(20, TimeUnit.SECONDS)) { throw new IllegalStateException("Test timeout"); } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            return family;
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
                IntStream.range(0, methodModules).mapToObj(i -> p.equals("external")
                    ? "ExternalDataProcessors/M" + i + "/ObjectModule.bsl" : "CommonModules/M" + i + "/Module.bsl").toList());
        }
        public boolean oldCommentFormat(String p) { return false; }
        public Module loadModule(String p, String path) {
            if (fatal) { throw new StackOverflowError("synthetic fatal"); }
            if (failLoad || path.equals(failPath)) { throw new NullPointerException("Synthetic load failure"); }
            if (path.equals(unavailablePath)) { return null; }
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
            return (Module) parser.parse(new StringReader(sourceFor(p, path))).getRootASTElement();
        }
        public ModuleFingerprint moduleFingerprint(String p, String path) {
            if (!fingerprints) { return null; }
            String source = sourceFor(p, path);
            String hash = MethodExtractor.hash(source);
            return new ModuleFingerprint(hash, hash, "");
        }
        /** One permit per indexing pass that took its lease. */
        final java.util.concurrent.Semaphore passStarted = new java.util.concurrent.Semaphore(0);
        volatile String busy;
        @Override public String busyReason() { return busy; }
        public Kind kind() { return Kind.HEADLESS; }
        public Registration registerJobSource(SemanticJobSource s) { source = s; return () -> source = null; }
        public Registration acquireLease(Duration d, Runnable r) {
            expiry = r;
            leased.incrementAndGet();
            passStarted.release();
            leaseOwner = Thread.currentThread();
            leases.incrementAndGet();
            return () -> {
                leaseCloser = Thread.currentThread();
                leases.decrementAndGet();
            };
        }
        public Registration registerPreDrain(Runnable r) { drain = r; return () -> drain = null; }
    }

    private static boolean sleep(long millis) throws InterruptedException { Thread.sleep(millis); return true; }

    private static SearchRequest request()
    {
        return new SearchRequest(Set.of(), "FindProduct", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, true,
            SemanticSearchService.MAX_TOP);
    }

    private static SearchRequest folderRequest(String word) {
        return new SearchRequest(Set.of(), word, Set.of(), Visibility.all, true, Set.of(Source.documentation), 10, 0, true,
            SemanticSearchService.MAX_TOP);
    }

    private static void awaitFolderRefresh(KeywordSearchService service) throws Exception {
        service.refreshFolders();
        String id = service.status().jobId();
        if (id != null) {
            var done = service.await(id, 30000);
            assertEquals(done.errorMessage(), State.DONE, done.state());
        }
    }

    @Test(timeout = 120_000) public void automaticRefreshWaitsForABusyHostOnlyUpToTheBound() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, clock::get)) {
            host.busy = "project base is building";
            String first = service.start();
            assertEquals("An explicit start is never deferred", State.DONE, service.await(first, 30000).state());
            assertEquals(1, host.leased.get());
            service.changed(Set.of("base"));
            host.projectCallers.clear();
            service.refreshChanged();
            // An automatic pass resolves the projects first; a deferred one must not reach that.
            assertFalse(host.projectCallers.contains(Thread.currentThread()));
            assertNull(service.status().jobId());
            clock.addAndGet(RefreshDeferral.MAX_MS);
            service.refreshChanged();
            // Signalled by the pass itself; the method's own JUnit timeout is the only clock.
            host.passStarted.acquire(2);
            assertEquals("The bound is reached: the refresh runs although EDT is still busy", 2, host.leased.get());
        }
    }

    @Test public void folderRefreshSkipsABusyTickOnlyUpToTheBound() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        host.projectRoot = temp.newFolder().toPath();
        var docs = java.nio.file.Files.createDirectories(host.projectRoot.resolve("base/docs"));
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "firstneedle");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", "docs", "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, clock::get)) {
            String first = service.start();
            assertEquals(State.DONE, service.await(first, 30000).state());
            var stamp = java.nio.file.Files.getLastModifiedTime(doc).toMillis();
            java.nio.file.Files.writeString(doc, "secondneedle");
            java.nio.file.Files.setLastModifiedTime(doc, java.nio.file.attribute.FileTime.fromMillis(stamp + 60_000));
            host.busy = "tool modify_metadata is running";
            host.projectCallers.clear();
            service.refreshFolders();
            assertFalse(host.projectCallers.contains(Thread.currentThread()));
            assertNull(service.status().jobId());
            clock.addAndGet(RefreshDeferral.MAX_MS);
            awaitFolderRefresh(service);
            assertEquals(1, service.search(folderRequest("secondneedle")).total());
        }
    }

    @Test public void aRunningServiceAlreadyOnTheSavedValuesNeedsNoRestart() throws Exception {
        var running = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none", "EDT_MCP_SEMANTIC_DEVICE", "cpu",
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var gpu = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none", "EDT_MCP_SEMANTIC_DEVICE", "gpu",
            "EDT_MCP_SEMANTIC_CACHE_DIR", running.environment().get("EDT_MCP_SEMANTIC_CACHE_DIR")));
        try (var service = new KeywordSearchService(new Host(false), temp.newFolder().toPath(), running)) {
            assertTrue(service.needsRestart(gpu));
            assertTrue(UiState.restartNeeded(running, gpu, service, false));
            assertFalse("switching back to what the service runs on", UiState.restartNeeded(gpu, running, service, false));
        }
    }

    @Test public void swappedFolderSettingsAreNamedInCoverage() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        // Gherkin under the documentation setting and Markdown under the test setting: both sources find nothing.
        var features = temp.newFolder().toPath();
        java.nio.file.Files.writeString(features.resolve("a.feature"), "Feature: Sales");
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("guide.md"), "# Guide");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", features.toString(),
            "EDT_MCP_SEMANTIC_TEST_DIRS", docs.toString(), "EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var sources = service.status().coverage().sources();
            var documentation = sources.stream().filter(c -> c.source() == Source.documentation).findFirst().orElseThrow();
            var tests = sources.stream().filter(c -> c.source() == Source.tests).findFirst().orElseThrow();
            assertTrue(documentation.detail(), documentation.detail().contains("No .md/.markdown files found in"));
            assertTrue(tests.detail(), tests.detail().contains("No .feature files found in"));
            assertTrue(documentation.detail(), documentation.detail().contains("they hold 1 .feature file: the documentation and test folders settings look swapped"));
            assertTrue(tests.detail(), tests.detail().contains("they hold 1 Markdown file: the documentation and test folders settings look swapped")); assertTrue(tests.detail(), tests.detail().contains("; matching files: 0;"));
        }
        // An empty folder is not called swapped.
        var empty = temp.newFolder().toPath();
        var plain = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", empty.toString(), "EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), plain)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var documentation = service.status().coverage().sources().stream().filter(c -> c.source() == Source.documentation).findFirst().orElseThrow();
            assertTrue(documentation.detail(), documentation.detail().contains("check that the documentation folders setting"));
            assertFalse(documentation.detail(), documentation.detail().contains("swapped"));
        }
    }

    @Test public void permanentReadFailureKeepsPriorChunksAndDoesNotScheduleAgain() throws Exception {
        for (boolean resume : List.of(false, true)) {
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 1;
            host.fingerprints = true;
            var docs = temp.newFolder().toPath();
            var doc = java.nio.file.Files.writeString(docs.resolve("blocked.md"), "retainedneedle");
            var root = temp.newFolder().toPath();
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
                "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
            var provider = new VectorLayerTest.Provider();
            var fail = new java.util.concurrent.atomic.AtomicBoolean();
            var opens = new AtomicInteger();
            var clock = new java.util.concurrent.atomic.AtomicLong();
            FolderCorpus.Opener opener = (file, options) -> {
                if (file.equals(doc)) {
                    opens.incrementAndGet();
                    if (fail.get()) { throw new java.nio.file.AccessDeniedException(file.toString(), null, "fixture denial"); }
                }
                return java.nio.file.Files.newInputStream(file, options);
            };
            try (var service = new KeywordSearchService(host, root, settings, clock::get,
                new ProviderFactory.Selection(provider, ""), java.nio.file.Files::walkFileTree, opener)) {
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                if (resume) {
                    // Simulate the committed partial snapshot, with fingerprint and
                    // folder chunk already checkpointed before cancellation.
                    var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
                    var data = new java.util.HashMap<>(index.manifest().data());
                    data.put("complete", "false");
                    try (var build = index.new Build(true)) { build.checkpoint(data); }
                }
                fail.set(true);
                java.nio.file.Files.writeString(doc, "changed but inaccessible");
                int before = host.modules.get();
                var job = service.await(service.start(), 30000);
                assertEquals(job.errorMessage(), State.DONE, job.state());
                assertEquals(before, host.modules.get());
                assertEquals(2, opens.get());
                var result = service.search(folderRequest("retainedneedle"));
                assertEquals(1, result.total());
                var coverage = result.coverage().sources().get(1);
                assertEquals(1, coverage.indexed());
                assertEquals(1, coverage.skipped());
                assertTrue(coverage.detail(), coverage.detail().contains("blocked.md")
                    && coverage.detail().contains("AccessDeniedException") && coverage.detail().contains("fixture denial"));
                assertTrue(result.coverage().message(), result.coverage().message().contains("2/2 documents have vectors"));
                String generation = new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get("generation");
                for (int tick = 0; tick < 3; tick++) { awaitFolderRefresh(service); }
                assertEquals(2, opens.get());
                assertEquals(generation, new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get("generation"));
                // An unrelated change does not reopen a stable failed entry.
                java.nio.file.Files.writeString(docs.resolve("other.md"), "unrelated");
                awaitFolderRefresh(service);
                assertEquals(2, opens.get());
                assertTrue(service.search(folderRequest("retainedneedle")).hits().stream()
                    .anyMatch(hit -> hit.text().contains("retainedneedle")));
                // Explicit start retries it even with an identical stamp.
                fail.set(false);
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                assertEquals(3, opens.get());
                assertEquals(0, service.status().coverage().sources().get(1).skipped());
                assertFalse(service.search(folderRequest("changed")).hits().isEmpty());
                java.nio.file.Files.delete(doc);
                clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
                awaitFolderRefresh(service);
                assertEquals(1, service.status().coverage().sources().get(1).indexed());
            }
        }
    }

    @Test public void firstRunPermanentReadProblemNeverSchedulesAnotherRun() throws Exception {
        for (boolean denied : List.of(true, false)) {
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 1;
            var docs = temp.newFolder().toPath();
            java.nio.file.Files.writeString(docs.resolve("bad.md"), "cannot read");
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
                "EDT_MCP_SEMANTIC_PROVIDER", "none"));
            var opens = new AtomicInteger();
            FolderCorpus.Opener opener = (file, options) -> {
                opens.incrementAndGet();
                if (denied) { throw new java.nio.file.AccessDeniedException(file.toString()); }
                throw new java.io.IOException("sharing violation");
            };
            try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
                new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                for (int tick = 0; tick < 3; tick++) { awaitFolderRefresh(service); }
                assertEquals(1, opens.get());
                assertEquals(1, host.modules.get());
                var coverage = service.status().coverage().sources().get(1);
                assertEquals(1, coverage.skipped());
                assertTrue(coverage.detail(), coverage.detail().contains("bad.md")
                    && coverage.detail().contains(denied ? "AccessDeniedException" : "sharing violation"));
            }
        }
    }

    @Test public void automaticStampHitSkipsReadButExplicitStartHashesPreservedStamp() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "originalneedle");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var opens = new AtomicInteger();
        FolderCorpus.Opener opener = (file, options) -> {
            opens.incrementAndGet();
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, opens.get());
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(1, opens.get());
            assertEquals(1, service.search(folderRequest("originalneedle")).total());
            var stamp = java.nio.file.Files.getLastModifiedTime(doc);
            java.nio.file.Files.writeString(doc, "replacedneedle");
            java.nio.file.Files.setLastModifiedTime(doc, stamp);
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(1, opens.get());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, opens.get());
            assertEquals(0, service.search(folderRequest("originalneedle")).total());
            assertEquals(1, service.search(folderRequest("replacedneedle")).total());
        }
    }

    @Test public void folderChangeObservedDuringARunGetsItsOwnPass() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        host.projectRoot = temp.newFolder().toPath();
        var docs = java.nio.file.Files.createDirectories(host.projectRoot.resolve("base/docs"));
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "originalneedle");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", "docs", "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.blockEnumeration = true;
            String running = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var stamp = java.nio.file.Files.getLastModifiedTime(doc);
                java.nio.file.Files.writeString(doc, "replacedneedle");
                java.nio.file.Files.setLastModifiedTime(doc, stamp);
                service.changed(Set.of("base"), Set.of(doc));
                Thread.sleep(2500); // The debounced refresh joins the running pass.
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(running, 30000).state());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (service.search(folderRequest("replacedneedle")).total() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertEquals("A save during a run must not leave the old text searchable", 0,
                service.search(folderRequest("originalneedle")).total());
            assertEquals(1, service.search(folderRequest("replacedneedle")).total());
        }
    }

    @Test public void observedFolderChangeRehashesPreservedStamp() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        host.projectRoot = temp.newFolder().toPath();
        var docs = java.nio.file.Files.createDirectories(host.projectRoot.resolve("base/docs"));
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "originalneedle");
        var unchanged = java.nio.file.Files.writeString(docs.resolve("b.md"), "otherneedle");
        var feature = java.nio.file.Files.writeString(docs.resolve("a.feature"), "Feature: oldtestneedle\nScenario: S\n  Given a step\n");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", "docs",
            "EDT_MCP_SEMANTIC_TEST_DIRS", "docs", "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        var opened = java.util.Collections.synchronizedList(new java.util.ArrayList<java.nio.file.Path>());
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree,
            (file, options) -> { opened.add(file); return java.nio.file.Files.newInputStream(file, options); })) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertTrue(service.configuredFolderFile("md", doc, "base"));
            assertTrue(service.configuredFolderFile("feature", feature, "base"));
            var oldTest = new SearchRequest(Set.of(), "oldtestneedle", Set.of(), Visibility.all, false, Set.of(Source.tests), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            var newTest = new SearchRequest(Set.of(), "newtestneedle", Set.of(), Visibility.all, false, Set.of(Source.tests), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertTrue(service.search(oldTest).total() > 0);
            String before = index.summary().data().get("generation");
            var stamp = java.nio.file.Files.getLastModifiedTime(doc);
            java.nio.file.Files.writeString(doc, "replacedneedle");
            java.nio.file.Files.setLastModifiedTime(doc, stamp);
            var featureStamp = java.nio.file.Files.getLastModifiedTime(feature);
            java.nio.file.Files.writeString(feature, "Feature: newtestneedle\nScenario: S\n  Given a step\n");
            java.nio.file.Files.setLastModifiedTime(feature, featureStamp);
            opened.clear();
            service.changed(Set.of("base"), Set.of(doc, feature));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (before.equals(index.summary().data().get("generation")) && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertNotEquals(before, index.summary().data().get("generation"));
            assertEquals("Observed content change must not retain old chunks", 0, service.search(folderRequest("originalneedle")).total());
            assertEquals(1, service.search(folderRequest("replacedneedle")).total());
            assertEquals(0, service.search(oldTest).total());
            assertTrue(service.search(newTest).total() > 0);
            assertTrue(opened.toString(), opened.contains(doc) && opened.contains(feature));
            assertFalse(opened.toString(), opened.contains(unchanged));
        }
    }

    @Test public void changedDuringReadGetsOneMoreJobAfterSettling() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("changing.md"), "initial");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var opens = new AtomicInteger();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        FolderCorpus.Opener opener = (file, options) -> {
            int n = opens.incrementAndGet();
            if (n <= 2) {
                java.nio.file.Files.writeString(file, n == 1 ? "changed once" : "settledneedle final contents");
            }
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, root, settings, clock::get,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, opens.get());
            awaitFolderRefresh(service);
            assertEquals(2, opens.get());
            assertEquals(2, host.modules.get());
            clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
            awaitFolderRefresh(service);
            assertEquals(3, opens.get());
            assertEquals(1, service.search(folderRequest("settledneedle")).total());
            assertEquals(0, service.status().coverage().sources().get(1).skipped());
            for (int tick = 0; tick < 3; tick++) {
                clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
                awaitFolderRefresh(service);
            }
            assertEquals(3, opens.get());
            assertEquals(3, host.modules.get());
        }
    }

    @Test public void folderFileChangedDuringReadKeepsTheIndexMarkedForIndexing() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("moving.md"), "movingneedle");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var opens = new AtomicInteger();
        FolderCorpus.Opener opener = (file, options) -> {
            if (opens.incrementAndGet() == 2) { java.nio.file.Files.writeString(file, "changed while being read"); }
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.search(folderRequest("movingneedle")).total());
            var freshness = service.status().coverage().freshness();
            assertEquals(freshness.reasons().toString(), FreshnessState.needsIndexing, freshness.state());
            assertTrue(freshness.reasons().toString(),
                freshness.reasons().contains("1 documentation file changed or could not be read during the last pass; their previous chunks are kept"));
        }
    }

    @Test public void oversizedFolderFileIsAnExclusionNotAReasonToIndex() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("small.md"), "smallneedle");
        java.nio.file.Files.write(docs.resolve("huge.md"), new byte[(int) FolderCorpus.maxBytes(Source.documentation) + 1]);
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var freshness = service.status().coverage().freshness();
            assertEquals(freshness.reasons().toString(), FreshnessState.upToDate, freshness.state());
        }
    }

    @Test public void retryFindingFileDeletedAfterEnumerationDropsIt() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("deleted.md"), "deletedneedle");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var opens = new AtomicInteger();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        FolderCorpus.Opener opener = (file, options) -> {
            int n = opens.incrementAndGet();
            if (n == 2) { java.nio.file.Files.writeString(file, "changed during the second start"); }
            if (n == 3) { java.nio.file.Files.delete(file); }
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, root, settings, clock::get,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.search(folderRequest("deletedneedle")).total());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, opens.get());
            assertEquals(1, service.search(folderRequest("deletedneedle")).total());
            awaitFolderRefresh(service);
            assertEquals(3, opens.get());
            assertFalse(java.nio.file.Files.exists(doc));
            assertEquals(3, host.modules.get());
            awaitFolderRefresh(service);
            assertEquals(3, host.modules.get()); // Still rate limited.
            clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
            awaitFolderRefresh(service);
            awaitFolderRefresh(service);
            assertEquals(0, service.search(folderRequest("deletedneedle")).total());
            assertEquals(0, service.status().coverage().sources().get(1).indexed());
            assertEquals(4, host.modules.get());
            for (int tick = 0; tick < 3; tick++) {
                clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
                awaitFolderRefresh(service);
            }
            assertEquals(3, opens.get());
            assertEquals(4, host.modules.get());
        }
    }

    @Test public void oldFolderConfigTriggersRateLimitedAutomaticRebuild() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("guide.md"), "upgradeneedle");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, root, settings, clock::get,
            new ProviderFactory.Selection(null, "none"))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.search(folderRequest("upgradeneedle")).total());
            var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
            for (int round = 0; round < 2; round++) {
                var data = new java.util.HashMap<>(index.manifest().data());
                data.put("documentation:config", "old-config");
                try (var build = index.new Build(true)) { build.checkpoint(data); }
                assertEquals(0, service.search(folderRequest("upgradeneedle")).total());
                if (round == 1) {
                    awaitFolderRefresh(service);
                    assertEquals(2, host.modules.get());
                    assertEquals(0, service.search(folderRequest("upgradeneedle")).total());
                    clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
                }
                awaitFolderRefresh(service);
                assertEquals(1, service.search(folderRequest("upgradeneedle")).total());
                assertEquals(round + 2, host.modules.get());
            }
            clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
            awaitFolderRefresh(service);
            assertEquals(3, host.modules.get());
        }
    }

    @Test public void folderChurnIsRateLimitedButMethodRefreshIsNot() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("changing.md"), "initial");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, clock::get)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            for (int tick = 1; tick <= 7; tick++) {
                clock.set(TimeUnit.MINUTES.toMillis(10 * tick));
                java.nio.file.Files.writeString(doc, "churning ".repeat(tick + 1));
                awaitFolderRefresh(service);
                assertEquals("tick " + tick, 2 + (tick - 1) / 3, host.modules.get());
            }
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(5, host.modules.get());
        }
    }

    @Test public void sharingViolationGetsBoundedAutomaticRetry() throws Exception {
        for (String reason : List.of("The process cannot access the file because it is being used by another process",
            "The process cannot access the file because another process has locked a portion of the file")) {
            sharingViolationGetsBoundedAutomaticRetry(reason);
        }
    }

    @Test public void russianSharingViolationGetsBoundedAutomaticRetry() throws Exception {
        sharingViolationGetsBoundedAutomaticRetry("\u041f\u0440\u043e\u0446\u0435\u0441\u0441 \u043d\u0435 \u043c\u043e\u0436\u0435\u0442 "
            + "\u043f\u043e\u043b\u0443\u0447\u0438\u0442\u044c \u0434\u043e\u0441\u0442\u0443\u043f \u043a "
            + "\u0444\u0430\u0439\u043b\u0443, \u0442\u0430\u043a \u043a\u0430\u043a \u044d\u0442\u043e\u0442 "
            + "\u0444\u0430\u0439\u043b \u0437\u0430\u043d\u044f\u0442 \u0434\u0440\u0443\u0433\u0438\u043c "
            + "\u043f\u0440\u043e\u0446\u0435\u0441\u0441\u043e\u043c");
    }

    @Test public void russianLockViolationGetsBoundedAutomaticRetry() throws Exception {
        sharingViolationGetsBoundedAutomaticRetry("\u041f\u0440\u043e\u0446\u0435\u0441\u0441 \u043d\u0435 \u043c\u043e\u0436\u0435\u0442 "
            + "\u043f\u043e\u043b\u0443\u0447\u0438\u0442\u044c \u0434\u043e\u0441\u0442\u0443\u043f \u043a "
            + "\u0444\u0430\u0439\u043b\u0443, \u0442\u0430\u043a \u043a\u0430\u043a \u0447\u0430\u0441\u0442\u044c "
            + "\u044d\u0442\u043e\u0433\u043e \u0444\u0430\u0439\u043b\u0430 "
            + "\u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u043d\u0430 "
            + "\u0434\u0440\u0443\u0433\u0438\u043c \u043f\u0440\u043e\u0446\u0435\u0441\u0441\u043e\u043c");
    }

    private void sharingViolationGetsBoundedAutomaticRetry(String reason) throws Exception {
        for (boolean settles : List.of(true, false)) {
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 0;
            var docs = temp.newFolder().toPath();
            java.nio.file.Files.writeString(docs.resolve("locked.md"), "recoveredneedle");
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
                "EDT_MCP_SEMANTIC_PROVIDER", "none"));
            var clock = new java.util.concurrent.atomic.AtomicLong();
            var opens = new AtomicInteger();
            FolderCorpus.Opener opener = (file, options) -> {
                if (opens.incrementAndGet() == 1 || !settles) {
                    throw new java.nio.file.FileSystemException(file.toString(), null, reason);
                }
                return java.nio.file.Files.newInputStream(file, options);
            };
            try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, clock::get,
                new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                awaitFolderRefresh(service);
                assertEquals(2, opens.get());
                assertEquals(settles ? 1 : 0, service.search(folderRequest("recoveredneedle")).total());
                for (int tick = 0; tick < 3; tick++) {
                    clock.addAndGet(TimeUnit.MINUTES.toMillis(30));
                    awaitFolderRefresh(service);
                }
                assertEquals(2, opens.get());
            }
        }
    }

    @Test public void oversizeDropsChunksButNulPlaceholderRetainsThem() throws Exception {
        policyRejectionDropsChunksButNulPlaceholderRetainsThem(true);
    }

    @Test public void decodeFailureDropsChunksButNulPlaceholderRetainsThem() throws Exception {
        policyRejectionDropsChunksButNulPlaceholderRetainsThem(false);
    }

    private void policyRejectionDropsChunksButNulPlaceholderRetainsThem(boolean oversize) throws Exception {
        for (boolean resume : List.of(false, true)) {
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 0;
            var docs = temp.newFolder().toPath();
            var rejected = java.nio.file.Files.writeString(docs.resolve("rejected.md"), "rejectedneedle");
            var nul = java.nio.file.Files.writeString(docs.resolve("nul.md"), "placeholderneedle");
            var root = temp.newFolder().toPath();
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
                "EDT_MCP_SEMANTIC_PROVIDER", "none"));
            try (var service = new KeywordSearchService(host, root, settings)) {
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                assertEquals(2, service.status().coverage().sources().get(1).indexed());
                if (resume) {
                    var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
                    var data = new java.util.HashMap<>(index.manifest().data());
                    data.put("complete", "false");
                    try (var build = index.new Build(true)) { build.checkpoint(data); }
                }
                java.nio.file.Files.write(rejected, oversize ? new byte[FolderCorpus.MAX_BYTES + 1] : new byte[] {(byte) 0xff});
                java.nio.file.Files.write(nul, new byte[64]);
                assertEquals(State.DONE, service.await(service.start(), 30000).state());
                assertEquals(0, service.search(folderRequest("rejectedneedle")).total());
                assertEquals(1, service.search(folderRequest("placeholderneedle")).total());
                var coverage = service.status().coverage().sources().get(1);
                assertEquals(1, coverage.indexed());
                assertEquals(2, coverage.skipped());
            }
        }
    }

    @Test public void unreadableChunksGetVectorsUnderNewIdentity() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("blocked.md"), "retainedneedle");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new VectorLayerTest.Provider();
        var fail = new java.util.concurrent.atomic.AtomicBoolean();
        FolderCorpus.Opener opener = (file, options) -> {
            if (fail.get()) { throw new java.nio.file.AccessDeniedException(file.toString()); }
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals("1", new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get("vectorCount"));
            fail.set(true);
            java.nio.file.Files.writeString(doc, "now unreadable contents");
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.status().coverage().sources().get(1).skipped());
            assertEquals("1", new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get("vectorCount"));
        }
        String previousIdentity = new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get("vectorIdentity");
        var newProvider = new VectorLayerTest.Provider() {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("new-test", "q:", "d:", "mean", 3, 2, "r", "");
            }
        };
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(newProvider, ""), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            var summary = new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data();
            assertNotEquals(previousIdentity, summary.get("vectorIdentity"));
            assertEquals("1", summary.get("vectorCount"));
            assertEquals(1, service.search(folderRequest("retainedneedle")).total());
            assertTrue(newProvider.observed.stream().anyMatch(t -> t.contains("retainedneedle")));
        }
    }

    @Test public void unchangedHardLinkAndStampHitAvoidReadingAgain() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        var original = java.nio.file.Files.writeString(docs.resolve("original.txt"), "old");
        var link = docs.resolve("linked.md");
        try { java.nio.file.Files.createLink(link, original); }
        catch (java.io.IOException | UnsupportedOperationException e) { org.junit.Assume.assumeNoException(e); }
        java.nio.file.Files.writeString(original, "hardlinkneedle longer");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var opens = new AtomicInteger();
        FolderCorpus.Opener opener = (file, options) -> {
            opens.incrementAndGet();
            return java.nio.file.Files.newInputStream(file, options);
        };
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"), java.nio.file.Files::walkFileTree, opener)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.search(folderRequest("hardlinkneedle")).total());
            for (int tick = 0; tick < 3; tick++) { awaitFolderRefresh(service); }
            assertEquals(1, opens.get());
            assertEquals(1, host.modules.get());
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(1, opens.get()); // automatic rebuild, same stamp, stored chunk
            java.nio.file.Files.writeString(original, "newhardlinkneedle different length");
            awaitFolderRefresh(service);
            assertEquals(2, opens.get());
            assertEquals(1, service.search(folderRequest("newhardlinkneedle")).total());
        }
    }

    @Test public void problemSummaryIsBoundedButCoverageCountIsExact() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        for (int i = 0; i < 15; i++) {
            java.nio.file.Files.write(docs.resolve(String.format("problem-%02d.md", i)), new byte[] {(byte) 0xff});
            java.nio.file.Files.createDirectory(docs.resolve(String.format(".hidden-%02d", i)));
        }
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(host, root, settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var summary = new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data();
            for (String key : List.of("documentation:missing", "documentation:problems")) {
                assertTrue(summary.get(key), summary.get(key).endsWith("and 5 more"));
                assertFalse(summary.get(key), summary.get(key).contains("-14"));
            }
            assertEquals("15", summary.get("documentation:missingCount"));
            assertEquals("15", summary.get("documentation:decode"));
            var coverage = service.status().coverage().sources().get(1);
            assertEquals(30, coverage.skipped());
            assertFalse(coverage.detail(), coverage.detail().contains("-14"));
        }
    }

    @Test public void folderSourcesHeadlessReconcileAndFilterBothLayers() throws Exception {
        var host = new Host(false);
        host.family = List.of("base", "ext");
        host.methodModules = 0;
        host.projectRoot = temp.newFolder().toPath();
        var docs = java.nio.file.Files.createDirectories(host.projectRoot.resolve("base/docs"));
        java.nio.file.Files.createDirectories(host.projectRoot.resolve("ext/docs"));
        var tests = temp.newFolder().toPath();
        var doc = docs.resolve("Guide.MD");
        var feature = tests.resolve("orders.feature");
        java.nio.file.Files.writeString(doc, "# Documentation\nquartzfication");
        java.nio.file.Files.writeString(feature, "Feature: Orders\n@smoke\nScenario: Purchase\n# quartzfication of the order\nGiven an order");
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", "docs",
            "EDT_MCP_SEMANTIC_TEST_DIRS", tests.toString(), "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(2, provider.observed.stream().filter(s -> s.startsWith("d:") && s.contains("quartzfication")).count());
            var docsRequest = new SearchRequest(Set.of(), "quartzfication", Set.of(ModuleKind.form),
                Visibility.internalApi, false, Set.of(Source.documentation), 10, 0, false, SemanticSearchService.MAX_TOP);
            var testsRequest = new SearchRequest(Set.of(), "quartzfication", Set.of(ModuleKind.form),
                Visibility.internalApi, false, Set.of(Source.tests), 10, 0, false, SemanticSearchService.MAX_TOP);
            var result = service.search(docsRequest);
            assertEquals(1, result.total());
            assertEquals(List.of("Guide.MD", "Documentation"), ((DocumentationHit) result.hits().get(0)).headings());
            assertEquals(1, result.coverage().sources().get(1).indexed());
            assertEquals(1, result.coverage().sources().get(2).indexed());
            assertEquals(0, result.coverage().sources().get(0).indexed());
            var hit = (TestHit) service.search(testsRequest).hits().get(0);
            assertEquals("Purchase", hit.scenario());
            var dense = service.search(new SearchRequest(Set.of(), "несуществующееслово", Set.of(ModuleKind.form),
                Visibility.internalApi, false, Set.of(Source.documentation, Source.tests), 10, 0, false,
                SemanticSearchService.MAX_TOP));
            assertEquals(2, dense.total());
            assertEquals(Set.of(Source.documentation, Source.tests), dense.hits().stream().map(Hit::source)
                .collect(java.util.stream.Collectors.toSet()));
            assertTrue(dense.coverage().message().contains("Dense (KNN)"));
            assertEquals(List.of("@smoke"), hit.tags());
            assertTrue(result.coverage().message().contains("2/2 documents have vectors"));
            provider.observed.clear();
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertFalse(provider.observed.stream().anyMatch(s -> s.startsWith("d:") && s.contains("quartzfication")));
            java.nio.file.Files.writeString(doc, "# Documentation\nnewquartz");
            java.nio.file.Files.delete(feature);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, provider.observed.stream().filter(s -> s.startsWith("d:") && s.contains("newquartz")).count());
            assertEquals(0, service.search(testsRequest).total());
            assertEquals(0, service.status().coverage().sources().get(2).indexed());
            assertTrue(service.search(docsRequest).hits().get(0).text().contains("newquartz"));
        }
    }

    @Test public void folderChurnWhileMethodsLoadKeepsMethodGeneration() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        var docs = temp.newFolder().toPath();
        var modified = java.nio.file.Files.writeString(docs.resolve("modified.md"), "oldword");
        var deleted = java.nio.file.Files.writeString(docs.resolve("deleted.md"), "deletedword");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings)) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                java.nio.file.Files.writeString(modified, "newword longer");
                java.nio.file.Files.delete(deleted);
            } finally { host.resume.countDown(); }
            var done = service.await(id, 30000);
            assertEquals(done.errorMessage(), State.DONE, done.state());
            var coverage = service.status().coverage();
            assertEquals(20, coverage.sources().get(0).indexed());
            var folder = coverage.sources().get(1);
            assertEquals(2, folder.skipped());
            assertTrue(folder.detail(), folder.detail().contains("modified.md") && folder.detail().contains("changed"));
            assertTrue(folder.detail(), folder.detail().contains("deleted.md") && folder.detail().contains("NoSuchFileException"));
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.status().coverage().sources().get(1).indexed());
        }
    }

    @Test public void editedDocDoesNotDiscardMethodCheckpoint() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        host.fingerprints = true;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "oldword");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        try (var service = new KeywordSearchService(host, root, settings)) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
        }
        java.nio.file.Files.writeString(doc, "different newer word");
        try (var service = new KeywordSearchService(host, root, settings)) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(20, host.modules.get());
            assertEquals(20, service.status().coverage().sources().get(0).indexed());
            assertEquals(1, service.status().coverage().sources().get(1).indexed());
        }
    }

    @Test public void incompleteSubtreeRetainsPublishedChunksAndCountsDenial() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        var denied = java.nio.file.Files.createDirectory(docs.resolve("denied"));
        java.nio.file.Files.writeString(denied.resolve("keep.md"), "retainedneedle");
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        var provider = new VectorLayerTest.Provider();
        var fail = new java.util.concurrent.atomic.AtomicBoolean();
        FolderCorpus.Walker walker = (folder, visitor) -> {
            if (fail.get()) {
                visitor.visitFileFailed(denied, new java.nio.file.AccessDeniedException(denied.toString()));
            } else { java.nio.file.Files.walkFileTree(folder, visitor); }
        };
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""), walker)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            fail.set(true);
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var result = service.search(new SearchRequest(Set.of(), "retainedneedle", Set.of(), Visibility.all,
                true, Set.of(Source.documentation), 10, 0, false, SemanticSearchService.MAX_TOP));
            assertEquals(1, result.total());
            var coverage = result.coverage().sources().get(1);
            assertEquals(1, coverage.skipped());
            assertTrue(coverage.detail(), coverage.detail().contains("denied") && coverage.detail().contains("AccessDeniedException"));
            assertEquals(1, result.coverage().sources().get(0).indexed());
            assertTrue(coverage.detail(), coverage.detail().contains("retained files in incomplete subtrees: 1"));
            assertTrue(result.coverage().message(), result.coverage().message().contains("2/2 documents have vectors"));
        }
    }

    @Test public void russianFolderLanguageRoutesIndependentlyOfEnglishCode() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        java.nio.file.Files.writeString(docs.resolve("ru.md"), "# Заказы\nПоиск русского документа");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new VectorLayerTest.Provider();
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var result = service.search(new SearchRequest(Set.of(), "русского документа", Set.of(), Visibility.all,
                true, Set.of(Source.documentation), 10, 0, true, SemanticSearchService.MAX_TOP));
            assertEquals(1, result.total());
            assertTrue(result.coverage().message(), result.coverage().message().contains("Hybrid (RRF)"));

        }
    }

    @Test public void folderChurnAfterEmbeddingIsRemovedWithoutFailingRun() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var docs = temp.newFolder().toPath();
        var file = java.nio.file.Files.writeString(docs.resolve("a.md"), "mutatedafterembedding");
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.stream().anyMatch(t -> t.contains("mutatedafterembedding"))) {
                    java.nio.file.Files.writeString(file, "updated longer document");
                }
                return super.rawEmbed(texts);
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var status = service.status().coverage();
            assertEquals(1, status.sources().get(0).indexed());
            assertEquals(0, status.sources().get(1).indexed());
            assertEquals(1, status.sources().get(1).skipped());
            assertTrue(status.message(), status.message().contains("1/1 methods have vectors"));
        }
    }

    @Test public void folderWalkVisitorTerminatesOnCancellation() throws Exception {
        var host = new Host(false);
        var docs = temp.newFolder().toPath();
        var file = java.nio.file.Files.writeString(docs.resolve("a.md"), "contents");
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var attrs = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        var scan = FolderCorpus.scan(host, List.of("base"), Source.documentation, List.of(docs.toString()), stop::get,
            (folder, visitor) -> {
                stop.set(true);
                assertEquals(java.nio.file.FileVisitResult.TERMINATE, visitor.visitFile(file, attrs));
            });
        assertTrue(scan.files().isEmpty());
    }

    @Test public void folderRefreshSurvivesUncheckedEnumerationFailure() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.loading = true;
            service.refreshFolders();
            host.loading = false;
            java.nio.file.Files.writeString(docs.resolve("a.md"), "added");
            service.refreshFolders();
            String id = service.status().jobId();
            if (id != null) { assertEquals(State.DONE, service.await(id, 30000).state()); }
            assertEquals(1, service.status().coverage().sources().get(1).indexed());
        }
    }

    @Test public void closingDuringFolderWalkTerminatesVisitor() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var file = java.nio.file.Files.writeString(docs.resolve("a.md"), "word");
        var attrs = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        var entered = new CountDownLatch(1);
        var terminated = new java.util.concurrent.atomic.AtomicBoolean();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        FolderCorpus.Walker walker = (folder, visitor) -> {
            entered.countDown();
            for (int i = 0; i < 1000; i++) {
                if (visitor.visitFile(file, attrs) == java.nio.file.FileVisitResult.TERMINATE) {
                    terminated.set(true);
                    return;
                }
                try { Thread.sleep(20); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
        };
        var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "keyword"), walker);
        long start;
        try {
            service.start();
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            start = System.nanoTime();
        } finally { service.close(); }
        assertTrue("close must not wait for all entries", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5000);
        assertTrue(terminated.get());
    }

    @Test public void explicitStartPreemptsScheduledFolderProbe() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var file = java.nio.file.Files.writeString(docs.resolve("a.md"), "contents");
        var attrs = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        var probe = new java.util.concurrent.atomic.AtomicBoolean();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        FolderCorpus.Walker walker = (folder, visitor) -> {
            if (probe.getAndSet(false)) {
                entered.countDown();
                try {
                    if (!proceed.await(10, TimeUnit.SECONDS)) { throw new java.io.IOException("Test timeout"); }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.IOException(e); }
                assertEquals(java.nio.file.FileVisitResult.TERMINATE, visitor.visitFile(file, attrs));
            } else { java.nio.file.Files.walkFileTree(folder, visitor); }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "keyword"), walker)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            // Run the periodic probe now, on the same single worker used by the real schedule.
            var field = KeywordSearchService.class.getDeclaredField("executor");
            field.setAccessible(true);
            var executor = (java.util.concurrent.ScheduledExecutorService) field.get(service);
            probe.set(true);
            var refreshing = executor.submit((Runnable) service::refreshFolders);
            String id;
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                id = service.start();
            } finally { proceed.countDown(); }
            refreshing.get(10, TimeUnit.SECONDS);
            assertEquals(State.DONE, service.await(id, 30000).state());
        }
    }

    @Test public void docOnlyRefreshKeepsMethodsAndTheirVectors() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        host.fingerprints = true;
        var docs = temp.newFolder().toPath();
        var doc = java.nio.file.Files.writeString(docs.resolve("a.md"), "oldnote");
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(),
            "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, host.modules.get());
            provider.observed.clear();
            java.nio.file.Files.writeString(doc, "changednote longer");
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, host.modules.get());
            assertTrue(service.status().coverage().message().contains("3/3 documents have vectors"));
            assertFalse(provider.observed.stream().anyMatch(t -> t.startsWith("d:") && t.contains("FindProduct")));
            assertTrue(provider.observed.stream().anyMatch(t -> t.startsWith("d:") && t.contains("changednote")));
        }
    }

    @Test public void automaticFolderWalkAndRemoteDirtyCapUseSharedJob() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var docs = temp.newFolder().toPath();
        var provider = new VectorLayerTest.Provider() { @Override public boolean remote() { return true; } };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
            "EDT_MCP_SEMANTIC_DOC_DIRS", docs.toString(), "EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP", "1"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            String before = service.status().coverage().message();
            service.refreshFolders();
            assertNull(service.status().jobId());
            assertEquals(before, service.status().coverage().message());
            java.nio.file.Files.writeString(docs.resolve("a.md"), "# First\nuniqueone");
            java.nio.file.Files.writeString(docs.resolve("b.md"), "# Second\nuniquetwo");
            provider.observed.clear();
            var automatic = service.await(service.autoRefresh(), 30000);
            assertEquals(State.CANCELLED, automatic.state());
            assertTrue(service.status().coverage().message().contains("2 dirty documents"));
            assertFalse(provider.observed.stream().anyMatch(s -> s.contains("uniqueone") || s.contains("uniquetwo")));
            assertEquals(0, service.status().coverage().sources().get(1).indexed());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, service.status().coverage().sources().get(1).indexed());
            java.nio.file.Files.delete(docs.resolve("b.md"));
            service.refreshFolders();
            String id = service.status().jobId();
            if (id != null) { assertEquals(State.DONE, service.await(id, 30000).state()); }
            assertEquals(1, service.status().coverage().sources().get(1).indexed());
        }
    }
    @Test public void traversalAndKeywordCoverageAndNoFolders() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 0;
        var dir = temp.newFolder().toPath();
        for (var name : List.of(".git", ".hidden", "node_modules")) {
            var skip = java.nio.file.Files.createDirectory(dir.resolve(name));
            java.nio.file.Files.writeString(skip.resolve("hidden.md"), "unwantedword");
        }
        var nested = java.nio.file.Files.createDirectory(dir.resolve("nested"));
        java.nio.file.Files.writeString(nested.resolve("Good.MARKDOWN"), "\uFEFF# Heading\nsearchneedle");
        java.nio.file.Files.writeString(nested.resolve("Acceptance.FEATURE"), "Feature: Inventory\nScenario: Verify\n  searchneedle description\nGiven stock");
        // Above the Markdown limit: a feature keeps only its titles, so it is still read.
        java.nio.file.Files.writeString(nested.resolve("Large.feature"), "Feature: Load\nScenario: largeneedle import\n"
            + "Given a row\n".repeat(FolderCorpus.MAX_BYTES / 10));
        java.nio.file.Files.writeString(dir.resolve("not-markdown.txt"), "unwantedword");
        java.nio.file.Files.write(dir.resolve("bad.md"), new byte[] {(byte) 0xff});
        try (var big = new java.io.RandomAccessFile(dir.resolve("large.md").toFile(), "rw")) {
            big.setLength(FolderCorpus.MAX_BYTES + 1);
        }
        var outside = temp.newFolder().toPath();
        java.nio.file.Files.writeString(outside.resolve("outside.md"), "unwantedword");
        try {
            java.nio.file.Files.createSymbolicLink(dir.resolve("link"), outside);
            java.nio.file.Files.createSymbolicLink(dir.resolve("link.md"), outside.resolve("outside.md"));
        } catch (java.io.IOException | UnsupportedOperationException e) {
            // Windows without Developer Mode or link privilege cannot create the optional fixture.
        }
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none", "EDT_MCP_SEMANTIC_DOC_DIRS",
            dir.toString(), "EDT_MCP_SEMANTIC_TEST_DIRS", dir.toString(), "EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var root = temp.newFolder().toPath();
        var request = new SearchRequest(Set.of(), "searchneedle", Set.of(ModuleKind.form), Visibility.publicApi,
            false, Set.of(Source.documentation), 10, 0, false, SemanticSearchService.MAX_TOP);
        try (var service = new KeywordSearchService(host, root, settings)) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var result = service.search(request);
            assertEquals(1, result.total());
            assertTrue(result.hits().get(0).location().path().endsWith("Good.MARKDOWN"));
            var testResult = service.search(new SearchRequest(Set.of(), "searchneedle", Set.of(ModuleKind.form),
                Visibility.publicApi, false, Set.of(Source.tests), 10, 0, false, SemanticSearchService.MAX_TOP));
            assertEquals(1, testResult.total());
            assertTrue(testResult.hits().get(0) instanceof TestHit);
            var mixed = service.search(new SearchRequest(Set.of(), "searchneedle", Set.of(ModuleKind.form),
                Visibility.publicApi, false, Set.of(Source.values()), 10, 0, false, SemanticSearchService.MAX_TOP));
            assertEquals(2, mixed.total());
            assertEquals(Set.of(Source.documentation, Source.tests), mixed.hits().stream().map(Hit::source)
                .collect(java.util.stream.Collectors.toSet()));
            assertEquals(0, service.search(new SearchRequest(Set.of(), "searchneedle", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            var coverage = result.coverage().sources().get(1);
            assertEquals(1, coverage.indexed());
            // Three excluded directories, oversize + decode, and each actually
            // created optional symlink (Windows may refuse either creation).
            long links = List.of(dir.resolve("link"), dir.resolve("link.md")).stream()
                .filter(java.nio.file.Files::isSymbolicLink).count();
            assertEquals(coverage.detail(), 5 + links, coverage.skipped());
            assertTrue(coverage.detail().contains("node_modules"));
            assertTrue(coverage.detail().contains("files above 2 MB: 1"));
            var tests = testResult.coverage().sources().get(2);
            assertTrue(tests.detail(), tests.detail().contains("files above 32 MB: 0"));
            assertEquals(1, service.search(new SearchRequest(Set.of(), "largeneedle", Set.of(), Visibility.all,
                true, Set.of(Source.tests), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            assertTrue(coverage.detail().contains("UTF-8 decode failures: 1"));
            assertEquals(0, service.search(new SearchRequest(Set.of(), "unwantedword", Set.of(), Visibility.all,
                true, Set.of(Source.documentation), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            java.nio.file.Files.delete(nested.resolve("Good.MARKDOWN"));
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(0, service.search(request).total());
        }
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(0, service.search(request).total());
            assertTrue(service.search(request).coverage().sources().get(1).detail().contains("no documentation folders configured"));
        }
    }
    @Test public void oversizedCacheIsCompactedAtMostOnceDailyAfterRun() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var cacheRoot = temp.newFolder().toPath();
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cacheRoot.toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var pack = cacheRoot.resolve(provider.descriptor().identity()).resolve("0/vectors.pack");
            long original = java.nio.file.Files.size(pack);
            long oversized = 64L * 1024 * 1024;
            // Simulate a large obsolete tail without constructing 100k documents in unit CI.
            try (var file = new java.io.RandomAccessFile(pack.toFile(), "rw")) { file.setLength(oversized); }
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!java.nio.file.Files.exists(cacheRoot.resolve("last-prune")) && System.nanoTime() < deadline) { Thread.sleep(10); }
            assertEquals(original, java.nio.file.Files.size(pack));
            assertTrue(service.status().coverage().message().contains("1/1 methods have vectors"));
            try (var file = new java.io.RandomAccessFile(pack.toFile(), "rw")) { file.setLength(oversized); }
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals("The shared daily maintenance slot is already used", oversized, java.nio.file.Files.size(pack));
        }
    }
    @Test public void interactiveSearchWaitsForAColdQueryModel() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var query = new SearchRequest(Set.of(), "find existing product", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
            SemanticSearchService.MAX_TOP);
        var cold = new AtomicInteger();
        var waits = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.get(0).startsWith("q:") && cold.getAndDecrement() > 0) {
                    throw EmbeddingProvider.QueryNotReady.starting("Query sidecar is still starting; retry later");
                }
                return super.rawEmbed(texts);
            }
            @Override public boolean awaitQueryReady(java.time.Duration wait, java.util.function.BooleanSupplier superseded) {
                waits.incrementAndGet();
                return !superseded.getAsBoolean();
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            cold.set(1);
            var ui = service.search(query, () -> false);
            assertFalse(ui.coverage().message(), ui.coverage().message().contains("Keyword-only"));
            assertEquals("The view waited once for the starting model", 1, waits.get());
            cold.set(1);
            var tool = service.search(query);
            assertTrue(tool.coverage().message(), tool.coverage().message().startsWith("Dense"));
            assertTrue(tool.hits().get(0).text(), tool.hits().get(0).text().contains("KNN score:"));
            assertEquals(2, waits.get());
            cold.set(2);
            var fallback = service.search(query);
            assertTrue(fallback.coverage().message(), fallback.coverage().message().contains("the query model is starting"));
            assertTrue(service.status().coverage().message(), service.status().coverage().message().startsWith("Vector generation available"));
        }
    }
    @Test public void interactiveFindSimilarWaitsForAColdModel() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        host.customSource = "Procedure FindProduct() Export\nEndProcedure\n";
        var cold = new AtomicInteger();
        var waits = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (cold.getAndDecrement() > 0) { throw EmbeddingProvider.QueryNotReady.starting("Query sidecar is still starting; retry later"); }
                return super.rawEmbed(texts);
            }
            @Override public boolean awaitQueryReady(java.time.Duration wait, java.util.function.BooleanSupplier superseded) {
                waits.incrementAndGet();
                return !superseded.getAsBoolean();
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().getAbsolutePath()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            // A changed description is embedded afresh: the document query meets the cold model.
            host.sourceOverrides.put("base/CommonModules/M0/Module.bsl",
                "// changed description\nProcedure FindProduct() Export\nEndProcedure\n");
            var location = new Location("base", "CommonModules/M0/Module.bsl", 2, 2);
            cold.set(1);
            var ui = service.similar(request(), location, () -> false);
            assertTrue(ui.coverage().message(), ui.coverage().message().startsWith("Dense"));
            assertEquals(1, waits.get());
            cold.set(1);
            var tool = service.similar(request(), location);
            assertTrue(tool.coverage().message(), tool.coverage().message().startsWith("Dense"));
            assertEquals(2, waits.get());
        }
    }
    @Test public void supersededSearchNeverReachesTheQueryProvider() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            provider.observed.clear();
            assertThrows(java.util.concurrent.CancellationException.class, () -> service.search(request(), () -> true));
            assertThrows(java.util.concurrent.CancellationException.class,
                () -> service.similar(request(), new Location("base", "x", 1, 1), () -> true));
            assertTrue("A superseded search must not embed: " + provider.observed, provider.observed.isEmpty());
            // Superseded after the keyword phase began: still before the query slot.
            var calls = new AtomicInteger();
            assertThrows(java.util.concurrent.CancellationException.class,
                () -> service.search(request(), () -> calls.incrementAndGet() > 1));
            assertEquals(2, calls.get());
            assertTrue(provider.observed.toString(), provider.observed.isEmpty());
            var current = service.search(request(), () -> false);
            assertTrue(current.coverage().message(), current.coverage().message().contains("Hybrid (RRF)") || current.coverage().message().contains("Dense (KNN)"));
            assertFalse("The current search embeds its query", provider.observed.isEmpty());
        }
    }

    @Test public void confirmedStartIsNotLostByJoiningANoDownloadPass() throws Exception {
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            String agent = service.start();
            String confirmed;
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                confirmed = service.start(false, true);
                assertNotEquals("A confirmed download queues behind a pass that may not download", agent, confirmed);
                assertEquals("A second confirmation joins the queued pass", confirmed, service.start(false, true));
                assertEquals("An agent start still joins the running pass", agent, service.start());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(agent, 30000).state());
            assertEquals(State.DONE, service.await(confirmed, 30000).state());
        }
    }

    @Test public void retryingIncompleteDownloadsNeverOpensSidecarBreaker() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, 1);
            try (var out = exchange.getResponseBody()) { out.write(42); }
        });
        server.start();
        var store = new ModelStore(temp.newFolder().toPath(), false, "http://127.0.0.1:" + server.getAddress().getPort(),
            java.net.http.HttpClient.newHttpClient(), ModelStore.ASSETS);
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new SidecarEmbeddingProvider(List.of("unused"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            for (int i = 0; i < 3; i++) {
                assertEquals(State.DONE, service.await(service.start(false, true), 30000).state());
                assertEquals(1, service.search(request()).total());
            }
            assertEquals(3, requests.get());
            assertFalse(provider.status(), provider.status().contains("breaker open"));
            assertTrue(provider.status(), provider.status().contains("Incomplete model download"));
            String message = service.status().coverage().message();
            assertFalse(message, message.contains("not installed"));
        } finally { server.stop(0); }
    }

    @Test public void explicitIndexRepairsManagedModelAfterIdentityFailure() throws Exception {
        var folder = temp.newFolder().toPath();
        var modelFile = folder.resolve(ModelStore.MODEL);
        var assets = new java.util.ArrayList<ModelStore.Asset>();
        for (var a : ModelStore.ASSETS) {
            var file = folder.resolve(a.name());
            java.nio.file.Files.createDirectories(file.getParent());
            String content = switch (a.name()) {
                case "tokenizer_config.json" -> "{\"pad_token\":\"pad\",\"model_max_length\":512}";
                case "1_Pooling/config.json" -> "{\"pooling_mode\":\"mean\",\"include_prompt\":true}";
                default -> "{}";
            };
            java.nio.file.Files.writeString(file, content);
            assets.add(new ModelStore.Asset(a.name(), java.nio.file.Files.size(file), ModelStore.sha256(file)));
        }
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, 2);
            try (var out = exchange.getResponseBody()) { out.write(new byte[]{'{', '}'}); }
        });
        server.start();
        var store = new ModelStore(folder, false, "http://127.0.0.1:" + server.getAddress().getPort(),
            java.net.http.HttpClient.newHttpClient(), assets);
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new SidecarEmbeddingProvider(List.of(folder.resolve("not-installed-sidecar").toString()), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            java.nio.file.Files.writeString(modelFile, "corrupt");
            assertThrows(java.io.IOException.class, provider::validateIdentity);
            // An agent start never repairs by downloading; only a start the user confirmed does.
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(0, requests.get());
            assertEquals(State.DONE, service.await(service.start(false, true), 30000).state());
            assertEquals(1, requests.get());
            assertEquals(store.expectedHashes(), store.hashes());
            provider.validateIdentity();
            assertEquals(1, service.search(request()).total());
        } finally { server.stop(0); }
    }

    @Test public void keywordGenerationIsReadyWhileDownloadBlocksAndCacheToolsDoNotWait() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            entered.countDown();
            try { release.await(20, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        var store = new ModelStore(temp.newFolder().toPath(), false, "http://127.0.0.1:" + server.getAddress().getPort(),
            java.net.http.HttpClient.newHttpClient(), ModelStore.ASSETS);
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new SidecarEmbeddingProvider(List.of("unused"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis));
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var id = service.start(false, true);
            try {
                assertTrue("Model request did not arrive", entered.await(20, TimeUnit.SECONDS));
                assertEquals("Keyword generation must already be published", 1, service.search(request()).total());
                var export = executor.submit(() -> assertThrows(java.io.IOException.class,
                    () -> service.exportCache(temp.getRoot().toPath().resolve("export"))));
                export.get(3, TimeUnit.SECONDS);
                var imp = executor.submit(() -> assertThrows(java.io.IOException.class,
                    () -> service.importCache(temp.getRoot().toPath().resolve("import"))));
                imp.get(3, TimeUnit.SECONDS);
            } finally { release.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            assertEquals(1, service.search(request()).total());
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }

    @Test public void testJvmUsesIsolatedHome() {
        assertTrue("Semantic tests must use target/test-home, never the real ~/.edt-mcp caches or downloads",
            java.nio.file.Path.of(System.getProperty("user.home")).endsWith("test-home"));
    }

    @Test public void defaultBuiltinAutomaticRefreshAndSearchDoNotDownload() throws Exception {
        defaultBuiltinUsesLocalMirror("auto", false);
    }

    @Test public void agentStartNeverDownloadsAndPointsToTheIdeConfirmation() throws Exception {
        defaultBuiltinUsesLocalMirror("agent", false);
    }

    @Test public void downloadEtaBecomesThePhaseEta() {
        var download = KeywordSearchService.Job.errorPhase(
            "Model preparation: downloading a.zip: 1/9 bytes; 4 bytes/s; ETA 2 s");
        assertEquals("Model preparation: downloading a.zip: 1/9 bytes; 4 bytes/s", download.state());
        assertEquals(Long.valueOf(2), download.etaSeconds());
        assertFalse(download.describe(), download.describe().contains("ETA unavailable"));
        var other = KeywordSearchService.Job.errorPhase("Sidecar/model preparation pending");
        assertEquals("Sidecar/model preparation pending", other.state());
        assertNull(other.etaSeconds());
    }

    @Test public void defaultBuiltinConfirmedStartRequestsPinnedArchiveAndRejectsWrongSha() throws Exception {
        defaultBuiltinUsesLocalMirror("confirmed", false);
    }

    @Test public void stoppingDuringModelDownloadIsNoProblem() throws Exception {
        defaultBuiltinUsesLocalMirror("confirmed", true);
    }

    /** {@code mode}: auto = automatic refresh, agent = API start, confirmed = IDE start with the download accepted. */
    private void defaultBuiltinUsesLocalMirror(String mode, boolean stopDuringDownload) throws Exception {
        boolean explicit = "confirmed".equals(mode);
        testJvmUsesIsolatedHome();
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var root = temp.newFolder().toPath();
        if ("auto".equals(mode)) {
            // Automatic refresh is intentionally limited to already indexed projects.
            try (var initial = new KeywordSearchService(host, root, keywordSettings())) {
                assertEquals(State.DONE, initial.await(initial.start(), 30000).state());
            }
        }
        String assetName = "win32".equals(org.eclipse.core.runtime.Platform.getOS())
            ? "rcore-sidecar-windows-x86_64.zip" : "rcore-sidecar-linux-x86_64.tar.gz";
        var asset = SidecarStore.ASSETS.stream().filter(a -> a.name().equals(assetName)).findFirst().orElseThrow();
        var requests = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                requests.add(path);
                if (!path.equals("/sidecar/" + assetName)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                // Synthetic bytes of the pinned length, never the real archive.
                // Reaching the SHA check proves the pin still applies to mirrors.
                exchange.sendResponseHeaders(200, asset.size());
                byte[] zeros = new byte[65536];
                for (long remaining = asset.size(); remaining > 0; remaining -= zeros.length) {
                    exchange.getResponseBody().write(zeros, 0, (int)Math.min(remaining, zeros.length));
                    if (stopDuringDownload) {
                        exchange.getResponseBody().flush();
                        try { Thread.sleep(200); } catch (InterruptedException e) { return; }
                    }
                }
            } finally { exchange.close(); }
        });
        server.start();
        try {
            String mirror = "http://127.0.0.1:" + server.getAddress().getPort();
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
                "EDT_MCP_SEMANTIC_SIDECAR_MIRROR", mirror + "/sidecar/",
                "EDT_MCP_SEMANTIC_MODEL_MIRROR", mirror + "/model/"));
            assertEquals("builtin", settings.providerKind());
            // A fresh managed home for each case, even on repeated Maven runs.
            // Both stores capture their paths during service construction.
            String home = System.getProperty("user.home");
            KeywordSearchService builtin;
            try {
                System.setProperty("user.home", temp.newFolder("builtin-home").toString());
                builtin = new KeywordSearchService(host, root, settings);
            } finally { System.setProperty("user.home", home); }
            try (var service = builtin) {
                if (stopDuringDownload) {
                    String id = service.start(false, true);
                    long deadline = System.currentTimeMillis() + 30000;
                    while (service.await(id, 100).progress().stream().noneMatch(p -> p.message().contains("Model preparation: downloading"))) {
                        assertTrue("download never started", System.currentTimeMillis() < deadline);
                    }
                    service.cancel(id);
                    var stopped = service.await(id, 30000);
                    assertNotEquals(State.RUNNING, stopped.state());
                    // The stop surfaces as an IOException inside the download; it is no failure.
                    assertNull(service.status().coverage().problem());
                    return;
                }
                var job = service.await(explicit ? service.start(false, true)
                    : "agent".equals(mode) ? service.start() : service.autoRefresh(), 30000);
                assertEquals(job.errorMessage(), State.DONE, job.state());
                var result = service.search(request());
                assertEquals(1, result.total());
                String message = result.coverage().message();
                assertTrue(message, message.contains("Keyword-only"));
                if (explicit) {
                    assertEquals(List.of("/sidecar/" + assetName), requests);
                    assertTrue(message, message.contains("Sidecar SHA-256 mismatch; check mirror"));
                    String problem = service.status().coverage().problem();
                    assertTrue(String.valueOf(problem), problem != null && problem.contains("SHA-256 mismatch"));
                    // The finished job keeps the download stage, once, in its history.
                    assertEquals(job.progress().toString(), 1, job.progress().stream()
                        .filter(p -> p.message().contains("Model preparation: downloading " + assetName)).count());
                } else {
                    assertTrue(message, message.contains(
                        "Built-in engine not downloaded yet: start indexing in EDT and confirm the download"));
                    assertTrue(mode + " start and search must not contact either mirror: " + requests, requests.isEmpty());
                    String problem = service.status().coverage().problem();
                    assertNull("An engine not downloaded yet is the expected state, not a problem: " + problem, problem);
                }
            }
        } finally { server.stop(0); }
    }

    @Test public void carryOverMatchingEmbedHashNeverReembedsAfterCacheClear() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 3;
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            service.clearCache();
            provider.observed.clear();
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertTrue(provider.observed.toString(), provider.observed.stream().noneMatch(t -> t.contains("FindProduct")));
            assertTrue(service.status().coverage().message().contains("3/3 methods have vectors"));
        }
    }

    @Test public void cancellationAtPublicationGateKeepsOldGeneration() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            String before = index.summary().data().get("generation");
            host.customSource = "Procedure QuartzTarget() Export\nEndProcedure\n";
            host.blockEnumeration = true;
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var jobId = new java.util.concurrent.atomic.AtomicReference<String>();
            try (var listener = service.listen(() -> {
                var id = jobId.get();
                if (id == null || entered.getCount() == 0) { return; }
                var snapshot = service.await(id, 0);
                if (snapshot.progress().stream().noneMatch(progress -> progress.message().equals("Publishing generation"))) { return; }
                entered.countDown();
                try { release.await(30, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            })) {
                String job = service.start();
                jobId.set(job);
                try {
                    assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                    host.resume.countDown();
                    assertTrue("Copy completed before commit decision", entered.await(30, TimeUnit.SECONDS));
                    assertEquals(before, index.summary().data().get("generation"));
                    assertEquals(SemanticJobSource.Outcome.TERMINATION_REQUESTED, service.cancel(job).outcome());
                } finally { host.resume.countDown(); release.countDown(); }
                assertEquals(State.CANCELLED, service.await(job, 30000).state());
            }
            assertEquals(before, index.summary().data().get("generation"));
            var old = service.search(request());
            assertEquals(2, old.total());
            assertTrue(old.hits().stream().allMatch(hit -> ((MethodHit)hit).methodName().equals("FindProduct")));
            var changed = new SearchRequest(Set.of(), "QuartzTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(0, service.search(changed).total());
        }
    }

    @Test public void cancellationAfterCommitCannotReportCancelled() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            String before = index.summary().data().get("generation");
            host.customSource = "Procedure QuartzTarget() Export\nEndProcedure\n";
            var field = KeywordSearchService.class.getDeclaredField("ioLock");
            field.setAccessible(true);
            String job;
            synchronized (field.get(service)) {
                job = service.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (before.equals(index.summary().data().get("generation")) && System.nanoTime() < deadline) {
                    Thread.sleep(50);
                }
                assertNotEquals(before, index.summary().data().get("generation"));
                assertEquals(SemanticJobSource.Outcome.ALREADY_COMMITTED, service.cancel(job).outcome());
            }
            assertEquals(State.DONE, service.await(job, 30000).state());
            var changed = new SearchRequest(Set.of(), "QuartzTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            var found = service.search(changed);
            assertEquals(2, found.total());
            assertTrue(found.hits().stream().allMatch(hit -> ((MethodHit)hit).methodName().equals("QuartzTarget")));
        }
    }

    @Test public void generationCommitsWithoutHoldingSearchMonitor() throws Exception {
        var initial = new Host(false);
        initial.family = List.of("base");
        initial.methodModules = 2;
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(initial, root, settings)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(true);
        host.family = List.of("base");
        host.methodModules = 2;
        host.blockAt = 2;
        host.customSource = "Procedure NewProduct() Export\nEndProcedure\n";
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        String before = index.summary().data().get("generation");
        try (var service = new KeywordSearchService(host, root, settings)) {
            var job = service.start();
            var field = KeywordSearchService.class.getDeclaredField("ioLock");
            field.setAccessible(true);
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                synchronized (field.get(service)) {
                    host.resume.countDown();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (before.equals(index.summary().data().get("generation")) && System.nanoTime() < deadline) {
                        Thread.yield();
                    }
                    assertNotEquals("The Lucene commit must not wait for the search monitor", before,
                        index.summary().data().get("generation"));
                }
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(job, 30000).state());
        }
    }
    @Test public void stopDuringProviderCheckIsNotPersistedAsAFailure() throws Exception {
        stopDuringProviderCheck(new EmbeddingProvider.Stopped("Embedding stopped"), null);
    }

    @Test public void failureRaisedBeforeAStopStillCounts() throws Exception {
        // The stop arrives while the real failure propagates; the flag alone must not hide it.
        stopDuringProviderCheck(new java.io.IOException("Sidecar exited"), "Sidecar exited");
    }

    private void stopDuringProviderCheck(java.io.IOException thrown, String expectedProblem) throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var calls = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (calls.getAndIncrement() == 0) {
                    entered.countDown();
                    try { release.await(30, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    throw thrown;
                }
                return super.rawEmbed(texts);
            }
        };
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var id = service.start();
            assertTrue(entered.await(30, TimeUnit.SECONDS));
            service.cancel(id);
            release.countDown();
            assertNotEquals(State.RUNNING, service.await(id, 30000).state());
            assertEquals(expectedProblem, service.status().coverage().problem());
        }
        // After a restart only the persisted reason is left.
        try (var service = new KeywordSearchService(host, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            var coverage = service.status().coverage();
            assertEquals(coverage.message(), expectedProblem, coverage.problem());
        }
    }

    @Test public void queryCanaryFailureDoesNotPoisonRunningWorker() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        var fail = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.get(0).startsWith("q:") && fail.getAndDecrement() > 0) { throw new java.io.IOException("Query timeout"); }
                return super.rawEmbed(texts);
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                fail.set(2);
                assertTrue(service.search(request()).coverage().message().contains("Keyword-only"));
                assertTrue(service.search(request()).coverage().message().contains("Keyword-only"));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            assertTrue(service.status().coverage().message(), service.status().coverage().message().contains("20/20 methods have vectors"));
        }
    }

    @Test public void resumeRetriesOnlySkippedAndChangedModules() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        host.fingerprints = true;
        host.failPath = "CommonModules/M0/Module.bsl";
        host.onLoad = n -> {
            if (n == 2) { host.sourceOverrides.put("base/CommonModules/M1/Module.bsl",
                "Procedure Changed() Export\nEndProcedure\n"); }
        };
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
        try (var service = new KeywordSearchService(host, root, settings)) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(2, service.status().coverage().sources().get(0).skipped());
        }
        host.failPath = null;
        host.onLoad = n -> {};
        int before = host.modules.get();
        try (var service = new KeywordSearchService(host, root, settings)) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(4, host.modules.get() - before);
            assertEquals(0, service.status().coverage().sources().get(0).skipped());
            assertEquals(20, service.status().coverage().sources().get(0).indexed());
        }
    }

    @Test public void partialExtractionDoesNotRestoreDeletedMethods() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        host.customSource = "Procedure FindProduct() Export\nEndProcedure\nProcedure Deleted() Export\nEndProcedure\n";
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure FindProduct() Export\nEndProcedure\nProcedure Broken(";
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(1, service.status().coverage().sources().get(0).indexed());
            assertEquals(1, service.status().coverage().sources().get(0).skipped());
            assertTrue(service.status().coverage().sources().get(0).detail().contains("Partial extraction"));
            assertTrue(service.status().coverage().sources().get(0).detail().contains("Methods skipped in 1 modules: the saved source does not close"));
            assertFalse(service.status().coverage().sources().get(0).detail().contains("fix the module source"));
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
        }
        try (var fresh = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            assertEquals(State.DONE, fresh.await(fresh.start(), 30000).state());
            assertEquals(1, fresh.status().coverage().sources().get(0).indexed());
            assertTrue(fresh.status().coverage().sources().get(0).detail().contains("Partial extraction"));
        }
    }

    @Test public void missingDetailsDoesNotBlockRebuild() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var root = temp.newFolder().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var dir = root.resolve(MethodExtractor.hash(KeywordSearchService.WORKSPACE));
            try (var files = java.nio.file.Files.list(dir)) {
                for (var file : files.filter(p -> p.getFileName().toString().startsWith("semantic-details-")).toList()) {
                    java.nio.file.Files.delete(file);
                }
            }
            var warning = service.status().coverage().message();
            var broken = service.status().coverage().freshness();
            assertEquals(FreshnessState.needsIndexing, broken.state());
            assertTrue(broken.reasons().toString(), broken.reasons().toString().contains("rebuild required"));
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertTrue(warning, warning.contains("details"));
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
        }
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
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var russian = new SearchRequest(Set.of(), "поиск товара", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, true,
                SemanticSearchService.MAX_TOP);
            var english = new SearchRequest(Set.of(), "find product", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            assertTrue(service.search(russian).coverage().message(), service.search(russian).coverage().message().contains("Hybrid (RRF)"));
            assertTrue(service.search(english).coverage().message(), service.search(english).coverage().message().contains("Dense (KNN)"));
            assertEquals(2, service.search(english).total());
            var exact = new SearchRequest(Set.of(), "НайтиТовар", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            assertTrue(service.search(exact).hits().get(0).text().contains("exact-name match"));
            int before = (int) provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count();
            host.customSource = "Процедура НайтиТовар() Экспорт\n  X = 1;\nКонецПроцедуры\n";
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(before, provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count());
            host.customSource = "#Region Internal\nПроцедура НайтиТовар() Экспорт\n  X = 1;\nКонецПроцедуры\n#EndRegion\n";
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(before, provider.observed.stream().filter(t -> t.startsWith("d:") && t.contains("НайтиТовар")).count());
            assertEquals(Long.valueOf(0), service.status().coverage().vectorProgress().embeddedDocuments());
            assertEquals(Long.valueOf(2), service.status().coverage().vectorProgress().cacheHits());
            host.methodModules = 1;
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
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
            assertNull(service.autoRefresh());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure ChangedProduct() Export\nEndProcedure\n";
            int count = provider.observed.size();
            var paused = service.await(service.autoRefresh(), 30000);
            assertEquals(State.CANCELLED, paused.state());
            assertTrue(paused.result().contains("2 dirty documents"));
            assertTrue(paused.result().contains("approximately"));
            assertTrue(provider.observed.subList(count, provider.observed.size()).stream().noneMatch(t -> t.contains("ChangedProduct")));
            assertNull(service.autoRefresh());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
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
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            oldMessage = service.status().coverage().message();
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
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var result = service.search(request());
                assertEquals(40, result.total());
                assertTrue(result.coverage().message(), result.coverage().message().contains("Keyword-only"));
                assertTrue(result.coverage().message().contains("another embedding identity"));
                assertTrue(result.coverage().message().contains(oldMessage.substring(oldMessage.indexOf("Generation "), oldMessage.indexOf("; 100%"))));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            var newResult = service.search(new SearchRequest(Set.of(), "ChangedProduct", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 50, 0, true, SemanticSearchService.MAX_TOP));
            assertEquals(40, newResult.total());
            assertTrue(newResult.coverage().message().contains("Hybrid"));
            assertFalse(newResult.coverage().message().contains(oldMessage.substring(oldMessage.indexOf("Generation "), oldMessage.indexOf("; 100%"))));
        }
    }

    @Test public void vectorsOfAnotherProviderIdentityNeedIndexing() throws Exception
    {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
        }
        var provider = new VectorLayerTest.Provider() {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("other-model", "q:", "d:", "mean", 3, 2, "r2", "");
            }
        };
        try (var service = new KeywordSearchService(host, root, settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var coverage = service.status().coverage();
            assertTrue(coverage.message(), coverage.message().contains("Keyword-only"));
            assertEquals(coverage.freshness().reasons().toString(), FreshnessState.needsIndexing, coverage.freshness().state());
            assertTrue(coverage.freshness().reasons().toString(), coverage.freshness().reasons()
                .contains("vectors belong to another model, revision or provider; searches use keywords until indexing rebuilds them"));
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
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var result = service.search(request());
                assertTrue(result.coverage().message(), result.coverage().message().contains("40%"));
                assertTrue(result.coverage().message().contains("Hybrid"));
                assertEquals(16, result.total());
                clock.set(30_000);
                var progress = service.status().coverage();
                assertEquals(16.0 / 30, progress.keywordProgress().documentsPerSecond(), 0.001);
                assertEquals(16.0 / 30, progress.vectorProgress().documentsPerSecond(), 0.001);
                assertEquals(Long.valueOf(45), progress.vectorProgress().etaSeconds());
                assertEquals(Long.valueOf(16), progress.vectorProgress().embeddedDocuments());
                assertEquals(Long.valueOf(0), progress.vectorProgress().cacheHits());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
        }
    }

    @Test public void similarMethodUsesPublishedVectorWithoutEmbeddingAndExcludesSelf() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        host.customSource = "Procedure FindProduct() Export\nEndProcedure\n";
        var provider = new VectorLayerTest.Provider();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().getAbsolutePath()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.failEnumeration = true; // Find similar must not walk the project tree.
            provider.observed.clear();
            var location = new Location("base", "CommonModules/M0/Module.bsl", 1, 1);
            var result = service.similar(request(), location);
            assertTrue(result.coverage().message(), result.coverage().message().startsWith("Dense"));
            assertTrue("The real reason, not a script mismatch", result.coverage().message()
                .contains("hybrid requested but not applied: find similar ranks by meaning only"));
            assertFalse(result.coverage().message(), result.coverage().message().contains("matches the query script"));
            assertEquals(1, result.hits().size());
            assertEquals("CommonModules/M1/Module.bsl", result.hits().get(0).location().path());
            assertTrue("An indexed document does not call the provider", provider.observed.isEmpty());
            host.sourceOverrides.put("base/CommonModules/M0/Module.bsl",
                "// changed description\nProcedure FindProduct() Export\nEndProcedure\n");
            var changed = service.similar(request(), new Location("base", location.path(), 2, 2));
            assertEquals(1, changed.hits().size());
            assertTrue(provider.observed.stream().anyMatch(s -> s.startsWith("d:") && s.contains("FindProduct")));
            provider.observed.clear();
            host.sourceOverrides.put("base/CommonModules/M0/Module.bsl",
                "Procedure FindProduct() Export\nEndProcedure\nProcedure PrivateMethod()\nEndProcedure\n");
            var unindexed = service.similar(request(), new Location("base", location.path(), 3, 3));
            assertEquals(2, unindexed.hits().size());
            assertTrue(provider.observed.stream().anyMatch(s -> s.startsWith("d:") && s.contains("PrivateMethod")));
        }
    }

    @Test public void unavailableSimilarSourceNeverSuggestsClearingIndex() throws Exception {
        var host = new Host(false);
        host.unavailablePath = "CommonModules/M0/Module.bsl";
        var location = new Location("base", host.unavailablePath, 1, 1);
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            var missing = assertThrows(IllegalStateException.class, () -> service.similar(request(), location));
            assertTrue(missing.getMessage(), missing.getMessage().contains("save it"));
            assertFalse(missing.getMessage(), missing.getMessage().contains("clearIndex"));
            host.unavailablePath = null;
            host.onLoad = n -> { throw new IllegalArgumentException("Module has no source node"); };
            var noNode = assertThrows(IllegalStateException.class, () -> service.similar(request(), location));
            assertTrue(noNode.getMessage(), noNode.getMessage().contains("wait for the project"));
        }
    }

    @Test public void fullBuildAndClear() throws Exception
    {
        var host = new Host(false);
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(Readiness.notIndexed, service.status().coverage().readiness());
            assertEquals(Map.of(), service.status().coverage().codeLanguages());
            String id = service.start();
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
            assertEquals(State.DONE, service.await(service.clearIndex(), 30000).state());
            assertEquals(Readiness.notIndexed, service.status().coverage().readiness());
            assertEquals(Map.of(), service.status().coverage().codeLanguages());
        }
        assertNull(host.source);
        assertNull(host.drain);
    }

    @Test public void cancellationPublishesCheckpointAndReleasesLease() throws Exception
    {
        var host = new Host(true);
        var root = temp.getRoot().toPath();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        try (var service = new KeywordSearchService(host, root, SemanticSettings.from(Map.of()), clock::get,
            new ProviderFactory.Selection(null, "Built-in engine not downloaded yet"))) {
            String id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertEquals(1, host.leases.get());
                assertEquals(id, service.status().jobId());
                assertEquals(Readiness.indexing, service.status().coverage().readiness());
                assertEquals(16, service.search(request()).total());
                assertEquals("Warming up", service.status().coverage().keywordProgress().state());
                assertTrue(service.status().coverage().vectorProgress().state().contains("not downloaded yet"));
                String providerStatus = service.status().coverage().message();
                assertTrue(providerStatus, providerStatus.contains("Provider: builtin; model " + ProviderDescriptor.USER2.model()));
                assertTrue(providerStatus, providerStatus.contains(ModelStore.REVISION));
                assertTrue(providerStatus, providerStatus.contains("fingerprint not loaded"));
                assertTrue(host.source.await(id, 0).progress().stream().anyMatch(p -> p.message().contains("Keyword: Warming up")));
                clock.set(30_000);
                var keyword = service.status().coverage().keywordProgress();
                assertEquals(16.0 / 30, keyword.documentsPerSecond(), 0.001);
                assertEquals(Long.valueOf(24), keyword.estimatedRemainingDocuments());
                assertEquals(Long.valueOf(45), keyword.etaSeconds());
                assertTrue(host.source.await(id, 0).progress().stream().anyMatch(p ->
                    p.message().contains("Keyword: " + keyword.describe())));
                clock.set(90_000);
                assertNull(service.status().coverage().keywordProgress().etaSeconds());
                assertEquals(State.RUNNING, host.source.await(id, 0).state());
                assertNull(host.source.await("unknown", 0));
                assertEquals(SemanticJobSource.Outcome.TERMINATION_REQUESTED, host.source.cancel(id).outcome());
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            assertSame("Only the worker confirms the stopped lease", host.leaseOwner, host.leaseCloser);
            assertEquals(Readiness.stopped, service.status().coverage().readiness());
            assertEquals(17, service.search(request()).total());
        }
        try (var reopened = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(17, reopened.search(request()).total());
        }
    }

    @Test public void leaseExpiryStopsAtCheckpoint() throws Exception
    {
        var host = new Host(true);
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            String id = service.start();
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
            assertTrue(service.status().coverage().message().contains("Maximum run time reached"));
        }
        try (var service = new KeywordSearchService(new Host(false), root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            var coverage = service.status().coverage();
            assertEquals(Readiness.stopped, coverage.readiness());
            assertTrue(coverage.message(), coverage.message().contains("Maximum run time reached"));
            assertTrue(coverage.message(), coverage.message().contains("start indexing to apply it"));
            assertFalse(coverage.message(), coverage.message().contains("resume with"));
        }
    }

    @Test public void preDrainStopsAndRejectsNewJobs() throws Exception
    {
        var host = new Host(true);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            String id = service.start();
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
                assertThrows(IllegalStateException.class, () -> service.start());
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            assertSame(host.leaseOwner, host.leaseCloser);
            assertThrows(IllegalStateException.class, () -> service.start());
            assertEquals(17, service.search(request()).total());
        }
    }

    @Test public void expiryBeforeFirstCheckpointStillReportsWhyIndexingStopped() throws Exception
    {
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            String id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                host.expiry.run();
                assertEquals(1, host.leases.get());
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(0, host.leases.get());
            var status = service.status();
            assertNull(status.jobId());
            assertEquals(Readiness.notIndexed, status.coverage().readiness());
            assertTrue(status.coverage().message().contains("Maximum run time reached"));
            assertEquals(0, service.search(request()).total());
        }
    }

    @Test public void preDrainDoesNotWaitForProjectResolution() throws Exception
    {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            host.blockResolution = true;
            var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Thread submitting = new Thread(() -> {
                try { service.start(); }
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

    private static SemanticSettings keywordSettings() {
        return SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
    }

    @Test public void headlessSettings()
    {
        var defaults = SemanticSettings.from(Map.of());
        assertEquals("builtin", defaults.providerKind());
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
        try (var enabled = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, enabled.await(enabled.start(), 30000).state());
        }
        try (var disabled = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_ENABLED", "false", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            assertThrows(IllegalStateException.class, () -> disabled.start());
            assertThrows(IllegalStateException.class, () -> disabled.reindex());
            assertEquals(Readiness.stopped, disabled.status().coverage().readiness());
            assertNull(disabled.status().jobId());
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
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            String id = service.start();
            var failed = service.await(id, 30000);
            assertEquals(State.DONE, failed.state());
            assertTrue(failed.progress().stream().anyMatch(p -> p.message().contains("Synthetic load failure")));
            assertEquals(0, host.leases.get());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            assertEquals(0, service.search(request()).total());
        }
    }

    @Test public void defaultScopeExcludesFormsAndPrivateMethods() throws Exception
    {
        var host = new Host(false);
        host.scopeFixture = true;
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(4, service.search(request()).total());
            var forms = service.search(new SearchRequest(Set.of(), "product", Set.of(ModuleKind.form), Visibility.all,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP));
            assertEquals(0, forms.total());
            assertTrue(forms.coverage().sources().get(0).detail().contains("outside the indexed scope"));
        }
        try (var service = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            assertEquals(State.DONE, service.await(service.reindex(), 30000).state());
            assertEquals(12, service.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP)).total());
            assertEquals(4, service.search(new SearchRequest(Set.of(), "product", Set.of(ModuleKind.form), Visibility.all,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP)).total());
        }
    }

    @Test public void startAppliesAChangedProjectSetWithoutReindex() throws Exception {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.family = List.of("base");
            assertTrue(service.status().coverage().message().contains("set changed"));
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var coverage = service.status().coverage();
            assertEquals(Readiness.ready, coverage.readiness());
            assertFalse(coverage.message(), coverage.message().contains("set changed"));
        }
    }

    @Test public void denseNotesSayScoresAreNotRelevanceAndWhyHybridWasDropped() {
        String plain = KeywordSearchService.denseNotes(null);
        assertTrue(plain, plain.contains("scores only order this query's hits, they do not mean relevant"));
        assertFalse("A low score is not declared unrelated: " + plain, plain.contains("unrelated"));
        assertFalse(plain, plain.contains("hybrid"));
        assertTrue(KeywordSearchService.denseNotes("why").endsWith("; hybrid requested but not applied: why"));
    }

    @Test public void startAppliesAChangedScopeWithoutReindex() throws Exception
    {
        var host = new Host(false);
        host.scopeFixture = true;
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        try (var service = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var all = service.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP));
            assertEquals(12, all.total());
            assertEquals(Readiness.ready, all.coverage().readiness());
            assertFalse(all.coverage().message(), all.coverage().message().contains("scope changed"));
        }
    }

    @Test public void stoppedScopeChangeHeaderAsksToStartIndexing() throws Exception {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        try (var service = new KeywordSearchService(new Host(false), root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            var before = service.status().coverage();
            assertEquals(Readiness.stopped, before.readiness());
            assertTrue(before.message(), before.message().contains("start indexing to apply"));
            assertFalse(before.message(), before.message().contains("resume with"));
        }
    }


    @Test public void freshnessSaysWhetherToIndexWhenItLastCompletedAndWhoRuns() throws Exception {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertEquals(FreshnessState.notIndexed, service.status().coverage().freshness().state());
            long before = System.currentTimeMillis();
            var first = service.submit(false);
            assertEquals(Placement.started, first.placement());
            assertEquals(State.DONE, service.await(first.jobId(), 30000).state());
            var done = service.status().coverage().freshness();
            assertEquals(FreshnessState.upToDate, done.state());
            assertTrue(done.lastIndexedAtMs() + " after " + before, done.lastIndexedAtMs() >= before
                && done.lastIndexedAtMs() <= System.currentTimeMillis());
            assertTrue(done.reasons().isEmpty());
        }
        var scopeAll = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none"));
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, root, scopeAll)) {
            var stale = service.status().coverage().freshness();
            assertEquals(FreshnessState.needsIndexing, stale.state());
            assertTrue(stale.reasons().toString(), stale.reasons().toString().contains("indexing scope"));
            assertNotNull("The published index keeps its completion time", stale.lastIndexedAtMs());
            host.blockEnumeration = true;
            String id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var coverage = service.status().coverage();
                var running = coverage.freshness();
                assertEquals(FreshnessState.indexing, running.state());
                assertEquals(id, running.jobId());
                assertFalse("An explicit start", running.automaticJob());
                assertTrue(coverage.message(), coverage.message().contains("Settings changed: indexing scope; the running job is indexing them."));
                assertFalse(coverage.message(), coverage.message().contains("not indexed yet; start indexing"));
                assertEquals("A second start joins the running pass", id, service.start());
                var joined = service.submit(true);
                assertEquals(Placement.joined, joined.placement());
                assertEquals(id, joined.jobId());
                assertFalse(joined.runningAutomatic());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
        }
        var refresh = new Host(false);
        refresh.blockEnumeration = true;
        try (var service = new KeywordSearchService(refresh, root, scopeAll)) {
            String automatic = service.autoRefresh();
            String queued = null;
            try {
                assertTrue(refresh.blocked.await(30, TimeUnit.SECONDS));
                var running = service.status().coverage().freshness();
                assertEquals(FreshnessState.indexing, running.state());
                assertEquals(automatic, running.jobId());
                assertTrue("A change started it", running.automaticJob());
                var placed = service.submit(false);
                queued = placed.jobId();
                assertEquals(Placement.queued, placed.placement());
                assertEquals(automatic, placed.runningJobId());
                assertTrue(placed.runningAutomatic());
                assertNotEquals("An explicit start queues after an automatic pass", automatic, queued);
                assertEquals(queued, service.status().coverage().freshness().queuedJobId());
            } finally { refresh.resume.countDown(); }
            assertEquals(State.DONE, service.await(automatic, 30000).state());
            assertEquals(State.DONE, service.await(queued, 30000).state());
        }
    }

    @Test public void automaticRefreshKeepsCompleteGenerationReady() throws Exception {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            String job = service.autoRefresh();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var running = service.status().coverage();
                assertEquals(Readiness.ready, running.readiness());
                assertTrue(running.message(), running.message().contains("Automatic refresh"));
                assertTrue(running.keywordProgress().state(), running.keywordProgress().state().contains("Automatic refresh"));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(job, 30000).state());
        }
    }

    @Test public void automaticMembershipChangeReportsIndexing() throws Exception {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.family = List.of("base");
            host.blockEnumeration = true;
            String id = service.autoRefresh();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var coverage = service.status().coverage();
                assertEquals(Readiness.indexing, coverage.readiness());
                assertFalse(coverage.message(), coverage.message().contains("resume with"));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
        }
    }

    @Test public void automaticScopeChangeReportsIndexing() throws Exception {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            String id = service.autoRefresh();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var coverage = service.status().coverage();
                assertEquals(Readiness.indexing, coverage.readiness());
                assertFalse(coverage.message(), coverage.message().contains("resume with"));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
        }
    }

    @Test public void explicitReindexDuringAutomaticRefreshForcesFollowUp() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        host.methodModules = 2;
        host.fingerprints = true;
        host.blockAt = Integer.MAX_VALUE;
        var clock = new java.util.concurrent.atomic.AtomicLong();
        host.onLoad = n -> clock.addAndGet(31_000);
        var modes = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
        var provider = new VectorLayerTest.Provider() {
            @Override public Runnable beginRun(java.util.function.BooleanSupplier cancelled, boolean download) {
                modes.add(download);
                return () -> {};
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            clock::get, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(false, true), 30000).state());
            int before = host.modules.get();
            host.blockAt = before + 2;
            host.customSource = "Procedure FindProduct(Name) Export\nEndProcedure\n";
            String automatic = service.autoRefresh();
            String explicit;
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                explicit = service.start(false, true);
                assertNotEquals("Explicit request needs a follow-up job", automatic, explicit);
                assertEquals(explicit, service.reindex());
                assertEquals(Readiness.indexing, service.status().coverage().readiness());
                service.cancel(automatic);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(automatic, 30000).state());
            assertEquals(State.DONE, service.await(explicit, 30000).state());
            assertEquals("Force must not resume the first staged module", before + 4, host.modules.get());
            assertEquals(List.of(true, false, true), modes);
        }
    }

    @Test public void startAfterCancelledFollowUpQueuesAFreshExplicitJob() throws Exception {
        var host = new Host(true);
        host.family = List.of("base");
        host.methodModules = 2;
        host.fingerprints = true;
        host.blockAt = Integer.MAX_VALUE;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.blockAt = host.modules.get() + 2;
            host.customSource = "Procedure FindProduct(Name) Export\nEndProcedure\n";
            String automatic = service.autoRefresh();
            String first;
            String second;
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                first = service.start();
                service.cancel(first);
                second = service.reindex();
                assertNotEquals("A cancelled follow-up must not absorb a new request", first, second);
                var refused = assertThrows(IllegalStateException.class, () -> service.clearIndex());
                assertTrue(refused.getMessage(), refused.getMessage().contains(second));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(automatic, 30000).state());
            assertEquals(State.CANCELLED, service.await(first, 30000).state());
            assertEquals(State.DONE, service.await(second, 30000).state());
        }
    }

    @Test public void tokenizerRejectionSkipsOnlyBadDocument() throws Exception {
        var fake = new SidecarProviderTest();
        fake.temp = temp;
        var store = fake.fixture();
        var marker = temp.getRoot().toPath().resolve("tokenizer");
        // The real platform: windows=true would bind a Windows Job Object on Linux CI.
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        // The fake answers DirectML to a non-CPU request, which a non-Windows provider rightly refuses.
        var provider = new SidecarEmbeddingProvider(fake.fake(store, marker), windows, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(5)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(null, windows ? "auto" : "cpu", 4));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 3;
        host.sourceOverrides.put("base/CommonModules/M1/Module.bsl", "Procedure BAD_TOKEN() Export\nEndProcedure\n");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            var done = service.await(service.start(), 30000);
            assertEquals(State.DONE, done.state());
            var coverage = service.status().coverage();
            assertTrue(coverage.message(), coverage.message().contains("2/3 methods have vectors"));
            assertTrue(coverage.message(), coverage.message().contains("1 documents without vectors: tokenizer rejected the text"));
            assertTrue(done.result(), done.result().contains("1 documents without vectors: tokenizer rejected the text"));
            assertTrue(done.progress().stream().anyMatch(p -> p.message().contains("Tokenizer rejected document")
                && p.message().contains("BAD_TOKEN")));
            for (int i = 0; i < 3; i++) {
                assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
                assertTrue(service.status().coverage().message().contains("2/3 methods have vectors"));
                assertTrue(service.status().coverage().message().contains("1 documents without vectors: tokenizer rejected the text"));
            }
            // On a CPU-only host the second launch is the asynchronous query pre-warm.
            var launches = java.nio.file.Path.of(marker + ".launches");
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
            while (java.nio.file.Files.readAllLines(launches).size() < 2 && System.nanoTime() < deadline) { Thread.sleep(50); }
            assertEquals(2, java.nio.file.Files.readAllLines(launches).size());
            assertEquals(0, provider.recentFailureCount());
            var hits = service.search(new SearchRequest(Set.of(), "BAD_TOKEN", Set.of(), Visibility.exported,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP)).hits();
            assertTrue(hits.stream().anyMatch(hit -> hit instanceof MethodHit method && "BAD_TOKEN".equals(method.methodName())));
        }
    }

    @Test public void jobStartCanaryRetriesAfterDmlFallback() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var fake = new SidecarProviderTest();
        fake.temp = temp;
        var store = fake.fixture();
        var marker = temp.getRoot().toPath().resolve("gpu");
        java.nio.file.Files.createFile(java.nio.file.Path.of(marker + ".fail-canary"));
        var provider = new SidecarEmbeddingProvider(fake.fake(store, marker), true, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), java.time.Duration.ofMinutes(5)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(null, "auto", 4));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var coverage = service.status().coverage();
            assertTrue(coverage.message(), coverage.message().contains("1/1 methods have vectors"));
            assertTrue(provider.status(), provider.status().contains("fallback to CPU"));
        }
    }

    @Test public void scopeChangeReadinessDuringReindex() throws Exception {
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(false);
        host.blockEnumeration = true;
        try (var service = new KeywordSearchService(host, root,
            SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SCOPES", "all", "EDT_MCP_SEMANTIC_PROVIDER", "none")))) {
            String job = service.reindex();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var running = service.status().coverage();
                assertEquals(Readiness.indexing, running.readiness());
                assertFalse(running.message(), running.message().contains("resume with"));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(job, 30000).state());
        }
    }

    @Test public void workspaceFiltersAndMembershipReuse() throws Exception {
        var host = new Host(false);
        host.fingerprints = true;
        host.methodModules = 2;
        host.family = List.of("base", "ext", "other", "external");
        var root = temp.getRoot().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var provider = new VectorLayerTest.Provider();
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(8, host.modules.get());
            assertEquals(8, service.search(request()).total());
            assertTrue(service.status().coverage().message().contains("8/8 methods have vectors"));
            var one = new SearchRequest(Set.of("base"), "FindProduct", Set.of(), Visibility.all, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            var two = new SearchRequest(Set.of("base", "external"), "FindProduct", Set.of(), Visibility.all, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(2, service.search(one).total());
            assertEquals(4, service.search(two).total());
            assertTrue(service.search(two).hits().stream().anyMatch(hit -> hit.location().path().startsWith("ExternalDataProcessors/")));
            assertEquals(Set.of("base", "external"), service.search(two).hits().stream()
                .map(hit -> hit.location().projectName()).collect(java.util.stream.Collectors.toSet()));
            var mixedLanguage = new SearchRequest(Set.of("base", "ext"), "find product", Set.of(), Visibility.all, true, Set.of(Source.methods), 50, 0, true,
                SemanticSearchService.MAX_TOP);
            var russianOnly = new SearchRequest(Set.of("ext"), "find product", Set.of(), Visibility.all, true, Set.of(Source.methods), 50, 0, true,
                SemanticSearchService.MAX_TOP);
            assertTrue(service.search(mixedLanguage).coverage().message().contains("Hybrid (RRF)"));
            assertTrue(service.search(russianOnly).coverage().message().contains("Dense (KNN)"));
            assertTrue("A dropped hybrid request says why", service.search(russianOnly).coverage().message()
                .contains("hybrid requested but not applied: no selected project's code script matches the query script en"));
            assertFalse(service.search(mixedLanguage).coverage().message().contains("hybrid requested but not applied"));

            var unknown = new SearchRequest(Set.of("absent"), "FindProduct", Set.of(), Visibility.all, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertTrue(assertThrows(IllegalArgumentException.class, () -> service.search(unknown)).getMessage().contains("absent"));
            host.loading = true;
            assertEquals(8, service.search(request()).total());
            assertTrue(service.status().coverage().message().contains("8/8 methods have vectors"));
            assertTrue(service.status().coverage().message().contains("still loading"));
            assertTrue(service.search(two).coverage().message().contains("still loading"));
            assertEquals(4, service.search(two).total());
            host.loading = false;
            host.family = List.of("base", "ext", "other", "external", "new");
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(10, host.modules.get());
            assertEquals(10, service.search(request()).total());
            assertTrue(service.status().coverage().message().contains("10/10 methods have vectors"));
            host.family = List.of("base", "ext", "other", "new");
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(10, host.modules.get());
            assertEquals(8, service.search(request()).total());
            assertTrue(service.status().coverage().message().contains("8/8 methods have vectors"));
            assertThrows(IllegalArgumentException.class, () -> service.search(two));
        }
    }
    @Test public void fatalErrorDoesNotReportDoneAndFailedEnumerationKeepsReady() throws Exception
    {
        var host = new Host(false);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.failEnumeration = true;
            assertEquals(State.FAILED, service.await(service.start(), 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            assertEquals(40, service.search(request()).total());
            host.failEnumeration = false;
            host.fatal = true;
            var failed = service.await(service.start(), 30000);
            assertEquals(State.FAILED, failed.state());
            assertEquals("synthetic fatal", failed.errorMessage());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            assertEquals(40, service.search(request()).total());
        }
    }

    @Test public void resumesFingerprintMatchedCheckpointAfterRestart() throws Exception
    {
        var host = new Host(true);
        host.fingerprints = true;
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertTrue(assertThrows(IllegalStateException.class, () -> service.clearIndex()).getMessage().contains(id));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(17, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(40, host.modules.get());
            assertEquals(40, service.search(request()).total());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
        }
    }

    @Test public void querySidecarStartupSlotWaitAndStallRespectSearchBudget() throws Exception {
        var fake = new SidecarProviderTest();
        fake.temp.create();
        try {
            var store = fake.fixture();
            var marker = fake.temp.getRoot().toPath().resolve("query");
            var gate = java.nio.file.Path.of(marker + ".slow-start");
            var starting = java.nio.file.Path.of(marker + ".starting");
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 1;
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
                "EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS", "3"));
            var providerClock = new java.util.concurrent.atomic.AtomicLong();
            var provider = new SidecarEmbeddingProvider(fake.fake(store, marker), false, store,
                new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
                new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(providerClock::get));
            try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
                System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
                var job = service.await(service.start(), 30000);
                assertEquals(job.errorMessage(), State.DONE, job.state());
                String status = service.status().coverage().message();
                assertTrue(status, status.contains("1/1 methods have vectors"));
                assertTrue(status, status.contains("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS (environment variable"));
                SidecarProviderTest.awaitStartup(provider);
                provider.beginQuery(Duration.ofSeconds(10)).run();
                providerClock.set(Duration.ofMinutes(11).toMillis());
                // unloadIdle skips a slot that is busy at that instant (its lock held or its reply still draining).
                long unloadBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                do { provider.unloadIdle(); } while (!provider.status().contains("query not resident") && System.nanoTime() < unloadBy && sleep(20));
                assertTrue(provider.status(), provider.status().contains("query not resident"));
                java.nio.file.Files.createFile(gate);
                assertEquals(1, assertColdBudgetFallback(service, request()).total());
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (!java.nio.file.Files.exists(starting) && System.nanoTime() < until) { Thread.sleep(20); }
                assertTrue("Startup must continue past the first query", java.nio.file.Files.exists(starting));
                // Repeated waiting must neither start another child nor trip the breaker/cooldown.
                for (int i = 0; i < 3; i++) { assertColdBudgetFallback(service, request()); }
                var starts = java.nio.file.Files.readAllLines(starting);
                assertEquals("Only one process may start", 1, starts.size());
                assertTrue("The initial process must survive timeouts",
                    ProcessHandle.of(Long.parseLong(starts.get(0))).map(ProcessHandle::isAlive).orElse(false));
                java.nio.file.Files.delete(gate);
                until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                SearchResult later;
                do { later = service.search(request()); }
                while (!later.coverage().message().contains("Hybrid (RRF)") && System.nanoTime() < until);
                assertTrue(later.coverage().message(), later.coverage().message().contains("Hybrid (RRF)"));
                assertFalse(provider.status(), provider.status().contains("breaker open"));

                // Hold the lifecycle lease on another thread while a search waits on its slot.
                var release = provider.beginQuery(Duration.ofSeconds(10));
                var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
                try {
                    var busy = executor.submit(() -> assertBudgetFallback(service, request())).get(15, TimeUnit.SECONDS);
                    assertTrue(busy.coverage().message(), busy.coverage().message().contains("busy"));
                } finally { release.run(); executor.shutdownNow(); }
                assertTrue(service.search(request()).coverage().message().contains("Hybrid (RRF)"));

                // Every new query takes 1.5x the configured budget. It remains the same
                // resident despite repeated fallbacks, and recovery needs no model reload.
                long child = Long.parseLong(starts.get(0));
                long generation = provider.queryGeneration();
                var delay = java.nio.file.Path.of(marker + ".delay");
                java.nio.file.Files.writeString(delay, "4500");
                for (int i = 0; i < 2; i++) {
                    assertBudgetFallback(service, request());
                    assertTrue(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
                    assertEquals(generation, provider.queryGeneration());
                    assertEquals(0, provider.recentFailureCount());
                }
                assertTrue(provider.status(), provider.status().contains("Query embedding slower than the 3 s budget"));
                java.nio.file.Files.delete(delay);
                until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                do { later = service.search(request()); }
                while (!later.coverage().message().contains("Hybrid (RRF)") && System.nanoTime() < until);
                assertTrue(later.coverage().message(), later.coverage().message().contains("Hybrid (RRF)"));
                assertEquals(generation, provider.queryGeneration());
                assertEquals(0, provider.recentFailureCount());
                assertFalse(provider.status(), provider.status().contains("Query embedding slower"));

                var stalled = new SearchRequest(Set.of(), "FindProduct BLOCK", Set.of(), Visibility.exported,
                    true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP);
                var result = assertBudgetFallback(service, stalled);
                assertTrue(java.nio.file.Files.exists(marker));
                assertTrue(result.coverage().message(), result.coverage().message().contains("query budget exhausted"));
                assertTrue(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
                assertEquals(0, provider.recentFailureCount());
            } finally { java.nio.file.Files.deleteIfExists(gate); }
        } finally { fake.temp.delete(); }
    }

    private static SearchResult assertColdBudgetFallback(KeywordSearchService service, SearchRequest request) {
        long before = System.nanoTime();
        var result = service.search(request);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
        System.out.println("Cold startup fallback: " + elapsed + " ms");
        assertTrue("Cold query took " + elapsed + " ms", elapsed < 13000);
        assertTrue(result.coverage().message(), result.coverage().message().startsWith("Keyword-only (BM25): the query model is starting"));
        return result;
    }

    private static SearchResult assertBudgetFallback(KeywordSearchService service, SearchRequest request) {
        long before = System.nanoTime();
        var result = service.search(request);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
        System.out.println("Budget fallback: " + elapsed + " ms");
        assertTrue("Query took " + elapsed + " ms", elapsed < 6000);
        assertTrue(result.coverage().message(), result.coverage().message().contains("Keyword-only (BM25)"));
        return result;
    }

    @Test public void invalidSettingsFallBackAndAreVisible() throws Exception
    {
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_ENABLED", "maybe",
            "EDT_MCP_SEMANTIC_MAX_RUN_MINUTES", "-1", "EDT_MCP_SEMANTIC_SCOPES", "invalid",
            "EDT_MCP_SEMANTIC_BATCH_SIZE", "999", "EDT_MCP_SEMANTIC_PROVIDER", "unknown",
            "EDT_MCP_SEMANTIC_SIDECAR_MIRROR", "http://127.0.0.1:1",
            "EDT_MCP_SEMANTIC_MODEL_MIRROR", "http://127.0.0.1:1"));
        assertTrue(settings.enabled());
        assertEquals(Duration.ofHours(6), settings.maximumRun());
        assertEquals(64, settings.embeddingBatchSize());
        try (var service = new KeywordSearchService(new Host(false), temp.getRoot().toPath(), settings)) {
            String status = service.status().coverage().message();
            assertTrue(status, status.contains("Bulk sessions x intra threads:"));
            assertTrue(status, status.contains("environment variable EDT_MCP_SEMANTIC_PROVIDER"));
            for (String bad : List.of("maybe", "-1", "invalid", "999", "unknown")) {
                assertTrue(status, status.contains(bad));
            }
        }
    }

    @Test public void writerLockFailureNamesRetryAndClearRecoversCorruptIndex() throws Exception
    {
        var root = temp.getRoot().toPath();
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        try (var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            try (var lock = index.new Build()) {
                var failed = service.await(service.start(), 30000);
                assertEquals(State.FAILED, failed.state());
                assertTrue(failed.errorMessage().contains("retry later"));
            }
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var dir = root.resolve(MethodExtractor.hash(KeywordSearchService.WORKSPACE));
            try (var files = java.nio.file.Files.list(dir)) {
                for (var file : files.filter(f -> f.getFileName().toString().startsWith("segments_")).toList()) {
                    java.nio.file.Files.writeString(file, "corrupt");
                }
            }
            assertTrue(assertThrows(IllegalStateException.class, () -> service.status()).getMessage().contains("action=clearIndex"));
            assertTrue(assertThrows(IllegalStateException.class, () -> service.search(request())).getMessage().contains("action=clearIndex"));
            assertEquals(State.DONE, service.await(service.clearIndex(), 30000).state());
            assertEquals(Readiness.notIndexed, service.status().coverage().readiness());
        }
    }
    @Test public void moduleLoadAssertionSkipsOnlyTheAffectedModule() throws Exception
    {
        var host = new Host(false);
        host.onLoad = n -> {
            if (n == 1) {
                // ForkJoinTask can rethrow a message-less copy with the original assertion as its cause.
                var failure = new AssertionError();
                failure.initCause(new AssertionError("Missing BSL context"));
                throw failure;
            }
        };
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var methods = service.status().coverage().sources().get(0);
            assertEquals(1, methods.skipped());
            assertTrue(methods.detail().contains("base/CommonModules/M0/Module.bsl"));
            assertTrue(methods.detail().contains("Missing BSL context"));
            assertEquals(39, service.search(request()).total());

            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(0, service.status().coverage().sources().get(0).skipped());
            assertEquals(40, service.search(request()).total());
        }
    }

    @Test public void rebuildSkipsOneBrokenModuleButPublishesOtherModulesReady() throws Exception
    {
        var host = new Host(false);
        var root = temp.getRoot().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure RefreshTarget() Export\nEndProcedure\n";
            host.failPath = "CommonModules/M3/Module.bsl";
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(2, service.search(request()).total());
            var changed = new SearchRequest(Set.of(), "RefreshTarget", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP);
            assertEquals(38, service.search(changed).total());
            var coverage = service.status().coverage();
            assertEquals(Readiness.ready, coverage.readiness());
            assertEquals(2, coverage.sources().get(0).skipped());
            assertTrue(coverage.sources().get(0).detail().contains("Synthetic load failure"));
        }
    }

    @Test public void cancelledRebuildResumesStagingWithoutChangingReadyGeneration() throws Exception
    {
        var root = temp.getRoot().toPath();
        var initial = new Host(false);
        try (var service = new KeywordSearchService(initial, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(true);
        host.fingerprints = true;
        host.customSource = "Procedure ChangedProduct() Export\nEndProcedure\n";
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var job = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertEquals(Readiness.indexing, service.status().coverage().readiness());
                assertEquals(40, service.search(request()).total());
                service.cancel(job);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(job, 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            var freshness = service.status().coverage().freshness();
            assertEquals("The complete generation predates the cancelled pass", FreshnessState.needsIndexing, freshness.state());
            assertTrue(freshness.reasons().toString(), freshness.reasons().toString().contains("job " + job + ", did not finish: Cancelled by user"));
            assertEquals(40, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(40, host.modules.get());
            var changed = new SearchRequest(Set.of(), "ChangedProduct", Set.of(), Visibility.exported,
                true, Set.of(Source.methods), 50, 0, false, SemanticSearchService.MAX_TOP);
            assertEquals(40, service.search(changed).total());
            assertTrue(service.search(changed).hits().get(0).text().contains("exact-name match"));
        }
    }

    @Test public void workspaceStartCoalescesWhileRunning() throws Exception {
        var host = new Host(true);
        try (var service = new KeywordSearchService(host, temp.getRoot().toPath(), keywordSettings())) {
            var id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertEquals(id, service.start());
                assertEquals(id, service.status().jobId());
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(id, 30000).state());
            assertEquals(40, service.search(request()).total());
        }
    }

    @Test public void closeWaitsForWorkerToReleaseLeaseAndWriter() throws Exception
    {
        var host = new Host(true);
        var root = temp.getRoot().toPath();
        var service = new KeywordSearchService(host, root, keywordSettings());
        String job = service.start();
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
        try (var lock = new KeywordIndex(root, KeywordSearchService.WORKSPACE).new ProjectLock()) { }
    }
    @Test public void firstCheckpointIsSmallButSubsequentCheckpointsAreTimeOrCountBounded() throws Exception
    {
        for (boolean clockAdvanced : new boolean[]{false, true}) {
            var host = new Host(true);
            host.blockAt = 33;
            var clock = new java.util.concurrent.atomic.AtomicLong();
            if (clockAdvanced) { host.onLoad = n -> { if (n == 32) { clock.set(30_000); } }; }
            try (var service = new KeywordSearchService(host, temp.newFolder().toPath(),
                keywordSettings(), clock::get)) {
                String id = service.start();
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
            String id = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                service.cancel(id);
            } finally { host.resume.countDown(); }
            assertEquals(State.CANCELLED, service.await(id, 30000).state());
            assertEquals(16, service.search(request()).total());
        }
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis, selection)) {
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertEquals(41, host.modules.get());
            assertEquals(40, service.search(request()).total());
            assertTrue(service.status().coverage().message().contains("40/40 methods have vectors"));
        }
    }

    @Test public void savedModuleChangedDuringRebuildKeepsOldModuleAndPublishesRest() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 3;
        host.fingerprints = true;
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure RefreshTarget() Export\nEndProcedure\n";
            host.onLoad = n -> {
                if (n == 5) { host.sourceOverrides.put("base/CommonModules/M0/Module.bsl",
                    "Procedure EditedAgain() Export\nEndProcedure\n"); }
            };
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var old = new SearchRequest(Set.of(), "FindProduct", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            var changed = new SearchRequest(Set.of(), "RefreshTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(1, service.search(old).total());
            assertEquals(2, service.search(changed).total());
            assertEquals(1, service.status().coverage().sources().get(0).skipped());
            assertTrue(service.status().coverage().sources().get(0).detail().contains("changed during indexing"));
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(0, service.search(old).total());
            assertEquals(0, service.status().coverage().sources().get(0).skipped());
        }
    }

    @Test public void armedFallbacksAreRetriedUntilTheBatchFits() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var failures = new AtomicInteger();
        var calls = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.stream().anyMatch(t -> t.startsWith("d:") && (t.contains("RefreshTarget") || t.contains("FailureTarget")))) {
                    calls.incrementAndGet();
                    if (failures.getAndDecrement() > 0) {
                        throw new EmbeddingProvider.FallbackArmed("batch halved", new java.io.IOException("embed_failed"));
                    }
                }
                return super.rawEmbed(texts);
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure RefreshTarget() Export\nEndProcedure\n";
            // 16 -> 8 -> 4 fails twice before the third retry fits.
            failures.set(3);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(4, calls.get());
            assertTrue(service.status().coverage().message().contains("2/2 methods have vectors"));
            assertNull(service.status().coverage().problem());
            service.clearCache();
            host.sourceOverrides.put("base/CommonModules/M1/Module.bsl", "Procedure FailureTarget() Export\nEndProcedure\n");
            failures.set(100);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals("A provider that keeps arming stops after the bounded retries",
                4 + 1 + KeywordSearchService.ARMED_RETRIES, calls.get());
            assertTrue(service.status().coverage().problem(), service.status().coverage().problem().contains("batch halved"));
        }
    }

    @Test public void failedBatchRetriedThenMessageLessFailurePublishesKeywords() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var failures = new AtomicInteger();
        var calls = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.stream().anyMatch(t -> t.startsWith("d:") && (t.contains("RefreshTarget") || t.contains("FailureTarget")))) {
                    calls.incrementAndGet();
                    if (failures.getAndDecrement() > 0) { throw new java.io.EOFException(); }
                }
                return super.rawEmbed(texts);
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure RefreshTarget() Export\nEndProcedure\n";
            failures.set(1);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(2, calls.get());
            assertTrue(service.status().coverage().message().contains("2/2 methods have vectors"));
            assertNull("A retried batch that succeeded is no failure", service.status().coverage().problem());
            service.clearCache();
            host.sourceOverrides.put("base/CommonModules/M1/Module.bsl", "Procedure FailureTarget() Export\nEndProcedure\n");
            failures.set(100);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(4, calls.get());
            var request = new SearchRequest(Set.of(), "FailureTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, true,
                SemanticSearchService.MAX_TOP);
            var result = service.search(request);
            assertEquals(2, result.total());
            assertTrue(result.coverage().message(), result.coverage().message().contains("Hybrid (RRF)"));
            assertTrue(result.coverage().message(), result.coverage().message().contains("1/2 methods have vectors"));
            assertTrue(result.coverage().message(), result.coverage().message().contains("EOFException"));
            String problem = service.status().coverage().problem();
            assertTrue(String.valueOf(problem), problem != null && problem.contains("EOFException"));
        }
    }

    @Test public void remoteOutagePublishesKeywordsAndSharedHitsDoNotConsumeDirtyCap() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var provider = new VectorLayerTest.Provider() { @Override public boolean remote() { return true; } };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
            "EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP", "1"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var other = new Host(false);
            other.family = host.family;
            other.methodModules = 2;
            other.customSource = "Procedure SharedTarget() Export\nEndProcedure\n";
            try (var warmed = new KeywordSearchService(other, temp.newFolder().toPath(), settings,
                System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
                assertEquals(State.DONE, warmed.await(warmed.start(), 30000).state());
            }
            host.customSource = other.customSource;
            assertEquals(State.DONE, service.await(service.autoRefresh(), 30000).state());
            assertEquals(Long.valueOf(2), service.status().coverage().vectorProgress().cacheHits());
            provider.failure = true;
            host.customSource = "Procedure OfflineTarget() Export\nEndProcedure\n";
            var job = service.await(service.autoRefresh(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            assertTrue(service.status().coverage().message().contains("Keyword-only (BM25): Offline"));
            var request = new SearchRequest(Set.of(), "OfflineTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(2, service.search(request).total());
        }
    }

    @Test public void routedDenseAndHybridRankDistinctVectors() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        host.baseLanguage = "Russian";
        host.sourceOverrides.put("base/CommonModules/M0/Module.bsl",
            "// поиск товара поиск товара\nПроцедура Лексика() Экспорт\nКонецПроцедуры\n");
        host.sourceOverrides.put("base/CommonModules/M1/Module.bsl",
            "Процедура Смысл() Экспорт\nКонецПроцедуры\n");
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) {
                return texts.stream().map(t -> t.contains("Лексика") ? new float[]{0,1,0} : new float[]{1,0,0}).toList();
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            var dense = new SearchRequest(Set.of(), "find product", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            var hybrid = new SearchRequest(Set.of(), "поиск товара", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, true,
                SemanticSearchService.MAX_TOP);
            var byMeaning = new SearchRequest(Set.of(), "поиск товара", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            assertTrue("Without hybrid the same query ranks by meaning", service.search(byMeaning).coverage().message().startsWith("Dense (KNN)"));
            assertEquals("Смысл", ((MethodHit)service.search(dense).hits().get(0)).methodName());
            assertEquals("Лексика", ((MethodHit)service.search(hybrid).hits().get(0)).methodName());
        }
    }

    @Test public void stopJobAbortsInFlightHttpEmbeddingAndReleasesLease() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                var input = com.google.gson.JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("input");
                if (input.get(0).getAsString().contains("FindProduct")) {
                    entered.countDown();
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                var rows = new java.util.ArrayList<String>();
                for (int i = 0; i < input.size(); i++) { rows.add("{\"index\":" + i + ",\"embedding\":[3,4,12]}"); }
                byte[] body = ("{\"data\":[" + String.join(",", rows) + "]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var provider = new OpenAiEmbeddingProvider(VectorLayerTest.DESCRIPTOR,
            "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "", 64,
            java.net.http.HttpClient.newHttpClient(), Duration.ofMinutes(1), Thread::sleep);
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            String job = service.start();
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                host.drain.run();
                assertEquals(State.CANCELLED, service.await(job, 3000).state());
                assertEquals(0, host.leases.get());
            } finally { release.countDown(); }
        } finally { release.countDown(); server.stop(0); }
    }

    @Test public void pruneCannotDeleteUncommittedLaterGenerationVectors() throws Exception {
        var root = temp.newFolder().toPath();
        var cacheRoot = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cacheRoot.toString()));
        var provider = new VectorLayerTest.Provider();
        var selection = new ProviderFactory.Selection(provider, "");
        var initial = new Host(false);
        initial.family = List.of("base");
        initial.methodModules = 2;
        try (var service = new KeywordSearchService(initial, root, settings, System::currentTimeMillis, selection)) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        var host = new Host(true);
        host.family = List.of("base");
        host.methodModules = 2;
        host.blockAt = 2;
        String source = IntStream.range(0, 256).mapToObj(i -> "Procedure NewMethod" + i + "() Export\nEndProcedure\n")
            .collect(java.util.stream.Collectors.joining());
        host.sourceOverrides.put("base/CommonModules/M0/Module.bsl", source);
        try (var service = new KeywordSearchService(host, root, settings, System::currentTimeMillis, selection)) {
            String job = service.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                assertTrue(provider.observed.stream().anyMatch(t -> t.contains("NewMethod255")));
                assertEquals(0, service.pruneCache(Duration.ZERO));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(job, 30000).state());
        }
    }

    @Test public void unavailableModuleOnRerunRetainsPreviousDocumentsAndAdvancesGeneration() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            String before = service.status().coverage().message();
            host.customSource = "Procedure NewTarget() Export\nEndProcedure\n";
            host.unavailablePath = "CommonModules/M0/Module.bsl";
            var job = service.await(service.start(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var old = new SearchRequest(Set.of(), "FindProduct", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            var changed = new SearchRequest(Set.of(), "NewTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 50, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(1, service.search(old).total());
            assertEquals(1, service.search(changed).total());
            var status = service.status().coverage();
            assertEquals(1, status.sources().get(0).skipped());
            assertNotEquals(before, status.message());
            assertTrue(status.sources().get(0).detail().contains("Saved module unavailable"));
            assertEquals(FreshnessState.needsIndexing, status.freshness().state());
            assertTrue(status.freshness().reasons().toString(), status.freshness().reasons().stream()
                .anyMatch(reason -> reason.contains("modules were unavailable")));
        }
    }

    @Test public void messageLessEmbeddingFailureHasReasonEvenAfterReadyVectorGeneration() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws java.io.IOException {
                if (texts.stream().anyMatch(t -> t.contains("OfflineTarget"))) { throw new java.io.EOFException(); }
                return super.rawEmbed(texts);
            }
        };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            host.customSource = "Procedure OfflineTarget() Export\nEndProcedure\n";
            var result = service.await(service.start(), 30000);
            assertEquals(result.errorMessage(), State.DONE, result.state());
            var request = new SearchRequest(Set.of(), "OfflineTarget", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(1, service.search(request).total());
            assertTrue(service.status().coverage().message(), service.status().coverage().message().contains("EOFException"));
            var freshness = service.status().coverage().freshness();
            assertEquals(FreshnessState.needsIndexing, freshness.state());
            assertTrue(freshness.reasons().toString(), freshness.reasons().toString().contains("vectors are incomplete"));
        }
    }

    @Test public void remoteCanaryOutageIsNotReportedAsDirtyCap() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        var provider = new VectorLayerTest.Provider() { @Override public boolean remote() { return true; } };
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString(),
            "EDT_MCP_SEMANTIC_REMOTE_DIRTY_CAP", "1"));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            provider.failure = true;
            host.customSource = "Procedure OfflineTarget() Export\nEndProcedure\n";
            var job = service.await(service.autoRefresh(), 30000);
            assertEquals(job.errorMessage(), State.DONE, job.state());
            var message = service.status().coverage().message();
            assertTrue(message, message.contains("Offline"));
            assertFalse(message.contains("dirty documents"));
        }
    }

    @Test public void liveVectorCoverageSeparatesPublishedGeneration() throws Exception {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var initial = new Host(false);
        initial.family = List.of("base");
        initial.methodModules = 260;
        try (var s = new KeywordSearchService(initial, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "Built-in sidecar not installed"))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
        }
        var host = new Host(true);
        host.family = initial.family;
        host.methodModules = 260;
        host.blockAt = 257;
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            String id = s.start();
            try {
                assertTrue(host.blocked.await(30, TimeUnit.SECONDS));
                var coverage = s.status().coverage();
                String message = coverage.message();
                assertEquals(Long.valueOf(4), coverage.vectorProgress().estimatedRemainingDocuments());
                assertTrue(coverage.vectorProgress().embeddedDocuments() + coverage.vectorProgress().estimatedRemainingDocuments() <= 260);
                assertTrue(message, message.contains("256/256 documents have vectors (in progress)"));
                assertTrue(message, message.contains("Keyword-only (BM25) until the running job publishes vectors"));
                assertFalse(message, message.contains("start indexing"));
                assertTrue(message, message.contains("0/260 methods have vectors"));
                assertTrue(s.await(id, 0).progress().stream().anyMatch(p ->
                    p.message().contains("256/256 documents have vectors (in progress)")));
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, s.await(id, 30000).state());
        }
    }

    @Test public void availableProviderReplacesPersistedUnavailableReason() throws Exception {
        for (String oldReason : List.of("Built-in sidecar not installed", "Built-in engine not downloaded yet",
            "Sidecar release not yet published")) {
            var root = temp.newFolder().toPath();
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 1;
            try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
                new ProviderFactory.Selection(null, oldReason))) {
                assertEquals(State.DONE, s.await(s.start(), 30000).state());
            }
            try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
                new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
                var c = s.status().coverage();
                assertFalse(c.message(), c.message().contains(oldReason));
                assertTrue(c.message(), c.message().contains("Not indexed with vectors; start indexing"));
                assertEquals("Not indexed with vectors; start indexing", c.vectorProgress().state());
            }
        }
    }

    @Test public void legacyUnavailabilityIsNotALastAttemptFailure() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        for (String reason : List.of("Built-in sidecar not installed", "Built-in engine not downloaded yet: start indexing",
            "Sidecar release not yet published; set EDT_MCP_SEMANTIC_SIDECAR_DIR",
            "Model missing; start indexing to download", "Model bundle missing; repair EDT_MCP_SEMANTIC_MODEL_DIR",
            "Self-provided sidecar missing or not executable", "Sidecar/model preparation pending",
            "Managed model corrupt; start indexing to repair", "Managed model missing or corrupt; start indexing to repair",
            "Managed model corrupt; start indexing in EDT and confirm the repair download",
            "Built-in engine not downloaded yet: start indexing in EDT and confirm the download",
            "Sidecar download failed: HTTP 503", "Offline: actual failure")) {
            var root = temp.newFolder().toPath();
            // Construct pre-marker Lucene commit data directly, not via today's service.
            var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
            try (var build = index.new Build()) {
                build.checkpoint(Map.of("generation", "legacy", "base", "base", "complete", "true",
                    "lang:base", "English", "vectorReason", reason));
            }
            try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
                new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
                String expected = "Not indexed with vectors; start indexing"
                    + (reason.startsWith("Offline") || reason.startsWith("Sidecar download failed")
                        ? "; last attempt: " + reason : "");
                var coverage = s.status().coverage();
                assertEquals(reason, expected, coverage.vectorProgress().state());
                boolean failure = reason.startsWith("Offline") || reason.startsWith("Sidecar download failed");
                assertEquals(reason, failure ? reason : null, coverage.problem());
                assertTrue(coverage.message(), coverage.message().startsWith("Keyword-only (BM25): " + expected + "."));
            }
        }
    }

    @Test public void aStopRefusedDuringThePreliminaryCheckpointAppliesBeforeTheDownload() throws Exception {
        var type = Class.forName(KeywordSearchService.class.getName() + "$Job");
        var ctor = type.getDeclaredConstructor(String.class, List.class, boolean.class, PhaseProgress.class,
            boolean.class, boolean.class, boolean.class);
        ctor.setAccessible(true);
        var job = ctor.newInstance(KeywordSearchService.WORKSPACE, List.of("base"), false,
            new PhaseProgress("Unavailable", null, null, null), false, false, true);
        var begin = type.getDeclaredMethod("beginPublication");
        var allow = type.getDeclaredMethod("allowCancellation");
        var stop = type.getDeclaredMethod("stop", String.class);
        var stopping = type.getDeclaredMethod("stopping");
        for (var m : List.of(begin, allow, stop, stopping)) { m.setAccessible(true); }
        assertTrue((Boolean) begin.invoke(job));
        assertFalse("The commit itself cannot be stopped", (Boolean) stop.invoke(job, "Cancelled by user"));
        assertFalse((Boolean) stopping.invoke(job));
        allow.invoke(job);
        assertTrue("The refused stop is applied once the checkpoint is published", (Boolean) stopping.invoke(job));
    }

    @Test public void runningCoverageNeverRendersNullErrorAcrossPreparationTransition() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            // Isolate the actual coverage reader and the volatile job field. A
            // tight writer models preparation clearing the error without disk IO.
            var type = Class.forName(KeywordSearchService.class.getName() + "$Job");
            var ctor = type.getDeclaredConstructor(String.class, List.class, boolean.class, PhaseProgress.class,
                boolean.class, boolean.class, boolean.class);
            ctor.setAccessible(true);
            var job = ctor.newInstance(KeywordSearchService.WORKSPACE, host.family, false, new PhaseProgress("Unavailable", null, null, null), false, false, false);
            var error = type.getDeclaredField("vectorError");
            error.setAccessible(true);
            var coverage = KeywordSearchService.class.getDeclaredMethod("coverage", KeywordIndex.Manifest.class, type,
                SearchRequest.class, List.class, String.class);
            coverage.setAccessible(true);
            var stop = new java.util.concurrent.atomic.AtomicBoolean();
            var entered = new CountDownLatch(1);
            var writer = new Thread(() -> {
                try {
                    entered.countDown();
                    while (!stop.get()) {
                        error.set(job, "Model preparation: downloading");
                        error.set(job, null);
                    }
                } catch (IllegalAccessException e) { throw new AssertionError(e); }
            });
            writer.start();
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 100_000; i++) {
                    var c = (Coverage) coverage.invoke(service, null, job, null, host.family, null);
                    assertFalse(c.message(), c.message().contains("while indexing is running: null"));
                    assertNotNull(c.vectorProgress().state());
                }
            } finally { stop.set(true); writer.join(); }
        }
    }

    @Test public void recoveredSelectedProviderReplacesItsUnavailableReason() throws Exception {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var unavailable = new VectorLayerTest.Provider() {
            @Override public String unavailableReason() { return "Model not installed"; }
            @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws java.io.IOException {
                throw new java.io.IOException(unavailableReason());
            }
        };
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(unavailable, ""))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            assertEquals("Model not installed", s.status().coverage().vectorProgress().state());
        }
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            var c = s.status().coverage();
            assertEquals("Not indexed with vectors; start indexing", c.vectorProgress().state());
            assertFalse(c.message(), c.message().contains("Model not installed"));
        }
    }

    @Test public void newFolderKeepsVectorWorkRemainingAfterPriorModules() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = temp.newFolder().toString();
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 256;
        var initial = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cache));
        try (var s = new KeywordSearchService(host, root, initial, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
        }
        var folder = temp.newFolder().toPath();
        for (int i = 0; i < 4; i++) {
            java.nio.file.Files.writeString(folder.resolve("doc" + i + ".md"), "# Guide\nDocument " + i);
        }
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cache,
            "EDT_MCP_SEMANTIC_DOC_DIRS", folder.toString()));
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""), java.nio.file.Files::walkFileTree,
            (path, options) -> {
                blocked.countDown();
                try { if (!release.await(30, TimeUnit.SECONDS)) { throw new java.io.IOException("test timeout"); } }
                catch (InterruptedException e) { throw new java.io.IOException(e); }
                return java.nio.file.Files.newInputStream(path, options);
            })) {
            String id = s.start();
            try {
                assertTrue(blocked.await(30, TimeUnit.SECONDS));
                var c = s.status().coverage();
                assertEquals(Long.valueOf(4), c.keywordProgress().estimatedRemainingDocuments());
                assertEquals(Long.valueOf(4), c.vectorProgress().estimatedRemainingDocuments());
                assertNotEquals("Checkpointing", c.vectorProgress().state());
            } finally { release.countDown(); }
            assertEquals(State.DONE, s.await(id, 30000).state());
            assertTrue(s.status().coverage().message().contains("260/260 documents have vectors"));
        }
    }

    @Test public void changedFolderConfigDiscardsEvenMatchingFilePriorCounts() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = temp.newFolder().toString();
        var oldFolder = temp.newFolder().toPath();
        var addedFolder = temp.newFolder().toPath();
        var oldFile = oldFolder.resolve("guide.md");
        String text = "# Guide\n" + "a long paragraph ".repeat(200);
        java.nio.file.Files.writeString(oldFile, text);
        java.nio.file.Files.writeString(addedFolder.resolve("new.md"), "# New\nNew content");
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var initial = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cache,
            "EDT_MCP_SEMANTIC_DOC_DIRS", oldFolder.toString()));
        try (var s = new KeywordSearchService(host, root, initial, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            assertTrue(s.status().coverage().sources().stream()
                .anyMatch(c -> c.source() == Source.documentation && c.indexed() > 2));
        }
        var current = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", cache,
            "EDT_MCP_SEMANTIC_DOC_DIRS", oldFolder + java.io.File.pathSeparator + addedFolder));
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var s = new KeywordSearchService(host, root, current, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""), java.nio.file.Files::walkFileTree,
            (file, options) -> {
                blocked.countDown();
                try { if (!release.await(30, TimeUnit.SECONDS)) { throw new java.io.IOException("test timeout"); } }
                catch (InterruptedException e) { throw new java.io.IOException(e); }
                return java.nio.file.Files.newInputStream(file, options);
            })) {
            String id = s.start();
            try {
                assertTrue(blocked.await(30, TimeUnit.SECONDS));
                assertEquals(Long.valueOf(2), s.status().coverage().keywordProgress().estimatedRemainingDocuments());
            } finally { release.countDown(); }
            assertEquals(State.DONE, s.await(id, 30000).state());
        }
    }

    @Test public void scopeChangeDiscardsOldFilteredDocumentCounts() throws Exception {
        for (String oldScope : List.of("exported", "default")) {
            var root = temp.newFolder().toPath();
            var cache = temp.newFolder().toString();
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 3;
            host.customSource = "Procedure FindProduct() Export\nEndProcedure\nProcedure InternalProduct()\nEndProcedure\n";
            try (var s = new KeywordSearchService(host, root, SemanticSettings.from(Map.of(
                "EDT_MCP_SEMANTIC_CACHE_DIR", cache, "EDT_MCP_SEMANTIC_SCOPES", oldScope)),
                System::currentTimeMillis, new ProviderFactory.Selection(null, "none"))) {
                assertEquals(State.DONE, s.await(s.start(), 30000).state());
            }
            var current = new Host(true);
            current.family = host.family;
            current.methodModules = 3;
            current.customSource = host.customSource;
            current.blockAt = 2;
            try (var s = new KeywordSearchService(current, root, SemanticSettings.from(Map.of(
                "EDT_MCP_SEMANTIC_CACHE_DIR", cache, "EDT_MCP_SEMANTIC_SCOPES", "all")),
                System::currentTimeMillis, new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
                String id = s.start();
                try {
                    assertTrue(current.blocked.await(30, TimeUnit.SECONDS));
                    assertEquals(Long.valueOf(4), s.status().coverage().keywordProgress().estimatedRemainingDocuments());
                } finally { current.resume.countDown(); }
                assertEquals(State.DONE, s.await(id, 30000).state());
            }
        }
    }

    @Test public void availableProviderPreservesPersistedCanaryFailure() throws Exception {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var provider = new VectorLayerTest.Provider() {
            @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws java.io.IOException {
                throw new java.io.IOException("Canary rejected: HTTP 401");
            }
        };
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
        }
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""))) {
            var c = s.status().coverage();
            assertTrue(c.message(), c.message().contains("Canary rejected: HTTP 401"));
            assertTrue(c.vectorProgress().state(), c.vectorProgress().state().contains("Canary rejected: HTTP 401"));
        }
    }

    @Test public void previousModuleDensityBoundsRemaining() throws Exception {
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 6;
        for (int i : List.of(2, 3)) {
            host.sourceOverrides.put("base/CommonModules/M" + i + "/Module.bsl",
                IntStream.range(0, 50).mapToObj(n -> "Procedure M" + n + "() Export\nEndProcedure\n")
                    .collect(java.util.stream.Collectors.joining()));
        }
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(null, "none"))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
        }
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(new VectorLayerTest.Provider(), ""))) {
            var remaining = new java.util.concurrent.CopyOnWriteArrayList<Long>();
            var vectorRemaining = new java.util.concurrent.CopyOnWriteArrayList<Long>();
            host.modules.set(0);
            host.onLoad = n -> {
                if (n > 1) {
                    try {
                        var c = s.status().coverage();
                        remaining.add(c.keywordProgress().estimatedRemainingDocuments());
                        vectorRemaining.add(c.vectorProgress().estimatedRemainingDocuments());
                    }
                    catch (Exception e) { throw new AssertionError(e); }
                }
            };
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            assertEquals(List.of(103L, 102L, 52L, 2L, 1L), remaining);
            assertEquals(List.of(104L, 104L, 104L, 104L, 104L), vectorRemaining);
        }
    }

    @Test public void explicitJobPrewarmsQueryAndResidentRefreshDoesNotSpawn() throws Exception {
        var fake = new SidecarProviderTest();
        fake.temp.create();
        try {
            var store = fake.fixture();
            var marker = fake.temp.getRoot().toPath().resolve("warm");
            var logs = new java.util.concurrent.CopyOnWriteArrayList<String>();
            var provider = new SidecarEmbeddingProvider(fake.fake(store, marker), false, store,
                new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
                new SidecarEmbeddingProvider.Logs(logs::add), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis));
            var host = new Host(false);
            host.family = List.of("base");
            host.methodModules = 1;
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
            try (var s = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
                new ProviderFactory.Selection(provider, ""))) {
                var gate = java.nio.file.Path.of(marker + ".slow-start");
                host.onLoad = n -> {
                    try { java.nio.file.Files.createFile(gate); }
                    catch (java.io.IOException e) { throw new AssertionError(e); }
                };
                assertEquals(State.DONE, s.await(s.start(), 30000).state());
                var release = java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try { java.nio.file.Files.deleteIfExists(gate); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }, java.util.concurrent.CompletableFuture.delayedExecutor(9, TimeUnit.SECONDS));
                // Job completion and pre-warm dispatch share the service's
                // monitor; the DONE latch alone can precede dispatch.
                synchronized (s) { /* Wait for dispatch. */ }
                try {
                    SidecarProviderTest.awaitStartup(provider);
                    assertTrue(provider.status(), provider.status().contains("query resident"));
                } finally { release.get(30, TimeUnit.SECONDS); }
                host.onLoad = n -> {};
                provider.beginQuery(Duration.ofSeconds(10)).run();
                for (int i = 0; i < 3; i++) {
                    assertEquals(State.DONE, s.await(s.autoRefresh(), 30000).state());
                    provider.canary(List.of("canary"), EmbeddingProvider.Role.QUERY, true);
                    provider.canary(List.of("canary"), EmbeddingProvider.Role.DOCUMENT, false);
                }
                assertEquals(2, java.nio.file.Files.readAllLines(java.nio.file.Path.of(marker + ".launches")).size());
                assertEquals(2, logs.stream().filter(l -> l.startsWith("Launching sidecar")).count());
            }
        } finally { fake.temp.delete(); }
    }

    @Test public void downloadProgressReachesJobAndCoverageForBothAssets() throws Exception {
        checkDownloadProgress(false);
    }

    @Test public void retryDownloadProgressReachesJobAndCoverageForBothAssets() throws Exception {
        checkDownloadProgress(true);
    }

    private void checkDownloadProgress(boolean retry) throws Exception {
        var failFirst = new java.util.concurrent.atomic.AtomicBoolean(retry);
        var archive = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(archive)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("rcore-sidecar.exe"));
            byte[] payload = new byte[512 * 1024];
            new java.util.Random(1129).nextBytes(payload);
            zip.write(payload); zip.closeEntry();
        }
        byte[] bytes = archive.toByteArray();
        var path = temp.newFile().toPath();
        java.nio.file.Files.write(path, bytes);
        var sidecarAsset = new ModelStore.Asset("sidecar.zip", bytes.length, ModelStore.sha256(path));
        var sidecarEntered = new CountDownLatch(1);
        var modelEntered = new CountDownLatch(1);
        var releaseSidecar = new CountDownLatch(1);
        var releaseModel = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                if (exchange.getRequestURI().getPath().equals("/sidecar.zip")) {
                    if (failFirst.getAndSet(false)) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    exchange.sendResponseHeaders(200, bytes.length);
                    int half = bytes.length / 2;
                    exchange.getResponseBody().write(bytes, 0, half);
                    exchange.getResponseBody().flush();
                    sidecarEntered.countDown();
                    releaseSidecar.await(20, TimeUnit.SECONDS);
                    exchange.getResponseBody().write(bytes, half, bytes.length - half);
                } else {
                    exchange.sendResponseHeaders(200, ModelStore.ASSETS.get(0).size());
                    exchange.getResponseBody().write(new byte[256 * 1024]);
                    exchange.getResponseBody().flush();
                    modelEntered.countDown();
                    releaseModel.await(20, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        String mirror = "http://127.0.0.1:" + server.getAddress().getPort();
        var http = java.net.http.HttpClient.newHttpClient();
        var sidecar = new SidecarStore(temp.newFolder().toPath().resolve("sidecar"), false, true, "test", sidecarAsset, mirror, http);
        var store = new ModelStore(temp.newFolder().toPath(), false, mirror, http, ModelStore.ASSETS);
        var provider = new SidecarEmbeddingProvider(List.of("unused"), true, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(sidecar, "cpu", 1));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        try (var s = new KeywordSearchService(host, temp.newFolder().toPath(), settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""))) {
            if (retry) {
                assertEquals(State.DONE, s.await(s.start(false, true), 30000).state());
                assertTrue(sidecar.missingReason(), sidecar.missingReason().startsWith("Sidecar download failed:"));
            }
            String id = s.start(false, true);
            try {
                assertTrue(sidecarEntered.await(20, TimeUnit.SECONDS));
                String sidePhase;
                try { sidePhase = awaitDownloadProgress(s, "sidecar.zip", bytes.length / 2, bytes.length); }
                catch (AssertionError e) { sidePhase = e.getMessage(); }
                String sideJob = s.await(id, 0).progress().toString();
                String sideHeader = s.status().coverage().message().split("\\.", 2)[0];
                releaseSidecar.countDown();
                assertTrue(modelEntered.await(20, TimeUnit.SECONDS));
                var modelAsset = ModelStore.ASSETS.get(0);
                String modelPhase;
                try { modelPhase = awaitDownloadProgress(s, modelAsset.name(), 256 * 1024, modelAsset.size()); }
                catch (AssertionError e) { modelPhase = e.getMessage(); }
                assertFalse(sidePhase + "; " + modelPhase,
                    sidePhase.startsWith("No download progress") || modelPhase.startsWith("No download progress"));
                String modelJob = s.await(id, 0).progress().toString();
                String modelHeader = s.status().coverage().message().split("\\.", 2)[0];
                assertTrue(sidePhase, sidePhase.contains("downloading sidecar.zip: " + bytes.length / 2 + "/" + bytes.length + " bytes"));
                assertTrue(sideJob, sideJob.contains(sidePhase));
                assertTrue(modelPhase, modelPhase.contains("downloading " + modelAsset.name() + ": " + (256 * 1024) + "/" + modelAsset.size() + " bytes"));
                assertTrue(modelJob, modelJob.contains(modelPhase));
                String preparing = "Keyword-only (BM25) while the running job prepares the built-in engine";
                assertEquals("Sidecar: " + sideHeader + "; Model: " + modelHeader, preparing, sideHeader);
                assertEquals(preparing, modelHeader);
            } finally { releaseSidecar.countDown(); releaseModel.countDown(); }
            assertEquals(State.DONE, s.await(id, 30000).state());
        } finally { releaseSidecar.countDown(); releaseModel.countDown(); server.stop(0); }
    }


    private static String awaitDownloadProgress(KeywordSearchService service, String asset, long bytes, long size) throws Exception {
        String expected = "downloading " + asset + ": " + bytes + "/" + size + " bytes";
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        String phase;
        do {
            var progress = service.status().coverage().vectorProgress();
            phase = progress.state();
            // The download ETA is the phase ETA, never a second "ETA" inside the state.
            if (phase.contains(expected) && phase.contains("bytes/s") && progress.etaSeconds() != null && !phase.contains("ETA")) {
                return phase;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < until);
        throw new AssertionError("No download progress for " + asset + ": " + phase);
    }

    @Test public void prewarmOnlyAfterSuccessfulExplicitVectorJob() throws Exception {
        var count = new AtomicInteger();
        var provider = new VectorLayerTest.Provider() {
            @Override public void prewarmQuery() { count.incrementAndGet(); }
        };
        var root = temp.newFolder().toPath();
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_CACHE_DIR", temp.newFolder().toString()));
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        try (var s = new KeywordSearchService(host, root, settings, System::currentTimeMillis,
            new ProviderFactory.Selection(provider, ""))) {
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            s.status();
            assertEquals(1, count.get());
            assertEquals(State.DONE, s.await(s.autoRefresh(), 30000).state());
            s.status();
            assertEquals(1, count.get());
            assertEquals(State.DONE, s.await(s.clearIndex(), 30000).state());
            s.status();
            assertEquals(1, count.get());
            host.methodModules = 0;
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            s.status();
            assertEquals(1, count.get());
            host.methodModules = 1;
            provider.failure = true;
            host.customSource = "Procedure UncachedFailure() Export\nEndProcedure\n";
            assertEquals(State.DONE, s.await(s.start(), 30000).state());
            s.status();
            assertEquals(1, count.get());
        }
        provider.failure = false;
        var blocked = new Host(true);
        blocked.family = List.of("base");
        blocked.methodModules = 20;
        try (var s = new KeywordSearchService(blocked, temp.newFolder().toPath(), settings,
            System::currentTimeMillis, new ProviderFactory.Selection(provider, ""))) {
            String id = s.start();
            try {
                assertTrue(blocked.blocked.await(30, TimeUnit.SECONDS));
                s.cancel(id);
            } finally { blocked.resume.countDown(); }
            assertEquals(State.CANCELLED, s.await(id, 30000).state());
            s.status();
            assertEquals(1, count.get());
        }
    }

    @Test public void settingsChangesInvalidatePublishedIndexUntilReconciled() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 1;
        var documents = temp.newFolder().toPath();
        java.nio.file.Files.writeString(documents.resolve("guide.md"), "# Guide\nquartzfication");
        var configured = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none",
            "EDT_MCP_SEMANTIC_DOC_DIRS", documents.toString()));
        var current = new java.util.concurrent.atomic.AtomicReference<>(keywordSettings());
        try (var service = new KeywordSearchService(host, temp.newFolder().toPath(), current.get())) {
            service.currentSettings(current::get);
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            current.set(configured);
            var status = service.status().coverage();
            assertEquals(Readiness.stopped, status.readiness());
            assertTrue(status.message(), status.message().contains("Settings changed: documentation folders not indexed yet"));
            assertEquals(Readiness.stopped, service.search(request()).coverage().readiness());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            var hit = service.search(folderRequest("quartzfication")).hits().get(0);
            assertEquals("", hit.location().projectName());
            current.set(keywordSettings());
            assertEquals(Readiness.stopped, service.status().coverage().readiness());
            assertTrue(service.status().coverage().message().contains("Settings changed: documentation folders not indexed yet"));
            assertEquals(0, service.search(folderRequest("quartzfication")).total());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            assertEquals(0, service.status().coverage().sources().get(1).indexed());
            current.set(SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none", "EDT_MCP_SEMANTIC_SCOPES", "all")));
            assertEquals(Readiness.stopped, service.status().coverage().readiness());
            assertTrue(service.search(request()).coverage().message().contains("indexing scope not indexed yet"));
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals(Readiness.ready, service.status().coverage().readiness());
        }
    }

    @Test public void startupRemovesLegacyIndexesButSkipsLockedDirectories() throws Exception {
        var root = temp.newFolder().toPath();
        var legacy = new KeywordIndex(root, "legacy");
        var locked = new KeywordIndex(root, "locked");
        var keep = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        try (var build = legacy.new Build()) { build.checkpoint(Map.of("base", "legacy")); }
        try (var build = locked.new Build()) { build.checkpoint(Map.of("base", "locked")); }
        try (var build = keep.new Build()) { build.checkpoint(Map.of("base", KeywordSearchService.WORKSPACE)); }
        // A hash-named directory that is not one of our indexes is never touched.
        var foreign = java.nio.file.Files.createDirectories(root.resolve(MethodExtractor.hash("foreign")));
        var foreignFile = java.nio.file.Files.writeString(foreign.resolve("data.bin"), "keep");
        var sibling = java.nio.file.Files.createDirectories(root.resolve(MethodExtractor.hash("legacy") + ".pending"));
        var siblingFile = java.nio.file.Files.writeString(sibling.resolve("data.bin"), "keep");
        var empty = new KeywordIndex(root, "empty");
        try (var build = empty.new Build()) { build.checkpoint(Map.of("base", "empty")); }
        var emptyPending = java.nio.file.Files.createDirectories(root.resolve(MethodExtractor.hash("empty") + ".pending"));
        java.nio.file.Files.createFile(emptyPending.resolve("write.lock"));
        var reverse = new KeywordIndex(root, "reverse");
        try (var build = reverse.staging().new Build()) { build.checkpoint(Map.of("base", "reverse")); }
        var reversePath = java.nio.file.Files.createDirectories(root.resolve(MethodExtractor.hash("reverse")));
        var reverseFile = java.nio.file.Files.writeString(reversePath.resolve("data.bin"), "keep");
        try (var lock = locked.new ProjectLock();
             var service = new KeywordSearchService(new Host(false), root, keywordSettings())) {
            assertFalse(java.nio.file.Files.exists(root.resolve(MethodExtractor.hash("legacy"))));
            assertFalse(java.nio.file.Files.exists(emptyPending));
            assertNotNull("A held writer lock keeps the directory", locked.summary());
            assertEquals("keep", java.nio.file.Files.readString(foreignFile));
            assertTrue("Foreign same-hash pending file removed", java.nio.file.Files.exists(siblingFile));
            assertEquals("keep", java.nio.file.Files.readString(siblingFile));
            assertEquals("keep", java.nio.file.Files.readString(reverseFile));
            assertNull(reverse.staging().summary());
            assertNotNull(keep.summary());
        }
    }
    @Test public void projectSetChangeDuringRunSchedulesFollowUp() throws Exception {
        var host = new Host(true);
        host.methodModules = 2;
        host.blockAt = 1;
        var root = temp.newFolder().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var first = service.start();
            try {
                assertTrue(host.blocked.await(10, TimeUnit.SECONDS));
                host.family = List.of("base", "ext", "other");
            } finally { host.resume.countDown(); }
            assertEquals(State.FAILED, service.await(first, 30000).state());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (service.status().coverage().readiness() != Readiness.ready && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertEquals(Readiness.ready, service.status().coverage().readiness());
            assertEquals(6, service.search(request()).total());
        }
    }

    @Test public void undeterminedMembershipAtTheEndKeepsThePassAndRechecksLater() throws Exception {
        var host = new Host(true);
        host.methodModules = 2;
        host.blockAt = 1;
        var root = temp.newFolder().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var first = service.start();
            try {
                assertTrue(host.blocked.await(10, TimeUnit.SECONDS));
                // A project opened mid-pass is still registering when the pass ends.
                host.loading = true;
            } finally { host.resume.countDown(); }
            assertEquals(State.DONE, service.await(first, 30000).state());
            host.family = List.of("base", "ext", "other");
            host.loading = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (service.search(request()).total() != 6 && System.nanoTime() < deadline) { Thread.sleep(50); }
            assertEquals("The re-check indexes the project that finished registering", 6, service.search(request()).total());
        }
    }

    @Test public void completedIndexDoesNotDetectOfflineEditsUntilExplicitStart() throws Exception {
        var host = new Host(false);
        host.family = List.of("base");
        host.methodModules = 2;
        host.fingerprints = true;
        var root = temp.newFolder().toPath();
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
        }
        host.sourceOverrides.put("base/CommonModules/M0/Module.bsl", "Procedure OfflineEdit() Export\nEndProcedure\n");
        host.modules.set(0);
        try (var service = new KeywordSearchService(host, root, keywordSettings())) {
            var query = new SearchRequest(Set.of(), "OfflineEdit", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            assertEquals(FreshnessState.upToDate, service.status().coverage().freshness().state());
            assertTrue(service.search(query).hits().isEmpty());
            assertEquals(State.DONE, service.await(service.start(), 30000).state());
            assertEquals("OfflineEdit", ((MethodHit)service.search(query).hits().get(0)).methodName());
            assertEquals("Only the module edited while EDT was closed is parsed", 1, host.modules.get());
        }
    }
    @Test public void projectFilterBeforeAnyIndexNamesTheStartAction() throws Exception {
        try (var service = new KeywordSearchService(new Host(false), temp.newFolder().toPath(), keywordSettings())) {
            var query = new SearchRequest(Set.of("base"), "find", Set.of(), Visibility.exported, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            var failure = assertThrows(IllegalArgumentException.class, () -> service.search(query));
            assertTrue(failure.getMessage(), failure.getMessage().contains("Nothing is indexed yet: call semantic_index action=start"));
        }
    }
}
