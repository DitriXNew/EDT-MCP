// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.IndexConfiguration.sourceCount;
import static com.ditrix.edt.mcp.server.semantic.IndexSearch.codeScripts;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CACHE_HITS;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CODE_SCRIPT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.COMPLETE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CONFIG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.DETAILS_PROBLEM;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.EMBEDDED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.GENERATION;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.HALF_16;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.INDEXED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.INDEXED_AT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.KEYWORD_ONLY_BM_25;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.LANG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.PROCESSED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.QUERY_SCRIPT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.REASON;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SCOPE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SETTINGS;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SIDECAR_MODEL_PREPARATION_PENDING;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SKIPPED_3;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.TOTAL;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.UNREADABLE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_COUNT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_IDENTITY;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_REASON;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_REASON_KIND;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_STORAGE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.WORKSPACE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.tokenizerSummary;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.ditrix.edt.mcp.server.semantic.KeywordSearchService.Job;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Coverage;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Freshness;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.FreshnessState;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.IndexStatus;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Readiness;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SearchRequest;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.SourceCoverage;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Visibility;

/**
 * The coverage a {@link KeywordSearchService} reports for a status request or a search: readiness, per-source coverage,
 * the search mode and its reasons, the keyword and vector phases, and how fresh the published generation is.
 */
final class IndexCoverage
{
    private static final String FILES = "files";
    private final KeywordSearchService service;
    private final IndexConfiguration config;
    private final SemanticSettings startupSettings;
    private final VectorSession vectors;
    private final String providerReason;
    private final Object ioLock;
    private final Map<String, String> queryProblems;
    private final PhaseProgress unavailable;

    IndexCoverage(KeywordSearchService service) {
        this.service = service;
        config = new IndexConfiguration(service);
        startupSettings = service.startupSettings;
        vectors = service.vectors;
        providerReason = service.providerReason;
        ioLock = service.ioLock;
        queryProblems = service.queryProblems;
        unavailable = service.indexJobs.unavailable;
    }

    IndexStatus workspaceStatus()
    {
        var projectNames = service.liveProjects();
        String base = WORKSPACE;
        Job job = service.coverageJob(base);
        KeywordIndex.Manifest manifest;
        synchronized (ioLock) {
            try { manifest = config.index(base).summary(); }
            catch (IOException | IllegalArgumentException e) { throw new IllegalStateException(UNREADABLE, e); }
        }
        return new IndexStatus(coverage(manifest, job, null, projectNames, null),
            job != null && job.state == State.RUNNING ? job.id : null);
    }

    private SourceCoverage folderCoverage(Map<String, String> data, Source source, List<String> projectNames, SearchRequest request) {
        var configured = config.configuredFolders(source);
        String label = source == Source.documentation ? "documentation" : "test";
        String selection = request != null && !request.sources().contains(source) ? "Not selected by sources. " : "";
        if (configured.isEmpty() && sourceCount(data, source, INDEXED) > 0) {
            return new SourceCoverage(source, "none", 0, 0, 0, selection + "Configured folders removed; start indexing to remove stale chunks.");
        }
        if (configured.isEmpty()) {
            return new SourceCoverage(source, "none", 0, 0, 0, selection + "no " + label
                + " folders configured: set them in Preferences \u2192 MCP Server \u2192 Semantic search");
        }
        String expected = config.expectedFolderConfig(source, projectNames, data);
        if (expected == null || !expected.equals(data.get(source + CONFIG))) {
            return new SourceCoverage(source, configured.toString(), 0, 0, 0,
                selection + "Configured folders not indexed yet; run semantic_index action=start.");
        }
        long oversized = sourceCount(data, source, "oversize"), decode = sourceCount(data, source, "decode");
        long pending = Math.max(0, sourceCount(data, source, FILES) - sourceCount(data, source, PROCESSED));
        // Zero matching files usually means swapped settings: Markdown under test folders or .feature under documentation.
        if (sourceCount(data, source, FILES) == 0) {
            long other = sourceCount(data, source, "otherKind");
            selection += "No " + (source == Source.documentation ? ".md/.markdown" : ".feature") + " files found in " + configured
                + noFilesHint(source, other, label);
        }
        return new SourceCoverage(source, configured.toString(), sourceCount(data, source, INDEXED), pending,
            oversized + decode + sourceCount(data, source, RETRY) + sourceCount(data, source, "stableProblems")
                + sourceCount(data, source, "missingCount"),
            selection + "Indexed folders: " + data.get(source + ":searched") + "; matching files: " + sourceCount(data, source, FILES) + "; excluded or incomplete entries: " + data.get(source + ":missing")
                + "; ignored by -: lines: " + sourceCount(data, source, "ignored")
                + "; files above " + FolderCorpus.maxBytes(source) / (1024 * 1024) + " MB: " + oversized + "; UTF-8 decode failures: " + decode
                + "; file problems: " + data.getOrDefault(source + ":problems", "[]")
                + "; retained files in incomplete subtrees: " + sourceCount(data, source, "retainedFiles")
                + "; processed files: " + (sourceCount(data, source, PROCESSED) - sourceCount(data, source, "retainedFiles")) + "; pending files: " + pending
            + "; indexed chunks: " + sourceCount(data, source, INDEXED));
    }

