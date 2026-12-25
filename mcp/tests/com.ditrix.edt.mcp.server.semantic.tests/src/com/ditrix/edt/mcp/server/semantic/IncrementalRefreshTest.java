// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.DocValues;
import org.apache.lucene.store.NIOFSDirectory;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.xtext.parser.IParser;
import org.junit.After;
import org.junit.Before;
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
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.MethodHit;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SearchRequest;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Visibility;

/** A refresh parses only the modules whose saved files changed, and leaves the index a full reindex would give. */
public class IncrementalRefreshTest
{
    private static final String GOODS = "CommonModules/Goods/Module.bsl";
    private static final String STOCK = "CommonModules/РаботаСоСкладом/Module.bsl";
    private static final String MANAGER = "Catalogs/Товары/ManagerModule.bsl";
    private static final String GOODS_TEXT = "// Finds a product.\nProcedure FindProduct() Export\nEndProcedure\n\n"
        + "// Shared entry.\nProcedure Fill() Export\nEndProcedure\n";
    private static final String STOCK_TEXT = "// Находит остаток товара.\nПроцедура НайтиОстаток() Экспорт\nКонецПроцедуры\n\n"
        + "// Общий вход.\nПроцедура Fill() Экспорт\nКонецПроцедуры\n";

    private static IParser parser;
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Host host = new Host();
    private final Provider provider = new Provider("test");
    private Path root;
    private Path cache;
    private KeywordSearchService service;

    @BeforeClass public static void setup() {
        parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    }

    @Before public void index() throws Exception {
        root = temp.newFolder().toPath();
        cache = temp.newFolder().toPath();
        host.put("base", GOODS, GOODS_TEXT);
        host.put("base", STOCK, STOCK_TEXT);
        host.put("base", MANAGER, "// Fills a new item.\nПроцедура Fill() Экспорт\nКонецПроцедуры\n");
        host.put("ext", GOODS, "// Extension part.\nProcedure Fill() Export\nEndProcedure\n");
        host.put("ext", STOCK, STOCK_TEXT);
        open(provider, Map.of());
        assertEquals(allModules(), parsedBy(service.start()));
    }

    @After public void close() { service.close(); }

    @Test public void aChangedExportedMethodParsesItsModuleOnly() throws Exception {
        for (String path : List.of(STOCK, GOODS)) {
            host.edit("base", path, text -> text.replace("НайтиОстаток()", "НайтиОстаток(Склад)").replace("FindProduct()", "FindProduct(Name)"));
            assertEquals(List.of("base/" + path), parsedBy(service.autoRefresh()));
            assertEquals("Only the changed method is embedded", "1", published("embedded"));
            assertSameAsReindex();
        }
    }

    @Test public void aChangedBodyParsesOneModuleAndEmbedsNothing() throws Exception {
        for (String path : List.of(STOCK, GOODS)) {
            host.edit("base", path, text -> text.replaceFirst("\nКонецПроцедуры", "\n\tА = 1;\nКонецПроцедуры")
                .replaceFirst("\nEndProcedure", "\n\tA = 1;\nEndProcedure"));
            assertEquals(List.of("base/" + path), parsedBy(service.autoRefresh()));
            assertEquals("0", published("embedded"));
            assertSameAsReindex();
        }
    }

    @Test public void anExplicitStartAndASaveWithoutAChangeParseNothing() throws Exception {
        assertEquals(List.of(), parsedBy(service.autoRefresh()));
        assertEquals(List.of(), parsedBy(service.start()));
        assertSameAsReindex();
    }

    @Test public void aChangedMetadataFileParsesItsModuleAgain() throws Exception {
        host.metadata.put("base/" + STOCK, "changed");
        assertEquals(List.of("base/" + STOCK), parsedBy(service.autoRefresh()));
        host.metadata.put("base/" + GOODS, "changed");
        assertEquals(List.of("base/" + GOODS), parsedBy(service.autoRefresh()));
    }

