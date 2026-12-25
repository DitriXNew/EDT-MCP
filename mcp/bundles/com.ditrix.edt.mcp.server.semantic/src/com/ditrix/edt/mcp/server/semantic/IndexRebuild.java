// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.ARMED_RETRIES;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CACHE_HITS;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CANARIES_2;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.COMPLETE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CONFIG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.DETAILS_PROBLEM;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.EMBEDDED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.FILE_PROBLEM;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.FILE_STAMP;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.GENERATION;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.HALF_16;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.INDEXED_AT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.LANG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.PROCESSED;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.REASON;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY_SET;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY_SETTLED_CANDIDATE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SCOPE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SETTINGS;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SKIPPED_3;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.STAMP;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.TOTAL;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_COUNT;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_IDENTITY;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_REASON;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_REASON_KIND;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.VECTOR_STORAGE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.failureReason;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.semantic.KeywordSearchService.Job;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/**
 * One index rebuild of a {@link KeywordSearchService} job: inventories the modules and folder files, indexes them with
 * their vectors into a checkpointed build, and publishes the generation. Runs on the service's indexing thread under the
 * job's project lock.
 */
final class IndexRebuild
{
    private static final String MODULES = "modules:";
    private static final String FOLDER_CHUNKER_VERSION = "folderChunkerVersion";
    private static final String FILE_DOCS = "fileDocs:";
    private static final String CANARY_TEXTS = "canaryTexts";
    private static final String SKIPPED_2 = "Skipped ";
    private static final String UNVERIFIED = "unverified";
    /** Names the code that made the stored methods; methods another version made are not carried over. */
    private static final String EXTRACTOR = "extractor";
    /** Marks a checkpoint of a full read: only such a checkpoint is continued while a reindex is owed. */
    private static final String FULL_READ = "fullRead";
    private static final int CHECKPOINT_MODULES = 256;
    private static final long CHECKPOINT_MS = 30_000;

    private final KeywordSearchService service;
    private final IndexConfiguration config;
    private final SemanticHost host;
    private final FolderCorpus.Walker folderWalker;
    private final FolderCorpus.Opener folderOpener;
    private final Path root;
    private final SemanticSettings startupSettings;
    private final LongSupplier clock;
    private final VectorSession vectors;
    private final String providerReason;
    private final VectorCache cache;
    private final Object ioLock;
    private final Map<String, String> queryProblems;

    IndexRebuild(KeywordSearchService service) {
        this.service = service;
        config = new IndexConfiguration(service);
        host = service.host;
        folderWalker = service.folderWalker;
        folderOpener = service.folderOpener;
        root = service.root;
        startupSettings = service.startupSettings;
        clock = service.clock;
        vectors = service.vectors;
        providerReason = service.providerReason;
        cache = service.cache;
        ioLock = service.ioLock;
        queryProblems = service.queryProblems;
    }

    /** Checks the vector provider; on failure records whether the provider was already known to be unavailable. */
    private void checkVectors(Job job) throws IOException {
        String unavailableBeforeCheck = vectors.provider.unavailableReason();
        try {
            checkVectorsRetryingFallback(job);
        }
        catch (IOException e) {
            // Do not classify a failure that occurred during the
            // check (e.g. HTTP 401 or a crashing sidecar) as a
            // previously unavailable provider, even if it opened
            // the breaker.
            job.vectorUnavailable = unavailableBeforeCheck != null
                && (e instanceof ModelStore.ModelUnavailable || unavailableBeforeCheck.equals(failureReason(e)));
            throw e;
        }
    }

    /** Checks the vector provider once more after it armed its fallback, unless the job is stopping. */
    private void checkVectorsRetryingFallback(Job job) throws IOException {
        try { vectors.check(); }
        catch (EmbeddingProvider.FallbackArmed first) {
            if (job.stopping()) { throw first; }
            vectors.check();
        }
    }

    void rebuild(Job job) throws IOException
    {
        job.appliedSettings = config.indexingSettings();
        var pass = new RebuildPass(job);
        if (!inventoryProjects(pass) || !scanFolderSources(pass)) { return; }
        recordFolderTotals(pass);
        if (job.stopping()) { return; }
        loadPublished(pass);
        VectorCache.Run cacheRun = beginVectorRun(pass);
        try (var run = cacheRun) {
            reusePublishedVectors(pass);
            resumeCheckpoint(pass);
            try (var priorText = openPriorText(pass);
                var resumedText = openResumedText(pass);
                var remote = openRemote(pass);
                var build = openBuild(pass)) {
                if (!indexAll(pass, priorText, resumedText, remote, build)) { return; }
            }
            job.closePrior();
            publishGeneration(pass);
        }
    }

    /** Chunks a documentation (Markdown) or tests (Gherkin) folder file. */
    private static List<TextDocument> chunkFolderFile(Source source, FolderCorpus.FileEntry file, FolderCorpus.Content content) {
        return source == Source.documentation
            ? FolderChunker.markdown(file.project(), file.folder().toString(), file.relative(), content.text())
            : FolderChunker.gherkin(file.project(), file.folder().toString(), file.relative(), content.text());
    }

    /** The state shared by the phases of {@link #rebuild(Job)}; each phase method runs one part of it in the original order. */
    private static final class RebuildPass {
        final Job job;
        final Map<String, SemanticHost.ProjectModules> projects = new LinkedHashMap<>();
        final Map<String, String> manifest = new LinkedHashMap<>();
        final Map<Source, FolderCorpus.Scan> folders = new LinkedHashMap<>();
        final List<IndexedDocument> pending = new ArrayList<>();
        final Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints = new LinkedHashMap<>();
        final Map<ModuleAddress, SemanticHost.ModuleFingerprint> recent = new LinkedHashMap<>();
        final FolderCorpus.Checks beforeRead = new FolderCorpus.Checks();
        final FolderCorpus.Checks afterRead = new FolderCorpus.Checks();
        final Map<String, FolderPrior> filePriors = new HashMap<>();
        int total;
        int folderTotal;
        int processed;
        int skipped;
        int folderProcessed;
        int lastProcessed;
        long lastCheckpoint;
        long moduleAdded;
        KeywordIndex published;
        KeywordIndex.Manifest previousManifest;
        boolean existing;
        KeywordIndex target;
        boolean checkRemoteCap;
        KeywordIndex.Manifest saved;
        boolean fullRead;
        boolean resume;
        Set<String> retryModules = Set.of();
        RemotePending remote;
        KeywordIndex.Build build;

        RebuildPass(Job job) { this.job = job; }
    }

    /** Enumerates each project's modules; false when the job stopped. */
    private boolean inventoryProjects(RebuildPass p) {
        for (String project : p.job.projectNames) {
            if (p.job.stopping()) { return false; }
            var modules = host.enumerateModules(project);
            p.projects.put(project, modules);
            p.manifest.put(LANG + project, modules.codeLanguage());
            p.manifest.put(MODULES + project, MethodExtractor.hash(modules.toString()));
            p.total += (int) modules.paths().stream().filter(path -> service.effectiveSettings().scope().includes(MethodExtractor.kind(path))).count();
        }
        return true;
    }

    /** Scans the documentation and tests folders; false when the job stopped. */
    private boolean scanFolderSources(RebuildPass p) throws IOException {
        for (Source source : List.of(Source.documentation, Source.tests)) {
            if (p.job.stopping()) { return false; }
            var scan = FolderCorpus.scan(host, p.job.projectNames, source, config.configuredFolders(source), p.job::stopping, folderWalker);
            if (p.job.stopping()) { return false; }
            p.folders.put(source, scan);
            p.manifest.put(source + CONFIG, config.folderConfig(source, p.job.projectNames));
            p.manifest.put(source + SETTINGS, config.folderSettings(source));
            p.manifest.put(source + STAMP, scan.stamp());
            p.manifest.put(source + ":searched", scan.searched().toString());
            p.manifest.put(source + ":missing", summarize(scan.missing()));
            p.manifest.put(source + ":missingCount", Integer.toString(scan.missing().size()));
            p.manifest.put(source + ":files", Integer.toString(scan.files().size()));
            p.manifest.put(source + ":otherKind", Integer.toString(scan.otherKind()));
            p.manifest.put(source + ":ignored", Integer.toString(scan.ignored()));
        }
        return true;
    }