    /** Why a folder source found no files: its folders hold the other kind of file, or the setting names the wrong folders. */
    private static String noFilesHint(Source source, long other, String label) {
        if (other <= 0) { return "; check that the " + label + " folders setting names the right folders. "; }
        return "; they hold " + other + (source == Source.documentation ? " .feature" : " Markdown")
            + (other == 1 ? " file" : " files") + ": the documentation and test folders settings look swapped. ";
    }

    private static boolean persistedVectorUnavailable(Map<String, String> data) {
        String kind = data.get(VECTOR_REASON_KIND);
        if (kind != null) { return "unavailable".equals(kind) || "stopped".equals(kind); }
        String reason = data.get(VECTOR_REASON);
        // Older manifests did not distinguish unavailable providers from
        // failed embedding attempts. Only recognize known availability text;
        // a genuine download/inference failure must remain visible.
        return reason != null && List.of("Built-in sidecar not installed", "Built-in engine not downloaded yet",
            "Sidecar release not yet published", "Model missing", "Model bundle missing",
            "Self-provided sidecar missing", SIDECAR_MODEL_PREPARATION_PENDING,
            "Managed model corrupt", "Managed model missing or corrupt")
            .stream().anyMatch(reason::startsWith);
    }

    Coverage coverage(KeywordIndex.Manifest manifest, Job job, SearchRequest request, List<String> projectNames, String route)
    {
        var data = manifest == null ? Map.<String, String>of() : manifest.data();
        var languages = languages(data);
        long total = Long.parseLong(data.getOrDefault(TOTAL, "0"));
        long processed = Long.parseLong(data.getOrDefault(PROCESSED, "0"));
        long skipped = Long.parseLong(data.getOrDefault(SKIPPED_3, "0"));
        boolean complete = Boolean.parseBoolean(data.get(COMPLETE));
        var view = JobView.of(job);
        boolean running = view.state() == State.RUNNING;
        String scope = data.getOrDefault(SCOPE, service.effectiveSettings().scope().name());
        boolean scopeChanged = !scope.equals(service.effectiveSettings().scope().name());
        var changedSettings = changedSettingNames(manifest, data, scopeChanged);
        var membership = membership(languages, projectNames);
        boolean loading = membership.loading();
        boolean membershipChanged = membership.changed();
        if (manifest != null && !loading && !membershipChanged) { addFolderConfigChanges(changedSettings, data, membership.projects()); }
        boolean refreshing = running && automaticRefresh(job, complete, changedSettings, membershipChanged);
        var readiness = running && !refreshing ? Readiness.indexing : idleReadiness(complete, changedSettings, loading, manifest, job);
        boolean publishedDrift = manifest != null && membershipChanged;
        readiness = stopIfReady(readiness, publishedDrift, scopeChanged);
        String detail = "Snapshot of open workspace projects; method coverage counts methods indexed and modules pending/skipped; folder coverage counts chunks and files."
            + requestDetail(request, scope) + driftDetail(publishedDrift, membership, scopeChanged) + extractionDetail(data, skipped);
        String reason = data.getOrDefault(REASON, "")
            + settingsReason(changedSettings, job, running, loading, publishedDrift) + latestJobReason(job, view);
        reason = settledReason(reason, running && (scopeChanged || membershipChanged), readiness, scopeChanged);
        boolean runningVectorJob = running && !job.clear && vectors != null;
        boolean preparingBuiltin = preparingBuiltin(job, runningVectorJob, view.vectorError());
        String providerUnavailable = providerUnavailable(route, preparingBuiltin);
        String vectorReason = vectorStateReason(providerUnavailable, data);
        String mode = searchMode(route, preparingBuiltin, providerUnavailable, runningVectorJob, view.vectorError(), vectorReason, data)
            + vectorNotes(manifest, data);
        reason += problemNotes(data);
        mode += requestedRoute(manifest, request, route);
        String message;
        if (startupSettings.enabled()) {
            message = mode + ". " + refreshNote(refreshing) + liveCoverage(job, running, request)
                + generationSummary(manifest, data, total, processed, running)
                + tokenizerSummary(Long.parseLong(data.getOrDefault(KeywordIndex.TOKENIZER_REJECTED, "0")))
                + reason;
        } else {
            message = "Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED.";
        }
        message += providerNotes(request);
        PhaseProgress keyword = keywordPhase(job, running, readiness, refreshing, view.stopReason());
        String problem = coverageProblem(view.state(), job, latestVectorFailure(), running, data);
        var freshness = freshness(manifest, data, job, running, readiness, new Drift(changedSettings, membershipChanged, loading, complete));
        return new Coverage(readiness, List.of(
            new SourceCoverage(Source.methods, scope, methodDocuments(manifest, data), Math.max(0, total - processed), skipped, detail),
            folderCoverage(data, Source.documentation, membership.folderProjects(), request),
            folderCoverage(data, Source.tests, membership.folderProjects(), request)), message, languages, keyword, running ? job.vectorPhase()
                    : idleVectorPhase(vectorReason, data), problem, freshness);
    }

