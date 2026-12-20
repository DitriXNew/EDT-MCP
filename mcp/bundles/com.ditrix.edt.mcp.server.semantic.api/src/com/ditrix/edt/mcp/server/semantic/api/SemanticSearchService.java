// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic.api;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Optional semantic search provider; all results are snapshots, not live index objects. */
public interface SemanticSearchService
{
    enum ModuleKind { common, manager, object, other, form }
    enum Visibility { publicApi, internalApi, exported, all }
    enum Source { methods, documentation, tests }
    enum Readiness { notIndexed, indexing, ready, stopped }
    enum TestKind { scenario }

    /** Empty moduleKinds means the indexed scope; paging is applied by the provider. */
    /** {@code hybrid} also ranks by the query's words where its language allows; otherwise by meaning only. */
    /** The most ranked candidates a search returns besides its exact-name matches. */
    int MAX_TOP = 100;

    /** {@code top}: how many best-ranked candidates the search keeps, 1..{@link #MAX_TOP}; pages cover only those. */
    record SearchRequest(Set<String> projects, String query, Set<ModuleKind> moduleKinds,
        Visibility visibility, boolean includeDeprecated, Set<Source> sources, int limit, int offset, boolean hybrid, int top)
    {
        public SearchRequest
        {
            projects = Set.copyOf(projects);
            moduleKinds = Set.copyOf(moduleKinds);
            sources = Set.copyOf(sources);
            if (top < 1 || top > MAX_TOP) { throw new IllegalArgumentException("top must be 1.." + MAX_TOP + ": " + top); }
        }
        public SearchRequest(Set<String> projects, String query, Set<ModuleKind> moduleKinds,
            Visibility visibility, boolean includeDeprecated, Set<Source> sources, int limit, int offset, boolean hybrid)
        {
            this(projects, query, moduleKinds, visibility, includeDeprecated, sources, limit, offset, hybrid, MAX_TOP);
        }
        public SearchRequest(Set<String> projects, String query, Set<ModuleKind> moduleKinds,
            Visibility visibility, boolean includeDeprecated, Set<Source> sources, int limit, int offset)
        {
            this(projects, query, moduleKinds, visibility, includeDeprecated, sources, limit, offset, false);
        }
    }

    /** Per-source coverage, including missing/skipped folders or scope and the reason. */
    record SourceCoverage(Source source, String scope, long indexed, long pending, long skipped, String detail) { }

    /** A phase-local rate; null values mean that an estimate is not yet available. */
    record PhaseProgress(String state, Double documentsPerSecond, Long estimatedRemainingDocuments, Long etaSeconds,
        Long embeddedDocuments, Long cacheHits, Integer percent)
    {
        public PhaseProgress(String state, Double documentsPerSecond, Long estimatedRemainingDocuments, Long etaSeconds)
        {
            this(state, documentsPerSecond, estimatedRemainingDocuments, etaSeconds, null, null, null);
        }

        public PhaseProgress(String state, Double documentsPerSecond, Long estimatedRemainingDocuments, Long etaSeconds,
            Long embeddedDocuments, Long cacheHits) {
            this(state, documentsPerSecond, estimatedRemainingDocuments, etaSeconds, embeddedDocuments, cacheHits, null);
        }

        public String describe()
        {
            String rate = documentsPerSecond == null ? "" : String.format(java.util.Locale.ROOT,
                "; %.1f documents/s", documentsPerSecond);
            String remaining = estimatedRemainingDocuments == null ? "" : "; estimated remaining documents: " + estimatedRemainingDocuments;
            String eta = etaSeconds == null ? "; ETA unavailable" : "; ETA: " + etaSeconds + " s";
            return state + rate + remaining + eta
                + (embeddedDocuments == null ? "" : "; embedded: " + embeddedDocuments)
                + (cacheHits == null ? "" : "; cache hits: " + cacheHits);
        }
    }

    /** Code languages are each project's script variant ("Russian" or "English"), including extensions. */
    /** problem: the latest failure (failed job, failed vector run), or null; expected unavailability is not one. */
    /** freshness: whether the index needs a pass, when it was last completed and which job runs; null when unknown. */
    record Coverage(Readiness readiness, List<SourceCoverage> sources, String message, Map<String, String> codeLanguages,
        PhaseProgress keywordProgress, PhaseProgress vectorProgress, String problem, Freshness freshness)
    {
        public Coverage(Readiness readiness, List<SourceCoverage> sources, String message, Map<String, String> codeLanguages,
            PhaseProgress keywordProgress, PhaseProgress vectorProgress, String problem)
        {
            this(readiness, sources, message, codeLanguages, keywordProgress, vectorProgress, problem, null);
        }

        public Coverage(Readiness readiness, List<SourceCoverage> sources, String message, Map<String, String> codeLanguages,
            PhaseProgress keywordProgress, PhaseProgress vectorProgress)
        {
            this(readiness, sources, message, codeLanguages, keywordProgress, vectorProgress, null);
        }

        public Coverage(Readiness readiness, List<SourceCoverage> sources, String message, Map<String, String> codeLanguages)
        {
            this(readiness, sources, message, codeLanguages, null, null);
        }

        public Coverage
        {
            sources = List.copyOf(sources);
            codeLanguages = Map.copyOf(codeLanguages);
        }
    }

