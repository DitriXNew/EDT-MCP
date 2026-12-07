// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.NIOFSDirectory;
import org.apache.lucene.util.BytesRef;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

final class KeywordIndex
{
    private static final List<String> LANGUAGES = List.of("ru", "en", "generic");
    private final Path path;

    KeywordIndex(Path root, String project) { path = root.resolve(MethodExtractor.hash(project)); }

    // Lucene commit data is the checkpoint manifest: the locator/hash fields and generation
    // progress are committed atomically with the indexed documents.
    record Manifest(Map<String, String> data, int count) { }
    record Page(int total, List<Hit> hits) { }

    private KeywordIndex(Path path) { this.path = path; }
    KeywordIndex staging() { return new KeywordIndex(path.resolveSibling(path.getFileName() + ".pending")); }

    // Serialize generation publication and clear across service lifetimes.
    final class ProjectLock implements AutoCloseable {
        private final NIOFSDirectory directory = new NIOFSDirectory(path);
        private final org.apache.lucene.store.Lock lock;
        ProjectLock() throws IOException {
            try { lock = directory.obtainLock("generation.lock"); }
            catch (IOException | RuntimeException e) { directory.close(); throw e; }
        }
        @Override public void close() throws IOException {
            try { lock.close(); } finally { directory.close(); }
        }
    }

    void publish(KeywordIndex staging, Map<String, String> manifest) throws IOException {
        try (var source = new NIOFSDirectory(staging.path); var build = new Build()) {
            build.writer.addIndexes(source);
            build.checkpoint(manifest);
        }
    }

    Manifest manifest() throws IOException { return readManifest(path); }

    static String previouslyIndexedBase(Path root, String project) throws IOException {
        if (!Files.isDirectory(root)) { return null; }
        try (var directories = Files.list(root)) {
            for (Path candidate : directories.filter(Files::isDirectory).toList()) {
                if (!candidate.getFileName().toString().matches("[a-f0-9]{64}")) { continue; }
                var manifest = readManifest(candidate);
                if (manifest == null || !manifest.data().containsKey("lang:" + project)) { continue; }
                String base = manifest.data().get("base");
                if (base != null) { return base; }
                for (String key : manifest.data().keySet()) {
                    if (key.startsWith("lang:") && MethodExtractor.hash(key.substring(5))
                        .equals(candidate.getFileName().toString())) { return key.substring(5); }
                }
            }
        }
        return null;
    }