    private void recordFolderTotals(RebuildPass p) {
        p.folderTotal = p.folders.values().stream().mapToInt(scan -> scan.files().size()).sum();
        p.manifest.put(FOLDER_CHUNKER_VERSION, FolderChunker.VERSION);
        p.manifest.put("base", p.job.base);
        p.manifest.put(SCOPE, service.effectiveSettings().scope().name());
        p.manifest.put(EXTRACTOR, MethodExtractor.identity(host));
        p.manifest.put(GENERATION, UUID.randomUUID().toString());
        p.manifest.put(TOTAL, Integer.toString(p.total));
    }

    /** Reads the published generation, sets the progress rate and picks the build target. */
    private void loadPublished(RebuildPass p) throws IOException {
        p.published = config.index(p.job.base);
        p.previousManifest = p.published.manifest();
        Map<String, Long> priorCounts = priorCounts(p);
        Map<String, Long> fileSizes = new HashMap<>();
        for (var scan : p.folders.values()) {
            for (var file : scan.files()) { fileSizes.put(FILE_DOCS + file.address(), file.size()); }
        }
        p.job.rate.set(new IndexRate(clock, (long) p.total + p.folderTotal, priorCounts.isEmpty() ? null : priorCounts, fileSizes));
        p.existing = p.previousManifest != null && (Boolean.parseBoolean(p.previousManifest.data().get(COMPLETE))
            || p.previousManifest.data().containsKey(DETAILS_PROBLEM));
        p.target = p.existing ? p.published.staging() : p.published;
    }

    /** Intersects prior counts with the current inventory. New paths have no prior count; their actual size becomes known at extraction. */
    private Map<String, Long> priorCounts(RebuildPass p) {
        Map<String, Long> priorCounts = new HashMap<>();
        if (p.previousManifest != null && Boolean.parseBoolean(p.previousManifest.data().get(COMPLETE))
            && !p.previousManifest.data().containsKey(DETAILS_PROBLEM)
            && service.effectiveSettings().scope().name().equals(p.previousManifest.data().get(SCOPE))) {
            var prior = p.previousManifest.data();
            rememberModuleCounts(p, prior, priorCounts);
            if (FolderChunker.VERSION.equals(prior.get(FOLDER_CHUNKER_VERSION))) {
                rememberFileCounts(p, prior, priorCounts);
            }
        }
        return priorCounts;
    }

    private void rememberModuleCounts(RebuildPass p, Map<String, String> prior, Map<String, Long> priorCounts) {
        for (var entry : p.projects.entrySet()) {
            for (String path : entry.getValue().paths()) {
                if (service.effectiveSettings().scope().includes(MethodExtractor.kind(path))) {
                    rememberCount(prior, priorCounts, KeywordIndex.DOCS + entry.getKey() + "/" + path);
                }
            }
        }
    }

    private static void rememberFileCounts(RebuildPass p, Map<String, String> prior, Map<String, Long> priorCounts) {
        for (var entry : p.folders.entrySet()) {
            String config = entry.getKey() + CONFIG;
            if (!p.manifest.get(config).equals(prior.get(config))) { continue; }
            for (var file : entry.getValue().files()) {
                rememberCount(prior, priorCounts, FILE_DOCS + file.address());
            }
        }
    }

    /** Begins the vector cache run, if any. The keyword checkpoint before explicit model preparation is also
     * intentionally built without an available vector provider. */
    private VectorCache.Run beginVectorRun(RebuildPass p) {
        VectorCache.Run cacheRun = null;
        p.job.vectorUnavailable = vectors == null || p.job.vectorError != null;
        if (vectors != null) {
            try {
                cacheRun = cache.beginRun();
                cache.register(root);
                if (p.job.vectorError == null) { recordVectorIdentity(p); }
            } catch (IOException e) {
                p.job.vectorError = failureReason(e);
                if (!p.job.vectorUnavailable) { p.job.failVector(e); }
            }
        } else { p.job.vectorError = providerReason; }
        return cacheRun;
    }

    private void recordVectorIdentity(RebuildPass p) throws IOException {
        checkVectors(p.job);
        p.manifest.put(VECTOR_IDENTITY, vectors.generationIdentity());
        p.manifest.put(VECTOR_STORAGE, HALF_16);
        p.manifest.put(CANARY_TEXTS, String.join("\n", VectorSession.CANARIES));
        p.manifest.put(CANARIES_2, vectors.canaryHeader());
        p.job.vectorRate.set(new IndexRate(clock, (long) p.total + p.folderTotal));
    }

    private void reusePublishedVectors(RebuildPass p) {
        if (p.existing && vectors != null && HALF_16.equals(p.previousManifest.data().get(VECTOR_STORAGE))
            && Long.parseLong(p.previousManifest.data().getOrDefault(VECTOR_COUNT, "0")) > 0) {
            var oldIdentity = p.previousManifest.data().get(VECTOR_IDENTITY);
            try {
                var header = cache.header(vectors.identity);
                if (!header.pending() && !header.canaries().isEmpty() &&
                    (vectors.identity + ":" + header.epoch()).equals(oldIdentity) &&
                    (!p.manifest.containsKey(VECTOR_IDENTITY) || oldIdentity.equals(p.manifest.get(VECTOR_IDENTITY)))) {
                    adoptPublishedVectorFields(p);
                    p.job.priorVectors = p.published.new PriorVectors();
                }
            } catch (IOException e) {
                p.job.progress("Cannot reuse published vectors: " + failureReason(e));
            }
        }
    }

    private static void adoptPublishedVectorFields(RebuildPass p) {
        for (String field : List.of(VECTOR_IDENTITY, VECTOR_STORAGE, CANARY_TEXTS, CANARIES_2)) {
            if (p.previousManifest.data().containsKey(field)) {
                p.manifest.putIfAbsent(field, p.previousManifest.data().get(field));
            }
        }
    }

    /** Decides whether the saved checkpoint resumes, and adopts it when it does. */
    private void resumeCheckpoint(RebuildPass p) throws IOException {
        p.checkRemoteCap = p.job.automatic && vectors != null && vectors.provider.remote() && p.job.vectorError == null;
        p.saved = p.target.manifest();
        p.fullRead = p.job.force || p.published.fullReadDue();
        if (p.fullRead) { p.manifest.put(FULL_READ, "true"); }
        p.resume = !p.job.force && !p.checkRemoteCap && resumable(p.saved, p.manifest, p.projects, p.fingerprints, p.existing);
        if (p.resume) { adoptSavedCheckpoint(p); }
        else { p.fingerprints.clear(); }
        p.lastCheckpoint = clock.getAsLong();
    }

    private static void adoptSavedCheckpoint(RebuildPass p) {
        var freshFolderData = new LinkedHashMap<>(p.manifest);
        p.manifest.putAll(p.saved.data());
        p.manifest.keySet().removeIf(k -> k.startsWith(LANG) || k.startsWith(MODULES));
        p.manifest.putAll(freshFolderData);
        p.manifest.remove(REASON);
        // Retry incomplete modules, preserving only fingerprint-verified modules.
        var verified = p.fingerprints.keySet().stream().map(a -> a.project() + "/" + a.path()).collect(java.util.stream.Collectors.toSet());
        p.retryModules = p.manifest.keySet().stream()
            .filter(k -> k.startsWith(KeywordIndex.FINGERPRINT) || k.startsWith(KeywordIndex.SKIPPED) || k.startsWith(KeywordIndex.DOCS))
            .map(k -> k.substring(k.indexOf(':') + 1))
            .filter(address -> !verified.contains(address))
            .collect(java.util.stream.Collectors.toSet());
        for (String address : p.retryModules) {
            p.manifest.remove(KeywordIndex.FINGERPRINT + address);
            p.manifest.remove(KeywordIndex.DOCS + address);
            p.manifest.remove(KeywordIndex.SKIPPED + address);
        }
        p.job.vectorCount.set(Long.parseLong(p.manifest.getOrDefault(VECTOR_COUNT, "0")));
        p.job.embedded.set(Long.parseLong(p.manifest.getOrDefault(EMBEDDED, "0")));
        p.job.cacheHits.set(Long.parseLong(p.manifest.getOrDefault(CACHE_HITS, "0")));
    }