    @Test public void theSameBytesReadInAnotherEncodingParseAgain() throws Exception {
        host.encoding = "windows-1251";
        // The English-only modules read the same in both encodings.
        assertEquals(List.of("base/" + MANAGER, "base/" + STOCK, "ext/" + STOCK), parsedBy(service.autoRefresh()));
    }

    @Test public void anAddedRenamedOrRemovedModuleLeavesTheOtherProjectAlone() throws Exception {
        host.put("ext", "CommonModules/Новый/Module.bsl", "Процедура НовыйМетод() Экспорт\nКонецПроцедуры\n");
        assertOnlyExtension(parsedBy(service.autoRefresh()));
        assertEquals(1, total("НовыйМетод"));
        assertSameAsReindex();

        host.put("ext", "CommonModules/Renamed/Module.bsl", host.remove("ext", "CommonModules/Новый/Module.bsl"));
        assertOnlyExtension(parsedBy(service.autoRefresh()));
        assertEquals("The method is stored once, under the new name", 1, total("НовыйМетод"));
        assertTrue(documents().keySet().stream().noneMatch(key -> key.contains("/Новый/")));
        assertSameAsReindex();

        host.remove("ext", "CommonModules/Renamed/Module.bsl");
        host.remove("ext", STOCK);
        assertOnlyExtension(parsedBy(service.autoRefresh()));
        assertEquals(0, total("НовыйМетод"));
        assertTrue(documents().keySet().stream().noneMatch(key -> key.startsWith("ext/" + STOCK)));
        assertSameAsReindex();
    }

    @Test public void skippedAndPartlyReadModulesAreReadAgain() throws Exception {
        host.unavailable = "base/" + STOCK;
        host.edit("base", STOCK, text -> text + "\n");
        host.edit("ext", GOODS, text -> text + "Procedure Broken(");
        assertEquals(List.of("base/" + STOCK, "ext/" + GOODS), parsedBy(service.autoRefresh()));
        assertEquals("2", published("skipped"));

        // Neither file changes again: both are read because their last read was not whole.
        host.unavailable = null;
        assertEquals(List.of("base/" + STOCK, "ext/" + GOODS), parsedBy(service.autoRefresh()));
        assertEquals("1", published("skipped"));
        assertEquals(List.of("ext/" + GOODS), parsedBy(service.autoRefresh()));
        assertSameAsReindex();
    }

    @Test public void aModuleChangedDuringThePassGoesIntoTheNextOne() throws Exception {
        host.edit("base", GOODS, text -> text.replace("FindProduct", "FirstEdit"));
        // One carried-over module and the parsed one are saved again while the pass runs.
        host.onLoad = address -> {
            host.onLoad = other -> { };
            host.edit("ext", STOCK, text -> text.replace("НайтиОстаток", "ПозднееИмя"));
        };
        assertEquals(List.of("base/" + GOODS), parsedBy(service.autoRefresh()));
        assertEquals(1, total("FirstEdit"));
        assertEquals("The published text stays until the module is read whole", 2, total("НайтиОстаток"));
        assertEquals("1", published("skipped"));

        assertEquals(List.of("ext/" + STOCK), parsedBy(service.autoRefresh()));
        assertEquals(1, total("ПозднееИмя"));
        assertEquals(1, total("НайтиОстаток"));
        assertSameAsReindex();
    }

    @Test public void aChangedScopeReadsEveryModule() throws Exception {
        host.edit("base", STOCK, text -> text + "\nПроцедура Внутренняя()\nКонецПроцедуры\n");
        assertEquals(List.of("base/" + STOCK), parsedBy(service.autoRefresh()));
        assertEquals(0, total("Внутренняя"));
        service.close();
        open(provider, Map.of("EDT_MCP_SEMANTIC_SCOPES", "all"));
        assertEquals(allModules(), parsedBy(service.autoRefresh()));
        assertEquals(1, total("Внутренняя"));
        assertEquals(List.of(), parsedBy(service.autoRefresh()));
    }