    /**
     * The index verdict for a caller deciding whether to start a pass.
     * lastIndexedAtMs: when the published index was last completed (epoch ms), or null;
     * jobId and automaticJob: the running pass and whether a change started it rather than an explicit start;
     * queuedJobId: an explicit pass queued after a running automatic one; reasons: why a pass is needed.
     */
    record Freshness(FreshnessState state, Long lastIndexedAtMs, String jobId, boolean automaticJob, String queuedJobId,
        List<String> reasons)
    {
        public Freshness { reasons = reasons == null ? List.of() : List.copyOf(reasons); }
    }

    enum FreshnessState { upToDate, indexing, needsIndexing, notIndexed, disabled }

    record IndexStatus(Coverage coverage, String jobId) { }

    /** How a start or reindex request was placed, decided where the job is enqueued. */
    enum Placement { started, joined, queued }

    /** The job a request was given; {@code runningJobId} is the pass it joined or queued behind. */
    record Submission(String jobId, Placement placement, String runningJobId, boolean runningAutomatic) { }

    record Location(String projectName, String path, int startLine, int endLine) { }

    sealed interface Hit permits MethodHit, DocumentationHit, TestHit
    {
        Location location();
        String text();
        Source source();
    }

    record MethodHit(Location location, String methodName, int declarationOrdinal, String contentHash,
        boolean duplicateName, boolean deprecated, String signature, String text) implements Hit
    {
        @Override public Source source() { return Source.methods; }
    }

    /**
     * {@code similarity}: the dense similarity when the search ranked by meaning, or null;
     * {@code match}: a hybrid hit's rank in each ranking, or null.
     */
    record DocumentationHit(Location location, List<String> headings, String text, Float similarity, String match) implements Hit
    {
        public DocumentationHit { headings = List.copyOf(headings); }
        public DocumentationHit(Location location, List<String> headings, String text, Float similarity)
        {
            this(location, headings, text, similarity, null);
        }
        public DocumentationHit(Location location, List<String> headings, String text) { this(location, headings, text, null); }
        @Override public Source source() { return Source.documentation; }
    }

    /** {@code similarity} and {@code match}: as for {@link DocumentationHit}. */
    record TestHit(Location location, TestKind kind, String feature, String scenario, List<String> tags,
        String text, int usageCount, List<Location> examples, Float similarity, String match) implements Hit
    {
        public TestHit { tags = List.copyOf(tags); examples = List.copyOf(examples); }
        public TestHit(Location location, TestKind kind, String feature, String scenario, List<String> tags,
            String text, int usageCount, List<Location> examples, Float similarity)
        {
            this(location, kind, feature, scenario, tags, text, usageCount, examples, similarity, null);
        }
        public TestHit(Location location, TestKind kind, String feature, String scenario, List<String> tags,
            String text, int usageCount, List<Location> examples)
        {
            this(location, kind, feature, scenario, tags, text, usageCount, examples, null);
        }
        @Override public Source source() { return Source.tests; }
    }

    record SearchResult(Coverage coverage, int total, List<Hit> hits)
    {
        public SearchResult { hits = List.copyOf(hits); }
    }

    record CacheStatus(long vectorBytes, int registeredWorkspaces) { }
    record CacheImport(int imported, int skipped) { }

    /** UI-only user-level cache operations; never exposed as MCP tool actions. */
    default CacheStatus cacheStatus() throws java.io.IOException { throw new UnsupportedOperationException(); }
    default int pruneCache(java.time.Duration grace) throws java.io.IOException { throw new UnsupportedOperationException(); }
    default int clearCache() throws java.io.IOException { throw new UnsupportedOperationException(); }
    default void exportCache(java.nio.file.Path file) throws java.io.IOException { throw new UnsupportedOperationException(); }
    default CacheImport importCache(java.nio.file.Path file) throws java.io.IOException { throw new UnsupportedOperationException(); }

    /** Search with the document prompt, excluding the selected declaration. */
    default SearchResult similar(SearchRequest request, Location selection) { throw new UnsupportedOperationException(); }
    /** The absolute documentation and test folders the settings name; an answer names them by folder name. */
    default List<String> configuredFolders() { return List.of(); }
    SearchResult search(SearchRequest request);
    String start();
    IndexStatus status();
    String reindex();
    /** A start ({@code fullRebuild=false}) or reindex that also says whether it started, joined or queued a pass. */
    default Submission submit(boolean fullRebuild) {
        return new Submission(fullRebuild ? reindex() : start(), null, null, false);
    }
    /** Returns a jobId, or null if the index was cleared synchronously. */
    String clearIndex();
}