    private static KeywordIndex.PriorText openPriorText(RebuildPass p) throws IOException {
        return p.folderTotal > 0 && p.previousManifest != null && !p.previousManifest.data().containsKey(DETAILS_PROBLEM)
            ? p.published.new PriorText() : null;
    }

    private static KeywordIndex.PriorText openResumedText(RebuildPass p) throws IOException {
        return p.folderTotal > 0 && p.resume && p.existing ? p.target.new PriorText() : null;
    }

    private RemotePending openRemote(RebuildPass p) throws IOException {
        return p.checkRemoteCap ? new RemotePending(root, p.job.base) : null;
    }

    private static KeywordIndex.Build openBuild(RebuildPass p) throws IOException {
        return p.target.new Build(p.resume);
    }

    /** Indexes modules and folder files into the open build; false when the pass must end without publishing. */
    private boolean indexAll(RebuildPass p, KeywordIndex.PriorText priorText, KeywordIndex.PriorText resumedText, RemotePending remote,
        KeywordIndex.Build build) throws IOException {
        p.remote = remote;
        p.build = build;
        prepareBuild(p);
        if (!indexModules(p) || !indexFolders(p, priorText, resumedText) || !drainRemote(p)) { return false; }
        // A stopped vector batch is not a resumable vector checkpoint.
        if (p.job.stopping() && vectors != null && p.job.vectorError == null && !p.pending.isEmpty()) { return false; }
        if (!flush(p.build, p.pending, p.manifest, p.job, p.processed + p.folderProcessed)) { return false; }
        p.skipped += markChanged(p.job.stopping() ? p.recent : p.fingerprints, p.fingerprints, p.build, p.manifest, p.job);
        if (!p.job.stopping() && !verifyIndexed(p)) { return false; }
        restoreSkippedModules(p);
        boolean complete = !p.job.stopping();
        if (complete && !p.existing) { complete = p.job.beginPublication(); }
        checkpoint(p.build, p.manifest, p.job, p.skipped, complete, !p.existing);
        return true;
    }

    private void prepareBuild(RebuildPass p) throws IOException {
        if (p.resume && !p.retryModules.isEmpty()) {
            p.build.deleteModules(p.retryModules);
            p.job.vectorCount.set(p.build.vectorCount());
        }
        // The method checkpoint is independent of folder enumeration/configuration.
        // Reconcile the folder portion against this walk before any resumed checkpoint.
        for (var entry : p.folders.entrySet()) { reconcileFolderSource(p, entry.getKey(), entry.getValue()); }
        if (reusesPublishedModules(p)) { restoreReusableModules(p); }
        p.job.vectorCount.set(p.build.vectorCount());
        p.manifest.put(VECTOR_COUNT, Long.toString(p.job.vectorCount.get()));
        if (!p.existing && !p.resume && p.previousManifest == null) {
            checkpoint(p.build, p.manifest, p.job, p.skipped, false, true);
        }
    }

    private void reconcileFolderSource(RebuildPass p, Source source, FolderCorpus.Scan scan) throws IOException {
        var current = scan.files().stream().map(FolderCorpus.FileEntry::address)
            .collect(java.util.stream.Collectors.toSet());
        if (p.resume) { retireFolderFiles(p, source, scan, current); }
        // Incomplete enumeration is not proof of deletion.
        String previousVersion = p.existing ? p.previousManifest.data().get(FOLDER_CHUNKER_VERSION) : null;
        boolean sameChunker = FolderChunker.VERSION.equals(previousVersion);
        if (p.existing && previousVersion != null && config.folderConfig(source, p.job.projectNames, previousVersion)
            .equals(p.previousManifest.data().get(source + CONFIG))) {
            restoreIncompleteFiles(p, source, scan, current, sameChunker);
        }
        long retainedFiles = fileAddresses(p.manifest, source).stream()
            .filter(address -> !current.contains(address)).count();
        p.manifest.put(source + ":retainedFiles", Long.toString(retainedFiles));
        p.manifest.put(source + ":files", Long.toString(current.size() + retainedFiles));
        recountFiles(p.manifest, source);
    }

    private static void retireFolderFiles(RebuildPass p, Source source, FolderCorpus.Scan scan, Set<String> current) throws IOException {
        var retired = new java.util.HashSet<String>();
        boolean sameConfig = java.util.Objects.equals(p.saved.data().get(source + CONFIG), p.manifest.get(source + CONFIG));
        for (String address : fileAddresses(p.manifest, source)) {
            if (!sameConfig || !current.contains(address) && !scan.incomplete(address, source)) {
                retired.add(address);
                forgetFile(p.manifest, address);
            }
        }
        p.build.deleteModules(retired);
    }

