// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.IndexJobs.cancelMessage;
import static com.ditrix.edt.mcp.server.semantic.IndexJobs.cancelOutcome;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

final class KeywordSearchService implements SemanticSearchService, SemanticJobSource, AutoCloseable
{
    static final String SIDECAR_MODEL_PREPARATION_PENDING = "Sidecar/model preparation pending";
    static final String LANG = "lang:";
    static final String CONFIG = ":config";
    static final String SETTINGS = ":settings";
    static final String STAMP = ":stamp";
    static final String SCOPE = "scope";
    static final String GENERATION = "generation";
    static final String TOTAL = "total";
    static final String COMPLETE = "complete";
    static final String DETAILS_PROBLEM = "detailsProblem";
    static final String VECTOR_IDENTITY = "vectorIdentity";
    static final String VECTOR_STORAGE = "vectorStorage";
    static final String HALF_16 = "half16";
    static final String CANARIES_2 = "canaries";
    static final String VECTOR_COUNT = "vectorCount";
    static final String REASON = "reason";
    static final String EMBEDDED = "embedded";
    static final String CACHE_HITS = "cacheHits";
    static final String FILE_PROBLEM = "fileProblem:";
    static final String FILE_STAMP = "fileStamp:";
    static final String VECTOR_REASON = "vectorReason";
    static final String PROCESSED = "processed";
    static final String RETRY_SET = ":retrySet";
    static final String RETRY_SETTLED_CANDIDATE = ":retrySettledCandidate";
    static final String VECTOR_REASON_KIND = "vectorReasonKind";
    static final String SKIPPED_3 = "skipped";
    static final String INDEXED_AT = "indexedAt";
    static final String INDEXED = "indexed";
    static final String RETRY = "retry";
    static final String QUERY_SCRIPT = "; query script ";
    static final String CODE_SCRIPT = ", code script ";
    static final String KEYWORD_ONLY_BM_25 = "Keyword-only (BM25): ";