    /** Whether the running job is an automatic refresh of a complete, current generation with nothing queued after it. */
    private static boolean automaticRefresh(Job job, boolean complete, List<String> changedSettings, boolean membershipChanged) {
        return job.automatic && complete && !job.clear && job.followUp.get() == null
            && changedSettings.isEmpty() && !membershipChanged;
    }

    /** A job's state, stop reason and vector error, each read once; all null without a job. */
    private record JobView(State state, String stopReason, String vectorError) {
        static JobView of(Job job) {
            if (job == null) { return new JobView(null, null, null); }
            return new JobView(job.state, job.stopReason, job.vectorError);
        }
    }

    /** The code language of each indexed project, in manifest order. */
    private static Map<String, String> languages(Map<String, String> data) {
        var languages = new LinkedHashMap<String, String>();
        data.forEach((key, value) -> { if (key.startsWith(LANG)) { languages.put(key.substring(5), value); } });
        return languages;
    }

    /** The settings that changed since the published pass: the indexing scope and each folder source's settings. */
    private List<String> changedSettingNames(KeywordIndex.Manifest manifest, Map<String, String> data, boolean scopeChanged) {
        var changedSettings = new ArrayList<String>();
        if (scopeChanged) { changedSettings.add("indexing scope"); }
        if (manifest != null) {
            for (Source source : List.of(Source.documentation, Source.tests)) {
                if (!config.folderSettings(source).equals(data.get(source + SETTINGS))) {
                    changedSettings.add(folderSourceName(source));
                }
            }
        }
        return changedSettings;
    }

    /** How a folder source is named among changed settings. */
    private static String folderSourceName(Source source) {
        return source == Source.documentation ? "documentation folders" : "test folders";
    }

    /** Adds each folder source whose configuration for these projects differs from the published one, once. */
    private void addFolderConfigChanges(List<String> changedSettings, Map<String, String> data, List<String> projectNames) {
        for (Source source : List.of(Source.documentation, Source.tests)) {
            String key = folderSourceName(source);
            if (!config.folderConfig(source, projectNames).equals(data.get(source + CONFIG)) && !changedSettings.contains(key)) {
                changedSettings.add(key);
            }
        }
    }

