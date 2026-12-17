// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.index.DocValues;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.TwoPhaseIterator;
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
    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    private static final List<String> LANGUAGES = List.of("ru", "en", "generic");
    private final Path path;

    KeywordIndex(Path root, String project) { path = root.resolve(MethodExtractor.hash(project)); }

    // Lucene commit data is the checkpoint manifest: the locator/hash fields and generation
    // progress are committed atomically with the indexed documents.
    record Manifest(Map<String, String> data, int count) { }
    // hybridDropped: why a requested hybrid ranking fell back to dense, or null.
    record Page(int total, List<Hit> hits, String vectorRoute, String hybridDropped) {
        Page(int total, List<Hit> hits) { this(total, hits, null, null); }
        Page(int total, List<Hit> hits, String vectorRoute) { this(total, hits, vectorRoute, null); }
    }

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

    boolean publish(KeywordIndex staging, Map<String, String> manifest, java.util.function.BooleanSupplier commit) throws IOException {
        try (var source = new NIOFSDirectory(staging.path); var build = new Build()) {
            build.writer.addIndexes(source);
            if (!commit.getAsBoolean()) { return false; }
            build.checkpoint(manifest);
            return true;
        }
    }

    Manifest manifest() throws IOException { return readManifest(path, true); }
    Manifest summary() throws IOException { return readManifest(path, false); }

    static void cleanLegacy(Path root, String workspace) {
        if (!Files.isDirectory(root)) { return; }
        String keep = MethodExtractor.hash(workspace);
        try (var dirs = Files.list(root)) {
            var names = dirs.filter(p -> Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                .map(p -> p.getFileName().toString()).filter(n -> n.matches("[a-f0-9]{64}(\\.pending)?"))
                .map(n -> n.replace(".pending", "")).distinct().toList();
            for (String name : names) {
                if (name.equals(keep)) { continue; }
                var index = new KeywordIndex(root.resolve(name));
                var staged = index.staging();
                try {
                    if (!directChild(root, index.path) || !directChild(root, staged.path)) { continue; }
                    // Only a directory proven to hold one of our indexes (a manifest with "base") is ever cleared.
                    if (!legacyIndex(index.path) && !legacyIndex(staged.path)) { continue; }
                    boolean publishedAbsent = !Files.exists(index.path, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    boolean clearedPublished, clearedPending;
                    try (var lock = index.new ProjectLock()) {
                        clearedPublished = clearLegacy(index.path, false);
                        clearedPending = clearLegacy(staged.path, true);
                    }
                    if (clearedPending || clearedPublished && emptyPending(staged.path)) { removeEmptyIndexDirectory(staged.path); }
                    if (clearedPublished || publishedAbsent) { removeEmptyIndexDirectory(index.path); }
                } catch (IOException | RuntimeException ignored) { /* Best effort: this index is left for the next pass. */ }
            }
        } catch (IOException ignored) { /* Best effort. */ }
    }

    private static boolean clearLegacy(Path path, boolean staging) throws IOException {
        if (!legacyIndex(path)) { return false; }
        try (var directory = new NIOFSDirectory(path);
             var generation = staging ? directory.obtainLock("generation.lock") : null;
             var writer = directory.obtainLock(IndexWriter.WRITE_LOCK_NAME)) {
            if (!legacyIndex(path)) { return false; }
            clearLocked(directory);
            return true;
        }
    }

    private static boolean legacyIndex(Path path) {
        try {
            var manifest = readManifest(path, false);
            return manifest != null && manifest.data().containsKey("base");
        } catch (IOException | RuntimeException unreadable) { return false; }
    }

    private static boolean directChild(Path root, Path candidate) throws IOException {
        if (!Files.exists(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { return true; }
        if (Files.isSymbolicLink(candidate)) { return false; }
        return candidate.toRealPath().equals(root.toRealPath().resolve(candidate.getFileName()));
    }

    private static boolean emptyPending(Path directory) throws IOException {
        if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { return false; }
        try (var entries = Files.list(directory)) {
            if (entries.anyMatch(p -> !Set.of(IndexWriter.WRITE_LOCK_NAME, "generation.lock").contains(p.getFileName().toString()))) { return false; }
        }
        try (var dir = new NIOFSDirectory(directory);
             var generation = dir.obtainLock("generation.lock");
             var writer = dir.obtainLock(IndexWriter.WRITE_LOCK_NAME)) { return true; }
    }

    private static void removeEmptyIndexDirectory(Path directory) {
        try {
            if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { return; }
            try (var entries = Files.list(directory)) {
                if (entries.anyMatch(p -> !Set.of(IndexWriter.WRITE_LOCK_NAME, "generation.lock").contains(p.getFileName().toString()))) { return; }
            }
            Files.deleteIfExists(directory.resolve(IndexWriter.WRITE_LOCK_NAME));
            Files.deleteIfExists(directory.resolve("generation.lock"));
            Files.deleteIfExists(directory);
        } catch (IOException ignored) { /* Best effort. */ }
    }

    private static Manifest readManifest(Path path, boolean details) throws IOException
    {
        if (!Files.isDirectory(path)) { return null; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return null; }
            try (var reader = DirectoryReader.open(directory)) {
                return readManifest(path, reader, details);
            }
        }
    }

    private static Manifest readManifest(Path path, DirectoryReader reader, boolean details) throws IOException {
        var data = new HashMap<>(reader.getIndexCommit().getUserData());
        // An index completed before the time was recorded: its commit file was written then.
        if (!data.containsKey("indexedAt") && Boolean.parseBoolean(data.get("complete"))) {
            try {
                data.put("indexedAt", Long.toString(Files.getLastModifiedTime(
                    path.resolve(reader.getIndexCommit().getSegmentsFileName())).toMillis()));
            } catch (IOException | RuntimeException e) { /* The time stays unknown. */ }
        }
        if (data.containsKey("details")) {
            String file = data.get("details");
            if (details) { data.remove("details"); }
            try {
                if (!file.matches("semantic-details-[a-f0-9-]{36}")) { throw new IOException("Invalid manifest details path"); }
                Path detailPath = path.resolve(file);
                if (!Files.isRegularFile(detailPath) || !Files.isReadable(detailPath) || Files.size(detailPath) < 4
                    || data.containsKey("detailsBytes") && !data.get("detailsBytes").equals(Long.toString(Files.size(detailPath)))) {
                    throw new IOException("Missing or unreadable manifest details");
                }
                if (details) {
                    var entries = new HashMap<String, String>();
                    try (var in = new java.io.DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(detailPath)))) {
                        int count = in.readInt();
                        if (count < 0 || count > Files.size(detailPath) / 4) { throw new IOException("Invalid manifest details count"); }
                        for (int i = 0; i < count; i++) { entries.put(in.readUTF(), in.readUTF()); }
                        if (in.read() != -1) { throw new IOException("Invalid manifest details tail"); }
                    }
                    data.putAll(entries);
                }
            } catch (IOException e) {
                data.put("detailsProblem", "Missing or unreadable semantic manifest details; rebuild required");
            }
        }
        if (details) { data.remove("detailsBytes"); }
        for (String key : List.of("total", "processed", "skipped", "vectorCount", "embedded", "cacheHits", "tokenizerRejected")) {
            if (data.containsKey(key)) {
                try {
                    if (Long.parseLong(data.get(key)) < 0) { throw new NumberFormatException(); }
                } catch (NumberFormatException e) { throw new IOException("Invalid semantic manifest field: " + key, e); }
            }
        }
        return new Manifest(Map.copyOf(data), reader.numDocs());
    }

    /** Compared by content; {@code toString} names only the vector's size. */
    record PriorVector(String embedHash, String cacheKey, byte[] encoded) {
        float[] vector() { return HalfVector.decode(encoded); }

        @Override
        public boolean equals(Object other) {
            return other instanceof PriorVector that && Objects.equals(embedHash, that.embedHash)
                && Objects.equals(cacheKey, that.cacheKey) && Arrays.equals(encoded, that.encoded);
        }

        @Override
        public int hashCode() { return 31 * Objects.hash(embedHash, cacheKey) + Arrays.hashCode(encoded); }

        @Override
        public String toString() {
            return "PriorVector[embedHash=" + embedHash + ", cacheKey=" + cacheKey + ", encoded="
                + (encoded == null ? 0 : encoded.length) + " bytes]";
        }
    }

    final class PriorVectors implements AutoCloseable {
        private final NIOFSDirectory directory;
        private final DirectoryReader reader;
        private final Map<String, Integer> docIds = new HashMap<>();
        PriorVectors() throws IOException {
            directory = new NIOFSDirectory(path);
            try { reader = DirectoryReader.open(directory); }
            catch (IOException | RuntimeException e) { directory.close(); throw e; }
            try {
                // Existing commits store the method key, but do not index it as a term.
                for (var leaf : reader.leaves()) {
                    var live = leaf.reader().getLiveDocs();
                    var fields = leaf.reader().storedFields();
                    var values = DocValues.getBinary(leaf.reader(), "halfVector");
                    for (int i = 0; i < leaf.reader().maxDoc(); i++) {
                        if ((live == null || live.get(i)) && values.advanceExact(i)) {
                            var key = fields.document(i, Set.of("key")).get("key");
                            if (key != null) { docIds.put(key, leaf.docBase + i); }
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                try { close(); } catch (IOException closing) { e.addSuppressed(closing); }
                throw e;
            }
        }

        PriorVector get(String key) throws IOException {
            Integer docId = docIds.get(key);
            if (docId == null) { return null; }
            var fields = reader.storedFields().document(docId, Set.of("embedHash", "vectorKey"));
            if (fields.get("vectorKey") == null) { return null; }
            var leaves = reader.leaves();
            var leaf = leaves.get(org.apache.lucene.index.ReaderUtil.subIndex(docId, leaves));
            var values = DocValues.getBinary(leaf.reader(), "halfVector");
            if (!values.advanceExact(docId - leaf.docBase)) { return null; }
            var bytes = values.binaryValue();
            return new PriorVector(fields.get("embedHash"), fields.get("vectorKey"),
                java.util.Arrays.copyOfRange(bytes.bytes, bytes.offset, bytes.offset + bytes.length));
        }

        @Override public void close() throws IOException {
            try { reader.close(); } finally { directory.close(); }
        }
    }

    /** Stored chunk metadata is independent of vector readiness and can be reused by file byte hash. */
    final class PriorText implements AutoCloseable {
        private final NIOFSDirectory directory;
        private final DirectoryReader reader;
        private final IndexSearcher searcher;
        PriorText() throws IOException {
            directory = new NIOFSDirectory(path);
            try { reader = DirectoryReader.open(directory); }
            catch (IOException | RuntimeException e) { directory.close(); throw e; }
            searcher = new IndexSearcher(reader);
        }
        List<TextDocument> chunks(FolderCorpus.FileEntry entry) throws IOException {
            var query = new TermQuery(new Term("module", entry.address()));
            int count = searcher.count(query);
            var result = new ArrayList<TextDocument>(count);
            for (var hit : searcher.search(query, Math.max(1, count)).scoreDocs) {
                String json = searcher.storedFields().document(hit.doc, Set.of("folderDocument")).get("folderDocument");
                if (json == null) { return null; }
                var document = GSON.fromJson(json, TextDocument.class);
                if (!document.folder().equals(entry.folder().toString()) || !document.project().equals(entry.project())) { return null; }
                result.add(document);
            }
            return result;
        }
        /** Restore the actual snapshot, even when the current writer has replaced
         * a resumed checkpoint. A term lookup avoids scanning all method docs. */
        record Restored(long chunks, long vectors) {}
        Restored restore(Build build, FolderCorpus.FileEntry entry, boolean retainVectors, List<IndexedDocument> pending) throws IOException {
            var query = new TermQuery(new Term("module", entry.address()));
            int count = searcher.count(query);
            long vectors = 0;
            for (var hit : searcher.search(query, Math.max(1, count)).scoreDocs) {
                var old = searcher.storedFields().document(hit.doc);
                var chunk = GSON.fromJson(old.get("folderDocument"), TextDocument.class);
                var doc = document(chunk);
                if (retainVectors && old.get("vectorKey") != null) {
                    var leaves = reader.leaves();
                    var leaf = leaves.get(org.apache.lucene.index.ReaderUtil.subIndex(hit.doc, leaves));
                    var values = DocValues.getBinary(leaf.reader(), "halfVector");
                    if (values.advanceExact(hit.doc - leaf.docBase)) {
                        doc.add(new BinaryDocValuesField("halfVector", BytesRef.deepCopyOf(values.binaryValue())));
                        stored(doc, "vectorKey", old.get("vectorKey"));
                        vectors++;
                        build.writer.addDocument(doc);
                        continue;
                    }
                }
                pending.add(chunk);
            }
            return new Restored(count, vectors);
        }
        @Override public void close() throws IOException {
            try { reader.close(); } finally { directory.close(); }
        }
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
        private String previousDetails;

        Build() throws IOException { this(false); }

        Build(boolean resume) throws IOException
        {
            directory = new NIOFSDirectory(path);
            analyzer = analyzer();
            try {
                // CREATE resets the writer's live commit data, not the previous reader's snapshot.
                if (DirectoryReader.indexExists(directory)) {
                    var commits = DirectoryReader.listCommits(directory);
                    previousDetails = commits.get(commits.size() - 1).getUserData().get("details");
                }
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

        void add(IndexedDocument method, float[] vector, String vectorKey, String moduleFingerprint) throws IOException {
            add(method, vector, vectorKey, moduleFingerprint, false);
        }

        void add(IndexedDocument method, float[] vector, String vectorKey, String moduleFingerprint, boolean tokenizerRejected) throws IOException {
            Document doc = method instanceof MethodDocument m ? document(m, moduleFingerprint) : document((TextDocument) method);
            if (tokenizerRejected) { indexed(doc, "tokenizerRejected", "true", true); }
            if (vector != null) {
                doc.add(new BinaryDocValuesField("halfVector", new BytesRef(HalfVector.encode(vector))));
                stored(doc, "vectorKey", vectorKey);
            }
            writer.addDocument(doc);
        }

        void deleteModules(Set<String> modules) throws IOException {
            if (!modules.isEmpty()) { writer.deleteDocuments(terms("module", modules)); }
        }

        // Copy only skipped modules from the published snapshot. Recreate indexed fields
        // from their stored headers; no AST or provider access is needed.
        void restoreModules(KeywordIndex previous, Set<String> modules, boolean retainVectors, SemanticSettings.Scope scope,
            List<IndexedDocument> pending) throws IOException {
            restoreModules(previous, modules, retainVectors, scope, pending, false);
        }

        // Verified unchanged modules can also supply the text for a missing vector.
        void restoreModules(KeywordIndex previous, Set<String> modules, boolean retainVectors, SemanticSettings.Scope scope,
            List<IndexedDocument> pending, boolean fillMissingVectors) throws IOException {
            if (modules.isEmpty()) { return; }
            deleteModules(modules);
            try (var source = new NIOFSDirectory(previous.path); var reader = DirectoryReader.open(source)) {
                for (var leaf : reader.leaves()) {
                    var live = leaf.reader().getLiveDocs();
                    var fields = leaf.reader().storedFields();
                    var values = DocValues.getBinary(leaf.reader(), "halfVector");
                    for (int i = 0; i < leaf.reader().maxDoc(); i++) {
                        if (live != null && !live.get(i)) { continue; }
                        var locator = fields.document(i, Set.of("project", "path", "source"));
                        if (locator.get("source") != null && !Source.methods.name().equals(locator.get("source"))) {
                            String address = locator.get("source") + ":" + locator.get("path");
                            if (!modules.contains(address)) { continue; }
                            var old = fields.document(i);
                            var chunk = GSON.fromJson(old.get("folderDocument"), TextDocument.class);
                            var doc = document(chunk);
                            if (retainVectors && old.get("vectorKey") != null && values.advanceExact(i)) {
                                doc.add(new BinaryDocValuesField("halfVector", BytesRef.deepCopyOf(values.binaryValue())));
                                stored(doc, "vectorKey", old.get("vectorKey"));
                                writer.addDocument(doc);
                            } else { pending.add(chunk); }
                            continue;
                        }
                        String address = locator.get("project") + "/" + locator.get("path");
                        if (!modules.contains(address)) { continue; }
                        var old = fields.document(i);
                        var method = new MethodDocument(old.get("project"), old.get("path"), old.get("name"),
                            number(old, "ordinal"), Boolean.parseBoolean(old.get("duplicate")), old.get("callPath"),
                            old.get("words"), old.get("signature"), old.get("description"), old.get("parameters"),
                            old.get("returns"), ModuleKind.valueOf(old.get("kind")), Boolean.parseBoolean(old.get("exported")),
                            Boolean.parseBoolean(old.get("deprecated")), old.get("regions").isEmpty() ? List.of()
                                : List.of(old.get("regions").split(" > ")), number(old, "start"), number(old, "end"),
                            old.get("hash"), old.get("language"));
                        if (!scope.includes(method)) { continue; }
                        var doc = document(method, "");
                        doc.removeFields("metaHash");
                        stored(doc, "metaHash", old.get("metaHash"));
                        if (retainVectors && old.get("vectorKey") != null && values.advanceExact(i)) {
                            doc.add(new BinaryDocValuesField("halfVector", BytesRef.deepCopyOf(values.binaryValue())));
                            stored(doc, "vectorKey", old.get("vectorKey"));
                        }
                        else if (fillMissingVectors && !"true".equals(old.get("tokenizerRejected"))) {
                            pending.add(method);
                            continue;
                        }
                        if (retainVectors && "true".equals(old.get("tokenizerRejected"))) { indexed(doc, "tokenizerRejected", "true", true); }
                        writer.addDocument(doc);
                    }
                }
            }
        }

        long tokenizerRejectedCount() throws IOException {
            try (var reader = DirectoryReader.open(writer)) {
                return new IndexSearcher(reader).count(new TermQuery(new Term("tokenizerRejected", "true")));
            }
        }

        long vectorCount() throws IOException {
            try (var reader = DirectoryReader.open(writer)) {
                return new IndexSearcher(reader).count(new org.apache.lucene.search.FieldExistsQuery("halfVector"));
            }
        }

        void checkpoint(Map<String, String> data) throws IOException
        {
            var summary = new HashMap<String, String>();
            var details = new java.util.TreeMap<String, String>();
            data.forEach((key, value) -> {
                if (key.startsWith("fingerprint:") || key.startsWith("docs:") || key.startsWith("skipped:") || key.startsWith("fileHash:")
                    || key.startsWith("fileDocs:") || key.startsWith("fileProblem:") || key.startsWith("fileStamp:")) {
                    details.put(key, value);
                } else { summary.put(key, value); }
            });
            String file = "semantic-details-" + java.util.UUID.randomUUID();
            VectorCache.atomic(path.resolve(file), out -> {
                out.writeInt(details.size());
                for (var e : details.entrySet()) { out.writeUTF(e.getKey()); out.writeUTF(e.getValue()); }
            });
            details.entrySet().stream().filter(e -> e.getKey().startsWith("skipped:")).limit(10)
                .forEach(e -> summary.put(e.getKey(), e.getValue()));
            summary.put("partialExtraction", Long.toString(details.entrySet().stream()
                .filter(e -> e.getKey().startsWith("skipped:") && e.getValue().matches("(Partial extraction \\(\\d+ methods indexed\\): )?Incomplete method declaration(?:: [^;]+)?(; Incomplete method declaration(?:: [^;]+)?)*"))
                .count()));
            summary.put("details", file);
            summary.put("detailsBytes", Long.toString(Files.size(path.resolve(file))));
            final String keep = previousDetails;
            writer.setLiveCommitData(summary.entrySet());
            writer.commit();
            previousDetails = file;
            try (var files = Files.list(path)) {
                for (Path old : files.filter(f -> f.getFileName().toString().matches("semantic-details-[a-f0-9-]{36}")
                    && !f.getFileName().toString().equals(file) && !f.getFileName().toString().equals(keep)).toList()) {
                    Files.deleteIfExists(old);
                }
            }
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
        indexed(d, "module", m.project() + "/" + m.path(), false);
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
        indexed(d, "source", Source.methods.name(), true);
        indexed(d, "exact", MethodExtractor.lower(m.name()), false);
        indexed(d, "exact", MethodExtractor.lower(m.callPath()), false);
        String text = String.join("\n", m.callPath(), m.description(), m.parameters(), m.returns());
        for (String lang : LANGUAGES) {
            d.add(new TextField(lang, text, Field.Store.NO));
            d.add(new TextField(lang + "Signature", m.signature(), Field.Store.NO));
        }
        return d;
    }

    private static Document document(TextDocument m) {
        var d = new Document();
        indexed(d, "project", m.project(), true);
        indexed(d, "source", m.source().name(), true);
        indexed(d, "module", m.address(), false);
        stored(d, "path", m.path());
        stored(d, "key", m.key());
        stored(d, "embedHash", MethodExtractor.hash(m.embedText()));
        stored(d, "start", Integer.toString(m.start()));
        stored(d, "end", Integer.toString(m.end()));
        stored(d, "description", m.text());
        stored(d, "folderDocument", GSON.toJson(m));
        indexed(d, "folderLanguage", m.language(), false);
        stored(d, "language", m.language());
        m.headings().forEach(v -> stored(d, "heading", v));
        stored(d, "feature", m.feature());
        stored(d, "scenario", m.scenario());
        m.tags().forEach(v -> indexed(d, "tag", v, true));
        for (String lang : LANGUAGES) {
            d.add(new TextField(lang, m.keywordText(), Field.Store.NO));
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
        return search(request, projects, vector, hybrid, null);
    }

    float[] storedVector(MethodDocument method) throws IOException {
        if (!Files.isDirectory(path)) { return null; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return null; }
            try (var reader = DirectoryReader.open(directory)) {
                var searcher = new IndexSearcher(reader);
                var module = new TermQuery(new Term("module", method.project() + "/" + method.path()));
                for (var candidate : searcher.search(module, Math.max(1, searcher.count(module))).scoreDocs) {
                    var doc = searcher.storedFields().document(candidate.doc, Set.of("key", "embedHash"));
                    if (!method.key().equals(doc.get("key")) || !MethodExtractor.hash(method.embedText()).equals(doc.get("embedHash"))) {
                        continue;
                    }
                    int leafId = org.apache.lucene.index.ReaderUtil.subIndex(candidate.doc, reader.leaves());
                    var leaf = reader.leaves().get(leafId);
                    var values = DocValues.getBinary(leaf.reader(), "halfVector");
                    if (values.advanceExact(candidate.doc - leaf.docBase)) {
                        var bytes = values.binaryValue();
                        return HalfVector.decode(java.util.Arrays.copyOfRange(bytes.bytes, bytes.offset, bytes.offset + bytes.length));
                    }
                }
            }
        }
        return null;
    }

    Page search(SearchRequest request, Set<String> projects, float[] vector, boolean hybrid, MethodDocument excluded) throws IOException {
        return searchSnapshot(request, projects, vector, hybrid, null, excluded).page();
    }

    record SearchSnapshot(Manifest manifest, Page page, boolean generationChanged) { }

    SearchSnapshot searchSnapshot(SearchRequest request, Set<String> projects, float[] vector, boolean hybrid,
        String expectedGeneration) throws IOException {
        return searchSnapshot(request, projects, vector, hybrid, expectedGeneration, null);
    }

    SearchSnapshot searchSnapshot(SearchRequest request, Set<String> projects, float[] vector, boolean hybrid,
        String expectedGeneration, MethodDocument excluded) throws IOException {
        return searchSnapshot(request, projects, vector, hybrid, expectedGeneration, excluded, null);
    }

    SearchSnapshot searchSnapshot(SearchRequest request, Set<String> projects, float[] vector, boolean hybrid,
        String expectedGeneration, MethodDocument excluded, Map<Source, String> expectedFolderConfig) throws IOException {
        if (!Files.isDirectory(path)) { return new SearchSnapshot(null, new Page(0, List.of()), vector != null); }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return new SearchSnapshot(null, new Page(0, List.of()), vector != null); }
            try (var reader = DirectoryReader.open(directory)) {
                var manifest = readManifest(path, reader, false);
                boolean changed = vector != null && expectedGeneration != null &&
                    !expectedGeneration.equals(manifest.data().get("generation"));
                if (expectedFolderConfig != null) {
                    var indexed = manifest.data().keySet().stream().filter(k -> k.startsWith("lang:"))
                        .map(k -> k.substring(5)).collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
                    var unknown = new java.util.TreeSet<>(request.projects());
                    unknown.removeAll(indexed);
                    if (!unknown.isEmpty()) {
                        throw new IllegalArgumentException("Unknown projects " + unknown + "; indexed projects: " + indexed);
                    }
                    var allowed = java.util.EnumSet.noneOf(Source.class);
                    allowed.addAll(request.sources());
                    for (Source source : List.of(Source.documentation, Source.tests)) {
                        String expected = expectedFolderConfig.get(source);
                        if (expected == null || !expected.equals(manifest.data().get(source + ":config"))) {
                            allowed.remove(source);
                        }
                    }
                    request = new SearchRequest(request.projects(), request.query(), request.moduleKinds(),
                        request.visibility(), request.includeDeprecated(), allowed, request.limit(), request.offset(), request.hybrid(),
                        request.top());
                }
                Page page = !request.sources().isEmpty()
                    ? search(reader, request, projects, changed ? null : vector, hybrid, excluded)
                    : new Page(0, List.of());
                return new SearchSnapshot(manifest, page, changed);
            }
        }
    }

    private Page search(DirectoryReader reader, SearchRequest request, Set<String> projects, float[] vector, boolean hybrid,
        MethodDocument excluded) throws IOException {
        var searcher = new IndexSearcher(reader);
        searcher.setSimilarity(new BM25Similarity());
        Query filters = filters(request, projects);
        int excludedDoc = -1;
        if (excluded != null) {
            // Legacy commits stored the key without indexing it.
            var sameModule = new TermQuery(new Term("module", excluded.project() + "/" + excluded.path()));
            for (var candidate : searcher.search(sameModule, Math.max(1, searcher.count(sameModule))).scoreDocs) {
                if (excluded.key().equals(searcher.storedFields().document(candidate.doc, Set.of("key")).get("key"))) {
                    excludedDoc = candidate.doc;
                    break;
                }
            }
        }
        Query exact = excluded == null ? terms("exact", exactTokens(request.query())) : new MatchNoDocsQuery();
        Query pinned = new BooleanQuery.Builder().add(filters, Occur.FILTER)
            .add(exact, Occur.MUST).build();
        Query rest = new BooleanQuery.Builder().add(filters, Occur.FILTER)
            .add(bm25(request.query()), Occur.MUST).add(exact, Occur.MUST_NOT).build();
        int pins = searcher.count(pinned);
        if (vector != null) {
            var nonPinned = new BooleanQuery.Builder().add(filters, Occur.FILTER).add(exact, Occur.MUST_NOT).build();
            var nearest = nearest(searcher, nonPinned, vector, excludedDoc < 0 ? 100 : 101);
            var ranked = new ArrayList<ScoreDoc>();
            Query hybridCandidates = new BooleanQuery.Builder()
                .add(new TermQuery(new Term("folderLanguage", FolderChunker.language(request.query()))), Occur.SHOULD)
                .add(hybrid ? new BooleanQuery.Builder().add(new MatchAllDocsQuery(), Occur.MUST)
                    .add(terms("source", List.of(Source.documentation.name(), Source.tests.name())), Occur.MUST_NOT).build()
                    : new MatchNoDocsQuery(), Occur.SHOULD)
                .build();
            // Keyword fusion only on request; otherwise every source ranks by meaning alone.
            boolean useHybrid = request.hybrid() && excluded == null && searcher.count(new BooleanQuery.Builder()
                .add(filters, Occur.FILTER).add(hybridCandidates, Occur.FILTER).build()) > 0;
            var keyword = new ScoreDoc[0];
            if (useHybrid) {
                Map<Integer, Double> scores = new java.util.LinkedHashMap<>();
                var keywordCandidates = new BooleanQuery.Builder().add(rest, Occur.MUST)
                    .add(hybridCandidates, Occur.FILTER).build();
                keyword = searcher.search(keywordCandidates, 100).scoreDocs;
                fuse(scores, keyword);
                fuse(scores, nearest);
                scores.entrySet().stream().sorted(Map.Entry.<Integer, Double>comparingByValue().reversed())
                    .forEach(e -> ranked.add(new ScoreDoc(e.getKey(), e.getValue().floatValue())));
            } else { ranked.addAll(List.of(nearest)); }
            final int omit = excludedDoc;
            ranked.removeIf(score -> score.doc == omit);
            var spans = mergeOverlaps(searcher, ranked);
            // Both rankings stay 100 deep so the fused order does not depend on top.
            if (ranked.size() > request.top()) { ranked.subList(request.top(), ranked.size()).clear(); }
            var results = new ArrayList<Hit>();
            if (request.offset() < pins) {
                append(searcher, pinned, request.offset(), Math.min(request.limit(), pins - request.offset()), true, results);
            }
            int offset = Math.max(0, request.offset() - pins);
            var similarity = new java.util.HashMap<Integer, Float>();
            if (useHybrid) { for (var near : nearest) { similarity.put(near.doc, near.score); } }
            var keywordRank = ranks(keyword);
            var denseRank = ranks(nearest);
            for (int i = offset; i < ranked.size() && results.size() < request.limit(); i++) {
                int doc = ranked.get(i).doc;
                String match = !useHybrid ? null
                    : "hybrid: " + rank("keyword", keywordRank.get(doc)) + ", " + rank("meaning", denseRank.get(doc));
                appendHit(searcher, ranked.get(i), false, useHybrid ? "RRF" : "KNN", results, similarity.get(doc), match, spans.get(doc));
            }
            String dropped = !request.hybrid() || useHybrid ? null
                : excluded != null ? "find similar ranks by meaning only"
                : !hybrid ? "no selected project's code script"
                    + (request.sources().stream().anyMatch(source -> source != Source.methods) ? " or folder language" : "")
                    + " matches the query script " + queryScript(request.query()) + "; write the query in the code language for keyword ranking"
                : "no keyword-eligible documents in the selected filters";
            return new Page(pins + ranked.size(), results, useHybrid ? "Hybrid (RRF)" : "Dense (KNN)", dropped);
        }
        if (excludedDoc >= 0) {
            int all = searcher.count(rest);
            boolean matched = searcher.explain(rest, excludedDoc).isMatch();
            int other = Math.min(all - (matched ? 1 : 0), request.top());
            var results = new ArrayList<Hit>();
            int seen = 0;
            int bound = Math.min(all, request.offset() + request.limit() + 1);
            if (bound > 0) {
                for (var score : searcher.search(rest, bound).scoreDocs) {
                    if (score.doc == excludedDoc) { continue; }
                    int index = seen++;
                    if (index >= request.offset() && index < other && results.size() < request.limit()) {
                        appendHit(searcher, score, false, "BM25", results);
                    }
                }
            }
            return new Page(other, results);
        }
        int other = Math.min(searcher.count(rest), request.top());
        var results = new ArrayList<Hit>();
        if (request.offset() < pins) {
            append(searcher, pinned, request.offset(), Math.min(request.limit(), pins - request.offset()), true, results);
        }
        int restOffset = Math.max(0, request.offset() - pins);
        int remaining = Math.min(request.limit() - results.size(), other - restOffset);
        if (remaining > 0) { append(searcher, rest, restOffset, remaining, false, results); }
        return new Page(pins + other, results);
    }

    static ScoreDoc[] nearest(IndexSearcher searcher, Query filter, float[] query, int limit) throws IOException {
        var weight = searcher.createWeight(searcher.rewrite(filter), ScoreMode.COMPLETE_NO_SCORES, 1);
        var order = java.util.Comparator.<ScoreDoc>comparingDouble(d -> d.score).reversed()
            .thenComparingInt(d -> d.doc);
        var best = new java.util.PriorityQueue<ScoreDoc>(limit, order.reversed());
        for (var leaf : searcher.getIndexReader().leaves()) {
            var scorer = weight.scorer(leaf);
            if (scorer == null) { continue; }
            var values = DocValues.getBinary(leaf.reader(), "halfVector");
            var twoPhase = scorer.twoPhaseIterator();
            var docs = twoPhase == null ? scorer.iterator() : TwoPhaseIterator.asDocIdSetIterator(twoPhase);
            var live = leaf.reader().getLiveDocs();
            for (int doc = docs.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = docs.nextDoc()) {
                if (Thread.currentThread().isInterrupted()) { throw new java.util.concurrent.CancellationException(); }
                if (live != null && !live.get(doc) || !values.advanceExact(doc)) { continue; }
                var bytes = values.binaryValue();
                if (bytes.length != query.length * 2) { throw new IOException("Vector dimension mismatch"); }
                float dot = 0;
                for (int i = 0; i < query.length; i++) {
                    dot += query[i] * HalfVector.component(bytes.bytes, bytes.offset + 2*i);
                }
                int id = leaf.docBase + doc;
                if (best.size() < limit || dot > best.peek().score
                    || dot == best.peek().score && id < best.peek().doc) {
                    if (best.size() == limit) { best.poll(); }
                    best.add(new ScoreDoc(id, dot));
                }
            }
        }
        return best.stream().sorted(order).toArray(ScoreDoc[]::new);
    }

    private static Map<Integer, Integer> ranks(ScoreDoc[] ranking) {
        var ranks = new java.util.HashMap<Integer, Integer>();
        for (int i = 0; i < ranking.length; i++) { ranks.putIfAbsent(ranking[i].doc, i + 1); }
        return ranks;
    }

    private static String rank(String ranking, Integer rank) {
        return rank == null ? ranking + " not in top 100" : ranking + " #" + rank;
    }

    /**
     * Drops a documentation chunk whose text mostly repeats a better-ranked chunk of the same file and section;
     * the kept chunk's span grows to cover both. Returns each kept documentation hit's span. Pieces of one long
     * line share their line numbers but not their text, so the repeat is measured on the text.
     */
    static Map<Integer, int[]> mergeOverlaps(IndexSearcher searcher, List<ScoreDoc> ranked) throws IOException {
        var spans = new java.util.HashMap<Integer, int[]>();
        var texts = new java.util.HashMap<Integer, String>();
        var kept = new java.util.HashMap<String, List<Integer>>();
        var fields = Set.of("source", "project", "path", "heading", "start", "end", "description");
        for (var it = ranked.iterator(); it.hasNext();) {
            var score = it.next();
            var doc = searcher.storedFields().document(score.doc, fields);
            if (!Source.documentation.name().equals(doc.get("source"))) { continue; }
            String section = doc.get("project") + "\n" + doc.get("path") + "\n" + String.join("\n", doc.getValues("heading"));
            int[] span = { number(doc, "start"), number(doc, "end") };
            String text = doc.get("description");
            int[] into = null;
            for (int other : kept.getOrDefault(section, List.of())) {
                int[] best = spans.get(other);
                String bestText = texts.get(other);
                boolean linesMeet = Math.min(best[1], span[1]) >= Math.max(best[0], span[0]);
                int repeated = Math.max(suffixPrefix(bestText, text), suffixPrefix(text, bestText));
                if (linesMeet && 2 * repeated >= Math.min(bestText.length(), text.length())) { into = best; break; }
            }
            if (into == null) {
                spans.put(score.doc, span);
                texts.put(score.doc, text);
                kept.computeIfAbsent(section, k -> new ArrayList<>()).add(score.doc);
            } else {
                into[0] = Math.min(into[0], span[0]);
                into[1] = Math.max(into[1], span[1]);
                it.remove();
            }
        }
        return spans;
    }

    /** The length of the longest suffix of {@code a} that is also a prefix of {@code b} (KMP, linear). */
    static int suffixPrefix(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) { return 0; }
        int[] fail = new int[b.length()];
        for (int i = 1, k = 0; i < b.length(); i++) {
            while (k > 0 && b.charAt(i) != b.charAt(k)) { k = fail[k - 1]; }
            if (b.charAt(i) == b.charAt(k)) { k++; }
            fail[i] = k;
        }
        int k = 0;
        for (int i = 0; i < a.length(); i++) {
            while (k > 0 && (k == b.length() || a.charAt(i) != b.charAt(k))) { k = fail[k - 1]; }
            if (a.charAt(i) == b.charAt(k)) { k++; }
        }
        return k;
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
        appendHit(searcher, score, pinned, mode, hits, null, null, null);
    }

    /** similarity: a hybrid hit's dense score; match: its rank in each ranking; span: merged documentation lines. */
    private static void appendHit(IndexSearcher searcher, ScoreDoc score, boolean pinned, String mode, List<Hit> hits,
        Float similarity, String match, int[] span) throws IOException
    {
            var doc = searcher.storedFields().document(score.doc);
            var location = new Location(doc.get("project"), doc.get("path"),
                span == null ? number(doc, "start") : span[0], span == null ? number(doc, "end") : span[1]);
            Float dense = "KNN".equals(mode) ? Float.valueOf(score.score) : similarity;
            if (Source.documentation.name().equals(doc.get("source"))) {
                hits.add(new DocumentationHit(location, List.of(doc.getValues("heading")), excerpt(doc.get("description")), dense, match));
                return;
            }
            if (Source.tests.name().equals(doc.get("source"))) {
                hits.add(new TestHit(location, TestKind.scenario, doc.get("feature"), doc.get("scenario"),
                    List.of(doc.getValues("tag")), excerpt(doc.get("description")), 0, List.of(), dense, match));
                return;
            }
            String visibility = doc.get("visibility");
            // exported/private already say it; only an API-region method needs its Export flag.
            String text = doc.get("callPath") + "; " + doc.get("kind") + "; " + visibility
                + (!visibility.endsWith("Api") ? "" : Boolean.parseBoolean(doc.get("exported")) ? "; exported" : "; non-exported")
                + (doc.get("regions").isBlank() ? "" : "; regions: " + doc.get("regions"))
                + (pinned ? "; exact-name match" : match != null ? "; " + match : "; " + mode + " score: " + score.score)
                + (similarity == null ? "" : "; KNN score: " + similarity) + "\n" + excerpt(doc.get("description"));
            hits.add(new MethodHit(location,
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
        var filter = new BooleanQuery.Builder().add(new MatchAllDocsQuery(), Occur.FILTER);
        if (!projects.isEmpty()) { filter.add(terms("project", projects), Occur.FILTER); }
        var sources = new BooleanQuery.Builder();
        if (request.sources().contains(Source.methods)) {
            var methods = new BooleanQuery.Builder()
                .add(new TermQuery(new Term("source", Source.methods.name())), Occur.FILTER);
            if (!request.moduleKinds().isEmpty()) {
                methods.add(terms("kind", request.moduleKinds().stream().map(Enum::name).toList()), Occur.FILTER);
            }
            if (request.visibility() == Visibility.exported) {
                methods.add(new TermQuery(new Term("exported", "true")), Occur.FILTER);
            } else if (request.visibility() != Visibility.all) {
                methods.add(new TermQuery(new Term("visibility", request.visibility().name())), Occur.FILTER);
            }
            if (!request.includeDeprecated()) { methods.add(new TermQuery(new Term("deprecated", "false")), Occur.FILTER); }
            sources.add(methods.build(), Occur.SHOULD);
        }
        for (Source source : List.of(Source.documentation, Source.tests)) {
            if (request.sources().contains(source)) {
                sources.add(new TermQuery(new Term("source", source.name())), Occur.SHOULD);
            }
        }
        filter.add(sources.build(), Occur.FILTER);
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
        var tokens = new ArrayList<String>();
        var token = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (Character.isLetterOrDigit(c) || c == '_' || c == '.') { token.appendCodePoint(c); }
            else { addExact(tokens, token); }
        });
        addExact(tokens, token);
        for (String candidate : tokens) {
            if (tokens.size() == 1 || candidate.contains(".") || candidate.contains("_")
                || candidate.matches(".*\\p{Ll}\\p{Lu}.*")) { values.add(MethodExtractor.lower(candidate)); }
        }
        return values;
    }

    private static void addExact(List<String> values, StringBuilder token)
    {
        String value = token.toString();
        while (value.startsWith(".")) { value = value.substring(1); }
        while (value.endsWith(".")) { value = value.substring(0, value.length() - 1); }
        if (!value.isEmpty()) { values.add(value); }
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
                clearLocked(directory);
            }
        }
    }
    private static void clearLocked(NIOFSDirectory directory) throws IOException {
        for (String file : directory.listAll()) {
            if (!file.equals(IndexWriter.WRITE_LOCK_NAME) && !file.equals("generation.lock")) {
                directory.deleteFile(file);
            }
        }
    }
}
