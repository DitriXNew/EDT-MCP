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

    Manifest manifest() throws IOException
    {
        if (!Files.isDirectory(path)) { return null; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return null; }
            try (var reader = DirectoryReader.open(directory)) {
                return new Manifest(Map.copyOf(reader.getIndexCommit().getUserData()), reader.numDocs());
            }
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

        Build() throws IOException
        {
            directory = new NIOFSDirectory(path);
            analyzer = analyzer();
            try {
                writer = new IndexWriter(directory, new IndexWriterConfig(analyzer)
                    .setOpenMode(IndexWriterConfig.OpenMode.CREATE)
                    .setCodec(new PinnedCodec()).setSimilarity(new BM25Similarity()).setRAMBufferSizeMB(32).setCommitOnClose(false));
            } catch (IOException | RuntimeException e) {
                analyzer.close();
                directory.close();
                throw e;
            }
        }

        void add(MethodDocument method) throws IOException { writer.addDocument(document(method)); }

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

    private static Document document(MethodDocument m)
    {
        var d = new Document();
        indexed(d, "project", m.project(), true);
        stored(d, "path", m.path());
        stored(d, "name", m.name());
        stored(d, "key", m.key());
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

    private static void append(IndexSearcher searcher, Query query, int offset, int limit, boolean pinned, List<Hit> hits)
        throws IOException
    {
        var found = searcher.search(query, offset + limit);
        for (int i = offset; i < found.scoreDocs.length; i++) {
            var score = found.scoreDocs[i];
            var doc = searcher.storedFields().document(score.doc);
            String text = doc.get("callPath") + "; " + doc.get("kind") + "; " + doc.get("visibility")
                + (Boolean.parseBoolean(doc.get("exported")) ? "; exported" : "; non-exported")
                + (doc.get("regions").isBlank() ? "" : "; regions: " + doc.get("regions"))
                + (pinned ? "; exact-name match" : "; BM25 score: " + score.score) + "\n" + excerpt(doc.get("description"));
            hits.add(new MethodHit(new Location(doc.get("project"), doc.get("path"), number(doc,"start"), number(doc,"end")),
                doc.get("name"), number(doc,"ordinal"), doc.get("hash"), Boolean.parseBoolean(doc.get("duplicate")),
                Boolean.parseBoolean(doc.get("deprecated")), doc.get("signature"), text));
        }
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
            for (String file : directory.listAll()) { directory.deleteFile(file); }
        }
        Files.delete(path);
    }
}