    /**
     * The open projects compared with the indexed ones: the projects (the indexed ones while the workspace list is
     * still loading), those not indexed and those no longer open.
     */
    private record Membership(List<String> projects, List<String> missing, List<String> removed, boolean loading) {
        boolean changed() { return !missing.isEmpty() || !removed.isEmpty(); }
        /** The projects a folder coverage compares, or null while the workspace list is still loading. */
        List<String> folderProjects() { return loading ? null : projects; }
    }

    private static Membership membership(Map<String, String> languages, List<String> projectNames) {
        boolean loading = projectNames == null;
        List<String> projects = loading ? new ArrayList<>(languages.keySet()) : projectNames;
        var missing = projects.stream().filter(p -> !languages.containsKey(p)).toList();
        var removed = new ArrayList<>(languages.keySet());
        removed.removeAll(projects);
        return new Membership(projects, missing, removed, loading);
    }

    /** A ready index reads as stopped once the project set or the scope drifted from it. */
    private static Readiness stopIfReady(Readiness readiness, boolean publishedDrift, boolean scopeChanged) {
        return (publishedDrift || scopeChanged) && readiness == Readiness.ready ? Readiness.stopped : readiness;
    }

    /** What the method coverage adds for a search: methods not selected, or a requested scope wider than the indexed one. */
    private static String requestDetail(SearchRequest request, String scope) {
        if (request == null) { return ""; }
        String detail = "";
        if (!request.sources().contains(Source.methods)) { detail += " Not selected by sources."; }
        if (request.sources().contains(Source.methods) && ("DEFAULT".equals(scope) && request.moduleKinds().contains(ModuleKind.form)
            || !"ALL".equals(scope) && request.visibility() == Visibility.all)) {
            detail += " Requested scope includes methods outside the indexed scope; ask the user to widen Preferences > MCP Server > Semantic search > General > Indexing > Scope, or find them with search_in_code.";
        }
        return detail;
    }

    /** What the method coverage says about a changed project set or scope that indexing has not applied yet. */
    private static String driftDetail(boolean publishedDrift, Membership membership, boolean scopeChanged) {
        String detail = "";
        if (publishedDrift) {
            detail += " Workspace project set changed; start indexing to apply it. Not indexed: " + membership.missing()
                + "; no longer included: " + membership.removed() + ".";
        }
        if (scopeChanged) { detail += " Configured scope changed; start indexing to apply it."; }
        return detail;
    }

    /** What the method coverage says about modules whose methods were partly or not extracted. */
    private static String extractionDetail(Map<String, String> data, long skipped) {
        String detail = "";
        long partial = Long.parseLong(data.getOrDefault("partialExtraction", "0"));
        if (partial > 0) { detail += " Methods skipped in " + partial + " modules: the saved source does not close their declaration"
            + " (no matching EndProcedure/EndFunction or an unclosed parameter list), or EDT could not read it."; }
        if (skipped > 0) {
            detail += " Modules with coverage warnings: " + data.entrySet().stream().filter(e -> e.getKey().startsWith(KeywordIndex.SKIPPED))
                .sorted(Map.Entry.comparingByKey()).limit(10)
                .map(e -> e.getKey().substring(8) + ": " + e.getValue()).toList();
        }
        return detail;
    }

    /** What the reason adds for changed settings, a loading project list or a changed project set. */
    private String settingsReason(List<String> changedSettings, Job job, boolean running, boolean loading, boolean publishedDrift) {
        String reason = "";
        // A running pass that enumerated the current settings is already applying them.
        boolean runningApplies = running && !job.clear && config.indexingSettings().equals(job.appliedSettings);
        if (!changedSettings.isEmpty()) {
            reason += " Settings changed: " + String.join(", ", changedSettings)
                + (runningApplies ? "; the running job is indexing them." : " not indexed yet; start indexing.");
        }
        if (loading) { reason += " Workspace project list is still loading."; }
        if (publishedDrift) { reason += " Workspace project set changed; start indexing."; }
        return reason;
    }

    /** What the reason adds for the latest job: its stop reason, or its error when it failed. */
    private static String latestJobReason(Job job, JobView view) {
        if (view.stopReason() != null) { return " Latest job " + job.id + ": " + view.stopReason(); }
        if (view.state() == State.FAILED) { return " Latest job " + job.id + ": " + job.error; }
        return "";
    }

