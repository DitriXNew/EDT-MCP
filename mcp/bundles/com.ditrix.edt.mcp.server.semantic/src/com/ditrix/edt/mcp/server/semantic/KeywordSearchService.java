// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

final class KeywordSearchService implements SemanticSearchService, SemanticJobSource, AutoCloseable
{
    private static final String SIDECAR_MODEL_PREPARATION_PENDING = "Sidecar/model preparation pending";
    private static final String LANG = "lang:";
    private static final String MODULES = "modules:";
    private static final String CONFIG = ":config";
    private static final String SETTINGS = ":settings";
    private static final String STAMP = ":stamp";
    private static final String FOLDER_CHUNKER_VERSION = "folderChunkerVersion";
    private static final String SCOPE = "scope";
    private static final String GENERATION = "generation";
    private static final String TOTAL = "total";
    private static final String COMPLETE = "complete";
    private static final String DETAILS_PROBLEM = "detailsProblem";
    private static final String FILE_DOCS = "fileDocs:";
    private static final String VECTOR_IDENTITY = "vectorIdentity";
    private static final String VECTOR_STORAGE = "vectorStorage";
    private static final String HALF_16 = "half16";
    private static final String CANARY_TEXTS = "canaryTexts";
    private static final String CANARIES_2 = "canaries";
    private static final String VECTOR_COUNT = "vectorCount";
    private static final String REASON = "reason";
    private static final String EMBEDDED = "embedded";
    private static final String CACHE_HITS = "cacheHits";
    private static final String FILE_PROBLEM = "fileProblem:";
    private static final String FILE_STAMP = "fileStamp:";
    private static final String SKIPPED_2 = "Skipped ";
    private static final String UNVERIFIED = "unverified";
    private static final String VECTOR_REASON = "vectorReason";
    private static final String PROCESSED = "processed";
    private static final String RETRY_SET = ":retrySet";
    private static final String RETRY_SETTLED_CANDIDATE = ":retrySettledCandidate";
    private static final String VECTOR_REASON_KIND = "vectorReasonKind";
    private static final String SKIPPED_3 = "skipped";
    private static final String INDEXED_AT = "indexedAt";
    private static final String INDEXED = "indexed";
    private static final String FILES = "files";
    private static final String RETRY = "retry";
    private static final String QUERY_SCRIPT = "; query script ";
    private static final String CODE_SCRIPT = ", code script ";
    private static final String KEYWORD_ONLY_BM_25 = "Keyword-only (BM25): ";

