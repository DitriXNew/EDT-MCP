// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class KeywordIndexTest
{
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static MethodDocument doc(String name, ModuleKind kind, boolean deprecated, boolean exported, String text)
    {
        return new MethodDocument("base", "CommonModules/Test/Module.bsl", name, 0, false, ("ЗначениеРеквизитаОбъекта".equals(name) ? "ОбщегоНазначения." : "Test.") + name,
            IdentifierSplitter.words(name), "Procedure " + name + "() Export", text, "", "",
            kind, exported, deprecated, List.of("Public"), 1, 3, "hash", "English");
    }

    private static SearchRequest request(String query, Set<ModuleKind> kinds, boolean deprecated, int offset)
    {
        return new SearchRequest(Set.of(), query, kinds, Visibility.exported, deprecated, Set.of(Source.methods), 1, offset, true,
            SemanticSearchService.MAX_TOP);
    }

    @Test public void vectorsRankBeforeLexicalNoiseButExactNamesPin() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(doc("Needle", ModuleKind.common, false, true, "same lexical words"), new float[]{0,1}, "a");
            build.add(doc("Meaning", ModuleKind.common, false, true, "other language"), new float[]{1,0}, "b");
            build.add(doc("Private", ModuleKind.common, false, false, "same lexical words"), new float[]{1,0}, "c");
            build.checkpoint(Map.of("generation", "test"));
            var request = request("same lexical words", Set.of(), true, 0);
            var dense = index.search(request, Set.of("base"), new float[]{1,0}, false);
            assertEquals(2, dense.total());
            assertEquals("Meaning", ((MethodHit)dense.hits().get(0)).methodName());
            var hybrid = index.search(request, Set.of("base"), new float[]{1,0}, true);
            assertEquals("Needle", ((MethodHit)hybrid.hits().get(0)).methodName());
            String head = hybrid.hits().get(0).text().split("\\R", 2)[0];
            assertTrue("A hybrid hit names its rank in each ranking and its dense similarity: " + head,
                head.matches(".*; hybrid: keyword #1, meaning #2; KNN score: [0-9.]+"));
            var both = index.search(new SearchRequest(Set.of(), "same lexical words", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 10, 0, true, SemanticSearchService.MAX_TOP), Set.of("base"), new float[]{1,0}, true);
            String meaning = both.hits().get(1).text().split("\\R", 2)[0];
            assertTrue(meaning, meaning.matches(".*; hybrid: keyword not in top 100, meaning #1; KNN score: [0-9.]+"));
            assertNotNull(SemanticUi.confidence(hybrid.hits().get(0), 1.0));
            assertTrue(SemanticUi.hybrid(hybrid.hits().get(0)));
            assertFalse("A hybrid hit is never hidden", SemanticUi.weak(hybrid.hits().get(0), 100.0, 80));
            assertFalse(dense.hits().get(0).text().contains("hybrid"));
            assertFalse(SemanticUi.hybrid(dense.hits().get(0)));
            var pinned = index.search(request("Needle", Set.of(), true, 0), Set.of("base"), new float[]{1,0}, false);
            assertEquals("Needle", ((MethodHit)pinned.hits().get(0)).methodName());
            assertTrue(pinned.hits().get(0).text().contains("exact-name match"));
            assertTrue(pinned.hits().get(0).text(), pinned.hits().get(0).text().startsWith("Test.Needle; common; publicApi; exported; "));
        }
    }

    @Test public void aDenseSearchGivesFolderHitsTheirSimilarity() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        String folder = temp.getRoot().getPath();
        try (var build = index.new Build()) {
            for (var d : FolderChunker.markdown("base", folder, "guide.md", "# Reservation\nReserve goods for an order.\n")) {
                build.add(d, new float[]{1,0}, "doc", "");
            }
            for (var d : FolderChunker.gherkin("base", folder, "orders.feature", "Feature: Orders\nScenario: Reserve goods\n  Given an order\n")) {
                build.add(d, new float[]{0.6f,0.8f}, "test", "");
            }
            build.checkpoint(Map.of("generation", "test"));
            var request = new SearchRequest(Set.of(), "reserve goods", Set.of(), Visibility.exported, true,
                Set.of(Source.documentation, Source.tests), 10, 0, false, SemanticSearchService.MAX_TOP);
            var dense = index.search(request, Set.of("base"), new float[]{1,0}, false);
            assertEquals(2, dense.total());
            for (var hit : dense.hits()) { assertNotNull(hit.toString(), SemanticUi.knnScore(hit)); }
            assertEquals("100%", SemanticUi.confidence(dense.hits().get(0), SemanticUi.knnScore(dense.hits().get(0))));
            assertTrue("The test hit is weaker than the document", SemanticUi.weak(dense.hits().get(1), SemanticUi.knnScore(dense.hits().get(0)), 80));
            var hybrid = index.search(new SearchRequest(Set.of(), "reserve goods", Set.of(), Visibility.exported, true,
                Set.of(Source.documentation, Source.tests), 10, 0, true,
                SemanticSearchService.MAX_TOP), Set.of("base"), new float[]{1,0}, true);
            assertTrue(hybrid.total() > 0);
            for (var hit : hybrid.hits()) {
                assertNotNull("A hybrid folder hit keeps its dense similarity: " + hit, SemanticUi.knnScore(hit));
                assertTrue(hit.toString(), SemanticUi.hybrid(hit));
                assertFalse("A hybrid hit is never hidden", SemanticUi.weak(hit, 100.0, 80));
            }
            var document = (DocumentationHit) hybrid.hits().stream().filter(DocumentationHit.class::isInstance).findFirst().orElseThrow();
            assertTrue(document.match(), document.match().matches("hybrid: keyword #[12], meaning #1"));
            assertNull("A dense hit has no hybrid ranks", ((DocumentationHit) dense.hits().get(0)).match());
        }
    }

    private static TextDocument chunk(String folder, List<String> headings, int part, int start, int end, String text)
    {
        return new TextDocument(Source.documentation, "base", folder, "guide.md", headings, "", "", List.of(),
            0, part, start, end, text, "", "en");
    }

    @Test public void overlappingChunksOfOneSectionShowOnceOverBothRanges() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        String folder = temp.getRoot().getPath();
        var section = List.of("Guide", "Reserve");
        try (var build = index.new Build()) {
            build.add(chunk(folder, section, 0, 82, 95, "Reserve goods for an order.\nThe reserve holds stock until shipping."), new float[]{1,0}, "a", "");
            build.add(chunk(folder, section, 1, 86, 97, "The reserve holds stock until shipping.\nThen ship."), new float[]{0.9f,0.1f}, "b", "");
            build.add(chunk(folder, section, 2, 120, 130, "Release a reservation."), new float[]{0.8f,0.2f}, "c", "");
            build.add(chunk(folder, List.of("Guide", "Release"), 0, 90, 96, "Reserve goods elsewhere."), new float[]{0.7f,0.3f}, "d", "");
            // Pieces of one long line: same line numbers, different text.
            build.add(chunk(folder, section, 3, 140, 140, "Reserve goods: first part of a long line."), new float[]{0.6f,0.4f}, "e", "");
            build.add(chunk(folder, section, 4, 140, 140, "second part of the same long line, about reserve."), new float[]{0.5f,0.5f}, "f", "");
            build.checkpoint(Map.of("generation", "test"));
            var request = new SearchRequest(Set.of(), "reserve goods", Set.of(), Visibility.exported, true,
                Set.of(Source.documentation), 10, 0, false, SemanticSearchService.MAX_TOP);
            var page = index.search(request, Set.of("base"), new float[]{1,0}, false);
            assertEquals("The repeated chunk is dropped; disjoint chunks, line pieces and another section stay", 5, page.total());
            var lines = page.hits().stream().map(hit -> hit.location().startLine() + "-" + hit.location().endLine()).toList();
            assertEquals(List.of("82-97", "120-130", "90-96", "140-140", "140-140"), lines);
        }
    }

    @Test public void suffixPrefixMeasuresTheRepeatedText()
    {
        assertEquals(5, KeywordIndex.suffixPrefix("abc hello", "hello world"));
        assertEquals(0, KeywordIndex.suffixPrefix("hello world", "abc hello"));
        assertEquals(0, KeywordIndex.suffixPrefix("first piece", "second piece"));
        assertEquals(3, KeywordIndex.suffixPrefix("aaa", "aaaa"));
        assertEquals(4, KeywordIndex.suffixPrefix("xabab", "ababz"));
        assertEquals(0, KeywordIndex.suffixPrefix("", "a"));
    }

    @Test public void topCapsRankedHitsAfterRankingButNeverExactMatches() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(doc("Needle", ModuleKind.common, false, true, "same lexical words"), new float[]{0,1}, "a");
            build.add(doc("First", ModuleKind.common, false, true, "same lexical words"), new float[]{1,0}, "b");
            build.add(doc("Second", ModuleKind.common, false, true, "other words"), new float[]{0.9f,0.1f}, "c");
            build.add(doc("Third", ModuleKind.common, false, true, "unrelated"), new float[]{0.8f,0.2f}, "d");
            build.checkpoint(Map.of("generation", "test"));
            for (boolean hybrid : List.of(false, true)) {
                var all = index.search(new SearchRequest(Set.of(), "Test.Needle lexical words", Set.of(), Visibility.exported, true,
                    Set.of(Source.methods), 10, 0, hybrid,
                    SemanticSearchService.MAX_TOP), Set.of("base"), new float[]{1,0}, hybrid);
                var top = index.search(new SearchRequest(Set.of(), "Test.Needle lexical words", Set.of(), Visibility.exported, true,
                    Set.of(Source.methods), 10, 0, hybrid, 2), Set.of("base"), new float[]{1,0}, hybrid);
                assertEquals("The exact-name match plus two ranked hits", 3, top.total());
                assertEquals(names(all).subList(0, 3), names(top));
            }
            var keyword = index.search(new SearchRequest(Set.of(), "lexical words", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 10, 0, false, 1));
            assertEquals("Without vectors top caps the keyword matches", 1, keyword.total());
            assertEquals(1, keyword.hits().size());
            var beyond = index.search(new SearchRequest(Set.of(), "lexical words", Set.of(), Visibility.exported, true,
                Set.of(Source.methods), 10, 1, false, 1));
            assertEquals(List.of(), beyond.hits());
        }
    }

    private static List<String> names(KeywordIndex.Page page)
    {
        return page.hits().stream().map(hit -> ((MethodHit) hit).methodName()).toList();
    }

    @Test public void hitTextNamesTheExportFlagOnlyWhereVisibilityDoesNot() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(new MethodDocument("base", "CommonModules/Test/Module.bsl", "Plain", 0, false, "Test.Plain",
                IdentifierSplitter.words("Plain"), "Procedure Plain() Export", "plain words", "", "",
                ModuleKind.common, true, false, List.of(), 1, 3, "hash", "English"), new float[]{1,0}, "a");
            build.checkpoint(Map.of("generation", "test"));
            String text = index.search(request("Plain", Set.of(), true, 0), Set.of("base"), new float[]{1,0}, false)
                .hits().get(0).text();
            assertTrue(text, text.startsWith("Test.Plain; common; exported; "));
            assertFalse(text, text.contains("exported; exported"));
        }
    }

    @Test public void viewReadsTheExportStateFromIndexHits() throws Exception
    {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(new MethodDocument("base", "CommonModules/Test/Module.bsl", "Plain", 0, false, "Test.Plain",
                IdentifierSplitter.words("Plain"), "Procedure Plain()", "plain words", "", "",
                ModuleKind.common, false, false, List.of(), 1, 3, "hash", "English"), new float[]{1,0}, "a");
            build.add(new MethodDocument("base", "CommonModules/Test/Module.bsl", "Shown", 1, false, "Test.Shown",
                IdentifierSplitter.words("Shown"), "Procedure Shown() Export", "shown words", "", "",
                ModuleKind.common, true, false, List.of(), 5, 7, "hash2", "English"), new float[]{1,0}, "b");
            build.add(doc("Api", ModuleKind.common, false, true, "api words"), new float[]{1,0}, "c");
            build.add(doc("Hidden", ModuleKind.common, false, false, "hidden words"), new float[]{1,0}, "d");
            build.checkpoint(Map.of("generation", "test"));
            var all = new SearchRequest(Set.of(), "words", Set.of(), Visibility.all, true, Set.of(Source.methods), 10, 0, false,
                SemanticSearchService.MAX_TOP);
            var hits = new java.util.HashMap<String, MethodHit>();
            index.search(all, Set.of("base"), null, false).hits().forEach(h -> hits.put(((MethodHit)h).methodName(), (MethodHit)h));
            assertEquals(hits.keySet().toString(), 4, hits.size());
            assertEquals("bsl/obj16/meth_obj", SemanticUi.methodIcon(hits.get("Plain")).get(0));
            assertEquals("A private common-module method is not called through its module", "Plain()", SemanticUi.callText(hits.get("Plain")));
            assertEquals("bsl/obj16/meth_exp_obj", SemanticUi.methodIcon(hits.get("Shown")).get(0));
            assertEquals("Test.Shown()", SemanticUi.callText(hits.get("Shown")));
            assertEquals("bsl/obj16/meth_exp_obj", SemanticUi.methodIcon(hits.get("Api")).get(0));
            assertEquals("bsl/obj16/meth_obj", SemanticUi.methodIcon(hits.get("Hidden")).get(0));
            assertEquals("Hidden()", SemanticUi.callText(hits.get("Hidden")));
        }
    }

    @Test public void similarReusesStoredVectorAndExcludesOnlyItsOwnDeclaration() throws Exception {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        var selected = doc("Needle", ModuleKind.common, false, true, "meaning");
        try (var build = index.new Build()) {
            build.add(selected, new float[]{1, 0}, "selected");
            build.add(doc("Similar", ModuleKind.common, false, true, "meaning"), new float[]{1, 0}, "similar");
            build.checkpoint(Map.of("generation", "test"));
            assertArrayEquals(new float[]{1, 0}, index.storedVector(selected).orElseThrow(), 0.0001f);
            assertTrue(index.storedVector(doc("Needle", ModuleKind.common, false, true, "changed")).isEmpty());
            var request = request("meaning", Set.of(), true, 0);
            var dense = index.search(request, Set.of("base"), index.storedVector(selected).orElseThrow(), false, selected);
            assertEquals(1, dense.total());
            assertEquals("Similar", ((MethodHit)dense.hits().get(0)).methodName());
            var lexical = index.search(request, Set.of("base"), null, false, selected);
            assertEquals(1, lexical.total());
            assertEquals("Similar", ((MethodHit)lexical.hits().get(0)).methodName());
        }
    }

    @Test public void generationCommitAndPruneReference() throws Exception
    {
        var workspace = temp.newFolder().toPath();
        var cache = new VectorCache(temp.newFolder().toPath());
        var session = new VectorSession(new VectorLayerTest.Provider(), cache);
        session.check();
        var vector = session.documents(List.of("doc")).vectors().get(0);
        cache.register(workspace);
        var index = new KeywordIndex(workspace, "base");
        var old = index.new Build();
        old.add(doc("Old", ModuleKind.common, false, true, "old"), vector, session.key("doc"));
        old.checkpoint(Map.of("generation","old"));
        old.close();
        assertEquals(0, cache.prune(java.time.Duration.ZERO));
        try (var next = index.new Build()) {
            next.add(doc("New", ModuleKind.common, false, true, "new"), vector, session.key("doc"));
            assertEquals("old", index.manifest().data().get("generation"));
            assertEquals(1, index.search(request("Old", Set.of(), true, 0)).total());
            assertThrows(IllegalStateException.class, () -> old.add(doc("Late", ModuleKind.common, false, true, "late")));
            next.checkpoint(Map.of("generation","new"));
            assertEquals("new", index.manifest().data().get("generation"));
            assertEquals(1, index.search(request("New", Set.of(), true, 0)).total());
        }
        index.clear();
        assertEquals(1, cache.prune(java.time.Duration.ZERO));
    }

    @Test public void previousCommitDetailsSurviveNextCheckpoint() throws Exception {
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, "base");
        var path = root.resolve(MethodExtractor.hash("base"));
        try (var build = index.new Build()) {
            build.add(doc("One", ModuleKind.common, false, true, "one"));
            build.checkpoint(Map.of("generation", "one", "docs:base/module", "1"));
            try (var dir = new org.apache.lucene.store.NIOFSDirectory(path);
                var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
                var previous = path.resolve(reader.getIndexCommit().getUserData().get("details"));
                build.checkpoint(Map.of("generation", "two", "docs:base/module", "1"));
                assertTrue(Files.isRegularFile(previous));
            }
        }
    }

    @Test public void previousCommitDetailsSurvivePublish() throws Exception {
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, "base");
        var path = root.resolve(MethodExtractor.hash("base"));
        try (var build = index.new Build()) {
            build.add(doc("One", ModuleKind.common, false, true, "one"));
            build.checkpoint(Map.of("generation", "one", "docs:base/module", "1"));
        }
        var staging = index.staging();
        var manifest = Map.of("generation", "two", "docs:base/module", "1");
        try (var build = staging.new Build()) {
            build.add(doc("Two", ModuleKind.common, false, true, "two"));
            build.checkpoint(manifest);
        }
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(path);
            var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
            var previous = path.resolve(reader.getIndexCommit().getUserData().get("details"));
            assertTrue(index.publish(staging, manifest, () -> true));
            assertTrue("A reader on the old published commit can still read its details", Files.isRegularFile(previous));
            assertEquals("two", index.manifest().data().get("generation"));
        }
    }

    @Test public void checkpointsExactNamesFiltersAndPaging() throws Exception
    {
        var index = new KeywordIndex(temp.getRoot().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(doc("Other", ModuleKind.common, false, true, "find product find product find product"));
            build.add(doc("FindProduct", ModuleKind.manager, true, true, "Find product"));
            build.add(doc("PrivateProduct", ModuleKind.common, false, false, "find product"));
            build.checkpoint(Map.of("generation","test"));
            assertEquals(3, index.manifest().count());
            var result = index.search(request("findproduct", Set.of(), true, 0));
            assertEquals("FindProduct", ((MethodHit)result.hits().get(0)).methodName());
            result = index.search(request("please find Test.FindProduct", Set.of(), true, 0));
            assertEquals(2, result.total());
            assertEquals("FindProduct", ((MethodHit)result.hits().get(0)).methodName());
            assertEquals("Other", ((MethodHit)index.search(request("please find Test.FindProduct", Set.of(), true, 1))
                .hits().get(0)).methodName());
            assertEquals(1, index.search(request("find product", Set.of(ModuleKind.common), true, 0)).total());
            assertEquals(1, index.search(request("find product", Set.of(), false, 0)).total());
            assertEquals(0, index.search(request("find product", Set.of(), true, 99)).hits().size());
            assertEquals(3, index.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.publicApi,
                true, Set.of(Source.methods), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            assertEquals(0, index.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.internalApi,
                true, Set.of(Source.methods), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            assertEquals(3, index.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            assertEquals(0, index.search(new SearchRequest(Set.of(), "product", Set.of(), Visibility.all, true,
                Set.of(Source.tests), 10, 0, false, SemanticSearchService.MAX_TOP)).total());
            build.add(doc("Uncommitted", ModuleKind.common, false, true, "product"));
            assertEquals(3, index.manifest().count());
        }
        assertEquals(3, index.manifest().count());
        index.clear();
        assertNull(index.manifest());
    }

    @Test public void fingerprintsAreNotInSearchCommitAndFilteredExactSearchUsesFloat16() throws Exception {
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, "base");
        try (var build = index.new Build()) {
            for (int i = 0; i < 120; i++) {
                build.add(doc("Exclude" + i, ModuleKind.manager, false, true, "noise"), new float[]{1,0}, "x");
            }
            build.add(doc("Eligible", ModuleKind.common, false, true, "different"), new float[]{0.6f,0.8f}, "eligible");
            build.add(doc("Lower", ModuleKind.common, false, true, "different"), new float[]{0,1}, "lower");
            build.checkpoint(Map.of("generation", "test", "fingerprint:base/module", "hash", "docs:base/module", "2"));
        }
        assertEquals("hash", index.manifest().data().get("fingerprint:base/module"));
        assertFalse(index.summary().data().containsKey("fingerprint:base/module"));
        var result = index.search(request("meaning", Set.of(ModuleKind.common), true, 0), Set.of("base"),
            new float[]{1,0}, false);
        assertEquals(2, result.total());
        assertEquals("Eligible", ((MethodHit)result.hits().get(0)).methodName());
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(root.resolve(MethodExtractor.hash("base")));
            var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
            assertFalse(reader.getIndexCommit().getUserData().containsKey("fingerprint:base/module"));
            var leaf = reader.leaves().get(0).reader();
            assertNull(leaf.getFloatVectorValues("vector"));
            var values = leaf.getBinaryDocValues("halfVector");
            assertTrue(values.advanceExact(0));
            assertEquals(4, values.binaryValue().length);
        }
    }

    @Test public void exactFloat16RanksAgainstIndependentNameOracle() throws Exception {
        var root = temp.newFolder().toPath();
        var path = root.resolve(MethodExtractor.hash("base"));
        // Deliberately insert out of rank order and across commits; no score ties.
        var data = Map.of("one", new float[]{0.25f, 0.5f}, "two", new float[]{-0.5f, 0.25f},
            "three", new float[]{0.75f, -0.5f}, "four", new float[]{0.5f, 0.75f});
        float[] query = {0.75f, 0.25f};
        var expected = data.entrySet().stream().sorted(java.util.Comparator.<Map.Entry<String, float[]>>comparingDouble(
            e -> e.getValue()[0] * query[0] + e.getValue()[1] * query[1]).reversed())
            .limit(3).map(Map.Entry::getKey).toList();
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(path); var analyzer = KeywordIndex.analyzer()) {
            try (var writer = new org.apache.lucene.index.IndexWriter(dir,
                new org.apache.lucene.index.IndexWriterConfig(analyzer).setCodec(new PinnedCodec()))) {
                for (String name : List.of("two", "four", "one", "three")) {
                    var doc = new org.apache.lucene.document.Document();
                    doc.add(new org.apache.lucene.document.StoredField("name", name));
                    doc.add(new org.apache.lucene.document.BinaryDocValuesField("halfVector",
                        new org.apache.lucene.util.BytesRef(HalfVector.encode(data.get(name)))));
                    writer.addDocument(doc);
                    writer.commit();
                }
            }
            try (var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
                var searcher = new org.apache.lucene.search.IndexSearcher(reader);
                var results = KeywordIndex.nearest(searcher, new org.apache.lucene.search.MatchAllDocsQuery(), query, 3);
                var fields = reader.storedFields();
                var actual = new java.util.ArrayList<String>();
                for (var result : results) { actual.add(fields.document(result.doc).get("name")); }
                assertEquals(expected, actual);
            }
        }
    }
    @Test public void largeBenchmarkIsOptIn() {
        String key = "edt.mcp.semantic.benchmark";
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "false");
            assertThrows(org.junit.AssumptionViolatedException.class, this::exactFloat16Latency100kBy256);
        } finally {
            if (previous == null) { System.clearProperty(key); } else { System.setProperty(key, previous); }
        }
    }
    @Test public void carryOverRetainedHeap100kBy256() throws Exception {
        org.junit.Assume.assumeTrue(Boolean.getBoolean("edt.mcp.semantic.carryHeapBenchmark"));
        var root = temp.newFolder().toPath();
        var path = root.resolve(MethodExtractor.hash("base"));
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(path); var analyzer = KeywordIndex.analyzer();
            var writer = new org.apache.lucene.index.IndexWriter(dir,
                new org.apache.lucene.index.IndexWriterConfig(analyzer).setCodec(new PinnedCodec()))) {
            float[] vector = new float[256];
            java.util.Arrays.fill(vector, 1f / 16);
            byte[] encoded = HalfVector.encode(vector);
            for (int n = 0; n < 100_000; n++) {
                var doc = new org.apache.lucene.document.Document();
                // Published commits store (rather than index) this key.
                doc.add(new org.apache.lucene.document.StoredField("key", heapKey(n)));
                doc.add(new org.apache.lucene.document.StoredField("embedHash", MethodExtractor.hash("embedding text " + n)));
                doc.add(new org.apache.lucene.document.StoredField("vectorKey", MethodExtractor.hash("vector cache key " + n)));
                doc.add(new org.apache.lucene.document.BinaryDocValuesField("halfVector", new org.apache.lucene.util.BytesRef(encoded)));
                writer.addDocument(doc);
            }
            writer.commit();
        }
        var index = new KeywordIndex(root, "base");
        long before = retainedHeap();
        long start = System.nanoTime();
        Object carry;
        long found = 0;
        // Run the identical measurement against the old eager and current lazy implementations.
        java.lang.reflect.Method eager = null;
        try { eager = KeywordIndex.class.getDeclaredMethod("previousVectors"); }
        catch (NoSuchMethodException expected) { /* Current implementation. */ }
        if (eager != null) {
            carry = eager.invoke(index);
            found = ((Map<?, ?>)carry).size();
        } else {
            var type = Class.forName(KeywordIndex.class.getName() + "$PriorVectors");
            carry = type.getDeclaredConstructor(KeywordIndex.class).newInstance(index);
            var get = type.getDeclaredMethod("get", String.class);
            for (int n = 0; n < 100_000; n++) {
                if (get.invoke(carry, heapKey(n)) != null) { found++; }
            }
        }
        try {
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            long retained = retainedHeap() - before;
            System.out.println("Carry-over: " + found + " vectors; retained heap delta " + retained + " bytes; " + elapsed + " ms");
            assertEquals(100_000, found);
            assertTrue("Carry-over retained " + retained + " bytes", retained < 40L * 1024 * 1024);
        } finally {
            java.lang.ref.Reference.reachabilityFence(carry);
            if (carry instanceof AutoCloseable closeable) { closeable.close(); }
        }
    }

    private static String heapKey(int n) { return "base/CommonModules/Module" + n + "/Module.bsl::FindProduct#0"; }

    private static long retainedHeap() throws InterruptedException {
        long[] samples = new long[5];
        for (int i = 0; i < samples.length; i++) {
            System.gc();
            Thread.sleep(100);
            samples[i] = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        }
        java.util.Arrays.sort(samples);
        return samples[2];
    }

    @Test public void exactFloat16Latency100kBy256() throws Exception {
        org.junit.Assume.assumeTrue(Boolean.getBoolean("edt.mcp.semantic.benchmark"));
        var root = temp.newFolder().toPath();
        var path = root.resolve(MethodExtractor.hash("base"));
        var random = new java.util.Random(1129);
        float[] expectedScores = new float[100_000];
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(path); var analyzer = KeywordIndex.analyzer()) {
            try (var writer = new org.apache.lucene.index.IndexWriter(dir,
                new org.apache.lucene.index.IndexWriterConfig(analyzer).setCodec(new PinnedCodec()))) {
                for (int n = 0; n < 100_000; n++) {
                    float[] vector = new float[256];
                    double squared = 0;
                    for (int i = 0; i < vector.length; i++) { vector[i] = random.nextFloat() * 2 - 1; squared += vector[i] * vector[i]; }
                    for (int i = 0; i < vector.length; i++) { vector[i] /= Math.sqrt(squared); }
                    var doc = new org.apache.lucene.document.Document();
                    for (var field : Map.of("project", "base", "source", "methods", "kind", "common",
                        "visibility", "exported", "exported", "true", "deprecated", "false").entrySet()) {
                        doc.add(new org.apache.lucene.document.StringField(field.getKey(), field.getValue(),
                            org.apache.lucene.document.Field.Store.YES));
                    }
                    for (var field : Map.ofEntries(Map.entry("path", "CommonModules/Test/Module.bsl"),
                        Map.entry("name", "Method" + n), Map.entry("ordinal", "0"), Map.entry("duplicate", "false"),
                        Map.entry("hash", "hash"), Map.entry("start", "1"), Map.entry("end", "2"),
                        Map.entry("signature", "Procedure Method" + n + "() Export"), Map.entry("description", ""),
                        Map.entry("callPath", "Test.Method" + n), Map.entry("regions", "")).entrySet()) {
                        doc.add(new org.apache.lucene.document.StoredField(field.getKey(), field.getValue()));
                    }
                    byte[] encoded = HalfVector.encode(vector);
                    expectedScores[n] = HalfVector.decode(encoded)[0];
                    doc.add(new org.apache.lucene.document.BinaryDocValuesField("halfVector",
                        new org.apache.lucene.util.BytesRef(encoded)));
                    writer.addDocument(doc);
                }
            }
            float[] query = new float[256];
            query[0] = 1;
            try (var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
                var searcher = new org.apache.lucene.search.IndexSearcher(reader);
                var filter = new org.apache.lucene.search.MatchAllDocsQuery();
                var expected = java.util.stream.IntStream.range(0, expectedScores.length).boxed()
                    .sorted(java.util.Comparator.<Integer>comparingDouble(i -> expectedScores[i]).reversed()
                        .thenComparingInt(i -> i)).limit(100).mapToInt(Integer::intValue).toArray();
                double[] samples = new double[7];
                for (int i = -3; i < samples.length; i++) {
                    long start = System.nanoTime();
                    var result = KeywordIndex.nearest(searcher, filter, query, 100);
                    double elapsed = (System.nanoTime() - start) / 1e6;
                    assertEquals(100, result.length);
                    var stored = reader.storedFields();
                    for (int rank = 0; rank < result.length; rank++) {
                        String name = stored.document(result[rank].doc).get("name");
                        int index = Integer.parseInt(name.substring("Method".length()));
                        assertEquals(expectedScores[expected[rank]], expectedScores[index], 0);
                    }
                    for (int j = 1; j < result.length; j++) { assertTrue(result[j-1].score >= result[j].score); }
                    if (i >= 0) { samples[i] = elapsed; }
                }
                java.util.Arrays.sort(samples);
                System.out.println("Exact float16 100k x 256, top 100, warm ms: " + java.util.Arrays.toString(samples));
                assertEquals(512, HalfVector.encode(query).length);
            }
        }
        var index = new KeywordIndex(root, "base");
        var request = new SearchRequest(Set.of(), "semantic benchmark", Set.of(ModuleKind.common), Visibility.exported,
            true, Set.of(Source.methods), 100, 0, false, SemanticSearchService.MAX_TOP);
        double[] endToEnd = new double[7];
        for (int i = -3; i < endToEnd.length; i++) {
            long start = System.nanoTime();
            var result = index.search(request, Set.of("base"), queryForBenchmark(), false);
            double elapsed = (System.nanoTime() - start) / 1e6;
            assertEquals(100, result.hits().size());
            if (i >= 0) { endToEnd[i] = elapsed; }
        }
        java.util.Arrays.sort(endToEnd);
        System.out.println("Exact float16 100k x 256, full filtered index.search top 100, warm ms: "
            + java.util.Arrays.toString(endToEnd));
    }

    private static float[] queryForBenchmark() {
        float[] query = new float[256];
        query[0] = 1;
        return query;
    }

    @Test public void vectorFieldUsesTwoBytesPerDimensionNotFloat32Hnsw() throws Exception {
        var root = temp.newFolder().toPath();
        var index = new KeywordIndex(root, "base");
        try (var build = index.new Build()) {
            var v = new float[256]; v[0] = 1;
            build.add(doc("Meaning", ModuleKind.common, false, true, "header"), v, "key");
            build.checkpoint(Map.of("generation", "test"));
        }
        try (var dir = new org.apache.lucene.store.NIOFSDirectory(root.resolve(MethodExtractor.hash("base")));
            var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
            var leaf = reader.leaves().get(0).reader();
            assertNull(leaf.getFloatVectorValues("vector"));
            var values = leaf.getBinaryDocValues("halfVector");
            assertTrue(values.advanceExact(0));
            assertEquals(512, values.binaryValue().length);
        }
    }

    @Test public void priorVectorsCompareByContentAndPrintOnlyTheirSize() {
        var vector = new KeywordIndex.PriorVector("hash", "key", new byte[]{1, 2});
        var same = new KeywordIndex.PriorVector("hash", "key", new byte[]{1, 2});
        assertEquals(vector, same);
        assertEquals(vector.hashCode(), same.hashCode());
        assertNotEquals(vector, new KeywordIndex.PriorVector("hash", "key", new byte[]{1, 3}));
        assertEquals("PriorVector[embedHash=hash, cacheKey=key, encoded=2 bytes]", vector.toString());
    }

    @Test public void sentencesPinOnlyIdentifierTokens() throws Exception {
        var index = new KeywordIndex(temp.newFolder().toPath(), "base");
        try (var build = index.new Build()) {
            for (String name : List.of("Find", "ReserveGoods", "ЗначениеРеквизитаОбъекта", "Получить")) {
                build.add(doc(name, ModuleKind.common, false, true, "noise"), new float[]{0,1}, name);
            }
            build.add(doc("Meaning", ModuleKind.common, false, true, "meaning"), new float[]{1,0}, "meaning");
            build.checkpoint(Map.of("generation", "test"));
            for (String query : List.of("Find the item", "Получить значение объекта")) {
                var page = index.search(request(query, Set.of(), true, 0), Set.of("base"), new float[]{1,0}, false);
                assertEquals("Meaning", ((MethodHit) page.hits().get(0)).methodName());
            }
            for (String query : List.of("Find", "use ReserveGoods now", "use ОбщегоНазначения.ЗначениеРеквизитаОбъекта now",
                    "ОбщегоНазначения.ЗначениеРеквизитаОбъекта", "Получить")) {
                var page = index.search(request(query, Set.of(), true, 0), Set.of("base"), new float[]{1,0}, false);
                assertTrue(query, page.hits().get(0).text().contains("exact-name match"));
            }
        }
    }
}