    /** The reason without an obsolete resume instruction, and with the cause of a stopped index first. */
    private static String settledReason(String reason, boolean runningDrift, Readiness readiness, boolean scopeChanged) {
        String settled = reason;
        if (runningDrift) { settled = settled.replace("; resume with semantic_index action=start", ""); }
        if (readiness != Readiness.stopped) { return settled; }
        if (scopeChanged) {
            // A checkpoint from an expired run may already carry the old
            // resume instruction. Preserve its cause, not the obsolete action.
            settled = settled.replace("; resume with semantic_index action=start", "");
            return "Configured scope changed; start indexing to apply it." + (settled.isBlank() ? "" : " " + settled);
        }
        return settled.isEmpty() ? "Stopped at the last committed checkpoint; resume with semantic_index action=start." : settled;
    }

    /** Whether a running job prepares the built-in engine, or a confirmed download pass waits to. */
    private boolean preparingBuiltin(Job job, boolean runningVectorJob, String jobVectorError) {
        // Missing assets and a previous failed download are expected while a
        // confirmed job prepares the built-in engine; don't tell users to start it again.
        Job next = runningVectorJob ? job.followUp.get() : null;
        boolean downloadQueued = next != null && !next.stopping() && next.download;
        return runningVectorJob
            && vectors.provider instanceof SidecarEmbeddingProvider sidecar
            && (downloadQueued || sidecar.preparingModel()
                || job.download && SIDECAR_MODEL_PREPARATION_PENDING.equals(jobVectorError));
    }

    /** Why the provider is unavailable; null without a provider, after a search chose its route, or while the engine is prepared. */
    private String providerUnavailable(String route, boolean preparingBuiltin) {
        return vectors == null || route != null || preparingBuiltin
            ? null : vectors.provider.unavailableReason();
    }

    /** What the search mode adds about vectors missing from the published generation. */
    private static String vectorNotes(KeywordIndex.Manifest manifest, Map<String, String> data) {
        String notes = "";
        // A tokenizer rejection is final and reported on its own; it must not keep the index "incomplete".
        long withVectors = Long.parseLong(data.getOrDefault(VECTOR_COUNT, "0"));
        long rejected = Long.parseLong(data.getOrDefault(KeywordIndex.TOKENIZER_REJECTED, "0"));
        if (manifest != null && withVectors > 0 && withVectors + rejected < manifest.count()) {
            notes += "; incomplete vectors";
        }
        if (data.containsKey(VECTOR_REASON) && Long.parseLong(data.getOrDefault(VECTOR_COUNT, "0")) > 0) {
            notes += "; incomplete vector refresh: " + data.get(VECTOR_REASON);
        }
        return notes;
    }

    /** What the reason adds for unreadable manifest details and workspaces a cache prune skipped. */
    private String problemNotes(Map<String, String> data) {
        String notes = "";
        if (data.containsKey(DETAILS_PROBLEM)) { notes += " " + data.get(DETAILS_PROBLEM); }
        if (service.cache.lastPruneSkipped() > 0) { notes += " Cache prune skipped " + service.cache.lastPruneSkipped() + " unreadable workspaces."; }
        return notes;
    }

    /** For a search that chose no route: the query and code scripts and the route it requested; otherwise empty. */
    private static String requestedRoute(KeywordIndex.Manifest manifest, SearchRequest request, String route) {
        if (request == null || route != null) { return ""; }
        String script = KeywordIndex.queryScript(request.query());
        String codeScript = codeScripts(manifest, request);
        return QUERY_SCRIPT + script + CODE_SCRIPT + codeScript
            + "; requested route " + (request.hybrid() && java.util.Arrays.asList(codeScript.split(",")).contains(script) ? "hybrid" : "dense");
    }

    private static String refreshNote(boolean refreshing) {
        return refreshing ? "Automatic refresh in progress; published generation remains available. " : "";
    }

    /** The running job's live vector coverage for a status request; empty for a search or when no job runs. */
    private static String liveCoverage(Job job, boolean running, SearchRequest request) {
        return running && request == null ? job.liveVectorCoverage() : "";
    }

