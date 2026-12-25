// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.IndexConfiguration.sourceCount;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CANARIES_2;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CODE_SCRIPT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CONFIG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.GENERATION;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.HALF_16;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.INDEXED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.KEYWORD_ONLY_BM_25;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.LANG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.QUERY_SCRIPT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.UNREADABLE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_COUNT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_IDENTITY;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_STORAGE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.WORKSPACE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.denseNotes;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.failureReason;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.indexedProjects;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import com.ditrix.edt.mcp.server.semantic.KeywordSearchService.Job;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SearchRequest;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SearchResult;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/**
 * One search of a {@link KeywordSearchService}'s published index: resolves a selection, plans the query vector, searches
 * the snapshot under the service's I/O lock, and reports the coverage with the route it took.
 */
final class IndexSearch
{
    private final KeywordSearchService service;
    private final IndexConfiguration config;
    private final SemanticHost host;
    private final Path root;
    private final SemanticSettings startupSettings;
    private final VectorSession vectors;
    private final VectorCache cache;
    private final Object ioLock;
    private final Map<String, String> queryProblems;

    IndexSearch(KeywordSearchService service) {
        this.service = service;
        config = new IndexConfiguration(service);
        host = service.host;
        root = service.root;
        startupSettings = service.startupSettings;
        vectors = service.vectors;
        cache = service.cache;
        ioLock = service.ioLock;
        queryProblems = service.queryProblems;
    }

    @FunctionalInterface private interface VectorCall { float[] embed() throws IOException; }

    // A cold query waits within its caller's budget, then retries the embedding once.
    private float[] waitingForModel(VectorCall call, java.time.Duration wait, BooleanSupplier superseded) throws IOException {
        try { return call.embed(); }
        catch (EmbeddingProvider.QueryNotReady e) {
            if (!e.startup() || !vectors.provider.awaitQueryReady(wait, superseded)) { throw e; }
            checkSuperseded(superseded);
            return call.embed();
        }
    }

    private static void checkSuperseded(BooleanSupplier superseded) {
        if (superseded.getAsBoolean()) { throw new java.util.concurrent.CancellationException("Search superseded"); }
    }

    SearchResult searchPublished(SearchRequest request, Location selection, BooleanSupplier superseded, java.time.Duration waitForModel)
    {
        checkSuperseded(superseded);
        var projectNames = service.liveProjects();
        String base = WORKSPACE;
        Job job = service.coverageJob(base);
        KeywordIndex.Manifest manifest;
        Searched searched;

        var index = config.index(base);
        MethodDocument selected = selection == null ? null : resolveSelection(selection);
        if (selected != null) {
            request = new SearchRequest(request.projects(), selected.embedText(), request.moduleKinds(),
                request.visibility(), request.includeDeprecated(), request.sources(), request.limit(), request.offset(), request.hybrid(),
                request.top());
        }
        try {
            synchronized (ioLock) { manifest = index.summary(); }
            var indexed = indexedProjects(manifest);
            var unknown = new java.util.TreeSet<>(request.projects());
            unknown.removeAll(indexed);
            if (!unknown.isEmpty()) { throw new IllegalArgumentException(unknownProjectsMessage(unknown, indexed, manifest)); }
            var expectedFolders = expectedFolders(projectNames, manifest);
            var plan = new QueryPlan(null, false, null);
            if (vectorsSearchable(request, manifest, expectedFolders)) {
                plan = queryPlan(request, selected, index, manifest, superseded, waitForModel);
            }
            searched = searchIndex(index, request, plan, manifest, selected, expectedFolders);
        } catch (IOException e) { throw new IllegalStateException(UNREADABLE, e); }
        return new SearchResult(service.coverage(searched.manifest(), job, request, projectNames, searched.route()),
            searched.page().total(), searched.page().hits());
    }

    /** The folder configuration each configured folder source must still have in the published index. */
    private java.util.EnumMap<Source, String> expectedFolders(List<String> projectNames, KeywordIndex.Manifest manifest) {
        var expectedFolders = new java.util.EnumMap<Source, String>(Source.class);
        for (Source source : List.of(Source.documentation, Source.tests)) {
            if (!config.configuredFolders(source).isEmpty() && manifest != null) {
                String expected = config.expectedFolderConfig(source, projectNames, manifest.data());
                if (expected != null) { expectedFolders.put(source, expected); }
            }
        }
        return expectedFolders;
    }