    // Halving the largest GPU batch (32) to 1 arms five fallbacks, CPU one more; the first retry is any failure's.
    static final int ARMED_RETRIES = 7;
    static final String UNREADABLE = "Cannot read semantic index; run semantic_index action=clearIndex, then start";
    final SemanticHost host;
    final FolderCorpus.Walker folderWalker;
    final FolderCorpus.Opener folderOpener;
    final Path root;
    static final String WORKSPACE = ":workspace:";
    final SemanticSettings startupSettings;
    private final AtomicReference<java.util.function.Supplier<SemanticSettings>> currentSettings = new AtomicReference<>();
    final ThreadLocal<SemanticSettings> settingsSnapshot = new ThreadLocal<>();
    void currentSettings(java.util.function.Supplier<SemanticSettings> supplier) { currentSettings.set(supplier); }
    /** True when {@code next} binds other startup values than this running service did. */
    boolean needsRestart(SemanticSettings next) { return !startupSettings.startupBound().equals(next.startupBound()); }
    SemanticSettings effectiveSettings() {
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
    final LongSupplier clock;
    final VectorSession vectors;
    final String providerReason;
    final VectorCache cache;
    final IndexJobs indexJobs;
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
    final Map<String, String> queryProblems = new java.util.concurrent.ConcurrentHashMap<>();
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
    final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "EDT semantic indexing");
        thread.setDaemon(true);
        return thread;
    });
    final Object ioLock = new Object();
    final Map<String, Job> active = new HashMap<>();
    final Map<String, Job> jobs = new LinkedHashMap<>();
    private final SemanticHost.Registration jobSource;
    private final SemanticHost.Registration preDrain;
    volatile boolean draining;
    final Set<String> paused = new java.util.HashSet<>();
    java.util.concurrent.ScheduledFuture<?> refresh;
    java.util.concurrent.ScheduledFuture<?> folderRefresh;

    void changed(Set<String> projects) { changed(projects, Set.of()); }

    synchronized void changed(Set<String> projects, Set<Path> files) { indexJobs.changed(projects, files); }

    void refreshChanged() { indexJobs.refreshChanged(); }

    String autoRefresh() throws IOException { return indexJobs.autoRefresh(); }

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
        this.host = host;
        this.root = root;
        this.startupSettings = settings;
        indexJobs = new IndexJobs(this);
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
    SidecarEmbeddingProvider.DownloadPlan downloadPlan() { return indexJobs.downloadPlan(); }

    // Agent and API starts never download the built-in engine: only a start the user confirmed in the IDE may.
    @Override public String start() { return indexJobs.request(false, false, false).jobId(); }
    @Override public String reindex() { return indexJobs.request(false, true, false).jobId(); }
    @Override public String clearIndex() { return indexJobs.request(true, false, false).jobId(); }
    @Override public Submission submit(boolean fullRebuild) { return indexJobs.request(false, fullRebuild, false); }

    /** An IDE start; {@code download} is true only when the user accepted the download question. */
    String start(boolean rebuild, boolean download) { return indexJobs.request(false, rebuild, download).jobId(); }

    static String failureReason(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    boolean configuredFolderFile(String extension, Path file, String project) {
        return new IndexConfiguration(this).configuredFolderFile(extension, file, project);
    }

    @Override public List<String> configuredFolders() { return new IndexConfiguration(this).configuredFolders(); }
    void refreshFolders() { indexJobs.refreshFolders(); }

    // The newest run of this base in any state; a clear resets it.
    synchronized Job latestJob(String base)
    {
        Job current = active.get(base);
        if (current != null) { return current; }
        Job latest = null;
        for (var job : jobs.values()) {
            if (job.base.equals(base)) { latest = job; }
        }
        return latest != null && !latest.clear ? latest : null;
    }

    synchronized Job coverageJob(String base)
    {
        Job latest = latestJob(base);
        return latest != null && (latest == active.get(base) || latest.state != State.DONE) ? latest : null;
    }

    @Override public IndexStatus status() {
        return withCurrentSettings(this::workspaceStatus);
    }

    private IndexStatus workspaceStatus() {
        return new IndexCoverage(this).workspaceStatus();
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

    private SearchResult search(SearchRequest request, Location selection, BooleanSupplier superseded, java.time.Duration waitForModel) {
        return withCurrentSettings(() -> searchPublished(request, selection, superseded, waitForModel));
    }

    private SearchResult searchPublished(SearchRequest request, Location selection, BooleanSupplier superseded, java.time.Duration waitForModel) {
        return new IndexSearch(this).searchPublished(request, selection, superseded, waitForModel);
    }

    static boolean stopped(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof EmbeddingProvider.Stopped || t instanceof InterruptedException) { return true; }
        }
        return false;
    }

    List<String> liveProjects() {
        try { return host.workspaceProjects(); }
        catch (IllegalStateException loading) { return null; } // NOSONAR null = project set undetermined (still loading), distinct from no projects
    }

    static Set<String> indexedProjects(KeywordIndex.Manifest manifest) {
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

    /** The coverage a status request or a search reports; see {@link IndexCoverage}. */
    Coverage coverage(KeywordIndex.Manifest manifest, Job job, SearchRequest request, List<String> projectNames, String route) {
        return new IndexCoverage(this).coverage(manifest, job, request, projectNames, route);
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

    static String tokenizerSummary(long count) {
        return count == 0 ? "" : count + " documents without vectors: tokenizer rejected the text. ";
    }

    static final class Job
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
                catch (IOException e) { progress("Cannot close previous vector reader: " + failureReason(e)); }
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
            catch (IOException e) { progress("Cannot reuse prior vector: " + failureReason(e)); return null; }
            return old != null && old.embedHash().equals(MethodExtractor.hash(method.embedText())) ? old : null;
        }

        boolean stopping() { return stopReason != null; }
        // Classified by the exception, not by the stop flag: a real failure raised before a stop still counts.
        void failVector(IOException e) {
            String reason = failureReason(e);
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

        private static final java.util.regex.Pattern PREPARATION_ETA =
            java.util.regex.Pattern.compile("(Model preparation: .*); ETA (\\d+) s");

        // A download line carries its own ETA; expose it as the phase ETA instead of "ETA unavailable".
        static PhaseProgress errorPhase(String state) {
            var m = PREPARATION_ETA.matcher(state);
            return m.matches() ? new PhaseProgress(m.group(1), null, null, Long.valueOf(m.group(2)))
                : new PhaseProgress(state, null, null, null);
        }
    }
}