    /** The provider status, the settings status for a status request, and any settings problems. */
    private String providerNotes(SearchRequest request) {
        String providerStatus = vectors != null ? vectors.provider.status() : startupSettings.providerKind();
        if (vectors == null && "builtin".equals(startupSettings.providerKind())) {
            providerStatus = "builtin; model " + ProviderDescriptor.USER2.model() + "; revision " + ModelStore.REVISION
                + "; fingerprint not loaded";
        }
        String notes = " Provider: " + providerStatus + ".";
        if (request == null) { notes += " " + startupSettings.status() + "."; }
        if (!startupSettings.problems().isEmpty()) { notes += " Settings: " + String.join("; ", startupSettings.problems()); }
        return notes;
    }

    /** The keyword phase: the running job's, or the idle readiness; an automatic refresh that was not stopped says so. */
    private static PhaseProgress keywordPhase(Job job, boolean running, Readiness readiness, boolean refreshing, String stopReason) {
        PhaseProgress keyword = running ? job.phase() : idlePhase(readiness);
        if (refreshing && stopReason == null) {
            keyword = new PhaseProgress("Automatic refresh: " + keyword.state(), keyword.documentsPerSecond(),
                keyword.estimatedRemainingDocuments(), keyword.etaSeconds(), null, null, keyword.percent());
        }
        return keyword;
    }

    /** The latest job's vector preparation failure, which stands even after the job finished; null when there is none. */
    private String latestVectorFailure() {
        // A finished (DONE) job is not the coverage job, but its preparation failure still stands.
        Job last = service.latestJob(WORKSPACE);
        return last == null ? null : last.vectorFailure;
    }

    /** The number of method documents: all indexed documents but the folder chunks; 0 when nothing is published. */
    private static long methodDocuments(KeywordIndex.Manifest manifest, Map<String, String> data) {
        return manifest == null ? 0 : Math.max(0, manifest.count() - sourceCount(data, Source.documentation, INDEXED) - sourceCount(data, Source.tests, INDEXED));
    }

    /** The readiness when no job is indexing: stopped when disabled, ready when current, else not indexed or stopped. */
    private Readiness idleReadiness(boolean complete, List<String> changedSettings, boolean loading, KeywordIndex.Manifest manifest, Job job) {
        if (!startupSettings.enabled()) { return Readiness.stopped; }
        if (complete && changedSettings.isEmpty() && !loading) { return Readiness.ready; }
        return manifest == null && (job == null || !job.modified) ? Readiness.notIndexed : Readiness.stopped;
    }

    /** Why the published index has no usable vectors: the provider's reason, a missing vector pass, or the recorded reason. */
    private String vectorStateReason(String providerUnavailable, Map<String, String> data) {
        if (providerUnavailable != null) { return providerUnavailable; }
        if (vectors != null && !data.containsKey(VECTOR_IDENTITY)) {
            return "Not indexed with vectors; start indexing"
                + (data.containsKey(VECTOR_REASON) && !persistedVectorUnavailable(data) ? "; last attempt: " + data.get(VECTOR_REASON) : "");
        }
        return data.getOrDefault(VECTOR_REASON, data.containsKey(VECTOR_IDENTITY) ? "Checkpointed" : "Not indexed");
    }

    /** The search mode: the given route, keyword-only with its cause, or the state of the published vector generation. */
    private String searchMode(String route, boolean preparingBuiltin, String providerUnavailable, boolean runningVectorJob,
        String jobVectorError, String vectorReason, Map<String, String> data) {
        if (route != null) { return route; }
        if (preparingBuiltin) { return "Keyword-only (BM25) while the running job prepares the built-in engine"; }
        if (providerUnavailable != null) { return KEYWORD_ONLY_BM_25 + providerUnavailable; }
        if (vectors == null) { return KEYWORD_ONLY_BM_25 + providerReason; }
        if (!data.containsKey(VECTOR_IDENTITY)) { return unpublishedVectorMode(runningVectorJob, jobVectorError, vectorReason); }
        return publishedVectorMode(vectorReason, data);
    }