    @Test public void aChangedModelReadsEveryModule() throws Exception {
        service.close();
        open(new Provider("another"), Map.of());
        assertEquals(allModules(), parsedBy(service.autoRefresh()));
        assertEquals(List.of(), parsedBy(service.autoRefresh()));
    }

    @Test public void aChangedCodeLanguageReadsThatProjectOnly() throws Exception {
        host.languages.put("base", "English");
        assertEquals(List.of("base/" + MANAGER, "base/" + GOODS, "base/" + STOCK), parsedBy(service.autoRefresh()));
        assertEquals(1, total("Catalogs.Товары.Fill"));
        assertSameAsReindex();
    }

    @Test public void documentsAnotherVersionMadeAreReadAgain() throws Exception {
        var index = new KeywordIndex(root, KeywordSearchService.WORKSPACE);
        for (String extractor : new String[] { "older", null }) {
            var data = new HashMap<>(index.manifest().data());
            assertFalse("The versions are recorded", data.getOrDefault("extractor", "").isEmpty());
            if (extractor == null) { data.remove("extractor"); } else { data.put("extractor", extractor); }
            try (var build = index.new Build(true)) { build.checkpoint(data); }
            assertEquals(allModules(), parsedBy(service.autoRefresh()));
            assertEquals(List.of(), parsedBy(service.autoRefresh()));
        }
    }

    @Test public void reindexReadsEveryModuleAndAStoppedOneIsStillOwed() throws Exception {
        assertEquals(allModules(), parsedBy(service.reindex()));
        for (int stopAt : List.of(1, 2)) {
            assertEquals(allModules().subList(0, stopAt), stoppedAfter(stopAt, service::reindex));
            // Stopped before its first batch of vectors, it kept no module.
            assertEquals(allModules(), parsedBy(service.autoRefresh()));
            assertEquals(List.of(), parsedBy(service.autoRefresh()));
        }
    }

    @Test public void aStoppedReindexWithoutVectorsResumesWithTheUnreadModules() throws Exception {
        keywordsOnly();
        var first = stoppedAfter(2, service::reindex);
        var rest = new ArrayList<>(allModules());
        rest.removeAll(first);
        assertEquals("Read modules stay, unread ones are not carried over", rest, parsedBy(service.autoRefresh()));
        assertEquals("The full read is complete", List.of(), parsedBy(service.autoRefresh()));
    }

    @Test public void aStoppedRefreshResumesWithoutReadingAnythingTwice() throws Exception {
        keywordsOnly();
        host.edit("base", GOODS, text -> text.replace("FindProduct", "FindGoods"));
        host.edit("base", STOCK, text -> text.replace("НайтиОстаток", "НайтиЗапас"));
        host.edit("ext", STOCK, text -> text.replace("НайтиОстаток", "НайтиРезерв"));
        assertEquals(List.of("base/" + GOODS), stoppedAfter(1, service::autoRefresh));
        assertEquals(2, total("НайтиОстаток"));
        assertEquals(List.of("base/" + STOCK), stoppedAfter(1, service::autoRefresh));
        assertEquals(List.of("ext/" + STOCK), parsedBy(service.autoRefresh()));
        assertEquals(1, total("НайтиРезерв"));
        assertSameAsReindex();
    }

    @Test public void methodsLeftWithoutVectorsGetThemFromTheNextPass() throws Exception {
        host.edit("base", STOCK, text -> text.replace("НайтиОстаток()", "НайтиОстаток(Склад)"));
        provider.failOn = "НайтиОстаток(Склад)";
        assertEquals(List.of("base/" + STOCK), parsedBy(service.autoRefresh()));
        int documents = documents().size();
        assertTrue(Integer.parseInt(published("vectorCount")) < documents);
        provider.failOn = null;
        assertEquals("The module is unchanged, but its methods need vectors", List.of("base/" + STOCK), parsedBy(service.autoRefresh()));
        assertEquals(Integer.toString(documents), published("vectorCount"));
        assertSameAsReindex();
    }