    private static Manifest readManifest(Path path) throws IOException
    {
        if (!Files.isDirectory(path)) { return null; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return null; }
            try (var reader = DirectoryReader.open(directory)) {
                var data = Map.copyOf(reader.getIndexCommit().getUserData());
                for (String key : List.of("total", "processed", "skipped", "vectorCount", "embedded", "cacheHits")) {
                    if (data.containsKey(key)) {
                        try {
                            if (Long.parseLong(data.get(key)) < 0) { throw new NumberFormatException(); }
                        } catch (NumberFormatException e) { throw new IOException("Invalid semantic manifest field: " + key, e); }
                    }
                }
                return new Manifest(data, reader.numDocs());
            }
        }
    }

    Map<String, String> embedHashes() throws IOException
    {
        var hashes = new HashMap<String, String>();
        if (!Files.isDirectory(path)) { return hashes; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return hashes; }
            try (var reader = DirectoryReader.open(directory)) {
                for (var leaf : reader.leaves()) {
                    var live = leaf.reader().getLiveDocs();
                    var fields = leaf.reader().storedFields();
                    for (int i = 0; i < leaf.reader().maxDoc(); i++) {
                        if (live == null || live.get(i)) {
                            var doc = fields.document(i, Set.of("key", "embedHash", "vectorKey"));
                            if (doc.get("vectorKey") != null) { hashes.put(doc.get("key"), doc.get("embedHash")); }
                        }
                    }
                }
            }
        }
        return hashes;
    }

    static Analyzer analyzer()
    {
        Map<String, Analyzer> fields = new HashMap<>();
        for (String lang : LANGUAGES) {
            fields.put(lang, new KeywordAnalyzer(lang, false));
            fields.put(lang + "Signature", new KeywordAnalyzer(lang, true));
        }
        return new PerFieldAnalyzerWrapper(new KeywordAnalyzer("generic", false), fields);
    }

    final class Build implements AutoCloseable
    {
        private final NIOFSDirectory directory;
        private final Analyzer analyzer;
        private final IndexWriter writer;

        Build() throws IOException { this(false); }

        Build(boolean resume) throws IOException
        {
            directory = new NIOFSDirectory(path);
            analyzer = analyzer();
            try {
                writer = new IndexWriter(directory, new IndexWriterConfig(analyzer)
                    .setOpenMode(resume ? IndexWriterConfig.OpenMode.APPEND : IndexWriterConfig.OpenMode.CREATE)
                    .setCodec(new PinnedCodec()).setSimilarity(new BM25Similarity()).setRAMBufferSizeMB(32).setCommitOnClose(false));
            } catch (IOException | RuntimeException e) {
                analyzer.close();
                directory.close();
                throw e;
            }
        }

        void add(MethodDocument method) throws IOException { add(method, null, null); }

        void add(MethodDocument method, float[] vector, String vectorKey) throws IOException {
            add(method, vector, vectorKey, "");
        }

        void add(MethodDocument method, float[] vector, String vectorKey, String moduleFingerprint) throws IOException {
            Document doc = document(method, moduleFingerprint);
            if (vector != null) {
                doc.add(new KnnFloatVectorField("vector", vector, VectorSimilarityFunction.COSINE));
                stored(doc, "vectorKey", vectorKey);
            }
            writer.addDocument(doc);
        }

        void checkpoint(Map<String, String> data) throws IOException
        {
            writer.setLiveCommitData(data.entrySet());
            writer.commit();
        }

        @Override public void close() throws IOException
        {
            try { writer.close(); }
            finally { try { analyzer.close(); } finally { directory.close(); } }
        }
    }

    private static Document document(MethodDocument m, String moduleFingerprint)
    {
        var d = new Document();
        indexed(d, "project", m.project(), true);
        stored(d, "path", m.path());
        stored(d, "name", m.name());
        stored(d, "key", m.key());
        stored(d, "embedHash", MethodExtractor.hash(m.embedText()));
        stored(d, "metaHash", MethodExtractor.hash(m.toString() + moduleFingerprint));
        stored(d, "ordinal", Integer.toString(m.ordinal()));
        stored(d, "duplicate", Boolean.toString(m.duplicate()));
        stored(d, "hash", m.hash());
        stored(d, "start", Integer.toString(m.start()));
        stored(d, "end", Integer.toString(m.end()));
        stored(d, "signature", m.signature());
        stored(d, "description", m.description());
        stored(d, "parameters", m.parameters());
        stored(d, "returns", m.returns());
        stored(d, "callPath", m.callPath());
        stored(d, "words", m.nameWords());
        stored(d, "regions", String.join(" > ", m.regions()));
        stored(d, "language", m.language());
        indexed(d, "kind", m.kind().name(), true);
        indexed(d, "visibility", m.visibility(), true);
        indexed(d, "exported", Boolean.toString(m.exported()), true);
        indexed(d, "deprecated", Boolean.toString(m.deprecated()), true);
        indexed(d, "source", Source.methods.name(), false);
        indexed(d, "exact", MethodExtractor.lower(m.name()), false);
        indexed(d, "exact", MethodExtractor.lower(m.callPath()), false);
        String text = String.join("\n", m.callPath(), m.description(), m.parameters(), m.returns());
        for (String lang : LANGUAGES) {
            d.add(new TextField(lang, text, Field.Store.NO));
            d.add(new TextField(lang + "Signature", m.signature(), Field.Store.NO));
        }
        return d;
    }

    private static void stored(Document doc, String field, String value) { doc.add(new StoredField(field, value)); }
    private static void indexed(Document doc, String field, String value, boolean store)
    {
        doc.add(new StringField(field, value, store ? Field.Store.YES : Field.Store.NO));
    }

    Page search(SearchRequest request) throws IOException
    {
        return search(request, Set.of());
    }

    Page search(SearchRequest request, Set<String> projects) throws IOException
    {
        return search(request, projects, null, false);
    }

    Page search(SearchRequest request, Set<String> projects, float[] vector, boolean hybrid) throws IOException
    {
        if (!request.sources().contains(Source.methods) || !Files.isDirectory(path)) {
            return new Page(0, List.of());
        }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return new Page(0, List.of()); }
            try (var reader = DirectoryReader.open(directory)) {
                var searcher = new IndexSearcher(reader);
                searcher.setSimilarity(new BM25Similarity());
                Query filters = filters(request, projects);
                Query exact = terms("exact", exactTokens(request.query()));
                Query pinned = new BooleanQuery.Builder().add(filters, Occur.FILTER)
                    .add(exact, Occur.MUST).build();
                Query rest = new BooleanQuery.Builder().add(filters, Occur.FILTER)
                    .add(bm25(request.query()), Occur.MUST).add(exact, Occur.MUST_NOT).build();
                int pins = searcher.count(pinned);
                if (vector != null) {
                    var nonPinned = new BooleanQuery.Builder().add(filters, Occur.FILTER).add(exact, Occur.MUST_NOT).build();
                    var nearest = searcher.search(new KnnFloatVectorQuery("vector", vector, 100, nonPinned), 100).scoreDocs;
                    var ranked = new ArrayList<ScoreDoc>();
                    if (hybrid) {
                        Map<Integer, Double> scores = new java.util.LinkedHashMap<>();
                        fuse(scores, searcher.search(rest, 100).scoreDocs);
                        fuse(scores, nearest);
                        scores.entrySet().stream().sorted(Map.Entry.<Integer, Double>comparingByValue().reversed())
                            .forEach(e -> ranked.add(new ScoreDoc(e.getKey(), e.getValue().floatValue())));
                    } else { ranked.addAll(List.of(nearest)); }
                    var results = new ArrayList<Hit>();
                    if (request.offset() < pins) {
                        append(searcher, pinned, request.offset(), Math.min(request.limit(), pins - request.offset()), true, results);
                    }
                    int offset = Math.max(0, request.offset() - pins);
                    for (int i = offset; i < ranked.size() && results.size() < request.limit(); i++) {
                        appendHit(searcher, ranked.get(i), false, hybrid ? "RRF" : "KNN", results);
                    }
                    return new Page(pins + ranked.size(), results);
                }
                int other = searcher.count(rest);
                var results = new ArrayList<Hit>();
                if (request.offset() < pins) {
                    append(searcher, pinned, request.offset(), Math.min(request.limit(), pins - request.offset()), true, results);
                }
                int restOffset = Math.max(0, request.offset() - pins);
                int remaining = Math.min(request.limit() - results.size(), other - restOffset);
                if (remaining > 0) { append(searcher, rest, restOffset, remaining, false, results); }
                return new Page(pins + other, results);
            }
        }
    }

    private static void fuse(Map<Integer, Double> scores, ScoreDoc[] ranking)
    {
        for (int i = 0; i < ranking.length; i++) {
            scores.merge(ranking[i].doc, 1.0 / (60 + i + 1), Double::sum);
        }
    }

    static String queryScript(String query)
    {
        long letters = query.codePoints().filter(Character::isLetter).count();
        long cyrillic = query.codePoints().filter(c -> Character.isLetter(c)
            && c >= 0x0400 && c <= 0x04ff).count();
        return letters > 0 && 2 * cyrillic >= letters ? "ru" : "en";
    }

    private static void append(IndexSearcher searcher, Query query, int offset, int limit, boolean pinned, List<Hit> hits)
        throws IOException
    {
        var found = searcher.search(query, offset + limit);
        for (int i = offset; i < found.scoreDocs.length; i++) {
            appendHit(searcher, found.scoreDocs[i], pinned, "BM25", hits);
        }
    }

    private static void appendHit(IndexSearcher searcher, ScoreDoc score, boolean pinned, String mode, List<Hit> hits)
        throws IOException
    {
            var doc = searcher.storedFields().document(score.doc);
            String text = doc.get("callPath") + "; " + doc.get("kind") + "; " + doc.get("visibility")
                + (Boolean.parseBoolean(doc.get("exported")) ? "; exported" : "; non-exported")
                + (doc.get("regions").isBlank() ? "" : "; regions: " + doc.get("regions"))
                + (pinned ? "; exact-name match" : "; " + mode + " score: " + score.score) + "\n" + excerpt(doc.get("description"));
            hits.add(new MethodHit(new Location(doc.get("project"), doc.get("path"), number(doc,"start"), number(doc,"end")),
                doc.get("name"), number(doc,"ordinal"), doc.get("hash"), Boolean.parseBoolean(doc.get("duplicate")),
                Boolean.parseBoolean(doc.get("deprecated")), doc.get("signature"), text));
    }

    private static String excerpt(String description)
    {
        int length = description.codePointCount(0, description.length());
        return length <= 600 ? description : description.substring(0, description.offsetByCodePoints(0, 600)) + "...";
    }

    private static int number(Document doc, String field) { return Integer.parseInt(doc.get(field)); }

    private static Query filters(SearchRequest request, Set<String> projects)
    {
        var filter = new BooleanQuery.Builder().add(new MatchAllDocsQuery(), Occur.FILTER)
            .add(new TermQuery(new Term("source", Source.methods.name())), Occur.FILTER);
        if (!projects.isEmpty()) { filter.add(terms("project", projects), Occur.FILTER); }
        if (!request.moduleKinds().isEmpty()) {
            filter.add(terms("kind", request.moduleKinds().stream().map(Enum::name).toList()), Occur.FILTER);
        }
        if (request.visibility() == Visibility.exported) {
            filter.add(new TermQuery(new Term("exported", "true")), Occur.FILTER);
        } else if (request.visibility() != Visibility.all) {
            filter.add(new TermQuery(new Term("visibility", request.visibility().name())), Occur.FILTER);
        }
        if (!request.includeDeprecated()) { filter.add(new TermQuery(new Term("deprecated", "false")), Occur.FILTER); }
        return filter.build();
    }

    private static Query terms(String field, Iterable<String> values)
    {
        var bytes = new ArrayList<BytesRef>();
        for (String value : values) { bytes.add(new BytesRef(value)); }
        return bytes.isEmpty() ? new MatchNoDocsQuery() : new TermInSetQuery(field, bytes);
    }

    private static Set<String> exactTokens(String text)
    {
        var values = new LinkedHashSet<String>();
        values.add(MethodExtractor.lower(text.strip()));
        var token = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (Character.isLetterOrDigit(c) || c == '_' || c == '.') { token.appendCodePoint(c); }
            else { addExact(values, token); }
        });
        addExact(values, token);
        return values;
    }

    private static void addExact(Set<String> values, StringBuilder token)
    {
        String value = token.toString();
        while (value.startsWith(".")) { value = value.substring(1); }
        while (value.endsWith(".")) { value = value.substring(0, value.length() - 1); }
        if (!value.isEmpty()) { values.add(MethodExtractor.lower(value)); }
        token.setLength(0);
    }

    private static Query bm25(String text) throws IOException
    {
        var query = new BooleanQuery.Builder();
        for (String lang : LANGUAGES) {
            for (boolean signature : List.of(false, true)) {
                try (var analyzer = new KeywordAnalyzer(lang, signature)) {
                    for (String token : analyzer.tokens(text).stream().distinct().limit(128).toList()) {
                        query.add(new TermQuery(new Term(signature ? lang + "Signature" : lang, token)), Occur.SHOULD);
                    }
                }
            }
        }
        return query.build();
    }

    void clear() throws IOException
    {
        if (!Files.isDirectory(path)) { return; }
        try (var directory = new NIOFSDirectory(path)) {
            try (var lock = directory.obtainLock(IndexWriter.WRITE_LOCK_NAME)) {
                for (String file : directory.listAll()) {
                    if (!file.equals(IndexWriter.WRITE_LOCK_NAME) && !file.equals("generation.lock")) {
                        directory.deleteFile(file);
                    }
                }
            }
        }
    }
}