    /** The search mode while no vector generation is published: waiting for the running job, or keyword-only for its reason. */
    private static String unpublishedVectorMode(boolean runningVectorJob, String jobVectorError, String vectorReason) {
        if (!runningVectorJob) { return KEYWORD_ONLY_BM_25 + vectorReason; }
        return jobVectorError == null ? "Keyword-only (BM25) until the running job publishes vectors"
            : "Keyword-only (BM25) while indexing is running: " + jobVectorError;
    }

    /** The search mode over a published vector generation: unusable for its cause, or available. */
    private String publishedVectorMode(String vectorReason, Map<String, String> data) {
        if (queryProblems.containsKey(WORKSPACE)) { return queryProblems.get(WORKSPACE); }
        if (data.containsKey(VECTOR_REASON) && Long.parseLong(data.getOrDefault(VECTOR_COUNT, "0")) == 0) {
            return KEYWORD_ONLY_BM_25 + vectorReason;
        }
        if (data.containsKey(VECTOR_IDENTITY) && !HALF_16.equals(data.get(VECTOR_STORAGE))) {
            return "Keyword-only (BM25): vector storage format changed; reindex";
        }
        if (data.containsKey(VECTOR_IDENTITY) && !data.get(VECTOR_IDENTITY).startsWith(vectors.identity + ":")) {
            return "Keyword-only (BM25): vector generation belongs to another provider identity";
        }
        return Long.parseLong(data.getOrDefault(VECTOR_COUNT, "0")) > 0 ? "Vector generation available; dense, hybrid on request"
            : "Keyword-only (BM25): no vector generation ready";
    }

    /** The published generation's module and vector progress, or empty when nothing is published. */
    private static String generationSummary(KeywordIndex.Manifest manifest, Map<String, String> data, long total, long processed,
        boolean running) {
        if (manifest == null) { return ""; }
        return "Generation " + data.get(GENERATION) + "; "
            + (total == 0 ? 100 : processed * 100 / total) + "% modules processed; "
            + data.getOrDefault(VECTOR_COUNT, "0") + "/" + manifest.count() + (sourceCount(data, Source.documentation, INDEXED) + sourceCount(data, Source.tests, INDEXED) == 0 ? " methods" : " documents") + " have vectors; published snapshot" + (running ? ". " : ", start indexing to refresh. ");
    }

    /** The keyword phase when no job is running: the readiness, with nothing remaining once ready. */
    private static PhaseProgress idlePhase(Readiness readiness) {
        return new PhaseProgress(readiness.name(), null, readiness == Readiness.ready ? 0L : null, readiness == Readiness.ready ? 0L : null);
    }

    /** The problem the coverage reports: a failed job, a vector preparation failure, or a recorded vector problem. */
    private static String coverageProblem(State jobState, Job job, String vectorFailure, boolean running, Map<String, String> data) {
        if (jobState == State.FAILED) { return "Latest job failed: " + job.error; }
        if (vectorFailure != null) { return vectorFailure; }
        return !running && data.containsKey(VECTOR_REASON) && !persistedVectorUnavailable(data) ? data.get(VECTOR_REASON) : null;
    }

    /** The vector phase when no job is running: unavailable without a provider, else the published counts. */
    private PhaseProgress idleVectorPhase(String vectorReason, Map<String, String> data) {
        if (vectors == null) { return unavailable; }
        return new PhaseProgress(vectorReason, null, null, null, Long.parseLong(data.getOrDefault(EMBEDDED, "0")),
            Long.parseLong(data.getOrDefault(CACHE_HITS, "0")));
    }

    /** How the published generation may lag what is configured: changed settings or projects, loading, an unfinished pass. */
    private record Drift(List<String> changedSettings, boolean membershipChanged, boolean loading, boolean complete) { }