    /** Whether the search can rank by vectors: a selected source is indexed and the published generation has usable vectors. */
    private boolean vectorsSearchable(SearchRequest request, KeywordIndex.Manifest manifest, Map<Source, String> expectedFolders) {
        boolean searchableSource = request.sources().contains(Source.methods);
        if (manifest != null) {
            for (Source source : request.sources()) {
                String expected = expectedFolders.get(source);
                if (expected != null && expected.equals(manifest.data().get(source + CONFIG))
                    && sourceCount(manifest.data(), source, INDEXED) > 0) { searchableSource = true; }
            }
        }
        return startupSettings.enabled() && searchableSource && manifest != null && vectors != null &&
            manifest.data().containsKey(VECTOR_IDENTITY) &&
            HALF_16.equals(manifest.data().get(VECTOR_STORAGE)) &&
            Long.parseLong(manifest.data().getOrDefault(VECTOR_COUNT, "0")) > 0;
    }

    /** The vector a search ranks by (null for keywords only), whether keyword fusion applies, and the route it reports. */
    private static final class QueryPlan {
        private final float[] vector;
        private final boolean hybrid;
        private final String route;

        QueryPlan(float[] vector, boolean hybrid, String route) {
            this.vector = vector;
            this.hybrid = hybrid;
            this.route = route;
        }
    }

    /**
     * Embeds the query, or for a selection reads its stored vector; a failure falls back to keywords and reports why.
     * A vector read before a failure stays in the plan.
     */
    private QueryPlan queryPlan(SearchRequest request, MethodDocument selected, KeywordIndex index, KeywordIndex.Manifest manifest,
        BooleanSupplier superseded, java.time.Duration waitForModel) {
        float[] queryVector = null;
        String route;
        String script = KeywordIndex.queryScript(request.query());
        String codeScript = codeScripts(manifest, request);
        boolean hybrid = request.hybrid() && java.util.Arrays.asList(codeScript.split(",")).contains(script);
        try {
            cache.register(root);
            // A superseded UI search must not compete with the fresh one for the single query slot.
            checkSuperseded(superseded);
            if (selected != null) {
                queryVector = storedQueryVector(index, selected, manifest).orElse(null);
                String generation = manifest.data().get(VECTOR_IDENTITY);
                if (!vectors.storedGenerationValid(generation, manifest.data().get(CANARIES_2))) { queryVector = null; }
                if (queryVector == null) {
                    var query = request.query();
                    var canaries = manifest.data().get(CANARIES_2);
                    queryVector = waitingForModel(() -> vectors.documentQuery(query, generation, canaries, superseded),
                        waitForModel, superseded);
                }
                hybrid = false;
            } else {
                var query = request.query();
                var identity = manifest.data().get(VECTOR_IDENTITY);
                var canaries = manifest.data().get(CANARIES_2);
                queryVector = waitingForModel(() -> vectors.query(query, identity, canaries, superseded),
                    waitForModel, superseded);
            }
            route = (hybrid ? "Hybrid (RRF)" : "Dense (KNN)") + QUERY_SCRIPT + script + CODE_SCRIPT + codeScript;
            queryProblems.remove(WORKSPACE);
        } catch (IOException e) {
            route = keywordFallbackRoute(e, superseded, script, codeScript, hybrid);
        }
        return new QueryPlan(queryVector, hybrid, route);
    }

    /** The selected method's stored vector when the published generation has not changed since the manifest was read; else empty. */
    private Optional<float[]> storedQueryVector(KeywordIndex index, MethodDocument selected, KeywordIndex.Manifest manifest) throws IOException {
        synchronized (ioLock) {
            var fresh = index.summary();
            if (fresh != null && java.util.Objects.equals(fresh.data().get(GENERATION), manifest.data().get(GENERATION))) {
                return index.storedVector(selected);
            }
        }
        return Optional.empty();
    }