    private void restoreIncompleteFiles(RebuildPass p, Source source, FolderCorpus.Scan scan, Set<String> current, boolean sameChunker)
        throws IOException {
        var restore = new java.util.HashSet<String>();
        for (String address : fileAddresses(p.previousManifest.data(), source)) {
            if (scan.incomplete(address, source) && !current.contains(address)
                && !p.manifest.containsKey(FILE_DOCS + address)) {
                restore.add(address);
                restoreFileEntries(p, address, sameChunker);
            }
        }
        p.build.restoreModules(p.published, restore, sameChunker && java.util.Objects.equals(
            p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY)), service.effectiveSettings().scope(), p.pending);
    }

    private static void restoreFileEntries(RebuildPass p, String address, boolean sameChunker) {
        for (String key : List.of(KeywordIndex.FILE_HASH, FILE_DOCS, FILE_PROBLEM, FILE_STAMP)) {
            String value = p.previousManifest.data().get(key + address);
            // Older chunker output remains visible, but cannot become an unchanged-file cache hit.
            if (value != null && (sameChunker || !key.equals(KeywordIndex.FILE_HASH) && !key.equals(FILE_STAMP))) {
                p.manifest.put(key + address, value);
            }
        }
    }

    /** Whether stored methods still equal what a fresh read gives for a module whose saved files did not change. */
    private static boolean reusesPublishedModules(RebuildPass p) {
        return p.existing && !p.fullRead
            && java.util.Objects.equals(p.previousManifest.data().get(SCOPE), p.manifest.get(SCOPE))
            && java.util.Objects.equals(p.previousManifest.data().get(EXTRACTOR), p.manifest.get(EXTRACTOR))
            && !p.previousManifest.data().containsKey(DETAILS_PROBLEM)
            && java.util.Objects.equals(p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY));
    }

    /** Carries the unchanged modules over from the published generation; the pass parses the rest. */
    private void restoreReusableModules(RebuildPass p) throws IOException {
        var reusable = new LinkedHashMap<ModuleAddress, SemanticHost.ModuleFingerprint>();
        verifyReusableModules(p.previousManifest, p.manifest, p.projects, reusable, p.job::stopping);
        // Nothing is lost: the next pass finds the same modules in the published generation.
        if (p.job.stopping()) { return; }
        var addresses = reusable.keySet().stream().map(ModuleAddress::key).collect(java.util.stream.Collectors.toSet());
        var restored = p.build.restoreVerifiedModules(p.published, addresses, service.effectiveSettings().scope(),
            p.job.vectorError == null && vectors != null);
        reusable.forEach((address, fingerprint) -> {
            String key = address.key();
            if (!restored.contains(key)) { return; }
            p.fingerprints.put(address, fingerprint);
            p.manifest.put(KeywordIndex.FINGERPRINT + key, p.previousManifest.data().get(KeywordIndex.FINGERPRINT + key));
            p.manifest.put(KeywordIndex.DOCS + key, p.previousManifest.data().get(KeywordIndex.DOCS + key));
        });
    }

    private boolean indexModules(RebuildPass p) throws IOException {
        for (var entry : p.projects.entrySet()) {
            var project = entry.getKey();
            var modules = entry.getValue();
            // Stops before the next module once the job is stopping.
            for (var paths = modules.paths().iterator(); paths.hasNext() && !p.job.stopping();) {
                if (!indexModule(p, project, modules, paths.next())) { return false; }
            }
            if (p.job.stopping()) { break; }
        }
        return true;
    }

    /** Indexes one module, or counts it when the checkpoint already has it; false when a flush failed. */
    private boolean indexModule(RebuildPass p, String project, SemanticHost.ProjectModules modules, String path) throws IOException {
        if (!service.effectiveSettings().scope().includes(MethodExtractor.kind(path))) { return true; }
        String key = KeywordIndex.FINGERPRINT + project + "/" + path;
        if (p.manifest.containsKey(key)) {
            countIndexedModule(p, project, path);
            return true;
        }
        extractModule(p, project, modules, path, key);
        p.processed++;
        return moduleCheckpoint(p);
    }

    private static void countIndexedModule(RebuildPass p, String project, String path) {
        p.processed++;
        // Only parsed modules bring the next checkpoint closer.
        p.lastProcessed++;
        p.skipped += p.manifest.containsKey(KeywordIndex.SKIPPED + project + "/" + path) ? 1 : 0;
        String countKey = KeywordIndex.DOCS + project + "/" + path;
        p.job.rate.get().resume(countKey, Long.parseLong(p.manifest.getOrDefault(countKey, "0")));
        IndexRate currentVectorRate = p.job.vectorRate.get();
        if (currentVectorRate != null) { currentVectorRate.resume(1, 0); p.job.vectorModules++; }
    }

    private void extractModule(RebuildPass p, String project, SemanticHost.ProjectModules modules, String path, String key) {
        p.moduleAdded = 0;
        String problem;
        try {
            problem = extractMethods(p, project, modules, path, key);
        } catch (RuntimeException e) {
            problem = e.toString();
        }
        if (problem != null) { recordModuleProblem(p, project, path, key, problem); }
        p.manifest.putIfAbsent(key, UNVERIFIED);
        p.manifest.put(KeywordIndex.DOCS + project + "/" + path, Long.toString(p.moduleAdded));
        p.job.rate.get().moduleCompleted(KeywordIndex.DOCS + project + "/" + path, p.moduleAdded);
    }

    /** Extracts a module's methods into the pending batch; returns its coverage problem, or null. */
    private String extractMethods(RebuildPass p, String project, SemanticHost.ProjectModules modules, String path, String key) {
        var fingerprint = host.moduleFingerprint(project, path);
        if (fingerprint != null) {
            p.manifest.put(key, recorded(fingerprint));
        }
        var module = loadModuleForRebuild(project, path);
        if (fingerprint != null && module != null
            && (!fingerprint.sourceTextHash().equals(MethodExtractor.sourceHash(module))
                || !fingerprint.equals(host.moduleFingerprint(project, path)))) {
            module = null;
            p.manifest.remove(key);
        }
        if (module == null) { return "Saved module unavailable or changed during load"; }
        var incomplete = new ArrayList<String>();
        var methods = MethodExtractor.extract(project, path, modules.codeLanguage(), modules.oldCommentFormat(),
            module, host::sourceMethods, incomplete::add);
        if (fingerprint != null) {
            var address = new ModuleAddress(project, path);
            p.fingerprints.put(address, fingerprint);
            p.recent.put(address, fingerprint);
        }
        String problem = null;
        if (!incomplete.isEmpty()) { problem = String.join("; ", incomplete); }
        for (var method : methods) {
            if (service.effectiveSettings().scope().includes(method)) { p.pending.add(method); p.moduleAdded++; }
        }
        return problem;
    }

    private static void recordModuleProblem(RebuildPass p, String project, String path, String key, String problem) {
        p.skipped++;
        p.manifest.remove(key);
        String detail = p.moduleAdded > 0 ? "Partial extraction (" + p.moduleAdded + " methods indexed): " + problem : problem;
        p.manifest.put(KeywordIndex.SKIPPED + project + "/" + path, detail);
        p.job.progress((p.moduleAdded == 0 ? SKIPPED_2 : "Coverage warning for ") + project + "/" + path + ": " + detail);
    }

    private boolean moduleCheckpoint(RebuildPass p) throws IOException {
        // Publish a small initial sample for first-use latency, then amortize fsync.
        boolean due = (!p.existing && !p.resume && p.processed == 16) || p.processed - p.lastProcessed >= CHECKPOINT_MODULES
            || clock.getAsLong() - p.lastCheckpoint >= CHECKPOINT_MS;
        if (!p.job.stopping() && (due || p.pending.size() >= Math.max(256, vectorChunk()))) {
            if (p.remote != null) {
                spool(p.remote, p.pending, p.job);
            } else if (!flush(p.build, p.pending, p.manifest, p.job, p.processed)) { return false; }
            if (due && p.remote == null) { checkpointAt(p, p.processed); }
        }
        return true;
    }

    /** Writes an intermediate checkpoint and restarts the checkpoint interval at the given processed count. */
    private void checkpointAt(RebuildPass p, int processedMark) throws IOException {
        p.skipped += markChanged(p.recent, p.fingerprints, p.build, p.manifest, p.job);
        checkpoint(p.build, p.manifest, p.job, p.skipped, false, !p.existing);
        p.recent.clear();
        p.lastCheckpoint = clock.getAsLong();
        p.lastProcessed = processedMark;
    }

    private boolean indexFolders(RebuildPass p, KeywordIndex.PriorText priorText, KeywordIndex.PriorText resumedText) throws IOException {
        for (var entry : p.folders.entrySet()) {
            Source source = entry.getKey();
            FolderPrior publishedPrior = folderPrior(source, p.job.projectNames, p.previousManifest, priorText);
            FolderPrior checkpointPrior = checkpointPrior(p, source, priorText, resumedText);
            for (var file : entry.getValue().files()) {
                if (p.job.stopping()) { break; }
                if (!indexFolderFile(p, source, file, publishedPrior, checkpointPrior)) { return false; }
            }
            if (p.job.stopping()) { break; }
        }
        return true;
    }

    private FolderPrior checkpointPrior(RebuildPass p, Source source, KeywordIndex.PriorText priorText, KeywordIndex.PriorText resumedText) {
        var checkpointText = resumedText == null ? priorText : resumedText;
        return p.resume ? folderPrior(source, p.job.projectNames, p.saved, checkpointText) : null;
    }

    /** Indexes, restores or keeps one folder file; false when a flush failed. */
    private boolean indexFolderFile(RebuildPass p, Source source, FolderCorpus.FileEntry file, FolderPrior publishedPrior,
        FolderPrior checkpointPrior) throws IOException {
        String address = file.address();
        String hashKey = KeywordIndex.FILE_HASH + address;
        String countKey = FILE_DOCS + address;
        String problemKey = FILE_PROBLEM + address;
        String stampKey = FILE_STAMP + address;
        boolean inCheckpoint = p.resume && p.manifest.containsKey(countKey);
        FolderPrior prior = usablePrior(p, address, countKey, inCheckpoint ? checkpointPrior : publishedPrior);
        String oldProblem = prior == null ? "" : prior.data().getOrDefault(problemKey, "");
        boolean matchingStamp = prior != null && prior.sameChunker()
            && !p.job.changedFolderFiles.contains(file.file())
            && file.stamp().equals(prior.data().get(stampKey));
        List<TextDocument> chunks = null;
        if (p.job.automatic && matchingStamp && oldProblem.isEmpty()) {
            chunks = prior.chunks(file).orElse(null);
        }
        // A stamp hit needs actual stored chunks, not just a manifest entry.
        // Stable failures are retried only on their own stamp change or explicit start.
        var content = chunks != null ? new FolderCorpus.Content(prior.data().get(hashKey), "", "")
            : readOrKeepFailure(file, matchingStamp && p.job.automatic, oldProblem, p.beforeRead, p.afterRead);
        long count = content.problem().isEmpty()
            ? countReadFile(p, source, file, prior, content, chunks, inCheckpoint)
            : countFailedFile(p, file, prior, content, inCheckpoint);
        p.manifest.put(countKey, Long.toString(count));
        p.manifest.put(problemKey, content.problem());
        p.manifest.put(stampKey, file.stamp());
        p.folderProcessed++;
        p.job.rate.get().moduleCompleted(countKey, count);
        return folderCheckpoint(p);
    }

    /** The prior when it has this file's entry, remembered for the final recheck; otherwise null. */
    private static FolderPrior usablePrior(RebuildPass p, String address, String countKey, FolderPrior candidate) {
        if (candidate == null || !candidate.data().containsKey(countKey)) { return null; }
        p.filePriors.put(address, candidate);
        return candidate;
    }

    private long countFailedFile(RebuildPass p, FolderCorpus.FileEntry file, FolderPrior prior, FolderCorpus.Content content,
        boolean inCheckpoint) throws IOException {
        p.job.progress(SKIPPED_2 + file.file() + ": " + content.problem());
        long count;
        if (FolderCorpus.policyRejection(content.problem())) {
            if (inCheckpoint) { dropFolderFile(p, file.address()); }
            count = 0;
        } else if (inCheckpoint) { count = Long.parseLong(p.manifest.get(FILE_DOCS + file.address())); }
        else {
            var restored = restoreFolder(p.build, prior, file, p.manifest, p.pending);
            count = restored.chunks();
            p.job.vectorCount.addAndGet(restored.vectors());
        }
        // Problems must not become a clean stamp/hash hit.
        p.manifest.remove(KeywordIndex.FILE_HASH + file.address());
        return count;
    }

    private static long countReadFile(RebuildPass p, Source source, FolderCorpus.FileEntry file, FolderPrior prior, FolderCorpus.Content content,
        List<TextDocument> storedChunks, boolean inCheckpoint) throws IOException {
        String hashKey = KeywordIndex.FILE_HASH + file.address();
        List<TextDocument> chunks = storedChunks;
        if (chunks == null && prior != null && prior.sameChunker()
            && content.hash().equals(prior.data().get(hashKey))) {
            chunks = prior.chunks(file).orElse(null);
        }
        long count;
        if (chunks != null && inCheckpoint && content.hash().equals(p.manifest.get(hashKey))) {
            count = chunks.size();
        } else {
            if (inCheckpoint) { dropFolderFile(p, file.address()); }
            if (chunks == null) { chunks = chunkFolderFile(source, file, content); }
            count = chunks.size();
            p.pending.addAll(chunks);
        }
        p.manifest.put(hashKey, content.hash());
        return count;
    }

    private static void dropFolderFile(RebuildPass p, String address) throws IOException {
        p.build.deleteModules(Set.of(address));
        p.job.vectorCount.set(p.build.vectorCount());
    }

    private boolean folderCheckpoint(RebuildPass p) throws IOException {
        boolean due = p.processed + p.folderProcessed - p.lastProcessed >= CHECKPOINT_MODULES
            || clock.getAsLong() - p.lastCheckpoint >= CHECKPOINT_MS;
        if (due || p.pending.size() >= Math.max(256, vectorChunk())) {
            if (p.remote != null) { spool(p.remote, p.pending, p.job); }
            else if (!flush(p.build, p.pending, p.manifest, p.job, p.processed + p.folderProcessed)) { return false; }
            if (p.remote == null && due) { checkpointAt(p, p.processed + p.folderProcessed); }
        }
        return true;
    }

    /** Embeds the spooled remote batch; false when the pass must end. */
    private boolean drainRemote(RebuildPass p) throws IOException {
        if (p.remote == null || p.job.stopping()) { return true; }
        spool(p.remote, p.pending, p.job);
        if (remoteCapExceeded(p.remote, p.job)) { return false; }
        try (var reader = p.remote.reader()) {
            for (String line; (line = reader.readLine()) != null;) {
                if (p.job.stopping()) { return false; }
                p.pending.add(line.startsWith("M") ? p.remote.gson.fromJson(line.substring(1), MethodDocument.class) : p.remote.gson.fromJson(line.substring(1), TextDocument.class));
                if (p.pending.size() >= vectorChunk()
                    && !flush(p.build, p.pending, p.manifest, p.job, p.processed + p.folderProcessed)) { return false; }
            }
        }
        return true;
    }

    /** Rechecks folder files, flushes, and verifies the project and module sets did not change; false when the pass must end. */
    private boolean verifyIndexed(RebuildPass p) throws IOException {
        recheckFolders(p);
        p.job.vectorCount.set(p.build.vectorCount());
        if (p.remote != null) {
            countRemoteDirty(p.remote, p.pending, p.job);
            if (remoteCapExceeded(p.remote, p.job)) { return false; }
        }
        if (!flush(p.build, p.pending, p.manifest, p.job, p.processed + p.folderProcessed)) { return false; }
        // An undetermined set (a project still registering) keeps this pass but re-checks membership later.
        var live = service.liveProjects();
        if (live == null) { p.job.recheckMembership = true; }
        else if (!live.equals(p.job.projectNames)) {
            p.job.recheckMembership = true;
            throw new IOException("Workspace project set changed during indexing; retry");
        }
        for (var entry : p.projects.entrySet()) {
            if (!entry.getValue().equals(host.enumerateModules(entry.getKey()))) {
                throw new IOException("Module enumeration changed during indexing; retry");
            }
        }
        return true;
    }

    private void recheckFolders(RebuildPass p) throws IOException {
        var finalChecks = new FolderCorpus.Checks();
        for (var entry : p.folders.entrySet()) {
            for (var file : entry.getValue().files()) {
                if (p.job.stopping()) { break; }
                recheckFolderFile(file, finalChecks, p.build, p.manifest, p.filePriors, p.pending, p.job);
            }
            finishFolderRetry(p.job, entry.getKey(), entry.getValue(), p.previousManifest, p.manifest);
        }
    }

    private void restoreSkippedModules(RebuildPass p) throws IOException {
        if (!p.job.stopping() && p.existing && p.skipped > 0) {
            var addresses = p.manifest.keySet().stream().filter(k -> k.startsWith(KeywordIndex.SKIPPED))
                .map(k -> k.substring(8)).filter(a -> "0".equals(p.manifest.get(KeywordIndex.DOCS + a)))
                .collect(java.util.stream.Collectors.toSet());
            p.build.restoreModules(p.published, addresses, java.util.Objects.equals(
                p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY)), service.effectiveSettings().scope(), p.pending);
            p.job.vectorCount.set(p.build.vectorCount());
            p.manifest.put(VECTOR_COUNT, Long.toString(p.job.vectorCount.get()));
        }
    }

    /** Publishes the staged generation over the published one; a published full read settles the owed reindex. */
    private void publishGeneration(RebuildPass p) throws IOException {
        if (p.existing && !p.job.stopping()) {
            p.manifest.remove(FULL_READ);
            // ProjectLock serializes writers. Lucene commits atomically replace the reader snapshot.
            boolean committed = p.published.publish(p.target, p.manifest, () -> {
                p.job.progress("Publishing generation");
                service.fireChanged();
                return p.job.beginPublication();
            });
            if (!committed) { return; }
            synchronized (ioLock) {
                p.job.modified = true;
                queryProblems.remove(p.job.base);
            }
            p.target.clear();
        } else if (p.existing || !Boolean.parseBoolean(p.manifest.get(COMPLETE))) { return; }
        if (p.fullRead) { p.published.fullReadDone(); }
    }

    private boolean resumable(KeywordIndex.Manifest saved, Map<String, String> next,
        Map<String, SemanticHost.ProjectModules> projects, Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints, boolean staging) {
        if (saved == null || saved.data().containsKey(DETAILS_PROBLEM) || !staging && Boolean.parseBoolean(saved.data().get(COMPLETE))
            || !java.util.Objects.equals(saved.data().get(VECTOR_IDENTITY), next.get(VECTOR_IDENTITY))
            || next.containsKey(VECTOR_IDENTITY) && saved.data().containsKey(VECTOR_REASON)) { return false; }
        for (var entry : next.entrySet()) {
            if (!folderManifestKey(entry.getKey()) && !entry.getKey().startsWith(LANG) && !entry.getKey().startsWith(MODULES) && !Set.of(GENERATION, CANARIES_2, CANARY_TEXTS, TOTAL).contains(entry.getKey())
                && !entry.getValue().equals(saved.data().get(entry.getKey()))) { return false; }
        }

        if (saved.data().keySet().stream().filter(k -> k.startsWith(KeywordIndex.DOCS)).count()
            != Long.parseLong(saved.data().getOrDefault(PROCESSED, "0"))) { return false; }
        verifyReusableModules(saved, next, projects, fingerprints, () -> false);
        return true;
    }

    // Each project's inventory includes its dialect and comment format. A changed
    // inventory cannot reuse its old documents, but does not invalidate siblings.
    private void verifyReusableModules(KeywordIndex.Manifest saved, Map<String, String> next,
        Map<String, SemanticHost.ProjectModules> projects, Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints,
        java.util.function.BooleanSupplier stopping) {
        for (var project : projects.entrySet()) {
            if (!java.util.Objects.equals(saved.data().get(MODULES + project.getKey()), next.get(MODULES + project.getKey()))) { continue; }
            for (String path : project.getValue().paths()) {
                if (stopping.getAsBoolean()) { return; }
                // A module the resumed checkpoint already holds is verified.
                if (next.containsKey(KeywordIndex.FINGERPRINT + project.getKey() + "/" + path)) { continue; }
                verifyReusableModule(saved, project.getKey(), path, fingerprints);
            }
        }
    }

    /** Keeps a module's current fingerprint when it still matches the verified one the saved index recorded. */
    private void verifyReusableModule(KeywordIndex.Manifest saved, String project, String path,
        Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints) {
        String address = project + "/" + path;
        if (!saved.data().containsKey(KeywordIndex.DOCS + address)) { return; }
        String value = saved.data().get(KeywordIndex.FINGERPRINT + address);
        boolean skipped = saved.data().containsKey(KeywordIndex.SKIPPED + project + "/" + path);
        if (value == null && !skipped) { return; }
        if (skipped || UNVERIFIED.equals(value)) { return; }
        SemanticHost.ModuleFingerprint current;
        try { current = host.moduleFingerprint(project, path); }
        catch (RuntimeException e) { current = null; }
        if (current != null && value.equals(recorded(current))) {
            fingerprints.put(new ModuleAddress(project, path), current);
        }
    }

    /** A fingerprint as the manifest stores it; the text hash tells a changed file encoding from the same bytes. */
    private static String recorded(SemanticHost.ModuleFingerprint fingerprint) {
        return fingerprint.sourceBytesHash() + ":" + fingerprint.sourceTextHash() + ":" + fingerprint.metadataHash();
    }

    private record FolderPrior(Map<String, String> data, KeywordIndex.PriorText text, boolean sameChunker) {
        /** The file's stored chunks when its manifest entry and their count still match; empty when they cannot be reused. */
        Optional<List<TextDocument>> chunks(FolderCorpus.FileEntry file) throws IOException {
            if (!data.containsKey(KeywordIndex.FILE_HASH + file.address())) { return Optional.empty(); }
            return text.chunks(file).filter(stored -> stored.size() == Long.parseLong(data.get(FILE_DOCS + file.address())));
        }
    }

    private FolderPrior folderPrior(Source source, List<String> projectNames, KeywordIndex.Manifest saved,
        KeywordIndex.PriorText text) {
        if (saved == null || text == null) { return null; }
        String version = saved.data().get(FOLDER_CHUNKER_VERSION);
        if (version == null || !config.folderConfig(source, projectNames, version).equals(saved.data().get(source + CONFIG))) { return null; }
        return new FolderPrior(saved.data(), text, FolderChunker.VERSION.equals(version));
    }

    /** Reads a folder file, or keeps its stable (not transient) failure when an automatic run sees the same stamp. */
    private FolderCorpus.Content readOrKeepFailure(FolderCorpus.FileEntry file, boolean unchangedAutomatic, String oldProblem,
        FolderCorpus.Checks beforeRead, FolderCorpus.Checks afterRead) throws IOException {
        if (unchangedAutomatic && !oldProblem.isEmpty() && !FolderCorpus.transientProblem(oldProblem)) {
            return new FolderCorpus.Content("", "", oldProblem);
        }
        return FolderCorpus.read(file, beforeRead, afterRead, folderOpener);
    }

    private KeywordIndex.PriorText.Restored restoreFolder(KeywordIndex.Build build, FolderPrior prior, FolderCorpus.FileEntry file,
        Map<String, String> manifest, List<IndexedDocument> pending) throws IOException {
        return prior == null ? new KeywordIndex.PriorText.Restored(0, 0) : prior.text().restore(build, file, prior.sameChunker() && java.util.Objects.equals(
            prior.data().get(VECTOR_IDENTITY), manifest.get(VECTOR_IDENTITY)), pending);
    }

    /** Rechecks a folder file that was read without a problem; one that changed since is restored from its prior and recorded. */
    private void recheckFolderFile(FolderCorpus.FileEntry file, FolderCorpus.Checks finalChecks, KeywordIndex.Build build,
        Map<String, String> manifest, Map<String, FolderPrior> filePriors, List<IndexedDocument> pending, Job job) throws IOException {
        String address = file.address();
        if (!manifest.getOrDefault(FILE_PROBLEM + address, "").isEmpty()) { return; }
        String problem = finalChecks.recheck(file);
        if (!problem.isEmpty()) {
            build.deleteModules(Set.of(address));
            long count = restoreFolder(build, filePriors.get(address), file, manifest, pending).chunks();
            manifest.put(FILE_PROBLEM + address, problem);
            manifest.put(FILE_DOCS + address, Long.toString(count));
            manifest.remove(KeywordIndex.FILE_HASH + address);
            job.progress(SKIPPED_2 + file.file() + ": " + problem);
        }
    }

    private void finishFolderRetry(Job job, Source source, FolderCorpus.Scan scan, KeywordIndex.Manifest previous,
        Map<String, String> manifest) throws IOException {
        var retry = scan.files().stream().map(FolderCorpus.FileEntry::address)
            .filter(a -> FolderCorpus.transientProblem(manifest.getOrDefault(FILE_PROBLEM + a, "")))
            .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        String signature = retry.isEmpty() ? "" : SemanticHash.text(retry.toString());
        boolean exhausted = job.automatic && !retry.isEmpty() && previous != null
            && signature.equals(previous.data().get(source + RETRY_SET));
        manifest.put(source + RETRY_SET, signature);
        manifest.put(source + ":retryExhausted", Boolean.toString(exhausted));
        manifest.put(source + RETRY_SETTLED_CANDIDATE, "false");
        if (exhausted && !job.stopping()) {
            // A repeated mid-run change must not force another full job solely by
            // invalidating the starting stamp. Observe the final walk, but only
            // adopt its stamp if nothing outside this changed-file set moved.
            var end = FolderCorpus.scan(host, job.projectNames, source, config.configuredFolders(source), job::stopping, folderWalker);
            var endAddresses = end.files().stream().map(FolderCorpus.FileEntry::address)
                .collect(java.util.stream.Collectors.toSet());
            // Do not hide a confirmed deletion behind the exhausted retry set.
            // Keep the starting stamp so the next rate-limited walk drops its chunks.
            boolean vanished = retry.stream().anyMatch(a -> !endAddresses.contains(a) && !end.incomplete(a, source));
            if (!job.stopping() && !vanished && scan.stampIgnoring(retry).equals(end.stampIgnoring(retry))) {
                manifest.put(source + STAMP, end.stamp());
                // fileStamp records the attempted stamp, not the end observation.
                // If the latter still matches on a later walk, the file may
                // finally have settled. Persist this signal with the baseline.
                boolean candidate = end.files().stream().anyMatch(file -> retry.contains(file.address())
                    && !file.stamp().equals(manifest.get(FILE_STAMP + file.address())));
                manifest.put(source + RETRY_SETTLED_CANDIDATE, Boolean.toString(candidate));
            }
        }
    }

    private static String summarize(List<String> items) {
        int limit = Math.min(10, items.size());
        return items.subList(0, limit) + (items.size() > limit ? " and " + (items.size() - limit) + " more" : "");
    }

    private static boolean folderManifestKey(String key) {
        return key.equals(FOLDER_CHUNKER_VERSION) || key.startsWith("documentation:") || key.startsWith("tests:");
    }
    private static Set<String> fileAddresses(Map<String, String> manifest, Source source) {
        return manifest.keySet().stream().filter(k -> k.startsWith(FILE_DOCS + source + ":"))
            .map(k -> k.substring(FILE_DOCS.length())).collect(java.util.stream.Collectors.toSet());
    }
    private static void forgetFile(Map<String, String> manifest, String address) {
        for (String key : List.of(KeywordIndex.FILE_HASH, FILE_DOCS, FILE_PROBLEM, FILE_STAMP)) { manifest.remove(key + address); }
    }
    private static void recountFiles(Map<String, String> manifest, Source source) {
        long indexed = 0, oversized = 0, decode = 0, retry = 0, stable = 0;
        var problems = new ArrayList<String>();
        var addresses = fileAddresses(manifest, source);
        for (String address : addresses.stream().sorted().toList()) {
            indexed += Long.parseLong(manifest.get(FILE_DOCS + address));
            String problem = manifest.getOrDefault(FILE_PROBLEM + address, "");
            if (!problem.isEmpty()) {
                problems.add(address + " (" + problem + ")");
                if ("oversize".equals(problem)) { oversized++; }
                else if ("decode failure".equals(problem)) { decode++; }
                else if (FolderCorpus.transientProblem(problem)) { retry++; }
                else { stable++; }
            }
        }
        manifest.put(source + ":indexed", Long.toString(indexed));
        manifest.put(source + ":processed", Integer.toString(addresses.size()));
        manifest.put(source + ":oversize", Long.toString(oversized));
        manifest.put(source + ":decode", Long.toString(decode));
        manifest.put(source + ":retry", Long.toString(retry));
        manifest.put(source + ":stableProblems", Long.toString(stable));
        manifest.put(source + ":problems", summarize(problems));
    }

    private record ModuleAddress(String project, String path) {
        /** The address as manifest keys and stored documents name it. */
        String key() { return project + "/" + path; }
    }

    private Module loadModuleForRebuild(String project, String path) {
        try {
            return host.loadModule(project, path);
        } catch (AssertionError failure) {
            // EDT can assert while resolving a module's BSL context. ForkJoinTask may copy
            // the assertion without its message. Keep the original diagnostic in the skip report.
            var detail = failure.getCause() instanceof AssertionError cause ? cause : failure;
            throw new IllegalStateException("EDT module load failed: " + failureReason(detail), failure);
        }
    }

    private int markChanged(Map<ModuleAddress, SemanticHost.ModuleFingerprint> checking,
        Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints, KeywordIndex.Build build,
        Map<String, String> manifest, Job job) throws IOException {
        Set<String> changed = new java.util.HashSet<>();
        int newlySkipped = 0;
        for (var e : List.copyOf(checking.entrySet())) {
            SemanticHost.ModuleFingerprint current;
            try { current = host.moduleFingerprint(e.getKey().project(), e.getKey().path()); }
            catch (RuntimeException failure) { current = null; }
            if (!e.getValue().equals(current)) {
                String address = e.getKey().project() + "/" + e.getKey().path();
                changed.add(address);
                manifest.put(KeywordIndex.FINGERPRINT + address, UNVERIFIED);
                manifest.put(KeywordIndex.DOCS + address, "0");
                if (manifest.put(KeywordIndex.SKIPPED + address, "Saved module changed during indexing; retry on next refresh") == null) {
                    newlySkipped++;
                }
                fingerprints.remove(e.getKey());
                job.progress("Module remains dirty: " + address);
            }
        }
        if (!changed.isEmpty()) {
            build.deleteModules(changed);
            service.changed(Set.of(job.base));
            job.vectorCount.set(build.vectorCount());
            manifest.put(VECTOR_COUNT, Long.toString(job.vectorCount.get()));
        }
        return newlySkipped;
    }

    // Automatic remote refresh first counts actual shared-cache misses. Spill headers
    // locally rather than keeping an entire configuration in memory or sending before consent.
    private static final class RemotePending implements AutoCloseable {
        final Path file;
        final java.io.BufferedWriter writer;
        final com.google.gson.Gson gson = new com.google.gson.Gson();
        long dirty, chars;
        RemotePending(Path root, String project) throws IOException {
            java.nio.file.Files.createDirectories(root);
            String prefix = "remote-pending-" + MethodExtractor.hash(project) + "-";
            // The project writer lock excludes any other run using this spool prefix.
            try (var files = java.nio.file.Files.list(root)) {
                for (Path old : files.filter(p -> p.getFileName().toString().matches(prefix + "\\d+\\.tmp")).toList()) {
                    java.nio.file.Files.deleteIfExists(old);
                }
            }
            file = java.nio.file.Files.createTempFile(root, prefix, ".tmp");
            try { writer = java.nio.file.Files.newBufferedWriter(file); }
            catch (IOException e) { java.nio.file.Files.deleteIfExists(file); throw e; }
        }
        java.io.BufferedReader reader() throws IOException {
            writer.close();
            return java.nio.file.Files.newBufferedReader(file);
        }
        @Override public void close() throws IOException {
            try { writer.close(); } finally { java.nio.file.Files.deleteIfExists(file); }
        }
    }
    private boolean remoteCapExceeded(RemotePending remote, Job job) {
        if (job.vectorError != null || remote.dirty <= startupSettings.remoteDirtyCap()) { return false; }
        synchronized (service) { service.paused.add(job.base); }
        job.stop("Remote embedding paused: " + remote.dirty + " dirty documents (approximately "
            + Math.round(remote.chars / 3.0) + " tokens); confirm with semantic_index action=start");
        return true;
    }

    private void countRemoteDirty(RemotePending remote, List<IndexedDocument> pending, Job job) {
        for (int start = 0; start < pending.size() && job.vectorError == null; start += startupSettings.embeddingBatchSize()) {
            var batch = pending.subList(start, Math.min(start + startupSettings.embeddingBatchSize(), pending.size()));
            try {
                var texts = batch.stream().filter(method -> job.matchingPrior(method) == null)
                    .map(IndexedDocument::embedText).toList();
                var cached = vectors.cached(texts);
                for (int i = 0; i < texts.size(); i++) {
                    if (!cached.get(i)) { remote.dirty++; remote.chars += texts.get(i).length(); }
                }
            } catch (IOException failure) { job.failVector(failure); }
        }
    }

    private void spool(RemotePending remote, List<IndexedDocument> pending, Job job) throws IOException {
        countRemoteDirty(remote, pending, job);
        for (var method : pending) {
            remote.writer.write((method instanceof MethodDocument ? "M" : "T") + remote.gson.toJson(method));
            remote.writer.newLine();
        }
        pending.clear();
    }

    /** Embeds the texts, retrying as the provider allows; null when the job stopped after a failure. */
    private VectorSession.Batch embedWithRetries(List<String> texts, Map<String, String> manifest, Job job) throws IOException {
        VectorSession.Batch result = null;
        for (int retries = 0; result == null; retries++) {
            try { result = vectors.documents(texts); }
            catch (IOException failure) {
                if (job.stopping()) { return null; }
                if (failure instanceof OpenAiEmbeddingProvider.RateLimited) { throw failure; }
                // Any failure is retried once; each further armed fallback (a halved GPU batch, then CPU) again.
                if (retries > 0 && !(failure instanceof EmbeddingProvider.FallbackArmed && retries < ARMED_RETRIES)) {
                    throw failure;
                }
                // Do not immediately recheck a canary mismatch. Only the next scheduled check confirms it.
                requireCurrentEpochOrRethrow(manifest, failure);
            }
        }
        return result;
    }

    /** Throws the given failure when the vector cache no longer matches the manifest's generation. */
    private void requireCurrentEpochOrRethrow(Map<String, String> manifest, IOException failure) throws IOException {
        try { vectors.requireCurrentEpoch(manifest.get(VECTOR_IDENTITY)); }
        catch (IOException invalid) { throw failure; }
    }

    // A provider that embeds several batches concurrently receives them in one call.
    private int vectorChunk() { return startupSettings.embeddingBatchSize() * (vectors == null ? 1 : vectors.provider.bulkFanOut()); }

    private boolean flush(KeywordIndex.Build build, List<IndexedDocument> pending, Map<String, String> manifest, Job job, int processed)
        throws IOException
    {
        int chunk = vectorChunk();
        for (int start = 0; start < pending.size(); start += chunk) {
            if (job.stopping() && vectors != null && job.vectorError == null) { return false; }
            var batch = pending.subList(start, Math.min(start + chunk, pending.size()));
            if (!flushBatch(build, batch, manifest, job)) { return false; }
        }
        IndexRate currentVectorRate = job.vectorRate.get();
        if (currentVectorRate != null && job.vectorError == null) {
            currentVectorRate.modulesCompleted((long) processed - job.vectorModules, 0);
            job.vectorModules = processed;
        }
        pending.clear();
        manifest.put(VECTOR_COUNT, Long.toString(job.vectorCount.get()));
        manifest.put(CACHE_HITS, Long.toString(job.cacheHits.get()));
        manifest.put(EMBEDDED, Long.toString(job.embedded.get()));
        recordVectorReason(manifest, job);
        return true;
    }

    /** Adds one batch with its vectors, reused from the prior generation or embedded now; false when the job stopped. */
    private boolean flushBatch(KeywordIndex.Build build, List<IndexedDocument> batch, Map<String, String> manifest, Job job)
        throws IOException
    {
        VectorSession.Batch result = null;
        var reused = new ArrayList<KeywordIndex.PriorVector>();
        var missing = new ArrayList<IndexedDocument>();
        for (var method : batch) {
            var old = job.matchingPrior(method);
            if (old != null) {
                reused.add(old);
                job.cacheHits.incrementAndGet();
                job.vectorCount.incrementAndGet();
            } else {
                reused.add(null);
                missing.add(method);
            }
        }
        if (job.vectorError == null && !missing.isEmpty()) {
            if (job.stopping()) { return false; }
            var embedding = embedMissing(missing, manifest, job);
            if (embedding.stopped()) { return false; }
            result = embedding.batch();
        }
        addBatch(build, batch, reused, result, manifest, job);
        return true;
    }

    /** The batch embedded for the documents without a reusable vector: none after a failure, or stopped when the job stopped. */
    private record Embedding(boolean stopped, VectorSession.Batch batch) { }

    /** Embeds the documents without a reusable vector; a failure stops vector indexing for this job. */
    private Embedding embedMissing(List<IndexedDocument> missing, Map<String, String> manifest, Job job) {
        try {
            var texts = missing.stream().map(IndexedDocument::embedText).toList();
            var result = embedWithRetries(texts, manifest, job);
            if (result == null) { return new Embedding(true, null); }
            job.cacheHits.addAndGet(result.hits());
            job.embedded.addAndGet(result.embedded());
            job.vectorCount.addAndGet(result.vectors().stream().filter(java.util.Objects::nonNull).count());
            IndexRate currentVectorRate = job.vectorRate.get();
            if (currentVectorRate != null) { currentVectorRate.modulesCompleted(0, result.embedded()); }
            return new Embedding(false, result);
        } catch (IOException e) {
            if (job.stopping()) { return new Embedding(true, null); }
            job.failVector(e);
            job.progress("Vector indexing stopped: " + job.vectorError);
            return new Embedding(false, null);
        }
    }

    /** Adds a batch's documents with their reused or embedded vectors; counts and reports the ones the tokenizer rejected. */
    private void addBatch(KeywordIndex.Build build, List<IndexedDocument> batch, List<KeywordIndex.PriorVector> reused,
        VectorSession.Batch result, Map<String, String> manifest, Job job) throws IOException
    {
        int embeddedIndex = 0;
        for (int i = 0; i < batch.size(); i++) {
            var method = batch.get(i);
            var old = reused.get(i);
            float[] vector = old != null ? old.vector() : embeddedVector(result, embeddedIndex);
            String key = old != null ? old.cacheKey() : embeddedKey(result, embeddedIndex);
            boolean rejected = old == null && result != null && vector == null;
            if (old == null) { embeddedIndex++; }
            if (rejected) { noteRejected(method, job); }
            build.add(method, vector, key, manifest.getOrDefault(KeywordIndex.FINGERPRINT + method.address(), ""), rejected);
        }
    }

    /** Counts a document the tokenizer rejected; the first five are logged and reported on the job. */
    private static void noteRejected(IndexedDocument method, Job job) {
        job.tokenizerRejected.incrementAndGet();
        if (job.loggedTokenizerRejections++ < 5) {
            String warning = "Tokenizer rejected document " + method.key();
            org.eclipse.core.runtime.Platform.getLog(org.osgi.framework.FrameworkUtil.getBundle(KeywordSearchService.class)).info(warning);
            job.progress(warning);
        }
    }

    /** The vector embedded at index in a batch, or null when the batch was not embedded. */
    private static float[] embeddedVector(VectorSession.Batch result, int index) {
        return result == null ? null : result.vectors().get(index);
    }

    /** The cache key of the vector embedded at index in a batch, or null when the batch was not embedded. */
    private static String embeddedKey(VectorSession.Batch result, int index) {
        return result == null ? null : result.keys().get(index);
    }

    private static void recordVectorReason(Map<String, String> manifest, Job job) {
        if (job.vectorError != null) {
            manifest.put(VECTOR_REASON, job.vectorError);
            if (job.vectorUnavailable) { manifest.put(VECTOR_REASON_KIND, "unavailable"); }
            // A stop surfaces as an IOException too; failVector kept it out of vectorFailure.
            else if (job.vectorFailure == null && job.vectorStopped) { manifest.put(VECTOR_REASON_KIND, "stopped"); }
            else { manifest.remove(VECTOR_REASON_KIND); }
        }
    }

    private void checkpoint(KeywordIndex.Build build, Map<String, String> manifest, Job job,
        int skipped, boolean complete, boolean published) throws IOException
    {
        if (vectors != null && job.vectorError == null && manifest.containsKey(VECTOR_IDENTITY)) {
            try { vectors.requireCurrentEpoch(manifest.get(VECTOR_IDENTITY)); }
            catch (IOException e) { job.failVector(e); }
        }
        recordVectorReason(manifest, job);
        job.tokenizerRejected.set(build.tokenizerRejectedCount());
        manifest.put(KeywordIndex.TOKENIZER_REJECTED, Long.toString(job.tokenizerRejected.get()));
        // Modules carried over count at once, so a stopped pass resumes from everything this checkpoint holds.
        long processed = manifest.keySet().stream().filter(k -> k.startsWith(KeywordIndex.DOCS)).count();
        manifest.put(PROCESSED, Long.toString(processed));
        manifest.put(SKIPPED_3, Integer.toString(skipped));
        manifest.put(COMPLETE, Boolean.toString(complete));
        if (complete) {
            // A staged one keeps the mark: a pass stopped at publication publishes it without reading again.
            if (published) { manifest.remove(FULL_READ); }
            manifest.put(INDEXED_AT, Long.toString(System.currentTimeMillis()));
        }
        manifest.put(REASON, checkpointReason(job, skipped));
        for (Source source : List.of(Source.documentation, Source.tests)) { recountFiles(manifest, source); }
        build.checkpoint(manifest);
        if (published) {
            job.modified = true;
            queryProblems.remove(job.base);
        }
        job.progress("Checkpoint: " + processed + "/" + manifest.get(TOTAL) + " modules; " + job.phaseMessage());
    }

    /** Why a checkpoint is partial: the job's stop reason, unavailable modules, or empty. */
    private static String checkpointReason(Job job, int skipped) {
        if (job.stopping()) { return job.stopReason; }
        return skipped > 0 ? "Some modules were unavailable or partially extracted" : "";
    }

    private static void rememberCount(Map<String, String> prior, Map<String, Long> counts, String key) {
        String count = prior.get(key);
        if (count != null) { counts.put(key, Long.parseLong(count)); }
    }
}