    private Freshness freshness(KeywordIndex.Manifest manifest, Map<String, String> data, Job job, boolean running,
        Readiness readiness, Drift drift)
    {
        Long indexedAt = indexedAt(data);
        if (!startupSettings.enabled()) { return new Freshness(FreshnessState.disabled, indexedAt, null, false, null, List.of()); }
        if (running) { return runningFreshness(job, indexedAt); }
        if (manifest == null) { return new Freshness(FreshnessState.notIndexed, null, null, false, null, List.of()); }
        var reasons = new ArrayList<String>();
        addDriftReasons(reasons, drift, job);
        if (data.containsKey(DETAILS_PROBLEM)) { reasons.add(data.get(DETAILS_PROBLEM)); }
        if (Long.parseLong(data.getOrDefault(SKIPPED_3, "0")) > Long.parseLong(data.getOrDefault("partialExtraction", "0"))) {
            reasons.add("some modules were unavailable or changed; retry indexing");
        }
        addRetryReasons(reasons, data);
        if (vectors != null && vectors.provider.unavailableReason() == null) { addVectorReasons(reasons, manifest, data); }
        if (reasons.isEmpty() && readiness != Readiness.ready && !drift.loading()) { reasons.add("the index is " + readiness); }
        return new Freshness(reasons.isEmpty() ? FreshnessState.upToDate : FreshnessState.needsIndexing, indexedAt, null, false, null, reasons);
    }

    /** When the published generation was indexed, or null when the manifest does not say or cannot be read. */
    private static Long indexedAt(Map<String, String> data) {
        try { if (data.containsKey(INDEXED_AT)) { return Long.valueOf(data.get(INDEXED_AT)); } }
        catch (NumberFormatException e) { /* An unreadable time reads as unknown. */ }
        return null;
    }

    /** The freshness while a job indexes: the job, and the pass queued after it unless that one is stopping. */
    private static Freshness runningFreshness(Job job, Long indexedAt) {
        Job queuedNext = job.followUp.get();
        Job queued = queuedNext == null || queuedNext.stopping() ? null : queuedNext;
        return new Freshness(FreshnessState.indexing, indexedAt, job.id, job.automatic, queued == null ? null : queued.id, List.of());
    }

    /** Adds why the published generation lags the configuration: changed settings or projects, or an unfinished pass. */
    private static void addDriftReasons(List<String> reasons, Drift drift, Job job) {
        if (!drift.changedSettings().isEmpty()) { reasons.add("settings changed since the last pass: " + String.join(", ", drift.changedSettings())); }
        if (drift.membershipChanged()) { reasons.add("the workspace project set changed"); }
        if (!drift.complete()) { reasons.add("the last pass stopped before it finished"); }
        // An older complete generation stays published when the latest pass fails or is cancelled.
        else if (job != null && job.state != State.DONE) {
            reasons.add("the latest pass, job " + job.id + ", did not finish"
                + jobCause(job));
        }
    }

    /** Adds, per folder source, the files that changed or could not be read during the last pass. */
    private static void addRetryReasons(List<String> reasons, Map<String, String> data) {
        for (Source source : List.of(Source.documentation, Source.tests)) {
            long retry = sourceCount(data, source, RETRY);
            if (retry > 0) {
                reasons.add(retry + (source == Source.documentation ? " documentation" : " test") + (retry == 1 ? " file" : " files")
                    + " changed or could not be read during the last pass; their previous chunks are kept");
            }
        }
    }

    /** Adds why the published vectors cannot serve the available provider: missing, foreign, in an old format or incomplete. */
    private void addVectorReasons(List<String> reasons, KeywordIndex.Manifest manifest, Map<String, String> data) {
        long withVectors = Long.parseLong(data.getOrDefault(VECTOR_COUNT, "0"));
        long rejected = Long.parseLong(data.getOrDefault(KeywordIndex.TOKENIZER_REJECTED, "0"));
        if (!data.containsKey(VECTOR_IDENTITY)) { reasons.add("vectors are not built yet"); }
        else if (!data.get(VECTOR_IDENTITY).startsWith(vectors.identity + ":")) {
            reasons.add("vectors belong to another model, revision or provider; searches use keywords until indexing rebuilds them");
        }
        else if (!HALF_16.equals(data.get(VECTOR_STORAGE))) { reasons.add("the vector storage format changed; indexing rebuilds the vectors"); }
        else if (withVectors + rejected < manifest.count()) {
            reasons.add("vectors are incomplete: " + withVectors + " of " + manifest.count() + " documents have one");
        }
    }

    /** A finished job's stop reason or error after a colon; empty when it has neither. */
    private static String jobCause(Job job) {
        if (job.stopReason != null) { return ": " + job.stopReason; }
        return job.error != null ? ": " + job.error : "";
    }
}