    /** The keyword-only route after a failed query embedding; a failure other than a model still starting is kept as the query problem. */
    private String keywordFallbackRoute(IOException e, BooleanSupplier superseded, String script, String codeScript, boolean hybrid) {
        if (Thread.currentThread().isInterrupted()) { throw new java.util.concurrent.CancellationException(); }
        checkSuperseded(superseded);
        String route = KEYWORD_ONLY_BM_25 + failureReason(e) + QUERY_SCRIPT + script + CODE_SCRIPT + codeScript
            + "; requested route " + (hybrid ? "hybrid" : "dense");
        if (e instanceof EmbeddingProvider.QueryNotReady notReady) {
            if (notReady.startup()) { route = "Keyword-only (BM25): the query model is starting; repeat the call in a few seconds"; }
        } else { queryProblems.put(WORKSPACE, route); }
        return route;
    }

    /** What a search of the published index found: the manifest it read, the page of hits, and the route it reports. */
    private record Searched(KeywordIndex.Manifest manifest, KeywordIndex.Page page, String route) { }

    /** Searches the published snapshot; a generation that changed since the manifest was read falls back to keywords. */
    private Searched searchIndex(KeywordIndex index, SearchRequest request, QueryPlan plan, KeywordIndex.Manifest manifest,
        MethodDocument selected, Map<Source, String> expectedFolders) throws IOException {
        synchronized (ioLock) {
            if (!startupSettings.enabled()) { return new Searched(manifest, new KeywordIndex.Page(0, List.of()), plan.route); }
            var snapshot = index.searchSnapshot(request, request.projects(), plan.vector, plan.hybrid,
                manifest == null ? null : manifest.data().get(GENERATION), selected, expectedFolders);
            String route = plan.route;
            if (snapshot.generationChanged()) {
                route = route != null && route.startsWith("Keyword-only (BM25): the query model is starting")
                    ? route + "; generation changed during query"
                    : "Keyword-only (BM25): generation changed during query; retry";
            }
            var page = snapshot.page();
            if (!snapshot.generationChanged() && page.vectorRoute() != null) {
                route = denseRoute(page, request, snapshot.manifest());
            }
            return new Searched(snapshot.manifest(), page, route);
        }
    }

    /** The route a vector page reports: its ranking, the query and code scripts, the folder query language, and the dense notes. */
    private static String denseRoute(KeywordIndex.Page page, SearchRequest request, KeywordIndex.Manifest manifest) {
        String queryScript = KeywordIndex.queryScript(request.query());
        String route = page.vectorRoute() + QUERY_SCRIPT + queryScript + CODE_SCRIPT + codeScripts(manifest, request);
        boolean folders = request.sources().stream().anyMatch(source -> source != Source.methods);
        if (folders) { route += "; folder query language " + FolderChunker.language(request.query()); }
        return route + denseNotes(page.hybridDropped());
    }

    /** Why a search that names projects the index does not hold is refused. */
    private static String unknownProjectsMessage(Set<String> unknown, Set<String> indexed, KeywordIndex.Manifest manifest) {
        if (indexed.isEmpty() && (manifest == null || manifest.count() == 0)) { return "Nothing is indexed yet: call semantic_index action=start"; }
        return "Unknown projects " + unknown
            + (indexed.isEmpty() ? "; no projects indexed; omit projects for the whole workspace" : "; indexed projects: " + indexed);
    }

    private MethodDocument resolveSelection(Location selection) {
        List<MethodDocument> methods;
        try {
            var module = host.loadModule(selection.projectName(), selection.path());
            if (module == null) { throw new IllegalArgumentException("Saved module unavailable"); }
            methods = MethodExtractor.extract(selection.projectName(), selection.path(), host.codeLanguage(selection.projectName()),
                host.oldCommentFormat(selection.projectName()), module, host::sourceMethods, reason -> { });
        } catch (RuntimeException e) {
            throw new IllegalStateException("Module not available yet; save it and wait for the project to load", e);
        }
        return methods.stream().filter(m -> m.start() <= selection.startLine() && selection.startLine() <= m.end())
            .findFirst().orElseThrow(() -> new IllegalStateException("Place the caret inside a saved method"));
    }

    static String codeScripts(KeywordIndex.Manifest manifest, SearchRequest request) {
        if (manifest == null) { return ""; }
        return indexedProjects(manifest).stream()
            .filter(p -> request.projects().isEmpty() || request.projects().contains(p))
            .map(p -> manifest.data().get(LANG + p))
            .map(code -> "Russian".equalsIgnoreCase(code) || "ru".equalsIgnoreCase(code) ? "ru" : "en")
            .distinct().sorted().collect(java.util.stream.Collectors.joining(","));
    }
}