    private static final int CHECKPOINT_MODULES = 256;
    private static final long CHECKPOINT_MS = 30_000;
    // Halving the largest GPU batch (32) to 1 arms five fallbacks, CPU one more; the first retry is any failure's.
    static final int ARMED_RETRIES = 7;
    private static final long FOLDER_REFRESH_INTERVAL_MS = TimeUnit.MINUTES.toMillis(30);
    private static final String UNREADABLE = "Cannot read semantic index; run semantic_index action=clearIndex, then start";
    private final SemanticHost host;
    private final FolderCorpus.Walker folderWalker;
    private final FolderCorpus.Opener folderOpener;
    private final Path root;
    static final String WORKSPACE = ":workspace:";
    private final SemanticSettings startupSettings;
    private final AtomicReference<java.util.function.Supplier<SemanticSettings>> currentSettings = new AtomicReference<>();
    private final ThreadLocal<SemanticSettings> settingsSnapshot = new ThreadLocal<>();
    void currentSettings(java.util.function.Supplier<SemanticSettings> supplier) { currentSettings.set(supplier); }
    /** True when {@code next} binds other startup values than this running service did. */
    boolean needsRestart(SemanticSettings next) { return !startupSettings.startupBound().equals(next.startupBound()); }
    private SemanticSettings effectiveSettings() {
        var run = settingsSnapshot.get();
        return run != null ? run : readCurrentSettings();
    }
    private SemanticSettings readCurrentSettings() {
        var supplier = currentSettings.get();
        return supplier == null ? startupSettings : supplier.get();
    }
    private <T> T withCurrentSettings(java.util.function.Supplier<T> read) {
        var previous = settingsSnapshot.get();
        settingsSnapshot.set(readCurrentSettings());
        try { return read.get(); }
        finally {
            if (previous == null) { settingsSnapshot.remove(); }
            else { settingsSnapshot.set(previous); }
        }
    }
    private final LongSupplier clock;
    private final VectorSession vectors;
    private final String providerReason;
    private final VectorCache cache;
    private final PhaseProgress unavailable;
    private final java.util.concurrent.CopyOnWriteArrayList<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    AutoCloseable listen(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }
    void fireChanged() {
        for (var listener : listeners) {
            try { listener.run(); }
            catch (RuntimeException e) { listeners.remove(listener); }
        }
    }
    void stop() {
        synchronized (this) {
            paused.add(WORKSPACE);
            var job = active.get(WORKSPACE);
            if (job != null) {
                job.stop("Stopped by user");
                Job queuedNext = job.followUp.get();
                if (queuedNext != null) { queuedNext.stop("Stopped by user"); }
            }
        }
        fireChanged();
    }
    private final Map<String, String> queryProblems = new java.util.concurrent.ConcurrentHashMap<>();
    @Override public CacheStatus cacheStatus() throws IOException { return new CacheStatus(cache.size(), cache.registeredWorkspaces()); }
    @Override public int pruneCache(java.time.Duration grace) throws IOException { return cache.prune(grace); }
    @Override public int clearCache() throws IOException { return cache.clear(); }
    @Override public void exportCache(Path file) throws IOException {
        if (vectors == null) { throw new IOException(providerReason); }
        vectors.check(); cache.exportTo(vectors.identity, file);
    }
    @Override public CacheImport importCache(Path file) throws IOException {
        if (vectors == null) { throw new IOException(providerReason); }
        vectors.check();
        var result = cache.importFrom(vectors.identity, file, vectors.provider.descriptor().truncateDim());
        return new CacheImport(result.imported(), result.skipped());
    }
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "EDT semantic indexing");
        thread.setDaemon(true);
        return thread;
    });
    private final Object ioLock = new Object();
    private final Map<String, Job> active = new HashMap<>();
    private final Map<String, Long> lastFolderRefresh = new HashMap<>();
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final SemanticHost.Registration jobSource;
    private final SemanticHost.Registration preDrain;
    private volatile boolean draining;
    private final Set<String> changedProjects = new java.util.HashSet<>();
    private final Set<Path> changedFolderFiles = new java.util.HashSet<>();
    private final Set<String> paused = new java.util.HashSet<>();
    private java.util.concurrent.ScheduledFuture<?> refresh;
    private java.util.concurrent.ScheduledFuture<?> folderRefresh;

    // Guarded by this: automatic refreshes wait, bounded, while EDT is busy.
    private final RefreshDeferral changeDeferral = new RefreshDeferral();
    private final RefreshDeferral folderDeferral = new RefreshDeferral();

    void changed(Set<String> projects) { changed(projects, Set.of()); }

    synchronized void changed(Set<String> projects, Set<Path> files) {
        if (draining || !startupSettings.enabled()) { return; }
        changedProjects.addAll(projects);
        files.forEach(file -> changedFolderFiles.add(file.toAbsolutePath().normalize()));
        // A refresh already waiting for EDT picks this change up; restarting its debounce would extend the bound.
        if (changeDeferral.deferring() && refresh != null && !refresh.isDone()) { return; }
        if (refresh != null) { refresh.cancel(false); }
        refresh = executor.schedule(this::refreshChanged, 2, TimeUnit.SECONDS);
    }

    void refreshChanged() {
        synchronized (this) { if (changedProjects.isEmpty()) { return; } }
        String busy = busyReason();
        Set<String> projects;
        synchronized (this) {
            long wait = changeDeferral.next(clock.getAsLong(), busy != null);
            if (wait > 0) {
                if (!draining) { refresh = executor.schedule(this::refreshChanged, wait, TimeUnit.MILLISECONDS); }
                return;
            }
            projects = Set.copyOf(changedProjects);
            changedProjects.clear();
        }
        if (!projects.isEmpty()) {
            try { autoRefresh(); }
            catch (IllegalStateException loading) {
                synchronized (this) {
                    if (!draining && !paused.contains(WORKSPACE)) {
                        changedProjects.addAll(projects);
                        refresh = executor.schedule(this::refreshChanged, 5, TimeUnit.SECONDS);
                    }
                }
            }
            catch (IOException e) { /* A later change or explicit start can retry. */ }
        }
    }

    private String busyReason() {
        try { return host.busyReason(); }
        catch (RuntimeException e) { return null; } // An unreadable signal must not stall indexing.
    }

    String autoRefresh() throws IOException {
        if (index(WORKSPACE).summary() == null) { return null; }
        var projectNames = host.workspaceProjects();
        synchronized (this) {
            if (draining || paused.contains(WORKSPACE)) { return null; }
            return enqueue(projectNames, false, true, false);
        }
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings)
    {
        this(host, root, settings, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings, LongSupplier clock)
    {
        this(host, root, settings, clock, ProviderFactory.create(settings, host.kind()));
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings, LongSupplier clock,
        ProviderFactory.Selection selection)
    {
        this(host, root, settings, clock, selection, java.nio.file.Files::walkFileTree);
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings, LongSupplier clock,
        ProviderFactory.Selection selection, FolderCorpus.Walker folderWalker)
    {
        this(host, root, settings, clock, selection, folderWalker, java.nio.file.Files::newInputStream);
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings, LongSupplier clock,
        ProviderFactory.Selection selection, FolderCorpus.Walker folderWalker, FolderCorpus.Opener folderOpener)
    {
        this.folderWalker = folderWalker;
        this.folderOpener = folderOpener;
        this.clock = clock;
        cache = new VectorCache(settings.cachePath());
        vectors = selection.provider() == null ? null : new VectorSession(selection.provider(), cache, clock, settings.queryTimeout());
        providerReason = selection.reason();
        unavailable = new PhaseProgress(providerReason.isBlank() ? "Warming up" : providerReason, null, null, null);
        this.host = host;
        this.root = root;
        this.startupSettings = settings;
        KeywordIndex.cleanLegacy(root, WORKSPACE);
        try { jobSource = host.registerJobSource(this); }
        catch (RuntimeException e) { if (vectors != null) { vectors.provider.close(); } executor.shutdown(); throw e; }
        try { preDrain = host.registerPreDrain(this::drain); }
        catch (RuntimeException e) {
            if (vectors != null) { vectors.provider.close(); }
            jobSource.close(); executor.shutdown(); throw e;
        }
        if (settings.enabled()) {
            folderRefresh = executor.scheduleWithFixedDelay(this::refreshFolders, 10, 10, TimeUnit.MINUTES);
        }
    }

    /** What a start downloads before indexing; empty unless the built-in engine still lacks files. */
    SidecarEmbeddingProvider.DownloadPlan downloadPlan() {
        return vectors != null && vectors.provider instanceof SidecarEmbeddingProvider sidecar
            ? sidecar.downloadPlan() : SidecarEmbeddingProvider.DownloadPlan.NONE;
    }

    // Agent and API starts never download the built-in engine: only a start the user confirmed in the IDE may.
    @Override public String start() { return request(false, false, false).jobId(); }
    @Override public String reindex() { return request(false, true, false).jobId(); }
    @Override public String clearIndex() { return request(true, false, false).jobId(); }
    @Override public Submission submit(boolean fullRebuild) { return request(false, fullRebuild, false); }

    /** An IDE start; {@code download} is true only when the user accepted the download question. */
    String start(boolean rebuild, boolean download) { return request(false, rebuild, download).jobId(); }

    private Submission request(boolean clear, boolean force, boolean download)
    {
        if (!startupSettings.enabled()) { throw new IllegalStateException("Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED"); }
        List<String> projectNames = clear ? List.of() : host.workspaceProjects();
        synchronized (this) {
            paused.remove(WORKSPACE);
            return place(projectNames, clear, false, force, download);
        }
    }

    private synchronized String enqueue(List<String> projectNames, boolean clear, boolean automatic, boolean force)
    {
        return place(projectNames, clear, automatic, force, false).jobId();
    }

    private synchronized Submission place(List<String> projectNames, boolean clear, boolean automatic, boolean force,
        boolean download)
    {
        if (draining) { throw new IllegalStateException("Semantic indexing is stopping"); }
        String base = WORKSPACE;
        Job previous = active.get(base);
        if (previous != null) {
            if (!clear && !previous.clear) {
                // A confirmed download must not be lost by joining a pass that may not download.
                if (!automatic && previous.automatic || download && !previous.download) {
                    // The running pass may already have made its no-download
                    // and resume decisions. Queue an explicit pass instead of
                    // mutating those decisions underneath the worker.
                    return queueExplicit(previous, projectNames, force, download);
                }
                return new Submission(previous.id, Placement.joined, previous.id, previous.automatic);
            }
            throw new IllegalStateException(runningMessage(previous));
        }
        Job job = new Job(base, projectNames, clear, unavailable, automatic, force, download);
        active.put(base, job);
        register(job);
        fireChanged();
        return new Submission(job.id, Placement.started, null, false);
    }

    /** Why a request is refused while a job runs and either one clears the index: names the job and its queued follow-up. */
    private static String runningMessage(Job previous) {
        Job queuedNext = previous.followUp.get();
        String queued = queuedNext == null || queuedNext.stopping() ? "" : ", then " + queuedNext.id;
        return "An index job is running (" + previous.id + queued + "); cancel it and wait before retrying.";
    }

    /** Queues an explicit pass after the running one, or widens the one already queued. */
    private synchronized Submission queueExplicit(Job previous, List<String> projectNames, boolean force, boolean download)
    {
        // A cancelled follow-up still drains from the executor; a new request needs its own job.
        Job queuedNext = previous.followUp.get();
        if (queuedNext == null || queuedNext.stopping()) {
            queuedNext = new Job(WORKSPACE, projectNames, false, unavailable, false, force, download);
            previous.followUp.set(queuedNext);
            register(queuedNext);
            previous.progress("Explicit indexing queued: " + queuedNext.id);
            fireChanged();
        } else {
            if (force) { queuedNext.force = true; }
            if (download) { queuedNext.download = true; }
        }
        return new Submission(queuedNext.id, Placement.queued, previous.id, true);
    }

    private void register(Job job) {
        jobs.put(job.id, job);
        while (jobs.size() > 100) {
            var expired = jobs.values().stream().filter(j -> j.state != State.RUNNING).findFirst();
            if (expired.isEmpty()) { break; }
            jobs.remove(expired.get().id);
        }
        executor.execute(() -> run(job));
    }

    private void run(Job job)
    {
        State result = State.FAILED;
        String message = null;
        boolean cleared = false;
        try {
            settingsSnapshot.set(effectiveSettings());
            synchronized (this) {
                if (!job.clear) {
                    job.changedFolderFiles = Set.copyOf(changedFolderFiles);
                    changedFolderFiles.clear();
                }
            }
            if (job.stopping()) { result = State.CANCELLED; message = job.stopReason; return; }
            try (var lease = host.acquireLease(startupSettings.maximumRun(),
                () -> job.stop("Maximum run time reached; resume with semantic_index action=start"))) {
                if (!job.stopping()) { cleared = indexUnderLock(job); }
            }
            result = State.DONE;
            if (!cleared && !job.modified && !job.stopping()) {
                result = State.FAILED; message = "No semantic checkpoint was published; retry indexing";
            }
            if (job.stopping() && !cleared) { result = State.CANCELLED; message = job.stopReason; }
        } catch (org.apache.lucene.store.LockObtainFailedException e) {
            result = State.FAILED;
            message = "Previous semantic index writer is still stopping; retry later.";
        } catch (Throwable e) { // NOSONAR record the failed state; an Error is rethrown below
            result = State.FAILED;
            message = reason(e);
            if (e instanceof Error error) { throw error; }
        } finally {
            finishJob(job, result, message);
            settingsSnapshot.remove();
            fireChanged();
        }
        if (!job.clear && !job.stopping() && vectors != null) { pruneCacheAfter(job); }
    }

    /** Clears or rebuilds the job's index under its project lock; true when it cleared the index. */
    private boolean indexUnderLock(Job job) throws IOException {
        var index = index(job.base);
        try (var lock = index.new ProjectLock()) {
            if (job.clear) {
                synchronized (ioLock) { index.staging().clear(); index.clear(); }
                queryProblems.remove(job.base);
                return true;
            }
            rebuildWithProvider(job);
            return false;
        }
    }

    /** Rebuilds inside the vector provider's run; a built-in model that still needs preparing gets a keyword pass first. */
    private void rebuildWithProvider(Job job) throws IOException {
        var release = vectors == null ? (Runnable) () -> {} : vectors.provider.beginRun(job::stopping, job.download);
        try {
            if (vectors != null && vectors.provider instanceof SidecarEmbeddingProvider sidecar
                && !job.automatic && sidecar.needsModelPreparation()
                && (job.download || sidecar.canPrepareLocally())) {
                // An explicit start installs from verified local files; only job.download
                // (an IDE start the user confirmed) may fetch. Publish keywords first.
                job.vectorError = SIDECAR_MODEL_PREPARATION_PENDING;
                rebuild(job);
                job.allowCancellation();
                if (!job.stopping()) { prepareModelAndRebuild(job, sidecar); }
            } else { rebuild(job); }
        } finally { release.run(); }
    }

    /** Records a run's end: keeps unindexed folder changes, pre-warms the query model, hands over to a follow-up, schedules a refresh. */
    private void finishJob(Job job, State result, String message) {
        synchronized (this) {
            job.closePrior();
            if (result != State.DONE) { changedFolderFiles.addAll(job.changedFolderFiles); }
            job.changedFolderFiles = Set.of();
            job.finish(result, message);
            if (result == State.DONE && !job.clear && !job.automatic && !job.stopping() && !draining
                && vectors != null && job.vectorError == null && job.vectorCount.get() > 0) {
                try { vectors.provider.prewarmQuery(); }
                catch (RuntimeException e) { job.progress("Query pre-warm deferred: " + reason(e)); }
            }
            Job queuedNext = job.followUp.get();
            if (queuedNext != null) { active.replace(job.base, job, queuedNext); }
            else { active.remove(job.base, job); }
            // Scheduled only now: a refresh while this job is still active would merge into it and be lost.
            // Files saved during the run joined it after its snapshot; they still need their own pass.
            boolean savedDuringRun = result == State.DONE && !job.clear && !changedFolderFiles.isEmpty();
            if (job.recheckMembership || savedDuringRun) { changed(Set.of(WORKSPACE)); }
        }
    }

    /** Prunes the vector cache after a run; a failure is noted on the job. */
    private void pruneCacheAfter(Job job) {
        try { cache.automaticPrune(); }
        catch (IOException e) { job.progress("Cache maintenance deferred: " + reason(e)); }
    }

    /** Prepares the sidecar model, then rebuilds with vectors; a preparation failure is recorded on the job. */
    private void prepareModelAndRebuild(Job job, SidecarEmbeddingProvider sidecar) throws IOException {
        try {
            long preparationStart = System.nanoTime();
            var stage = new java.util.concurrent.atomic.AtomicReference<String>();
            sidecar.prepareModel(s -> {
                job.vectorError = "Model preparation: " + s;
                // History keeps each stage (asset, extraction), not every byte update.
                String key = s.indexOf(':') < 0 ? s : s.substring(0, s.indexOf(':'));
                if (!key.equals(stage.getAndSet(key))) { job.progress("Model preparation: " + s); }
            });
            job.progress(String.format(java.util.Locale.ROOT, "Model preparation done in %.1f s",
                (System.nanoTime() - preparationStart) / 1e9));
            job.closePrior();
            job.vectorError = null;
            job.vectorCount.set(0);
            job.cacheHits.set(0);
            job.embedded.set(0);
            job.tokenizerRejected.set(0);
            job.vectorModules = 0;
            rebuild(job);
        } catch (ModelStore.ModelUnavailable e) {
            job.failVector(e);
            job.progress("Sidecar/model preparation failed: " + job.vectorError);
        }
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
                && (e instanceof ModelStore.ModelUnavailable || unavailableBeforeCheck.equals(reason(e)));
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

    private void rebuild(Job job) throws IOException
    {
        job.appliedSettings = indexingSettings();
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
            p.total += (int) modules.paths().stream().filter(path -> effectiveSettings().scope().includes(MethodExtractor.kind(path))).count();
        }
        return true;
    }

    /** Scans the documentation and tests folders; false when the job stopped. */
    private boolean scanFolderSources(RebuildPass p) throws IOException {
        for (Source source : List.of(Source.documentation, Source.tests)) {
            if (p.job.stopping()) { return false; }
            var scan = FolderCorpus.scan(host, p.job.projectNames, source, configuredFolders(source), p.job::stopping, folderWalker);
            if (p.job.stopping()) { return false; }
            p.folders.put(source, scan);
            p.manifest.put(source + CONFIG, folderConfig(source, p.job.projectNames));
            p.manifest.put(source + SETTINGS, folderSettings(source));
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
        p.manifest.put(SCOPE, effectiveSettings().scope().name());
        p.manifest.put(GENERATION, UUID.randomUUID().toString());
        p.manifest.put(TOTAL, Integer.toString(p.total));
    }

    /** Reads the published generation, sets the progress rate and picks the build target. */
    private void loadPublished(RebuildPass p) throws IOException {
        p.published = index(p.job.base);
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
            && effectiveSettings().scope().name().equals(p.previousManifest.data().get(SCOPE))) {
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
                if (effectiveSettings().scope().includes(MethodExtractor.kind(path))) {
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
                p.job.vectorError = reason(e);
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
                p.job.progress("Cannot reuse published vectors: " + reason(e));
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
        checkpoint(p.build, p.manifest, p.job, p.processed, p.skipped, complete, !p.existing);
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
            checkpoint(p.build, p.manifest, p.job, p.processed, p.skipped, false, true);
        }
    }

    private void reconcileFolderSource(RebuildPass p, Source source, FolderCorpus.Scan scan) throws IOException {
        var current = scan.files().stream().map(FolderCorpus.FileEntry::address)
            .collect(java.util.stream.Collectors.toSet());
        if (p.resume) { retireFolderFiles(p, source, scan, current); }
        // Incomplete enumeration is not proof of deletion.
        String previousVersion = p.existing ? p.previousManifest.data().get(FOLDER_CHUNKER_VERSION) : null;
        boolean sameChunker = FolderChunker.VERSION.equals(previousVersion);
        if (p.existing && previousVersion != null && folderConfig(source, p.job.projectNames, previousVersion)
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
            p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY)), effectiveSettings().scope(), p.pending);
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

    private static boolean reusesPublishedModules(RebuildPass p) {
        return !p.resume && p.existing && !p.job.force
            && !indexedProjects(p.previousManifest).equals(p.projects.keySet())
            && java.util.Objects.equals(p.previousManifest.data().get(SCOPE), p.manifest.get(SCOPE))
            && !p.previousManifest.data().containsKey(DETAILS_PROBLEM)
            && java.util.Objects.equals(p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY));
    }

    private void restoreReusableModules(RebuildPass p) throws IOException {
        verifyReusableModules(p.previousManifest, p.manifest, p.projects, p.fingerprints);
        var reuse = new java.util.HashSet<String>();
        for (var address : p.fingerprints.keySet()) {
            String key = address.project() + "/" + address.path();
            reuse.add(key);
            p.manifest.put(KeywordIndex.FINGERPRINT + key, p.previousManifest.data().get(KeywordIndex.FINGERPRINT + key));
            p.manifest.put(KeywordIndex.DOCS + key, p.previousManifest.data().get(KeywordIndex.DOCS + key));
        }
        p.build.restoreModules(p.published, reuse, true, effectiveSettings().scope(), p.pending, p.job.vectorError == null && vectors != null);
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
        if (!effectiveSettings().scope().includes(MethodExtractor.kind(path))) { return true; }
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
            p.manifest.put(key, fingerprint.sourceBytesHash() + ":" + fingerprint.metadataHash());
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
            if (effectiveSettings().scope().includes(method)) { p.pending.add(method); p.moduleAdded++; }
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
        checkpoint(p.build, p.manifest, p.job, p.processed, p.skipped, false, !p.existing);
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
        var live = liveProjects();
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
                p.previousManifest.data().get(VECTOR_IDENTITY), p.manifest.get(VECTOR_IDENTITY)), effectiveSettings().scope(), p.pending);
            p.job.vectorCount.set(p.build.vectorCount());
            p.manifest.put(VECTOR_COUNT, Long.toString(p.job.vectorCount.get()));
        }
    }

    /** Publishes the staged generation over the published one. */
    private void publishGeneration(RebuildPass p) throws IOException {
        if (p.existing && !p.job.stopping()) {
            // ProjectLock serializes writers. Lucene commits atomically replace the reader snapshot.
            boolean committed = p.published.publish(p.target, p.manifest, () -> {
                p.job.progress("Publishing generation");
                fireChanged();
                return p.job.beginPublication();
            });
            if (!committed) { return; }
            synchronized (ioLock) {
                p.job.modified = true;
                queryProblems.remove(p.job.base);
            }
            p.target.clear();
        }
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
        verifyReusableModules(saved, next, projects, fingerprints);
        return true;
    }

    // Each project's inventory includes its dialect and comment format. A changed
    // inventory cannot reuse its old documents, but does not invalidate siblings.
    private void verifyReusableModules(KeywordIndex.Manifest saved, Map<String, String> next,
        Map<String, SemanticHost.ProjectModules> projects, Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints) {
        for (var project : projects.entrySet()) {
            if (!java.util.Objects.equals(saved.data().get(MODULES + project.getKey()), next.get(MODULES + project.getKey()))) { continue; }
            for (String path : project.getValue().paths()) {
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
        if (current != null && value.equals(current.sourceBytesHash() + ":" + current.metadataHash())) {
            fingerprints.put(new ModuleAddress(project, path), current);
        }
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
        if (version == null || !folderConfig(source, projectNames, version).equals(saved.data().get(source + CONFIG))) { return null; }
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
            var end = FolderCorpus.scan(host, job.projectNames, source, configuredFolders(source), job::stopping, folderWalker);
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

    private static boolean retryStampMoved(FolderCorpus.Scan scan, Map<String, String> details) {
        return scan.files().stream().anyMatch(file -> FolderCorpus.transientProblem(details.getOrDefault(
            FILE_PROBLEM + file.address(), "")) && details.containsKey(FILE_STAMP + file.address())
            && !file.stamp().equals(details.get(FILE_STAMP + file.address())));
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

    private record ModuleAddress(String project, String path) { }

    private Module loadModuleForRebuild(String project, String path) {
        try {
            return host.loadModule(project, path);
        } catch (AssertionError failure) {
            // EDT can assert while resolving a module's BSL context. ForkJoinTask may copy
            // the assertion without its message. Keep the original diagnostic in the skip report.
            var detail = failure.getCause() instanceof AssertionError cause ? cause : failure;
            throw new IllegalStateException("EDT module load failed: " + reason(detail), failure);
        }
    }

    private static String reason(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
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
            changed(Set.of(job.base));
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
        synchronized (this) { paused.add(job.base); }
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
        int processed, int skipped, boolean complete, boolean published) throws IOException
    {
        if (vectors != null && job.vectorError == null && manifest.containsKey(VECTOR_IDENTITY)) {
            try { vectors.requireCurrentEpoch(manifest.get(VECTOR_IDENTITY)); }
            catch (IOException e) { job.failVector(e); }
        }
        recordVectorReason(manifest, job);
        job.tokenizerRejected.set(build.tokenizerRejectedCount());
        manifest.put(KeywordIndex.TOKENIZER_REJECTED, Long.toString(job.tokenizerRejected.get()));
        manifest.put(PROCESSED, Integer.toString(processed));
        manifest.put(SKIPPED_3, Integer.toString(skipped));
        manifest.put(COMPLETE, Boolean.toString(complete));
        if (complete) { manifest.put(INDEXED_AT, Long.toString(System.currentTimeMillis())); }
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

    boolean configuredFolderFile(String extension, Path file, String project) {
        if (extension == null || file == null) { return false; }
        Source source = switch (extension.toLowerCase(java.util.Locale.ROOT)) {
            case "md", "markdown" -> Source.documentation;
            case "feature" -> Source.tests;
            default -> null;
        };
        if (source == null) { return false; }
        // A wildcard line's base folder is a superset: a false trigger only costs a refresh walk.
        for (var include : FolderRules.parse(configuredFolders(source)).includes) {
            try {
                Path path = Path.of(include.base());
                if (!path.isAbsolute()) { path = host.projectRoot(project).resolve(path); }
                if (file.toAbsolutePath().normalize().startsWith(path.toAbsolutePath().normalize())) { return true; }
            } catch (RuntimeException e) { /* A missing/invalid root is reported by the reconciliation walk. */ }
        }
        return false;
    }

    @Override public List<String> configuredFolders() {
        var folders = new ArrayList<String>();
        for (var source : List.of(Source.documentation, Source.tests)) {
            for (var include : FolderRules.parse(configuredFolders(source)).includes) {
                try {
                    var base = java.nio.file.Path.of(include.base());
                    if (base.isAbsolute()) { folders.add(base.normalize().toString()); }
                } catch (java.nio.file.InvalidPathException invalid) { /* Never indexed: nothing to name. */ }
            }
        }
        return folders;
    }
    private List<String> configuredFolders(Source source) {
        return source == Source.documentation ? effectiveSettings().documentationFolders() : effectiveSettings().testFolders();
    }
    private String folderConfig(Source source, List<String> projectNames) {
        return folderConfig(source, projectNames, FolderChunker.VERSION);
    }
    private String folderConfig(Source source, List<String> projectNames, String version) {
        var resolved = new ArrayList<String>();
        for (var include : FolderRules.parse(configuredFolders(source)).includes) {
            String folder = include.base();
            try {
                Path path = Path.of(folder);
                if (path.isAbsolute()) { resolved.add(path.normalize().toString()); }
                else {
                    for (String project : projectNames) { resolved.add(projectFolder(project, path, folder)); }
                }
            } catch (RuntimeException e) { resolved.add("unavailable:" + folder); }
        }
        return SemanticHash.text(new com.google.gson.Gson().toJson(List.of(version, configuredFolders(source), resolved)));
    }
    /** A relative folder resolved against one project's root, or an unavailable marker for that project. */
    private String projectFolder(String project, Path path, String folder) {
        try {
            Path location = host.projectRoot(project);
            return project + ":" + (location == null ? "unavailable:" + folder
                : location.resolve(path).toAbsolutePath().normalize());
        } catch (RuntimeException e) { return project + ":unavailable:" + folder; }
    }
    private String indexingSettings() {
        return effectiveSettings().scope().name() + "|" + folderSettings(Source.documentation) + "|" + folderSettings(Source.tests);
    }
    private String folderSettings(Source source) {
        return SemanticHash.text(new com.google.gson.Gson().toJson(configuredFolders(source)));
    }
    private String expectedFolderConfig(Source source, List<String> projects, Map<String, String> data) {
        if (projects != null) { return folderConfig(source, projects); }
        return folderSettings(source).equals(data.get(source + SETTINGS)) ? data.get(source + CONFIG) : null;
    }
    private static long sourceCount(Map<String, String> data, Source source, String suffix) {
        return Long.parseLong(data.getOrDefault(source + ":" + suffix, "0"));
    }
    private SourceCoverage folderCoverage(Map<String, String> data, Source source, List<String> projectNames, SearchRequest request) {
        var configured = configuredFolders(source);
        String label = source == Source.documentation ? "documentation" : "test";
        String selection = request != null && !request.sources().contains(source) ? "Not selected by sources. " : "";
        if (configured.isEmpty() && sourceCount(data, source, INDEXED) > 0) {
            return new SourceCoverage(source, "none", 0, 0, 0, selection + "Configured folders removed; start indexing to remove stale chunks.");
        }
        if (configured.isEmpty()) {
            return new SourceCoverage(source, "none", 0, 0, 0, selection + "no " + label
                + " folders configured: set them in Preferences \u2192 MCP Server \u2192 Semantic search");
        }
        String expected = expectedFolderConfig(source, projectNames, data);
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
    void refreshFolders() {
        String base = WORKSPACE;
        try {
            synchronized (this) {
                if (draining || !active.isEmpty()) { return; }
                if (paused.contains(base)) { return; }
            }
            String busy = busyReason();
            synchronized (this) {
                // Skips at most one tick: the next one is past the deferral bound.
                if (folderDeferral.next(clock.getAsLong(), busy != null) > 0) { return; }
            }
            var projectNames = host.workspaceProjects();
            var manifest = index(base).summary();
            if (manifest == null) { return; }
            for (Source source : List.of(Source.documentation, Source.tests)) {
                if (refreshFolderSource(base, source, projectNames, manifest)) { break; }
            }
        } catch (IOException | RuntimeException e) {
            // Leave the published snapshot intact. Retry at the next interval.
        }
    }

    /** Queues a folder refresh when this source's folders changed or wait for a retry; true when the pass ends here. */
    private boolean refreshFolderSource(String base, Source source, List<String> projectNames, KeywordIndex.Manifest manifest)
        throws IOException {
        var configured = configuredFolders(source);
        var scan = FolderCorpus.scan(host, projectNames, source, configured, () -> folderRefreshStopping(base), folderWalker);
        if (folderRefreshStopping(base)) { return true; }
        boolean changed = !scan.stamp().equals(manifest.data().get(source + STAMP))
            || !configured.isEmpty() && !folderConfig(source, projectNames).equals(manifest.data().get(source + CONFIG));
        boolean retry = !manifest.data().getOrDefault(source + RETRY_SET,
            sourceCount(manifest.data(), source, RETRY) > 0 ? "legacy" : "").isEmpty();
        boolean exhausted = Boolean.parseBoolean(manifest.data().get(source + ":retryExhausted"));
        boolean settled = Boolean.parseBoolean(manifest.data().get(source + RETRY_SETTLED_CANDIDATE));
        // Older exhausted manifests already have both observations:
        // the attempted per-file stamps and the adopted end-walk stamp.
        if (!changed && retry && exhausted && !manifest.data().containsKey(source + RETRY_SETTLED_CANDIDATE)) {
            var details = index(base).manifest();
            settled = details != null && retryStampMoved(scan, details.data());
        }
        if (changed || retry && (!exhausted || settled)) {
            queueFolderRefresh(base, projectNames);
            return true;
        }
        return false;
    }

    /** Queues an automatic folder refresh unless indexing is busy or paused, at most once per refresh interval. */
    private void queueFolderRefresh(String base, List<String> projectNames) {
        synchronized (this) {
            if (folderRefreshStopping(base)) { return; }
            long now = clock.getAsLong();
            Long last = lastFolderRefresh.get(base);
            if (last == null || now - last >= FOLDER_REFRESH_INTERVAL_MS) {
                enqueue(projectNames, false, true, false);
                lastFolderRefresh.put(base, now);
            }
        }
    }

    private synchronized boolean folderRefreshStopping(String base) {
        return draining || !active.isEmpty() || paused.contains(base);
    }
    private KeywordIndex index(String project) { return new KeywordIndex(root, project); }

    // The newest run of this base in any state; a clear resets it.
    private synchronized Job latestJob(String base)
    {
        Job current = active.get(base);
        if (current != null) { return current; }
        Job latest = null;
        for (var job : jobs.values()) {
            if (job.base.equals(base)) { latest = job; }
        }
        return latest != null && !latest.clear ? latest : null;
    }

    private synchronized Job coverageJob(String base)
    {
        Job latest = latestJob(base);
        return latest != null && (latest == active.get(base) || latest.state != State.DONE) ? latest : null;
    }

    @Override public IndexStatus status() {
        return withCurrentSettings(this::workspaceStatus);
    }

    private IndexStatus workspaceStatus()
    {
        var projectNames = liveProjects();
        String base = WORKSPACE;
        Job job = coverageJob(base);
        KeywordIndex.Manifest manifest;
        synchronized (ioLock) {
            try { manifest = index(base).summary(); }
            catch (IOException | IllegalArgumentException e) { throw new IllegalStateException(UNREADABLE, e); }
        }
        return new IndexStatus(coverage(manifest, job, null, projectNames, null),
            job != null && job.state == State.RUNNING ? job.id : null);
    }

    @Override public SearchResult search(SearchRequest request)
    {
        return search(request, null, () -> false, TOOL_QUERY_MODEL_WAIT);
    }

    @Override public SearchResult similar(SearchRequest request, Location selection) {
        return search(request, selection, () -> false, TOOL_QUERY_MODEL_WAIT);
    }

    /** UI search that gives up before taking the query slot once {@code superseded} turns true. */
    SearchResult search(SearchRequest request, BooleanSupplier superseded) {
        return search(request, null, superseded, QUERY_MODEL_WAIT);
    }

    SearchResult similar(SearchRequest request, Location selection, BooleanSupplier superseded) {
        return search(request, selection, superseded, QUERY_MODEL_WAIT);
    }
    // How long an interactive search waits for a cold query model before falling back to keywords.
    static final java.time.Duration TOOL_QUERY_MODEL_WAIT = java.time.Duration.ofSeconds(10);
    static final java.time.Duration QUERY_MODEL_WAIT = java.time.Duration.ofSeconds(60);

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

    private SearchResult search(SearchRequest request, Location selection, BooleanSupplier superseded, java.time.Duration waitForModel) {
        return withCurrentSettings(() -> searchPublished(request, selection, superseded, waitForModel));
    }

    private SearchResult searchPublished(SearchRequest request, Location selection, BooleanSupplier superseded, java.time.Duration waitForModel)
    {
        checkSuperseded(superseded);
        var projectNames = liveProjects();
        String base = WORKSPACE;
        Job job = coverageJob(base);
        KeywordIndex.Manifest manifest;
        Searched searched;

        var index = index(base);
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
        return new SearchResult(coverage(searched.manifest(), job, request, projectNames, searched.route()),
            searched.page().total(), searched.page().hits());
    }

    /** The folder configuration each configured folder source must still have in the published index. */
    private java.util.EnumMap<Source, String> expectedFolders(List<String> projectNames, KeywordIndex.Manifest manifest) {
        var expectedFolders = new java.util.EnumMap<Source, String>(Source.class);
        for (Source source : List.of(Source.documentation, Source.tests)) {
            if (!configuredFolders(source).isEmpty() && manifest != null) {
                String expected = expectedFolderConfig(source, projectNames, manifest.data());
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
        String route = KEYWORD_ONLY_BM_25 + reason(e) + QUERY_SCRIPT + script + CODE_SCRIPT + codeScript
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

    private static void rememberCount(Map<String, String> prior, Map<String, Long> counts, String key) {
        String count = prior.get(key);
        if (count != null) { counts.put(key, Long.parseLong(count)); }
    }

    static boolean stopped(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof EmbeddingProvider.Stopped || t instanceof InterruptedException) { return true; }
        }
        return false;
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

    /** What a folder list selects now, before it is saved; nothing is indexed. */
    FolderCorpus.Scan checkFolders(Source source, List<String> lines) throws java.io.IOException {
        return FolderCorpus.scan(host, host.workspaceProjects(), source, lines, () -> false, folderWalker);
    }

    private List<String> liveProjects() {
        try { return host.workspaceProjects(); }
        catch (IllegalStateException loading) { return null; } // NOSONAR null = project set undetermined (still loading), distinct from no projects
    }

    private static Set<String> indexedProjects(KeywordIndex.Manifest manifest) {
        var names = new java.util.TreeSet<String>();
        if (manifest != null) { manifest.data().keySet().stream().filter(k -> k.startsWith(LANG))
            .map(k -> k.substring(5)).forEach(names::add); }
        return names;
    }

    // A vector route returns the nearest documents whatever their distance; say so, and why hybrid was not applied.
    static String denseNotes(String hybridDropped) {
        return "; scores only order this query's hits, they do not mean relevant: read a candidate before reusing it or concluding none exists"
            + (hybridDropped == null ? "" : "; hybrid requested but not applied: " + hybridDropped);
    }

    private static String codeScripts(KeywordIndex.Manifest manifest, SearchRequest request) {
        if (manifest == null) { return ""; }
        return indexedProjects(manifest).stream()
            .filter(p -> request.projects().isEmpty() || request.projects().contains(p))
            .map(p -> manifest.data().get(LANG + p))
            .map(code -> "Russian".equalsIgnoreCase(code) || "ru".equalsIgnoreCase(code) ? "ru" : "en")
            .distinct().sorted().collect(java.util.stream.Collectors.joining(","));
    }

    private Coverage coverage(KeywordIndex.Manifest manifest, Job job, SearchRequest request, List<String> projectNames, String route)
    {
        var data = manifest == null ? Map.<String, String>of() : manifest.data();
        var languages = languages(data);
        long total = Long.parseLong(data.getOrDefault(TOTAL, "0"));
        long processed = Long.parseLong(data.getOrDefault(PROCESSED, "0"));
        long skipped = Long.parseLong(data.getOrDefault(SKIPPED_3, "0"));
        boolean complete = Boolean.parseBoolean(data.get(COMPLETE));
        var view = JobView.of(job);
        boolean running = view.state() == State.RUNNING;
        String scope = data.getOrDefault(SCOPE, effectiveSettings().scope().name());
        boolean scopeChanged = !scope.equals(effectiveSettings().scope().name());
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
                if (!folderSettings(source).equals(data.get(source + SETTINGS))) {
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
            if (!folderConfig(source, projectNames).equals(data.get(source + CONFIG)) && !changedSettings.contains(key)) {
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
        boolean runningApplies = running && !job.clear && indexingSettings().equals(job.appliedSettings);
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
        if (cache.lastPruneSkipped() > 0) { notes += " Cache prune skipped " + cache.lastPruneSkipped() + " unreadable workspaces."; }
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
        Job last = latestJob(WORKSPACE);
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

    @Override public Snapshot await(String jobId, long waitMillis)
    {
        Job job;
        synchronized (this) { job = jobs.get(jobId); }
        if (job == null) { return null; }
        job.waitForFinish(waitMillis);
        return job.snapshot();
    }

    @Override public Cancellation cancel(String jobId)
    {
        Job job;
        synchronized (this) { job = jobs.get(jobId); }
        if (job == null) { return null; }
        boolean changed, publishing;
        synchronized (job) {
            changed = job.stop("Cancelled by user");
            publishing = !changed && job.state == State.RUNNING && job.publicationIrrevocable;
        }
        fireChanged();
        return new Cancellation(cancelOutcome(changed, publishing), job.snapshot(), cancelMessage(job, changed, publishing));
    }

    /** The outcome of a cancel request: stop requested, too late during publication, or already finished. */
    private static Outcome cancelOutcome(boolean changed, boolean publishing) {
        if (changed) { return Outcome.TERMINATION_REQUESTED; }
        return publishing ? Outcome.ALREADY_COMMITTED : Outcome.ALREADY_TERMINAL;
    }

    /** What a cancel request tells the caller, matching its outcome. */
    private static String cancelMessage(Job job, boolean changed, boolean publishing) {
        if (changed) {
            return job.clear ? "Clear cancellation requested; a completed clear is not undone." : "Stopping after the current module and checkpointing.";
        }
        return publishing ? "Generation publication can no longer be cancelled; the job stops right after it." : "Job already finished.";
    }

    /** A finished job's stop reason or error after a colon; empty when it has neither. */
    private static String jobCause(Job job) {
        if (job.stopReason != null) { return ": " + job.stopReason; }
        return job.error != null ? ": " + job.error : "";
    }

    private synchronized void drain()
    {
        draining = true;
        active.values().forEach(j -> {
            j.stop("Host is shutting down");
            Job queuedNext = j.followUp.get();
            if (queuedNext != null) { queuedNext.stop("Host is shutting down"); }
        });
        if (refresh != null) { refresh.cancel(false); }
        // Signal only: the worker owns checkpoint I/O and lease confirmation.
        if (folderRefresh != null) { folderRefresh.cancel(false); }
        executor.shutdown();
    }

    @Override public void close()
    {
        drain();
        try {
            // The host pre-drain callback only signals; DS deactivation may wait for the worker.
            executor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        finally { if (vectors != null) { vectors.provider.close(); } preDrain.close(); jobSource.close(); }
    }

    private static String tokenizerSummary(long count) {
        return count == 0 ? "" : count + " documents without vectors: tokenizer rejected the text. ";
    }

    private static final java.util.regex.Pattern PREPARATION_ETA =
        java.util.regex.Pattern.compile("(Model preparation: .*); ETA (\\d+) s");

    // A download line carries its own ETA; expose it as the phase ETA instead of "ETA unavailable".
    static PhaseProgress errorPhase(String state) {
        var m = PREPARATION_ETA.matcher(state);
        return m.matches() ? new PhaseProgress(m.group(1), null, null, Long.valueOf(m.group(2)))
            : new PhaseProgress(state, null, null, null);
    }

    private static final class Job
    {
        final String id = UUID.randomUUID().toString();
        final String base;
        final List<String> projectNames;
        final boolean clear;
        final boolean automatic;
        Set<Path> changedFolderFiles = Set.of();
        volatile boolean force;
        // Set only by an IDE start the user confirmed; nothing else may download the built-in engine.
        volatile boolean download;
        final java.util.concurrent.atomic.AtomicReference<Job> followUp = new java.util.concurrent.atomic.AtomicReference<>();
        final long started = System.currentTimeMillis();
        // Wakes waitForFinish once finish() has moved the state off RUNNING.
        private final ReentrantLock finishLock = new ReentrantLock();
        private final Condition finishedSignal = finishLock.newCondition();
        final List<Progress> progressLog = new ArrayList<>();
        volatile State state = State.RUNNING;
        volatile boolean modified;
        volatile boolean publicationIrrevocable;
        private String deferredStop;
        // The scope and folder settings this pass indexes, captured when it enumerates.
        volatile String appliedSettings;
        volatile boolean recheckMembership;
        final java.util.concurrent.atomic.AtomicReference<IndexRate> rate = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<IndexRate> vectorRate = new java.util.concurrent.atomic.AtomicReference<>();
        volatile String vectorError;
        // A real vector failure of this run; vectorError also carries unavailability and preparation progress.
        volatile String vectorFailure;
        volatile boolean vectorStopped;
        boolean vectorUnavailable;
        final java.util.concurrent.atomic.AtomicLong vectorCount = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong embedded = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong cacheHits = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong tokenizerRejected = new java.util.concurrent.atomic.AtomicLong();
        int loggedTokenizerRejections;
        KeywordIndex.PriorVectors priorVectors;

        void closePrior() {
            if (priorVectors != null) {
                try { priorVectors.close(); }
                catch (IOException e) { progress("Cannot close previous vector reader: " + reason(e)); }
                finally { priorVectors = null; }
            }
        }
        int vectorModules;
        final PhaseProgress unavailable;
        volatile String stopReason;
        long completed;
        String error;

        Job(String base, List<String> projectNames, boolean clear, PhaseProgress unavailable, boolean automatic, boolean force,
            boolean download)
        {
            this.base = base; this.projectNames = List.copyOf(projectNames); this.clear = clear; this.unavailable = unavailable; this.automatic = automatic; this.force = force;
            this.download = download;
            progress("Queued: workspace");
        }

        synchronized void progress(String message)
        {
            if (progressLog.size() >= 100) { progressLog.remove(0); }
            progressLog.add(new Progress(System.currentTimeMillis(), message));
        }

        PhaseProgress phase()
        {
            var current = rate.get();
            String startState = clear ? "Clearing" : "Warming up (enumerating modules)";
            var phase = current == null ? new PhaseProgress(startState, null, null, null) : current.snapshot();
            return stopping() ? new PhaseProgress("Stopping", phase.documentsPerSecond(),
                phase.estimatedRemainingDocuments(), null, null, null, phase.percent()) : phase;
        }

        PhaseProgress vectorPhase() {
            var currentVectorRate = vectorRate.get();
            String currentError = vectorError;
            if (currentVectorRate == null) { return currentError == null ? unavailable : errorPhase(currentError); }
            Long expected = rate.get().estimatedTotalDocuments();
            Long remaining = expected == null ? null : Math.max(0, expected - vectorCount.get() - tokenizerRejected.get());
            // Path B does not know the future cache-hit ratio until it extracts the remaining modules.
            var phase = currentVectorRate.embeddingSnapshot(remaining);
            var errorProgress = currentError == null ? null : errorPhase(currentError);
            return new PhaseProgress(errorProgress == null ? phase.state() : errorProgress.state(),
                phase.documentsPerSecond(), remaining, reportedEta(phase, errorProgress), embedded.get(), cacheHits.get(), phase.percent());
        }

        /** The ETA to report: none once stopping, else the error phase's or the embedding phase's. */
        private Long reportedEta(PhaseProgress phase, PhaseProgress errorProgress) {
            if (stopping()) { return null; }
            return errorProgress == null ? phase.etaSeconds() : errorProgress.etaSeconds();
        }

        String liveVectorCoverage() {
            var current = rate.get();
            if (current == null || vectorRate.get() == null) { return ""; }
            long live = vectorCount.get();
            return live + "/" + Math.max(live, current.documents()) + " documents have vectors (in progress); counts extracted so far. "
                + tokenizerSummary(tokenizerRejected.get());
        }

        String phaseMessage()
        {
            return "Keyword: " + phase().describe() + "; Vector: " + liveVectorCoverage() + vectorPhase().describe();
        }

        KeywordIndex.PriorVector matchingPrior(IndexedDocument method) {
            if (priorVectors == null) { return null; }
            KeywordIndex.PriorVector old;
            try { old = priorVectors.get(method.key()); }
            catch (IOException e) { progress("Cannot reuse prior vector: " + reason(e)); return null; }
            return old != null && old.embedHash().equals(MethodExtractor.hash(method.embedText())) ? old : null;
        }

        boolean stopping() { return stopReason != null; }
        // Classified by the exception, not by the stop flag: a real failure raised before a stop still counts.
        void failVector(IOException e) {
            String reason = reason(e);
            vectorError = reason;
            if (stopped(e)) { vectorStopped = true; } else { vectorFailure = reason; }
        }

        synchronized boolean beginPublication() {
            if (stopping()) { return false; }
            publicationIrrevocable = true;
            return true;
        }

        // The preliminary keyword checkpoint is followed by cancellable model preparation.
        // A stop refused during that checkpoint applies now, so the download never starts.
        synchronized void allowCancellation() {
            publicationIrrevocable = false;
            if (deferredStop != null && stopReason == null) { stopReason = deferredStop; progress(deferredStop); }
            deferredStop = null;
        }

        synchronized boolean stop(String reason)
        {
            if (state == State.RUNNING && publicationIrrevocable && deferredStop == null) { deferredStop = reason; }
            if (state != State.RUNNING || publicationIrrevocable) { return false; }
            if (stopReason == null) { stopReason = reason; progress(reason); }
            return true;
        }

        synchronized void finish(State terminal, String error)
        {
            this.error = error;
            completed = System.currentTimeMillis();
            state = terminal;
            finishLock.lock();
            try { finishedSignal.signalAll(); } finally { finishLock.unlock(); }
        }

        /** Waits until {@link #finish} runs or the wait runs out; the caller then reads the latest snapshot. */
        void waitForFinish(long waitMillis)
        {
            finishLock.lock();
            try {
                long left = TimeUnit.MILLISECONDS.toNanos(Math.max(0, waitMillis));
                while (state == State.RUNNING && left > 0) { left = finishedSignal.awaitNanos(left); }
            }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { finishLock.unlock(); }
        }

        synchronized Snapshot snapshot()
        {
            var entries = new ArrayList<>(progressLog);
            if (state == State.RUNNING && !clear) {
                entries.add(new Progress(System.currentTimeMillis(), phaseMessage()));
            }
            return new Snapshot(id, "semantic_index", state, started, completed,
                (completed == 0 ? System.currentTimeMillis() : completed) - started, entries,
                resultMessage(),
                error, clear ? "Cancel clearing the workspace index" + " before it begins; a completed clear is not undone."
                    : "Stop indexing the workspace" + " after the current module; committed checkpoints remain searchable.");
        }

        /** A finished job's summary: cleared, or checkpointed with its tokenizer note, or cancelled; null otherwise. */
        private String resultMessage() {
            if (state == State.DONE) {
                if (clear) { return "Index cleared"; }
                return "Index checkpointed" + (tokenizerRejected.get() == 0 ? "" : "; " + tokenizerSummary(tokenizerRejected.get()).strip());
            }
            return state == State.CANCELLED ? stopReason + ". Committed checkpoints remain searchable." : null;
        }
    }
}
