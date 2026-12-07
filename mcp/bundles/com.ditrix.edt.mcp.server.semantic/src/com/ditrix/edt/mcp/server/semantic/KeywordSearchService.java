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
import java.util.concurrent.ScheduledExecutorService;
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
    private final VectorSession vectors;
    private final String providerReason;
    private final VectorCache cache;
    private final PhaseProgress unavailable;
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
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final SemanticHost.Registration jobSource;
    private final SemanticHost.Registration preDrain;
    private boolean draining;
    private final Set<String> changedProjects = new java.util.HashSet<>();
    private final Set<String> paused = new java.util.HashSet<>();
    private java.util.concurrent.ScheduledFuture<?> refresh;

    synchronized void changed(Set<String> projects) {
        if (draining || !settings.enabled()) { return; }
        changedProjects.addAll(projects);
        if (refresh != null) { refresh.cancel(false); }
        refresh = executor.schedule(this::refreshChanged, 2, TimeUnit.SECONDS);
    }

    private void refreshChanged() {
        Set<String> projects;
        synchronized (this) {
            projects = Set.copyOf(changedProjects);
            changedProjects.clear();
        }
        for (String project : projects) {
            try { autoRefresh(project); }
            catch (RuntimeException | IOException e) {
                // The next explicit status/start remains available if a project is closed or removed.
            }
        }
    }

    String autoRefresh(String project) throws IOException {
        List<String> family;
        try { family = host.configurationProjects(project); }
        catch (RuntimeException e) {
            String base = KeywordIndex.previouslyIndexedBase(root, project);
            if (base == null || base.equals(project)) { return null; }
            family = host.configurationProjects(base);
        }
        if (index(family.get(0)).manifest() == null) { return null; }
        synchronized (this) {
            if (draining || paused.contains(family.get(0))) { return null; }
            return enqueue(family, false, true);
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
        this.clock = clock;
        cache = new VectorCache(settings.cachePath());
        vectors = selection.provider() == null ? null : new VectorSession(selection.provider(), cache);
        providerReason = selection.reason();
        unavailable = new PhaseProgress(providerReason.isBlank() ? "Warming up" : providerReason, null, null, null);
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
        synchronized (this) {
            paused.remove(family.get(0));
            return enqueue(family, clear, false);
        }
    }

    private synchronized String enqueue(List<String> family, boolean clear, boolean automatic)
    {
        if (draining) { throw new IllegalStateException("Semantic indexing is stopping"); }
        String base = family.get(0);
        Job previous = active.get(base);
        if (previous != null) {
            if (!clear && !previous.clear) { return previous.id; }
            throw new IllegalStateException("An index job is running; cancel it and wait before retrying.");
        }
        Job job = new Job(base, family, clear, unavailable, automatic);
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
                        queryProblems.remove(job.base);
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
        manifest.put("base", job.base);
        manifest.put("scope", settings.scope().name());
        manifest.put("generation", UUID.randomUUID().toString());
        manifest.put("total", Integer.toString(total));
        if (job.stopping()) { return; }
        job.rate = new IndexRate(clock, total);
        int processed = 0, skipped = 0;
        var previousManifest = index(job.base).manifest();
        boolean existing = previousManifest != null;
        if (vectors != null) {
            try {
                cache.register(root);
                vectors.check();
                manifest.put("vectorIdentity", vectors.generationIdentity());
                manifest.put("canaryTexts", String.join("\n", VectorSession.CANARIES));
                manifest.put("canaries", vectors.canaryHeader());
                job.vectorRate = new IndexRate(clock, total);
            } catch (IOException e) { job.vectorError = e.getMessage(); }
        } else { job.vectorError = providerReason; }
        var pending = new ArrayList<MethodDocument>();
        var fingerprints = new LinkedHashMap<ModuleAddress, SemanticHost.ModuleFingerprint>();
        var recent = new LinkedHashMap<ModuleAddress, SemanticHost.ModuleFingerprint>();
        boolean checkRemoteCap = job.automatic && vectors != null && vectors.provider.remote();
        Map<String, String> previousHashes = checkRemoteCap && existing
            && java.util.Objects.equals(previousManifest.data().get("vectorIdentity"), manifest.get("vectorIdentity"))
            ? index(job.base).embedHashes() : Map.of();
        try (var build = index(job.base).new Build()) {
            if (!existing) { checkpoint(build, manifest, job, processed, skipped, false); }
            outer: for (var entry : projects.entrySet()) {
                var project = entry.getKey();
                var modules = entry.getValue();
                for (String path : modules.paths()) {
                    if (job.stopping()) { break outer; }
                    if (!settings.scope().includes(MethodExtractor.kind(path))) { continue; }
                    long added = 0;
                    var address = new ModuleAddress(project, path);
                    var fingerprint = host.moduleFingerprint(project, path);
                    var module = host.loadModule(project, path);
                    if (fingerprint != null && (module == null
                        || !fingerprint.sourceTextHash().equals(MethodExtractor.sourceHash(module))
                        || !fingerprint.equals(host.moduleFingerprint(project, path)))) {
                        module = null;
                    }
                    if (fingerprint != null && module != null) {
                        fingerprints.put(address, fingerprint);
                        recent.put(address, fingerprint);
                        manifest.put("fingerprint:" + project + "/" + path,
                            fingerprint.sourceBytesHash() + ":" + fingerprint.metadataHash());
                    }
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
                            if (settings.scope().includes(method)) { pending.add(method); added++; }
                        }
                    }
                    job.rate.moduleCompleted(added);

                    processed++;
                    if (!checkRemoteCap && (processed % CHECKPOINT_MODULES == 0 || pending.size() >= 256)) {
                        flush(build, pending, manifest, job, processed);
                        if (!existing) {
                            verifyFingerprints(recent);
                            checkpoint(build, manifest, job, processed, skipped, false);
                            recent.clear();
                        }
                    }
                }
            }
            if (checkRemoteCap && !job.stopping()) {
                long dirty = 0, chars = 0;
                for (var method : pending) {
                    if (!MethodExtractor.hash(method.embedText()).equals(previousHashes.get(method.key()))) {
                        dirty++; chars += method.embedText().length();
                    }
                }
                if (dirty > settings.remoteDirtyCap()) {
                    synchronized (this) { paused.add(job.base); }
                    job.stop("Remote embedding paused: " + dirty + " dirty documents (approximately "
                        + Math.round(chars / 3.0) + " tokens); confirm with semantic_index action=start");
                    return;
                }
            }
            flush(build, pending, manifest, job, processed);
            if (vectors != null && existing && job.vectorError != null
                && Long.parseLong(previousManifest.data().getOrDefault("vectorCount", "0")) > 0) {
                job.stop("Vector indexing stopped: " + job.vectorError + "; previous generation retained");
                return;
            }
            if (!existing || !job.stopping() && skipped == 0) {
                verifyFingerprints(job.stopping() ? recent : fingerprints);
                if (!job.stopping()) {
                    if (!host.configurationProjects(job.base).equals(job.family)) {
                        throw new IOException("Configuration membership changed during indexing; retry");
                    }
                    for (var entry : projects.entrySet()) {
                        if (!entry.getValue().equals(host.enumerateModules(entry.getKey()))) {
                            throw new IOException("Module enumeration changed during indexing; retry");
                        }
                    }
                }
                checkpoint(build, manifest, job, processed, skipped, !job.stopping());
            }
        }
    }

    private record ModuleAddress(String project, String path) { }

    private void verifyFingerprints(Map<ModuleAddress, SemanticHost.ModuleFingerprint> fingerprints) throws IOException {
        for (var e : fingerprints.entrySet()) {
            if (!e.getValue().equals(host.moduleFingerprint(e.getKey().project(), e.getKey().path()))) {
                throw new IOException("Saved module changed during indexing; retry: " + e.getKey().path());
            }
        }
    }

    private void flush(KeywordIndex.Build build, List<MethodDocument> pending, Map<String, String> manifest, Job job, int processed)
        throws IOException
    {
        long before = job.embedded;
        for (int start = 0; start < pending.size(); start += settings.embeddingBatchSize()) {
            var batch = pending.subList(start, Math.min(start + settings.embeddingBatchSize(), pending.size()));
            VectorSession.Batch result = null;
            if (job.vectorError == null && !job.stopping()) {
                try {
                    result = vectors.documents(batch.stream().map(MethodDocument::embedText).toList());
                    job.cacheHits += result.hits();
                    job.embedded += result.embedded();
                    job.vectorCount += batch.size();
                } catch (IOException e) {
                    job.vectorError = e.getMessage();
                    job.progress("Vector indexing stopped: " + job.vectorError);
                }
            }
            for (int i = 0; i < batch.size(); i++) {
                var method = batch.get(i);
                build.add(method, result == null ? null : result.vectors().get(i),
                    result == null ? null : vectors.key(method.embedText()),
                    manifest.getOrDefault("fingerprint:" + method.project() + "/" + method.path(), ""));
            }
        }
        if (job.vectorRate != null && job.vectorError == null) {
            job.vectorRate.modulesCompleted(processed - job.vectorModules, job.embedded - before);
            job.vectorModules = processed;
        }
        pending.clear();
        manifest.put("vectorCount", Long.toString(job.vectorCount));
        manifest.put("cacheHits", Long.toString(job.cacheHits));
        manifest.put("embedded", Long.toString(job.embedded));
        if (job.vectorError != null) { manifest.put("vectorReason", job.vectorError); }
    }

    private void checkpoint(KeywordIndex.Build build, Map<String, String> manifest, Job job,
        int processed, int skipped, boolean complete) throws IOException
    {
        if (job.vectorError == null && manifest.containsKey("vectorIdentity")) {
            try { vectors.requireCurrentEpoch(manifest.get("vectorIdentity")); }
            catch (IOException e) { job.vectorError = e.getMessage(); }
        }
        if (job.vectorError != null) { manifest.put("vectorReason", job.vectorError); }
        manifest.put("processed", Integer.toString(processed));
        manifest.put("skipped", Integer.toString(skipped));
        manifest.put("complete", Boolean.toString(complete && skipped == 0));
        manifest.put("reason", job.stopping() ? job.stopReason : skipped > 0 ? "Some modules were unavailable" : "");
        synchronized (ioLock) { build.checkpoint(manifest); }
        queryProblems.remove(job.base);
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
        return new IndexStatus(coverage(manifest, job, null, family, null),
            job != null && job.state == State.RUNNING ? job.id : null);
    }

    @Override public SearchResult search(SearchRequest request)
    {
        var family = host.configurationProjects(request.projectName());
        String base = family.get(0);
        Job job = coverageJob(base);
        KeywordIndex.Manifest manifest;
        KeywordIndex.Page page;
        String route = null;
        var index = index(base);
        try {
            synchronized (ioLock) { manifest = index.manifest(); }
            float[] queryVector = null;
            boolean hybrid = false;
            if (settings.enabled() && manifest != null && vectors != null &&
                manifest.data().containsKey("vectorIdentity") &&
                !manifest.data().containsKey("vectorReason") &&
                Long.parseLong(manifest.data().getOrDefault("vectorCount", "0")) > 0) {
                String script = KeywordIndex.queryScript(request.query());
                String code = manifest.data().getOrDefault("lang:" + base, "");
                String codeScript = "Russian".equalsIgnoreCase(code) || "ru".equalsIgnoreCase(code) ? "ru" : "en";
                hybrid = script.equals(codeScript);
                try {
                    cache.register(root);
                    queryVector = vectors.query(request.query(), manifest.data().get("vectorIdentity"), manifest.data().get("canaries"));
                    route = (hybrid ? "Hybrid (RRF)" : "Dense (KNN)") + "; query script " + script + ", code script " + codeScript;
                    queryProblems.remove(base);
                } catch (IOException e) {
                    route = "Keyword-only (BM25): " + e.getMessage() + "; query script " + script + ", code script " + codeScript
                        + "; requested route " + (hybrid ? "hybrid" : "dense");
                    queryProblems.put(base, route);
                }
            }
            synchronized (ioLock) {
                var current = index.manifest();
                if (queryVector != null && (current == null || !java.util.Objects.equals(
                    current.data().get("generation"), manifest.data().get("generation")))) {
                    queryVector = null;
                    route = "Keyword-only (BM25): generation changed during query; retry";
                }
                manifest = current;
                page = settings.enabled() && manifest != null ? index.search(request, Set.copyOf(family), queryVector, hybrid)
                    : new KeywordIndex.Page(0, List.of());
            }
        } catch (IOException e) { throw new IllegalStateException("Cannot search semantic index", e); }
        return new SearchResult(coverage(manifest, job, request, family, route), page.total(), page.hits());
    }

    private Coverage coverage(KeywordIndex.Manifest manifest, Job job, SearchRequest request, List<String> family, String route)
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
        String mode = route != null ? route : queryProblems.containsKey(family.get(0)) ? queryProblems.get(family.get(0))
            : vectors == null ? "Keyword-only (BM25): " + providerReason
            : data.containsKey("vectorReason") ? "Keyword-only (BM25): " + data.get("vectorReason")
            : data.containsKey("vectorIdentity") && !data.get("vectorIdentity").startsWith(vectors.identity + ":")
                ? "Keyword-only (BM25): vector generation belongs to another provider identity"
            : Long.parseLong(data.getOrDefault("vectorCount", "0")) > 0 ? "Vector generation available; language-routed hybrid/dense"
            : "Keyword-only (BM25): no vector generation ready";
        if (request != null && route == null) {
            String script = KeywordIndex.queryScript(request.query());
            String language = languages.get(family.get(0));
            if (language != null) {
                String codeScript = "Russian".equalsIgnoreCase(language) || "ru".equalsIgnoreCase(language) ? "ru" : "en";
                mode += "; query script " + script + ", code script " + codeScript
                    + "; requested route " + (script.equals(codeScript) ? "hybrid" : "dense");
            }
        }
        String message = settings.enabled() ? mode + ". "
            + (manifest == null ? "" : "Generation " + data.get("generation") + "; "
                + (total == 0 ? 100 : processed * 100 / total) + "% modules processed; "
                + data.getOrDefault("vectorCount", "0") + "/" + manifest.count() + " methods have vectors; snapshot, reindex to refresh. ")
            + reason : "Semantic search disabled by EDT_MCP_SEMANTIC_ENABLED.";
        PhaseProgress keyword = job != null && job.state == State.RUNNING
            ? job.phase() : new PhaseProgress(readiness.name(), null, readiness == Readiness.ready ? 0L : null,
                readiness == Readiness.ready ? 0L : null);
        return new Coverage(readiness, List.of(
            new SourceCoverage(Source.methods, scope, manifest == null ? 0 : manifest.count(),
                Math.max(0, total - processed), skipped, detail),
            new SourceCoverage(Source.documentation, "not supported", 0, 0, 0, "Not supported by this feature version"),
            new SourceCoverage(Source.tests, "not supported", 0, 0, 0, "Not supported by this feature version")), message, languages, keyword, job != null && job.state == State.RUNNING ? job.vectorPhase()
                    : vectors == null ? unavailable : new PhaseProgress(
                        data.getOrDefault("vectorReason", data.containsKey("vectorIdentity") ? "Checkpointed" : "Not indexed"),
                        null, null, null, Long.parseLong(data.getOrDefault("embedded", "0")),
                        Long.parseLong(data.getOrDefault("cacheHits", "0"))));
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
        if (refresh != null) { refresh.cancel(false); }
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
        final boolean automatic;
        final long started = System.currentTimeMillis();
        final CountDownLatch finished = new CountDownLatch(1);
        final List<Progress> progress = new ArrayList<>();
        volatile State state = State.RUNNING;
        volatile IndexRate rate;
        volatile IndexRate vectorRate;
        volatile String vectorError;
        volatile long vectorCount, embedded, cacheHits;
        int vectorModules;
        final PhaseProgress unavailable;
        volatile String stopReason;
        long completed;
        String error;

        Job(String base, List<String> family, boolean clear, PhaseProgress unavailable, boolean automatic)
        {
            this.base = base; this.family = List.copyOf(family); this.clear = clear; this.unavailable = unavailable; this.automatic = automatic;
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

        PhaseProgress vectorPhase() {
            if (vectorRate == null) { return vectorError == null ? unavailable :
                new PhaseProgress(vectorError, null, null, null); }
            var phase = vectorRate.snapshot();
            return new PhaseProgress(vectorError == null ? phase.state() : vectorError,
                phase.documentsPerSecond(), phase.estimatedRemainingDocuments(),
                vectorError == null ? phase.etaSeconds() : null, embedded, cacheHits);
        }

        String phaseMessage()
        {
            return "Keyword: " + phase().describe() + "; Vector: " + vectorPhase().describe();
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
