// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.IndexConfiguration.sourceCount;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CONFIG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.FILE_PROBLEM;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.FILE_STAMP;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY_SET;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.RETRY_SETTLED_CANDIDATE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SIDECAR_MODEL_PREPARATION_PENDING;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.STAMP;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.WORKSPACE;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.failureReason;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import com.ditrix.edt.mcp.server.semantic.KeywordSearchService.Job;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Outcome;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.PhaseProgress;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Placement;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Submission;

/**
 * The jobs of a {@link KeywordSearchService}: places explicit and automatic index jobs, runs them on the service's
 * indexing thread, records how they end, and schedules the automatic refreshes after changes and of configured folders.
 * Everything it shares with the service is guarded by the service's monitor.
 */
final class IndexJobs
{
    private static final long FOLDER_REFRESH_INTERVAL_MS = TimeUnit.MINUTES.toMillis(30);
    private final KeywordSearchService service;
    private final IndexConfiguration config;
    private final SemanticHost host;
    private final FolderCorpus.Walker folderWalker;
    private final SemanticSettings startupSettings;
    private final ThreadLocal<SemanticSettings> settingsSnapshot;
    private final LongSupplier clock;
    private final VectorSession vectors;
    private final VectorCache cache;
    private final Map<String, String> queryProblems;
    private final ScheduledExecutorService executor;
    private final Object ioLock;
    private final Map<String, Job> active;
    private final Map<String, Long> lastFolderRefresh = new HashMap<>();
    private final Map<String, Job> jobs;
    private final Set<String> changedProjects = new java.util.HashSet<>();
    private final Set<Path> changedFolderFiles = new java.util.HashSet<>();
    private final Set<String> paused;
    final PhaseProgress unavailable;

    // Guarded by the service: automatic refreshes wait, bounded, while EDT is busy.
    private final RefreshDeferral changeDeferral = new RefreshDeferral();
    private final RefreshDeferral folderDeferral = new RefreshDeferral();

    IndexJobs(KeywordSearchService service) {
        this.service = service;
        config = new IndexConfiguration(service);
        host = service.host;
        folderWalker = service.folderWalker;
        startupSettings = service.startupSettings;
        settingsSnapshot = service.settingsSnapshot;
        clock = service.clock;
        vectors = service.vectors;
        cache = service.cache;
        queryProblems = service.queryProblems;
        executor = service.executor;
        ioLock = service.ioLock;
        active = service.active;
        jobs = service.jobs;
        paused = service.paused;
        unavailable = new PhaseProgress(service.providerReason.isBlank() ? "Warming up" : service.providerReason, null, null, null);
    }

    /** Runs under the service monitor: {@link KeywordSearchService#changed(Set, Set)} holds it. */
    void changed(Set<String> projects, Set<Path> files) {
        if (service.draining || !startupSettings.enabled()) { return; }
        changedProjects.addAll(projects);
        files.forEach(file -> changedFolderFiles.add(file.toAbsolutePath().normalize()));
        // A refresh already waiting for EDT picks this change up; restarting its debounce would extend the bound.
        if (changeDeferral.deferring() && service.refresh != null && !service.refresh.isDone()) { return; }
        if (service.refresh != null) { service.refresh.cancel(false); }
        service.refresh = executor.schedule(this::refreshChanged, 2, TimeUnit.SECONDS);
    }

