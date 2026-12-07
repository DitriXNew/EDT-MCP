// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

final class KeywordSearchService implements SemanticSearchService, SemanticJobSource, AutoCloseable
{
    private static final int CHECKPOINT_MODULES = 16;
    private final SemanticHost host;
    private final Path root;
    private final SemanticSettings settings;
    private final LongSupplier clock;
    private static final PhaseProgress VECTOR_PROGRESS = new PhaseProgress("Not supported", null, null, null);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "EDT semantic indexing");
        thread.setDaemon(true);
        return thread;
    });
    private final Object ioLock = new Object();
    private final Map<String, Job> active = new HashMap<>();
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final SemanticHost.Registration jobSource;
    private final SemanticHost.Registration preDrain;
    private boolean draining;

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings)
    {
        this(host, root, settings, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    KeywordSearchService(SemanticHost host, Path root, SemanticSettings settings, LongSupplier clock)
    {
        this.clock = clock;
        this.host = host;
        this.root = root;
        this.settings = settings;
        jobSource = host.registerJobSource(this);
        try { preDrain = host.registerPreDrain(this::drain); }
        catch (RuntimeException e) { jobSource.close(); executor.shutdown(); throw e; }
    }

    @Override public String start(String project) { return submit(project, false); }
    @Override public String reindex(String project) { return submit(project, false); }
    @Override public String clearIndex(String project) { return submit(project, true); }

    private String submit(String project, boolean clear)
    {
        if (!settings.enabled()) { throw new IllegalStateException("Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED"); }
        List<String> family = host.configurationProjects(project);
        return enqueue(family, clear);
    }

    private synchronized String enqueue(List<String> family, boolean clear)
    {
        if (draining) { throw new IllegalStateException("Semantic indexing is stopping"); }
        String base = family.get(0);
        Job previous = active.get(base);
        if (previous != null) {
            if (!clear && !previous.clear) { return previous.id; }
            throw new IllegalStateException("An index job is running; cancel it and wait before retrying.");
        }
        Job job = new Job(base, family, clear);
        active.put(base, job);
        jobs.put(job.id, job);
        while (jobs.size() > 100) {
            var expired = jobs.values().stream().filter(j -> j.state != State.RUNNING).findFirst();
            if (expired.isEmpty()) { break; }
            jobs.remove(expired.get().id);
        }
        executor.execute(() -> run(job));
        return job.id;
    }

    private void run(Job job)
    {
        State result = State.DONE;
        String message = null;
        boolean cleared = false;
        try {
            if (job.stopping()) { result = State.CANCELLED; message = job.stopReason; return; }
            try (var lease = host.acquireLease(settings.maximumRun(),
                () -> job.stop("Maximum run time reached; resume with semantic_index action=start"))) {
                if (!job.stopping()) {
                    if (job.clear) {
                        synchronized (ioLock) { index(job.base).clear(); }
                        cleared = true;
                    } else { rebuild(job); }
                }
            }
            if (job.stopping() && !cleared) { result = State.CANCELLED; message = job.stopReason; }
        } catch (Exception | LinkageError e) {
            result = State.FAILED;
            message = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            synchronized (this) {
                job.finish(result, message);
                active.remove(job.base, job);
            }
        }
    }

    private void rebuild(Job job) throws IOException
    {
        var projects = new LinkedHashMap<String, SemanticHost.ProjectModules>();
        var manifest = new LinkedHashMap<String, String>();
        int total = 0;
        for (String project : job.family) {
            if (job.stopping()) { return; }
            var modules = host.enumerateModules(project);
            projects.put(project, modules);
            manifest.put("lang:" + project, modules.codeLanguage());
            total += (int) modules.paths().stream().filter(p -> settings.scope().includes(MethodExtractor.kind(p))).count();
        }
        manifest.put("scope", settings.scope().name());
        manifest.put("generation", UUID.randomUUID().toString());
        manifest.put("total", Integer.toString(total));
        if (job.stopping()) { return; }
        job.rate = new IndexRate(clock, total);
        int processed = 0, skipped = 0;
        try (var build = index(job.base).new Build()) {
            checkpoint(build, manifest, job, processed, skipped, false);
            outer: for (var entry : projects.entrySet()) {
                var project = entry.getKey();
                var modules = entry.getValue();
                for (String path : modules.paths()) {
                    if (job.stopping()) { break outer; }
                    if (!settings.scope().includes(MethodExtractor.kind(path))) { continue; }
                    long added = 0;
                    var module = host.loadModule(project, path);
                    if (module == null) {
                        skipped++;
                        job.progress("Could not load " + project + "/" + path);
                    } else {
                        List<MethodDocument> methods;
                        try { methods = MethodExtractor.extract(project, path, modules.codeLanguage(), modules.oldCommentFormat(), module); }
                        catch (IllegalArgumentException e) {
                            methods = List.of();
                            skipped++;
                            job.progress("Could not extract " + project + "/" + path + ": " + e.getMessage());
                        }
                        for (var method : methods) {
                            if (settings.scope().includes(method)) { build.add(method); added++; }
                        }
                    }
                    job.rate.moduleCompleted(added);
                    processed++;
                    if (processed % CHECKPOINT_MODULES == 0) {
                        checkpoint(build, manifest, job, processed, skipped, false);
                    }
                }
            }
            checkpoint(build, manifest, job, processed, skipped, !job.stopping());
        }
    }

    private void checkpoint(KeywordIndex.Build build, Map<String, String> manifest, Job job,
        int processed, int skipped, boolean complete) throws IOException
    {
        manifest.put("processed", Integer.toString(processed));
        manifest.put("skipped", Integer.toString(skipped));
        manifest.put("complete", Boolean.toString(complete && skipped == 0));
        manifest.put("reason", job.stopping() ? job.stopReason : skipped > 0 ? "Some modules were unavailable" : "");
        synchronized (ioLock) { build.checkpoint(manifest); }
        job.progress("Checkpoint: " + processed + "/" + manifest.get("total") + " modules; " + job.phaseMessage());
    }

    private KeywordIndex index(String project) { return new KeywordIndex(root, project); }

    private synchronized Job coverageJob(String base)
    {
        Job current = active.get(base);
        if (current != null) { return current; }
        Job latest = null;
        for (var job : jobs.values()) {
            if (job.base.equals(base)) { latest = job; }
        }
        return latest != null && !latest.clear && latest.state != State.DONE ? latest : null;
    }

    @Override public IndexStatus status(String project)
    {
        var family = host.configurationProjects(project);
        String base = family.get(0);
        Job job = coverageJob(base);
        KeywordIndex.Manifest manifest;
        synchronized (ioLock) {
            try { manifest = index(base).manifest(); }
            catch (IOException e) { throw new IllegalStateException("Cannot read semantic manifest", e); }
        }
        return new IndexStatus(coverage(manifest, job, null, family),
            job != null && job.state == State.RUNNING ? job.id : null);
    }

    @Override public SearchResult search(SearchRequest request)
    {
        var family = host.configurationProjects(request.projectName());
        String base = family.get(0);
        Job job = coverageJob(base);
        KeywordIndex.Manifest manifest;
        KeywordIndex.Page page;
        synchronized (ioLock) {
            try {
                var index = index(base);
                manifest = index.manifest();
                page = settings.enabled() && manifest != null ? index.search(request, Set.copyOf(family))
                    : new KeywordIndex.Page(0, List.of());
            } catch (IOException e) { throw new IllegalStateException("Cannot search semantic index", e); }
        }
        return new SearchResult(coverage(manifest, job, request, family), page.total(), page.hits());
    }

    private Coverage coverage(KeywordIndex.Manifest manifest, Job job, SearchRequest request, List<String> family)
    {
        var data = manifest == null ? Map.<String, String>of() : manifest.data();
        var languages = new LinkedHashMap<String, String>();
        data.forEach((key, value) -> { if (key.startsWith("lang:")) { languages.put(key.substring(5), value); } });
        long total = Long.parseLong(data.getOrDefault("total", "0"));
        long processed = Long.parseLong(data.getOrDefault("processed", "0"));
        long skipped = Long.parseLong(data.getOrDefault("skipped", "0"));
        var readiness = !settings.enabled() ? Readiness.stopped
            : job != null && job.state == State.RUNNING ? Readiness.indexing
            : job != null && job.state != State.DONE ? Readiness.stopped
            : manifest == null ? Readiness.notIndexed
            : Boolean.parseBoolean(data.get("complete")) ? Readiness.ready : Readiness.stopped;
        String scope = data.getOrDefault("scope", settings.scope().name());
        String detail = "Snapshot of configuration and open extensions; indexed counts methods, pending/skipped count modules.";
        if (request != null && ("DEFAULT".equals(scope) && request.moduleKinds().contains(ModuleKind.form)
            || !"ALL".equals(scope) && request.visibility() == Visibility.all)) {
            detail += " Requested scope includes methods outside the indexed scope.";
        }
        var missing = family.stream().filter(p -> !languages.containsKey(p)).toList();
        var removed = languages.keySet().stream().filter(p -> !family.contains(p)).toList();
        if (manifest != null && (!missing.isEmpty() || !removed.isEmpty())) {
            detail += " Configuration membership changed; reindex. Not indexed: " + missing + "; no longer included: " + removed + ".";
            if (readiness == Readiness.ready) { readiness = Readiness.stopped; }
        }
        if (!scope.equals(settings.scope().name())) {
            detail += " Configured scope changed; reindex to apply it.";
            if (readiness == Readiness.ready) { readiness = Readiness.stopped; }
        }
        languages.keySet().retainAll(family);
        for (String project : missing) {
            try {
                String language = host.codeLanguage(project);
                if (language != null) { languages.put(project, language); }
                else { detail += " Code language unavailable for " + project + "."; }
            } catch (RuntimeException e) {
                detail += " Code language unavailable for " + project + ": " + e.getMessage() + ".";
            }
        }
        String reason = data.getOrDefault("reason", "");
        if (job != null && job.stopping()) { reason = job.stopReason; }
        else if (job != null && job.state == State.FAILED) { reason = job.error; }
        if (readiness == Readiness.stopped && reason.isEmpty()) {
            reason = "Stopped at the last committed checkpoint; resume with semantic_index action=start.";
        }
        String message = settings.enabled() ? "Keyword-only (BM25; embedding search is not supported by this feature version). "
            + (manifest == null ? "" : "Generation " + data.get("generation") + "; "
                + (total == 0 ? 100 : processed * 100 / total) + "% modules processed; snapshot, reindex to refresh. ")
            + reason : "Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED.";
        PhaseProgress keyword = job != null && job.state == State.RUNNING
            ? job.phase() : new PhaseProgress(readiness.name(), null, readiness == Readiness.ready ? 0L : null,
                readiness == Readiness.ready ? 0L : null);
        return new Coverage(readiness, List.of(
            new SourceCoverage(Source.methods, scope, manifest == null ? 0 : manifest.count(),
                Math.max(0, total - processed), skipped, detail),
            new SourceCoverage(Source.documentation, "not supported", 0, 0, 0, "Not supported by this feature version"),
            new SourceCoverage(Source.tests, "not supported", 0, 0, 0, "Not supported by this feature version")), message, languages, keyword, VECTOR_PROGRESS);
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
        boolean changed = job.stop("Cancelled by user");
        return new Cancellation(changed ? Outcome.TERMINATION_REQUESTED : Outcome.ALREADY_TERMINAL,
            job.snapshot(), changed ? (job.clear ? "Clear cancellation requested; a completed clear is not undone."
                : "Stopping after the current module and checkpointing.") : "Job already finished.");
    }

    private synchronized void drain()
    {
        draining = true;
        active.values().forEach(j -> j.stop("Host is shutting down"));
        // Signal only: the worker owns checkpoint I/O and lease confirmation.
        executor.shutdown();
    }

    @Override public void close()
    {
        drain();
        preDrain.close();
        jobSource.close();
    }

    private static final class Job
    {
        final String id = UUID.randomUUID().toString();
        final String base;
        final List<String> family;
        final boolean clear;
        final long started = System.currentTimeMillis();
        final CountDownLatch finished = new CountDownLatch(1);
        final List<Progress> progress = new ArrayList<>();
        volatile State state = State.RUNNING;
        volatile IndexRate rate;
        volatile String stopReason;
        long completed;
        String error;

        Job(String base, List<String> family, boolean clear)
        {
            this.base = base; this.family = List.copyOf(family); this.clear = clear;
            progress("Queued: " + base);
        }

        synchronized void progress(String message)
        {
            if (progress.size() >= 100) { progress.remove(0); }
            progress.add(new Progress(System.currentTimeMillis(), message));
        }

        PhaseProgress phase()
        {
            var current = rate;
            var phase = current == null ? new PhaseProgress(clear ? "Clearing" : "Warming up (enumerating modules)", null, null, null)
                : current.snapshot();
            return stopping() ? new PhaseProgress("Stopping", phase.documentsPerSecond(),
                phase.estimatedRemainingDocuments(), null) : phase;
        }

        String phaseMessage()
        {
            return "Keyword: " + phase().describe() + "; Vector: " + VECTOR_PROGRESS.state();
        }

        boolean stopping() { return stopReason != null; }

        synchronized boolean stop(String reason)
        {
            if (state != State.RUNNING) { return false; }
            if (stopReason == null) { stopReason = reason; progress(reason); }
            return true;
        }

        synchronized void finish(State terminal, String error)
        {
            this.error = error;
            completed = System.currentTimeMillis();
            state = terminal;
            finished.countDown();
        }

        void waitForFinish(long waitMillis)
        {
            try { finished.await(Math.max(0, waitMillis), TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

        synchronized Snapshot snapshot()
        {
            var entries = new ArrayList<>(progress);
            if (state == State.RUNNING && !clear) {
                entries.add(new Progress(System.currentTimeMillis(), phaseMessage()));
            }
            return new Snapshot(id, "semantic_index", state, started, completed,
                (completed == 0 ? System.currentTimeMillis() : completed) - started, entries,
                state == State.DONE ? (clear ? "Index cleared" : "Index checkpointed")
                    : state == State.CANCELLED ? stopReason + ". Committed checkpoints remain searchable." : null,
                error, clear ? "Cancel clearing " + base + " before it begins; a completed clear is not undone."
                    : "Stop indexing " + base + " after the current module; committed checkpoints remain searchable.");
        }
    }
}