    /** Compares the documents, their vectors and the ranked answers with those a full reindex gives. */
    private void assertSameAsReindex() throws Exception {
        var documents = documents();
        var answers = answers();
        assertEquals(allModules(), parsedBy(service.reindex()));
        assertEquals(documents(), documents);
        assertEquals(answers(), answers);
    }

    /** Every published document by its key: its stored fields and vector. */
    private Map<String, List<String>> documents() throws IOException {
        var result = new TreeMap<String, List<String>>();
        try (var directory = new NIOFSDirectory(root.resolve(MethodExtractor.hash(KeywordSearchService.WORKSPACE)));
            var reader = DirectoryReader.open(directory)) {
            for (var leaf : reader.leaves()) {
                var live = leaf.reader().getLiveDocs();
                var vectors = DocValues.getBinary(leaf.reader(), "halfVector");
                for (int i = 0; i < leaf.reader().maxDoc(); i++) {
                    if (live != null && !live.get(i)) { continue; }
                    var fields = new ArrayList<String>();
                    var document = leaf.reader().storedFields().document(i);
                    document.forEach(field -> fields.add(field.name() + "=" + field.stringValue()));
                    Collections.sort(fields);
                    fields.add(vectors.advanceExact(i) ? vectors.binaryValue().toString() : "no vector");
                    assertEquals("One document per method", null, result.put(document.get("key"), fields));
                }
            }
        }
        return result;
    }

    /** The hits of exact-name, keyword and dense queries, with a page smaller than the number of equal names. */
    private List<Object> answers() {
        var answers = new ArrayList<Object>();
        for (String query : List.of("Fill", "Find product", "остаток товара", "НайтиОстаток", "Shared entry")) {
            for (int limit : List.of(3, 50)) { answers.add(service.search(request(query, limit)).hits()); }
        }
        return answers;
    }

    private long total(String method) {
        return service.search(request(method, 50)).hits().stream()
            .filter(hit -> hit.text().contains("exact-name match") && hit instanceof MethodHit).count();
    }

    private static SearchRequest request(String query, int limit) {
        return new SearchRequest(Set.of(), query, Set.of(), Visibility.all, true, Set.of(Source.methods), limit, 0, false, 50);
    }

    private String published(String field) throws IOException {
        return new KeywordIndex(root, KeywordSearchService.WORKSPACE).summary().data().get(field);
    }

    private void open(Provider vectors, Map<String, String> settings) {
        var environment = new HashMap<>(settings);
        environment.put("EDT_MCP_SEMANTIC_CACHE_DIR", cache.toString());
        service = new KeywordSearchService(host, root, SemanticSettings.from(environment), System::currentTimeMillis,
            new ProviderFactory.Selection(vectors, vectors == null ? "none" : ""));
    }