    void refreshChanged() {
        synchronized (service) { if (changedProjects.isEmpty()) { return; } }
        String busy = busyReason();
        Set<String> projects;
        synchronized (service) {
            long wait = changeDeferral.next(clock.getAsLong(), busy != null);
            if (wait > 0) {
                if (!service.draining) { service.refresh = executor.schedule(this::refreshChanged, wait, TimeUnit.MILLISECONDS); }
                return;
            }
            projects = Set.copyOf(changedProjects);
            changedProjects.clear();
        }
        if (!projects.isEmpty()) {
            try { autoRefresh(); }
            catch (IllegalStateException loading) {
                synchronized (service) {
                    if (!service.draining && !paused.contains(WORKSPACE)) {
                        changedProjects.addAll(projects);
                        service.refresh = executor.schedule(this::refreshChanged, 5, TimeUnit.SECONDS);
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
        if (config.index(WORKSPACE).summary() == null) { return null; }
        var projectNames = host.workspaceProjects();
        synchronized (service) {
            if (service.draining || paused.contains(WORKSPACE)) { return null; }
            return enqueue(projectNames, false, true, false);
        }
    }

    /** What a start downloads before indexing; empty unless the built-in engine still lacks files. */
    SidecarEmbeddingProvider.DownloadPlan downloadPlan() {
        return vectors != null && vectors.provider instanceof SidecarEmbeddingProvider sidecar
            ? sidecar.downloadPlan() : SidecarEmbeddingProvider.DownloadPlan.NONE;
    }

    Submission request(boolean clear, boolean force, boolean download)
    {
        if (!startupSettings.enabled()) { throw new IllegalStateException("Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED"); }
        List<String> projectNames = clear ? List.of() : host.workspaceProjects();
        synchronized (service) {
            paused.remove(WORKSPACE);
            return place(projectNames, clear, false, force, download);
        }
    }

    private String enqueue(List<String> projectNames, boolean clear, boolean automatic, boolean force)
    {
        synchronized (service) {
            return place(projectNames, clear, automatic, force, false).jobId();
        }
    }

    private Submission place(List<String> projectNames, boolean clear, boolean automatic, boolean force,
        boolean download)
    {
        synchronized (service) {
            if (service.draining) { throw new IllegalStateException("Semantic indexing is stopping"); }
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
            service.fireChanged();
            return new Submission(job.id, Placement.started, null, false);
        }
    }

    /** Why a request is refused while a job runs and either one clears the index: names the job and its queued follow-up. */
    private static String runningMessage(Job previous) {
        Job queuedNext = previous.followUp.get();
        String queued = queuedNext == null || queuedNext.stopping() ? "" : ", then " + queuedNext.id;
        return "An index job is running (" + previous.id + queued + "); cancel it and wait before retrying.";
    }

    /** Queues an explicit pass after the running one, or widens the one already queued. */
    private Submission queueExplicit(Job previous, List<String> projectNames, boolean force, boolean download)
    {
        synchronized (service) {
            // A cancelled follow-up still drains from the executor; a new request needs its own job.
            Job queuedNext = previous.followUp.get();
            if (queuedNext == null || queuedNext.stopping()) {
                queuedNext = new Job(WORKSPACE, projectNames, false, unavailable, false, force, download);
                previous.followUp.set(queuedNext);
                register(queuedNext);
                previous.progress("Explicit indexing queued: " + queuedNext.id);
                service.fireChanged();
            } else {
                if (force) { queuedNext.force = true; }
                if (download) { queuedNext.download = true; }
            }
            return new Submission(queuedNext.id, Placement.queued, previous.id, true);
        }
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
            settingsSnapshot.set(service.effectiveSettings());
            synchronized (service) {
                if (!job.clear) {
                    job.changedFolderFiles = Set.copyOf(changedFolderFiles);
                    changedFolderFiles.clear();
                }
            }
            // Recorded before anything can stop or fail, a cancel in the queue included.
            if (job.force) { config.index(job.base).requireFullRead(); }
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
            message = failureReason(e);
            if (e instanceof Error error) { throw error; }
        } finally {
            finishJob(job, result, message);
            settingsSnapshot.remove();
            service.fireChanged();
        }
        if (!job.clear && !job.stopping() && vectors != null) { pruneCacheAfter(job); }
    }

    /** Clears or rebuilds the job's index under its project lock; true when it cleared the index. */
    private boolean indexUnderLock(Job job) throws IOException {
        var index = config.index(job.base);
        try (var lock = index.new ProjectLock()) {
            if (job.clear) {
                synchronized (ioLock) { index.staging().clear(); index.clear(); }
                index.fullReadDone();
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
        synchronized (service) {
            job.closePrior();
            if (result != State.DONE) { changedFolderFiles.addAll(job.changedFolderFiles); }
            job.changedFolderFiles = Set.of();
            job.finish(result, message);
            if (result == State.DONE && !job.clear && !job.automatic && !job.stopping() && !service.draining
                && vectors != null && job.vectorError == null && job.vectorCount.get() > 0) {
                try { vectors.provider.prewarmQuery(); }
                catch (RuntimeException e) { job.progress("Query pre-warm deferred: " + failureReason(e)); }
            }
            Job queuedNext = job.followUp.get();
            if (queuedNext != null) { active.replace(job.base, job, queuedNext); }
            else { active.remove(job.base, job); }
            // Scheduled only now: a refresh while this job is still active would merge into it and be lost.
            // Files saved during the run joined it after its snapshot; they still need their own pass.
            boolean savedDuringRun = result == State.DONE && !job.clear && !changedFolderFiles.isEmpty();
            if (job.recheckMembership || savedDuringRun) { service.changed(Set.of(WORKSPACE)); }
        }
    }

    /** Prunes the vector cache after a run; a failure is noted on the job. */
    private void pruneCacheAfter(Job job) {
        try { cache.automaticPrune(); }
        catch (IOException e) { job.progress("Cache maintenance deferred: " + failureReason(e)); }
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

    /** Rebuilds the job's index; see {@link IndexRebuild}. */
    private void rebuild(Job job) throws IOException {
        new IndexRebuild(service).rebuild(job);
    }

    private static boolean retryStampMoved(FolderCorpus.Scan scan, Map<String, String> details) {
        return scan.files().stream().anyMatch(file -> FolderCorpus.transientProblem(details.getOrDefault(
            FILE_PROBLEM + file.address(), "")) && details.containsKey(FILE_STAMP + file.address())
            && !file.stamp().equals(details.get(FILE_STAMP + file.address())));
    }

    void refreshFolders() {
        String base = WORKSPACE;
        try {
            synchronized (service) {
                if (service.draining || !active.isEmpty()) { return; }
                if (paused.contains(base)) { return; }
            }
            String busy = busyReason();
            synchronized (service) {
                // Skips at most one tick: the next one is past the deferral bound.
                if (folderDeferral.next(clock.getAsLong(), busy != null) > 0) { return; }
            }
            var projectNames = host.workspaceProjects();
            var manifest = config.index(base).summary();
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
        var configured = config.configuredFolders(source);
        var scan = FolderCorpus.scan(host, projectNames, source, configured, () -> folderRefreshStopping(base), folderWalker);
        if (folderRefreshStopping(base)) { return true; }
        boolean changed = !scan.stamp().equals(manifest.data().get(source + STAMP))
            || !configured.isEmpty() && !config.folderConfig(source, projectNames).equals(manifest.data().get(source + CONFIG));
        boolean retry = !manifest.data().getOrDefault(source + RETRY_SET,
            sourceCount(manifest.data(), source, RETRY) > 0 ? "legacy" : "").isEmpty();
        boolean exhausted = Boolean.parseBoolean(manifest.data().get(source + ":retryExhausted"));
        boolean settled = Boolean.parseBoolean(manifest.data().get(source + RETRY_SETTLED_CANDIDATE));
        // Older exhausted manifests already have both observations:
        // the attempted per-file stamps and the adopted end-walk stamp.
        if (!changed && retry && exhausted && !manifest.data().containsKey(source + RETRY_SETTLED_CANDIDATE)) {
            var details = config.index(base).manifest();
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
        synchronized (service) {
            if (folderRefreshStopping(base)) { return; }
            long now = clock.getAsLong();
            Long last = lastFolderRefresh.get(base);
            if (last == null || now - last >= FOLDER_REFRESH_INTERVAL_MS) {
                enqueue(projectNames, false, true, false);
                lastFolderRefresh.put(base, now);
            }
        }
    }

    private boolean folderRefreshStopping(String base) {
        synchronized (service) {
            return service.draining || !active.isEmpty() || paused.contains(base);
        }
    }

    /** The outcome of a cancel request: stop requested, too late during publication, or already finished. */
    static Outcome cancelOutcome(boolean changed, boolean publishing) {
        if (changed) { return Outcome.TERMINATION_REQUESTED; }
        return publishing ? Outcome.ALREADY_COMMITTED : Outcome.ALREADY_TERMINAL;
    }

    /** What a cancel request tells the caller, matching its outcome. */
    static String cancelMessage(Job job, boolean changed, boolean publishing) {
        if (changed) {
            return job.clear ? "Clear cancellation requested; a completed clear is not undone." : "Stopping after the current module and checkpointing.";
        }
        return publishing ? "Generation publication can no longer be cancelled; the job stops right after it." : "Job already finished.";
    }
}