    /** A pass without vectors keeps a checkpoint when it stops, wherever it stops. */
    private void keywordsOnly() throws Exception {
        service.close();
        root = temp.newFolder().toPath();
        open(null, Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
        assertEquals(allModules(), parsedBy(service.start()));
    }

    /** The modules a completed job parsed, in order. */
    private List<String> parsedBy(String job) {
        var done = service.await(job, 60_000);
        assertEquals(done.errorMessage(), State.DONE, done.state());
        return host.takeParsed();
    }

    /** The modules a job parsed before it was stopped while it loaded the given one. */
    private List<String> stoppedAfter(int modules, java.util.concurrent.Callable<String> start) throws Exception {
        var job = new AtomicReference<String>();
        var submitted = new java.util.concurrent.CountDownLatch(1);
        host.onLoad = address -> {
            if (host.parsed.size() < modules) { return; }
            try { assertTrue(submitted.await(30, java.util.concurrent.TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
            service.cancel(job.get());
        };
        job.set(start.call());
        submitted.countDown();
        assertEquals(State.CANCELLED, service.await(job.get(), 60_000).state());
        host.onLoad = address -> { };
        return host.takeParsed();
    }

    private List<String> allModules() {
        var all = new ArrayList<String>();
        for (String project : host.workspaceProjects()) {
            host.enumerateModules(project).paths().forEach(path -> all.add(project + "/" + path));
        }
        return all;
    }

    private static void assertOnlyExtension(List<String> parsed) {
        assertTrue(parsed.toString(), parsed.stream().allMatch(address -> address.startsWith("ext/")));
    }

    /** A vector per text, so that a dense ranking depends on what the document says. */
    private static final class Provider extends VectorLayerTest.Provider {
        private final String model;
        volatile String failOn;
        Provider(String model) { this.model = model; }
        @Override public ProviderDescriptor descriptor() { return new ProviderDescriptor(model, "q:", "d:", "mean", 3, 2, "r", ""); }
        @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
            String fail = failOn;
            if (fail != null && texts.stream().anyMatch(text -> text.contains(fail))) { throw new IOException("Offline"); }
            return texts.stream().map(text -> new float[] { 1 + Math.floorMod(text.hashCode(), 97), 1 + Math.floorMod(text.length(), 13), 1 }).toList();
        }
    }

    /** A workspace of saved modules that records which of them were parsed. */
    private static final class Host implements SemanticHost {
        final Map<String, Map<String, String>> projects = new TreeMap<>();
        final Map<String, String> languages = new HashMap<>();
        final Map<String, String> metadata = new HashMap<>();
        final List<String> parsed = new CopyOnWriteArrayList<>();
        volatile Consumer<String> onLoad = address -> { };
        volatile String unavailable;
        volatile String encoding = "UTF-8";

        void put(String project, String path, String text) { projects.computeIfAbsent(project, p -> new TreeMap<>()).put(path, text); }
        String remove(String project, String path) { return projects.get(project).remove(path); }
        void edit(String project, String path, java.util.function.UnaryOperator<String> change) {
            String old = projects.get(project).get(path);
            String text = change.apply(old);
            assertNotEquals("The edit changes the module", old, text);
            put(project, path, text);
        }
        List<String> takeParsed() {
            var taken = List.copyOf(parsed);
            parsed.clear();
            return taken;
        }

        @Override public <T> T readBatch(String p, String n, BiFunction<IBmTransaction, IProgressMonitor, T> read) {
            throw new UnsupportedOperationException();
        }
        @Override public List<String> workspaceProjects() { return List.copyOf(projects.keySet()); }
        @Override public ProjectModules enumerateModules(String project) {
            return new ProjectModules(codeLanguage(project), false, List.copyOf(projects.get(project).keySet()));
        }
        @Override public String codeLanguage(String project) { return languages.getOrDefault(project, "Russian"); }
        @Override public ModuleFingerprint moduleFingerprint(String project, String path) {
            byte[] bytes = projects.get(project).get(path).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return new ModuleFingerprint(MethodExtractor.hash(java.util.HexFormat.of().formatHex(bytes)),
                MethodExtractor.hash(new String(bytes, java.nio.charset.Charset.forName(encoding))),
                metadata.getOrDefault(project + "/" + path, ""));
        }
        @Override public Module loadModule(String project, String path) {
            String address = project + "/" + path;
            parsed.add(address);
            onLoad.accept(address);
            if (address.equals(unavailable)) { return null; }
            String text = new String(projects.get(project).get(path).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.charset.Charset.forName(encoding));
            return (Module) parser.parse(new StringReader(text)).getRootASTElement();
        }
        @Override public Kind kind() { return Kind.HEADLESS; }
        @Override public Registration registerJobSource(SemanticJobSource source) { return () -> { }; }
        @Override public Registration acquireLease(Duration maximum, Runnable onExpiry) { return () -> { }; }
        @Override public Registration registerPreDrain(Runnable callback) { return () -> { }; }
    }
}
