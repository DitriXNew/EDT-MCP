// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;

final class SidecarEmbeddingProvider implements EmbeddingProvider, AutoCloseable {
    private static final String IDLE_UNLOADED = "idle-unloaded";
    private static final String EMBEDDING_STOPPED = "Embedding stopped";
    private static final String SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS = "Sidecar/model download in progress";
    private static final String QUERY_2 = "query";
    private static final String READY = "ready";
    private static final String TOKENIZE_FAILED = "tokenize_failed";
    private static final String EMBED = "embed";
    private static final String DEVICE = "device";

    private static final Duration MIN_QUERY_BUDGET = Duration.ofMillis(500);
    private static final Duration MIN_QUERY_STALL = Duration.ofSeconds(30);
    private static final int QUERY_STALL_BUDGET_MULTIPLIER = 3;
    private static final Duration STARTUP_POLL = Duration.ofMillis(200);
    private static final long BREAKER_WINDOW = Duration.ofMinutes(5).toMillis();
    private final List<String> command;
    private final SidecarStore sidecarStore;
    private final String configuredDevice;
    private final int gpuBatch;
    // Halved after each DirectML inference failure, for the rest of the EDT session; guarded by the bulk lock.
    private final AtomicInteger bulkBatch = new AtomicInteger();
    private volatile String bulkDevice = "", queryDevice = "CPU";
    private volatile String runtimeFallback = "", bulkRefusal = "";
    private final boolean windows;
    private final ModelStore store;
    private final Map<String, String> hashes;
    private final ProviderDescriptor descriptor;
    private final int sessions, intraThreads;
    private final Duration idle, bulkRequestTimeout;
    private final ScheduledExecutorService spawner = Executors.newSingleThreadScheduledExecutor(
        r -> SidecarProcess.daemon(r, "EDT sidecar parent"));
    private final ExecutorService queryStarter = Executors.newSingleThreadExecutor(
        r -> SidecarProcess.daemon(r, "EDT query sidecar startup"));
    private record QueryLease(long deadline, Duration budget, BooleanSupplier superseded) {}
    private final ThreadLocal<QueryLease> queryLease = new ThreadLocal<>();
    // Guarded by the query slot lock. The startup owns its own cancellation/timeout.
    private final AtomicReference<CompletableFuture<Void>> queryStartup = new AtomicReference<>();
    private final Slot bulk = new Slot(), query = new Slot();
    private final ThreadLocal<BooleanSupplier> cancellation = new ThreadLocal<>();
    private final ThreadLocal<Boolean> download = new ThreadLocal<>();
    private final Consumer<String> log, launchLog;
    private final LongSupplier clock, nanoClock;
    private volatile String querySlow = "";
    private final ArrayDeque<Long> failures = new ArrayDeque<>();
    private long breakerOpened;
    private volatile String breaker, identityProblem, state = "model missing", notice = "";
    private volatile boolean verified, preparing;
    private volatile boolean closed;
    private static final class CpuCanaryFailure extends IOException {
        private static final long serialVersionUID = 1L;

        CpuCanaryFailure(IOException cause) { super("Cannot validate DirectML against CPU: " + cause.getMessage(), cause); }
    }
    private static final class BulkRefused extends IOException {
        private static final long serialVersionUID = 1L;

        BulkRefused(String reason) { super(reason); }
    }
    private static final class BreakerOpen extends IOException {
        private static final long serialVersionUID = 1L;

        BreakerOpen(String reason) { super("Sidecar breaker open: " + reason); }
    }

    /**
     * The engine's shape: output dimension, bulk sessions, intra-op threads, how long an idle sidecar stays loaded,
     * and the bulk request timeout (120 s unless given).
     */
    record Engine(int dim, int sessions, int intraThreads, Duration idle, Duration bulkRequestTimeout) {
        Engine(int dim, int sessions, int intraThreads, Duration idle) {
            this(dim, sessions, intraThreads, idle, Duration.ofSeconds(120));
        }
    }

    /** Where warnings go, and where launch notes go (the warning log unless given). */
    record Logs(Consumer<String> log, Consumer<String> launchLog) {
        Logs(Consumer<String> log) { this(log, log); }
    }

    /** The wall clock in ms and the monotonic clock in ns ({@link System#nanoTime} unless given). */
    record Clocks(LongSupplier clock, LongSupplier nanoClock) {
        Clocks(LongSupplier clock) { this(clock, System::nanoTime); }
    }

    /** Where inference runs: the managed sidecar runtime (null when self-provided), the device and its GPU batch. */
    record Placement(SidecarStore sidecarStore, String device, int gpuBatch) {
        static final Placement CPU = new Placement(null, "cpu", 1);
    }

    SidecarEmbeddingProvider(List<String> command, boolean windows, ModelStore store, Engine engine, Logs logs,
        Clocks clocks) throws IOException {
        this(command, windows, store, engine, logs, clocks, Placement.CPU);
    }

    SidecarEmbeddingProvider(List<String> command, boolean windows, ModelStore store, Engine engine, Logs logs,
        Clocks clocks, Placement placement) throws IOException {
        this.bulkRequestTimeout = engine.bulkRequestTimeout();
        this.sidecarStore = placement.sidecarStore(); this.configuredDevice = placement.device();
        this.gpuBatch = placement.gpuBatch(); this.bulkBatch.set(placement.gpuBatch());
        this.nanoClock = clocks.nanoClock();
        this.command = List.copyOf(command); this.windows = windows; this.store = store;
        this.sessions = engine.sessions(); this.intraThreads = engine.intraThreads(); this.idle = engine.idle();
        this.log = logs.log(); this.launchLog = logs.launchLog(); this.clock = clocks.clock();
        hashes = store.supplied ? store.hashes() : store.expectedHashes();
        var base = ProviderDescriptor.USER2;
        descriptor = new ProviderDescriptor(base.model(), base.queryTemplate(), base.documentTemplate(),
            "mean+normalize;max_length=512;micro_batch=1", engine.dim(), engine.dim(), ModelStore.REVISION,
            SemanticHash.text(new TreeMap<>(hashes).toString()));
        if (sidecarStore != null && !sidecarStore.present()) { state = sidecarStore.missingReason(); }
        else if (store.present()) { state = IDLE_UNLOADED; }
        idleExecutor.scheduleWithFixedDelay(this::unloadIdle, 1, 1, TimeUnit.SECONDS);
    }

    /** The one-time download an explicit start performs before indexing. */
    record DownloadPlan(long modelBytes, long sidecarBytes, List<Path> folders, List<String> sources) {
        static final DownloadPlan NONE = new DownloadPlan(0, 0, List.of(), List.of());
        boolean empty() { return modelBytes + sidecarBytes == 0; }
    }
    DownloadPlan downloadPlan() {
        long model = store.missing().stream().mapToLong(ModelStore.Asset::size).sum();
        var archive = sidecarStore == null ? null : sidecarStore.pendingDownload();
        var folders = new ArrayList<Path>();
        var sources = new LinkedHashSet<String>();
        if (model > 0) { folders.add(store.directory); sources.add(store.source()); }
        if (archive != null) { folders.add(sidecarStore.directory()); sources.add(sidecarStore.source()); }
        return new DownloadPlan(model, archive == null ? 0 : archive.size(), List.copyOf(folders), List.copyOf(sources));
    }

    @Override public ProviderDescriptor descriptor() { return descriptor; }
    @Override public long queryGeneration() {
        var child = query.process.get();
        long generation = query.generation.get();
        return child != null && !child.alive() ? -generation : generation;
    }
    @Override public String unavailableReason() {
        refreshBreaker();
        if (breaker != null) { return "Sidecar breaker open: " + breaker; }
        if (identityProblem != null) { return identityProblem; }
        if (sidecarStore != null && !sidecarStore.present()) { return sidecarStore.missingReason(); }
        if (!store.present()) { return store.missingReason(); }
        if (!store.supplied && needsModelPreparation()) { return "Managed model corrupt; start indexing in EDT and confirm the repair download"; }
        return null;
    }

    @Override public String status() {
        refreshBreaker();
        var startup = queryStartup.get();
        return "builtin; model " + descriptor.model() + "; revision " + descriptor.revision()
            + "; file " + store.modelFile()
            + "; fingerprint " + hashes.get(store.modelFile()) + (verified ? " (verified)" : " (expected)")
            + "; sidecar " + (breaker == null ? state : "breaker open: " + breaker)
            + "; bulk " + bulk.phase() + "; query " + (startup != null && !startup.isDone() ? "starting" : query.phase())
            + (bulkDevice.isEmpty() ? "" : "; bulk device " + bulkDevice)
            + "; query device " + queryDevice
            + (runtimeFallback.isEmpty() ? "" : "; bulk fallback to CPU for this EDT session: " + runtimeFallback)
            + (bulkRefusal.isEmpty() ? "" : "; bulk refused for this EDT session: " + bulkRefusal)
            + (bulkBatch.get() < gpuBatch ? "; DirectML batch reduced to " + bulkBatch.get() + " for this EDT session" : "")
            + (notice.isEmpty() ? "" : "; " + notice)
            + (querySlow.isEmpty() ? "" : "; " + querySlow);
    }

    @Override public Runnable beginRun(BooleanSupplier cancelled) { return beginRun(cancelled, true); }

    @Override public Runnable beginRun(BooleanSupplier cancelled, boolean mayDownload) {
        cancellation.set(cancelled); download.set(mayDownload);
        return () -> { cancellation.remove(); download.remove(); };
    }

    private BooleanSupplier cancelled() {
        var current = cancellation.get();
        return () -> closed || (current != null && current.getAsBoolean());
    }

    @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
        return prepared(texts, Role.DOCUMENT, false, false);
    }

    @Override public List<float[]> embed(List<String> texts, Role role) throws IOException {
        return embedOn(texts, role, role == Role.QUERY, true);
    }

    boolean preparingModel() { return preparing; }

    boolean needsModelPreparation() {
        if (sidecarStore != null && !sidecarStore.present()) { return true; }
        if (store.supplied) { return false; }
        try { store.hashes(); return false; }
        catch (ModelStore.ModelUnavailable e) { return true; }
    }

    /** True when every missing part can be installed from verified local files, without the network. */
    boolean canPrepareLocally() {
        if (sidecarStore != null && !sidecarStore.present() && !sidecarStore.cachedArchive()) { return false; }
        if (store.supplied) { return true; }
        try { store.hashes(); return true; }
        catch (ModelStore.ModelUnavailable e) { return false; }
    }

    /** Installs missing parts from verified local files; fetches them only in a run that may download. */
    void prepareModel(Consumer<String> progress) throws ModelStore.ModelUnavailable {
        boolean fetch = Boolean.TRUE.equals(download.get());
        preparing = true;
        BooleanSupplier stop = cancelled();
        try {
            // Do not keep residents configured against a bundle being repaired.
            for (Slot slot : List.of(bulk, query)) {
                ModelStore.checkCancelled(stop);
                while (!slot.lock.tryLock(100, TimeUnit.MILLISECONDS)) { ModelStore.checkCancelled(stop); }
                try { slot.close(); } finally { slot.lock.unlock(); }
            }
            Consumer<String> update = s -> { state = s; progress.accept(s); };
            if (sidecarStore != null) { sidecarStore.ensure(fetch, true, stop, update); }
            store.ensure(fetch, stop, update);
            state = IDLE_UNLOADED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelStore.ModelUnavailable("Model preparation stopped", e);
        } catch (IOException e) {
            state = String.valueOf(e.getMessage());
            throw e instanceof ModelStore.ModelUnavailable failure ? failure
                : new ModelStore.ModelUnavailable(e.getMessage(), e);
        } finally { preparing = false; }
    }

    @Override public boolean queryLifecycleLease() { return true; }

    @Override public Runnable beginQuery(Duration timeout) throws IOException {
        return beginQuery(timeout, () -> false);
    }

    @Override public Runnable beginQuery(Duration timeout, BooleanSupplier superseded) throws IOException {
        long deadline = nanoClock.getAsLong() + timeout.toNanos();
        // Waiting for startup is never part of a leased inference budget.
        var startup = queryStartup.get();
        if (startup != null && !startup.isDone()) {
            throw startupOutcome(startup, deadline);
        }
        lockQuery(deadline, superseded);
        boolean leased = false;
        try {
            if (closed) { throw new QueryNotReady(EMBEDDING_STOPPED); }
            refreshBreaker();
            if (breaker != null) { throw new BreakerOpen(breaker); }
            if (identityProblem != null) { throw new ModelStore.ModelUnavailable(identityProblem); }
            if (preparing) { throw new ModelStore.ModelUnavailable(SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS); }
            if (query.alive() && isSettled(queryStartup.get())) {
                requireQueryBudget(deadline);
                queryLease.set(new QueryLease(deadline, timeout, superseded));
                leased = true;
                return () -> {
                    queryLease.remove();
                    query.last = clock.getAsLong();
                    query.lock.unlock();
                };
            }
            startup = startQueryIfNeeded(QUERY_2, true);
        } finally { if (!leased) { query.lock.unlock(); } }
        throw startupOutcome(startup, deadline);
    }

    private QueryNotReady startupOutcome(CompletableFuture<Void> startup, long deadline) throws IOException {
        try {
            startup.get(Math.min(remaining(deadline), STARTUP_POLL.toNanos()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw QueryNotReady.starting("Query sidecar is still starting; retry later");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QueryNotReady(EMBEDDING_STOPPED);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) { throw io; }
            if (e.getCause() instanceof Error fatal) {
                throw new QueryNotReady("Query startup aborted; retry later", fatal);
            }
            throw new IOException("Query sidecar startup failed", e.getCause());
        }
        return QueryNotReady.starting("Query sidecar ready; retry with a fresh budget");
    }

    private long requireQueryBudget(long deadline) throws QueryNotReady {
        long nanos = remaining(deadline);
        if (nanos < MIN_QUERY_BUDGET.toNanos()) {
            throw new QueryNotReady("Insufficient query budget; retry later");
        }
        return nanos;
    }

    private long remaining(long deadline) throws QueryNotReady {
        long nanos = deadline - nanoClock.getAsLong();
        if (nanos <= 0) { throw new QueryNotReady("Embedding query budget exhausted"); }
        return nanos;
    }

    private void lockQuery(long deadline, BooleanSupplier superseded) throws IOException {
        try {
            while (!query.lock.tryLock(Math.min(remaining(deadline), STARTUP_POLL.toNanos()), TimeUnit.NANOSECONDS)) {
                if (superseded.getAsBoolean()) { throw new QueryNotReady("Search superseded"); }
                var startup = queryStartup.get();
                if (startup != null && !startup.isDone()) { throw startupOutcome(startup, deadline); }
                if (deadline - nanoClock.getAsLong() <= 0) { throw new QueryNotReady("Query sidecar busy; retry later"); }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new QueryNotReady(EMBEDDING_STOPPED);
        }
    }

    @Override public boolean awaitQueryReady(Duration wait, BooleanSupplier superseded) {
        long end = nanoClock.getAsLong() + wait.toNanos();
        var startup = queryStartup.get();
        if (startup == null) { return false; }
        while (!startup.isDone()) {
            if (closed || superseded.getAsBoolean() || nanoClock.getAsLong() >= end) { return false; }
            try { startup.get(200, TimeUnit.MILLISECONDS); }
            catch (TimeoutException | ExecutionException e) { /* Polled again or reported below. */ }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return !startup.isCompletedExceptionally() && !closed;
    }

    // Both paths share the same guarded future and slot. A speculative startup
    // must never compete with an admitted query or count its own launch failure.
    @Override public void prewarmQuery() {
        if (closed || preparing) { return; }
        var startup = queryStartup.get();
        if (startup != null && !startup.isDone()) { return; }
        if (query.lock.tryLock()) {
            try { prewarmLocked(); } finally { query.lock.unlock(); }
        } else {
            // Idle unload or an admitted query may briefly own the lock.
            // Never block the indexing worker; retry the guarded check off-thread.
            queryStarter.execute(() -> {
                query.lock.lock();
                try { prewarmLocked(); } finally { query.lock.unlock(); }
            });
        }
    }

    private void prewarmLocked() {
        refreshBreaker();
        if (closed || preparing || breaker != null || identityProblem != null) { return; }
        if (query.alive()) {
            // A completed explicit bulk run is a new opportunity to use this resident.
            query.last = clock.getAsLong();
            return;
        }
        startQueryIfNeeded("prewarm", false);
    }

    private CompletableFuture<Void> startQueryIfNeeded(String trigger, boolean countFailures) {
        if (isSettled(queryStartup.get())) {
            var pending = new CompletableFuture<Void>();
            queryStartup.set(pending);
            queryStarter.execute(() -> startQuery(pending, trigger, countFailures));
        }
        return queryStartup.get();
    }

    private void startQuery(CompletableFuture<Void> startup, String trigger, boolean countFailures) {
        query.lock.lock();
        try {
            BooleanSupplier stop = () -> closed;
            ModelStore.checkCancelled(stop);
            refreshBreaker();
            if (breaker != null) { throw new BreakerOpen(breaker); }
            if (preparing) { throw new ModelStore.ModelUnavailable(SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS); }
            connect(query, true, stop, trigger);
            state = READY;
            startup.complete(null);
        } catch (IOException e) {
            processFailure(query, () -> closed, e, countFailures);
            if (closed) { state = IDLE_UNLOADED; }
            startup.completeExceptionally(e);
        } catch (Throwable e) { // NOSONAR fail the startup for its waiters; an Error is rethrown below
            try {
                processFailure(query, () -> closed, new IOException("Query startup failed: " + e, e), countFailures);
                if (closed) { state = IDLE_UNLOADED; }
            }
            finally { startup.completeExceptionally(e); }
            if (e instanceof Error fatal) { throw fatal; }
        } finally {
            try {
                if (!startup.isDone()) { startup.completeExceptionally(new IOException("Query startup aborted")); }
                query.last = clock.getAsLong();
            } finally { query.lock.unlock(); }
        }
    }

    @Override public List<float[]> embedDocumentQuery(List<String> texts) throws IOException {
        return embedOn(texts, Role.DOCUMENT, true, true);
    }

    @Override public void validateIdentity() throws IOException {
        // The leased process was configured against pinned hashes before publication.
        // Do not perform potentially blocking model I/O on the query thread.
        if (queryLease.get() != null) { return; }
        if (preparing) { throw new ModelStore.ModelUnavailable(SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS); }
        if (identityProblem != null) { throw new IOException(identityProblem); }
        if (verified || store.present()) {
            try {
                if (!hashes.equals(store.hashes())) { throw new IOException("Model hash changed"); }
            } catch (IOException e) {
                throw identityFailure(e);
            }
        }
    }

    /** Records a failed model identity check and returns the failure to throw. */
    private ModelStore.ModelUnavailable identityFailure(IOException e) {
        if (!store.supplied) {
            verified = false;
            if (!preparing) { state = "Managed model missing or corrupt; start indexing in EDT and confirm the repair download"; }
            return new ModelStore.ModelUnavailable(
                "Managed model missing or corrupt; start indexing in EDT and confirm the repair download", e);
        }
        identityProblem = "Local model files changed or are corrupt; repair the model, restart EDT and rebuild";
        state = identityProblem;
        return new ModelStore.ModelUnavailable(identityProblem, e);
    }

    @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws IOException {
        var input = prefixed(texts, role);
        var actual = preparedBatch(input, role, forQuery, false);
        // The generation is queried on CPU. Keep its reference vectors on
        // that same path, even when documents are generated on DirectML.
        if (!forQuery && actual.directML()) {
            return prepared(input, role, true, false);
        }
        return actual.vectors();
    }

    private List<String> prefixed(List<String> texts, Role role) {
        String prefix = role == Role.QUERY ? descriptor.queryTemplate() : descriptor.documentTemplate();
        return texts.stream().map(t -> prefix + t).toList();
    }

    private List<float[]> embedOn(List<String> texts, Role role, boolean forQuery, boolean finalEmbedding) throws IOException {
        return prepared(prefixed(texts, role), role, forQuery, finalEmbedding);
    }

    private record PreparedBatch(List<float[]> vectors, boolean directML) {}

    private List<float[]> prepared(List<String> texts, Role role, boolean forQuery, boolean finalEmbedding) throws IOException {
        return preparedBatch(texts, role, forQuery, finalEmbedding).vectors();
    }

    private PreparedBatch preparedBatch(List<String> texts, Role role, boolean forQuery, boolean finalEmbedding) throws IOException {
        QueryLease lease = forQuery ? queryLease.get() : null;
        Long deadline = lease == null ? null : lease.deadline();
        requireAvailable(forQuery);
        var slot = forQuery ? query : bulk;
        BooleanSupplier stop = cancelled();
        boolean validated = false;
        lockSlot(slot, deadline, stop);
        try {
            // The query slot never takes the bulk lock, including during canary checks.
            ModelStore.checkCancelled(stop);
            requireStillAvailable(forQuery);
            try {
                if (deadline != null && !slot.alive()) {
                    throw new IOException("Query sidecar exited during the request");
                }
                String trigger = launchTrigger(forQuery, finalEmbedding);
                var process = deadline == null ? connect(slot, forQuery, stop, trigger) : slot.process.get();
                validated = true;
                notice = "";
                var result = new ArrayList<float[]>();
                for (var chunk : SidecarProtocol.chunks(texts, 32, s -> notice = s)) {
                    ModelStore.checkCancelled(stop);
                    var params = Map.of("texts", chunk, "role", role.name().toLowerCase(Locale.ROOT));
                    if (slot.pending != null) {
                        // Never send a second request before validating/discarding the old id.
                        drainLeftover(slot, deadline, stop);
                    }
                    var reply = embedReply(slot, process, lease, params, stop);
                    result.addAll(SidecarProtocol.decode(reply, descriptor.outputDim(), chunk.size()));
                }
                if (forQuery && finalEmbedding) { querySlow = ""; }
                state = READY;
                return new PreparedBatch(result, slot.directML);
            } catch (IOException e) {
                throw requestFailure(slot, lease, stop, e, validated && finalEmbedding);
            } finally { slot.last = clock.getAsLong(); }
        } finally { slot.lock.unlock(); }
    }

    /** Fails fast, before waiting for the slot, while the breaker is open, the model is unusable or bulk is refused. */
    private void requireAvailable(boolean forQuery) throws IOException {
        refreshBreaker();
        if (breaker != null) { throw new BreakerOpen(breaker); }
        if (identityProblem != null) { throw new IOException(identityProblem); }
        if (preparing) { throw new ModelStore.ModelUnavailable(SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS); }
        if (!forQuery && !bulkRefusal.isEmpty()) { throw new BulkRefused(bulkRefusal); }
    }

    /** The same checks again once the slot lock is held: they may have changed while this caller waited. */
    private void requireStillAvailable(boolean forQuery) throws IOException {
        if (breaker != null) { throw new BreakerOpen(breaker); }
        if (!forQuery && !bulkRefusal.isEmpty()) { throw new BulkRefused(bulkRefusal); }
        if (preparing) { throw new ModelStore.ModelUnavailable(SIDECAR_MODEL_DOWNLOAD_IN_PROGRESS); }
    }

    /** Takes the slot lock, checking for a stop every 100 ms; an interrupt stops the request. */
    private static void lockSlot(Slot slot, Long deadline, BooleanSupplier stop) throws IOException {
        try {
            while (!slot.lock.tryLock(100, TimeUnit.MILLISECONDS)) { ModelStore.checkCancelled(stop); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (deadline != null) { throw new QueryNotReady(EMBEDDING_STOPPED); }
            throw new Stopped(EMBEDDING_STOPPED, e);
        }
    }

    /** What a launch made by this request is logged as. */
    private String launchTrigger(boolean forQuery, boolean finalEmbedding) {
        String trigger = "canary";
        if (finalEmbedding) { trigger = forQuery ? QUERY_2 : "embedding"; }
        Boolean explicit = download.get();
        if (explicit != null && !forQuery) { trigger += explicit ? " (explicit indexing)" : " (automatic refresh)"; }
        return trigger;
    }

    /** Embeds one chunk: a bulk call waits up to the bulk timeout, a leased query within its budget. */
    private com.google.gson.JsonObject embedReply(Slot slot, SidecarProcess process, QueryLease lease,
        Map<String, ?> params, BooleanSupplier stop) throws IOException {
        if (lease == null) {
            return process.call(EMBED, params, bulkRequestTimeout, stop);
        }
        requireQueryBudget(lease.deadline());
        // A leftover was drained above; a superseded caller sends nothing new.
        if (lease.superseded().getAsBoolean()) { throw new QueryNotReady("Search superseded"); }
        Duration stall = lease.budget().multipliedBy(QUERY_STALL_BUDGET_MULTIPLIER);
        if (stall.compareTo(MIN_QUERY_STALL) < 0) { stall = MIN_QUERY_STALL; }
        slot.pending = process.send(EMBED, params, stall, nanoClock);
        return drain(slot, lease.deadline(), stop);
    }

    /** The failure an embedding request throws: a slow or stopped query is not a process failure. */
    private IOException requestFailure(Slot slot, QueryLease lease, BooleanSupplier stop, IOException e, boolean inferring) {
        if (lease != null && (e instanceof QueryNotReady || Thread.currentThread().isInterrupted())) {
            if (!Thread.currentThread().isInterrupted() && !stop.getAsBoolean()) {
                querySlow = "Query embedding slower than the " + lease.budget().toSeconds()
                    + " s budget; raise EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS / -Dedt.mcp.semantic.queryTimeoutSeconds";
            }
            return e instanceof QueryNotReady ? e : new QueryNotReady(EMBEDDING_STOPPED);
        }
        if (!(e instanceof QueryNotReady)) { return processFailure(slot, stop, e, true, inferring); }
        return e;
    }

    /** Drains a previous caller's pending reply; a tokenizer rejection of that caller's text is not this request's failure. */
    private void drainLeftover(Slot slot, Long deadline, BooleanSupplier stop) throws IOException {
        try { drain(slot, deadline == null ? nanoClock.getAsLong() + MIN_QUERY_STALL.toNanos() : deadline, stop); }
        catch (SidecarProtocol.RemoteError e) {
            if (!TOKENIZE_FAILED.equals(e.code())) { throw e; }
            // This rejected text belonged to a previous caller.
        }
    }

    private static com.google.gson.JsonObject drain(Slot slot, long deadline, BooleanSupplier stop) throws IOException {
        try {
            var reply = slot.pending.await(deadline, stop);
            slot.pending = null;
            return reply;
        } catch (SidecarProtocol.RemoteError e) {
            // The matching response was consumed, including a rejected input.
            slot.pending = null;
            throw e;
        }
    }

    private IOException processFailure(Slot slot, BooleanSupplier stop, IOException e) {
        return processFailure(slot, stop, e, true);
    }

    private IOException processFailure(Slot slot, BooleanSupplier stop, IOException e, boolean countFailures) {
        return processFailure(slot, stop, e, countFailures, false);
    }

    /** What the next indexing launch changes after a failed session: CPU, a smaller DirectML batch, or nothing. */
    private String nextLaunchNote(boolean fallback, boolean shrink) {
        if (fallback) { return "; the next indexing launch uses CPU"; }
        return shrink ? "; the next indexing launch uses DirectML batch " + bulkBatch : "";
    }

    // inferring: the failure came from a document or query embedding on a validated session, never from a launch or canary.
    private IOException processFailure(Slot slot, BooleanSupplier stop, IOException e, boolean countFailures, boolean inferring) {
        if (e instanceof SidecarProtocol.RemoteError remote && TOKENIZE_FAILED.equals(remote.code())) {
            return e;
        }
        boolean inference = inferenceFailure(e);
        // A validated DirectML session first retries with a smaller batch: memory pressure fails large batches.
        boolean shrink = inferring && slot == bulk && slot.directML && bulkBatch.get() > 1 && inference;
        boolean fallback = !shrink && slot == bulk && (slot.directML || slot.autoConfiguring) && "auto".equals(configuredDevice) && inference;
        boolean failedOnDirectML = slot.directML; // close() resets it
        slot.close();
        if (slot == query) { querySlow = ""; }
        if (!stop.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
            return reportSessionFailure(slot, e, failedOnDirectML, shrink, fallback, countFailures);
        }
        return e;
    }

    /** A crash, timeout or failed embedding of a running session, as opposed to a launch or configuration failure. */
    private static boolean inferenceFailure(IOException e) {
        return e instanceof SidecarProcess.ProcessExited || e instanceof SidecarProcess.RequestTimeout
            || e instanceof SidecarProtocol.RemoteError remote && "embed_failed".equals(remote.code());
    }

    /** Reports a session failure the caller did not stop: status, warning, batch shrink, CPU fallback or a strike. */
    private IOException reportSessionFailure(Slot slot, IOException e, boolean failedOnDirectML, boolean shrink,
        boolean fallback, boolean countFailures) {
        String reason = String.valueOf(e.getMessage());
        if (!preparing) { state = reason; }
        if (shrink) { bulkBatch.updateAndGet(batch -> Math.max(1, batch / 2)); }
        // A missing model is reported in the status; a refused call repeats the failure that opened the breaker.
        if (!(e instanceof ModelStore.ModelUnavailable) && !(e instanceof BreakerOpen)) {
            warn((slot == query ? QUERY_2 : "indexing") + " session failed on " + (failedOnDirectML ? "DirectML" : "CPU")
                + ": " + reason + nextLaunchNote(fallback, shrink));
        }
        if (shrink) {
            // Like the CPU fallback: no partial vectors, and the retry does not count toward the breaker.
            return new EmbeddingProvider.FallbackArmed(reason, e);
        }
        if (fallback) {
            // Do not publish partial vectors. The caller may retry the whole
            // batch; the next bulk launch must use CPU even after idle unload.
            armFallback(reason);
            return new EmbeddingProvider.FallbackArmed(reason, e);
        } else if (countFailures && !(e instanceof ModelStore.ModelUnavailable) && !(e instanceof BreakerOpen)
            && !(e instanceof CpuCanaryFailure) && !(e instanceof BulkRefused)) {
            failure(reason);
        }
        return e;
    }

    private void armFallback(String reason) {
        runtimeFallback = reason;
        bulkDevice = "CPU (next launch)";
    }

    private SidecarProcess connect(Slot slot, boolean forQuery, BooleanSupplier stop, String trigger) throws IOException {
        var resident = slot.process.get();
        if (resident != null && resident.alive()) { return resident; }
        if (resident != null) { retireCrashed(slot); }
        if (sidecarStore != null) { ensureSidecarInstalled(stop); }
        store.ensure(false, stop, s -> state = s);
        if (!hashes.equals(store.hashes())) { throw new ModelStore.ModelUnavailable("Local model files changed; restart EDT and rebuild"); }
        String slotName = forQuery ? QUERY_2 : "bulk";
        state = "starting " + slotName;
        slot.process.set(spawn(stop, slotName, trigger));
        var launch = launchSettings(forQuery);
        // Until validated, auto may be running DirectML: its crash or timeout is a fallback, not a strike.
        slot.autoConfiguring = slot == bulk && windows && "auto".equals(launch.requested());
        var info = slot.process.get().call("configure", Map.ofEntries(
            Map.entry("model_path", store.directory.toString()), Map.entry("model_file", store.modelFile()),
            Map.entry("max_length", 512), Map.entry("truncate_dim", descriptor.truncateDim()),
            Map.entry("sessions", launch.pool()), Map.entry("intra_threads", launch.threads()),
            Map.entry("micro_batch", launch.batch()),
            Map.entry("query_prefix", ""), Map.entry("document_prefix", ""), Map.entry(DEVICE, launch.requested())),
            Duration.ofMinutes(3), stop);
        try {
            String effective = validateConfigured(info, launch);
            slot.directML = "dml".equals(info.get(DEVICE).getAsString());
            slot.autoConfiguring = false;
            if (forQuery) { queryDevice = effective; } else { bulkDevice = effective; }
        } catch (RuntimeException e) { throw new IOException("Invalid sidecar configure response", e); }
        if (slot.directML && !directMLMatchesCpu(slot, stop)) {
            return connect(slot, false, stop, trigger);
        }
        verified = true;
        slot.generation.incrementAndGet();
        return slot.process.get();
    }

    /** Session pool, intra-op threads, requested device and inference batch of a sidecar launch. */
    private record LaunchSettings(int pool, int threads, String requested, int batch) {}

    private LaunchSettings launchSettings(boolean forQuery) {
        int pool = forQuery ? 1 : sessions;
        int threads = forQuery ? Math.min(2, Runtime.getRuntime().availableProcessors()) : intraThreads;
        String requested = forQuery || !runtimeFallback.isEmpty() ? "cpu" : configuredDevice;
        int batch = "cpu".equals(requested) ? 1 : bulkBatch.get();
        return new LaunchSettings(pool, threads, requested, batch);
    }

    /** Closes a resident process found dead: a strike, or the CPU fallback for an auto DirectML bulk session. */
    private void retireCrashed(Slot slot) throws BreakerOpen {
        boolean fallback = slot == bulk && slot.directML && "auto".equals(configuredDevice);
        slot.close();
        // Speculation exempts its own launch failure, not the crash of
        // an already resident process discovered by that launch.
        warn("sidecar process exited unexpectedly" + (fallback ? "; the next indexing launch uses CPU" : ""));
        if (fallback) { armFallback("Sidecar crashed"); }
        else { failure("Sidecar crashed"); }
        if (breaker != null) { throw new BreakerOpen(breaker); }
    }

    /** Checks the configure reply against the pinned model and the requested launch; returns the effective device. */
    private String validateConfigured(com.google.gson.JsonObject info, LaunchSettings launch) throws IOException {
        if (!info.get("configured").getAsBoolean()
            || !hashes.get(store.modelFile()).equals(info.get("model_fingerprint").getAsString())
            || info.get("model_dim").getAsInt() != ProviderDescriptor.USER2.outputDim()
            || info.get("dim").getAsInt() != descriptor.outputDim() || info.get("max_length").getAsInt() != 512
            || !info.get("query_prefix").getAsString().isEmpty()
            || !info.get("module_chain").toString().equals("[\"mean_pooling\",\"l2_normalize\"]")
            || !info.get("document_prefix").getAsString().isEmpty()) {
            throw new IOException("Sidecar configuration or model fingerprint mismatch");
        }
        String effective = validateDevice(info, launch.requested(), launch.pool(), launch.threads(), launch.batch());
        if (!windows && "dml".equals(info.get(DEVICE).getAsString())) { throw new IOException("DirectML response on non-Windows sidecar"); }
        var actual = info.getAsJsonObject("file_sha256");
        if (!actual.keySet().equals(hashes.keySet())) { throw new IOException("Unexpected sidecar model files"); }
        for (var entry : hashes.entrySet()) {
            if (!entry.getValue().equals(actual.get(entry.getKey()).getAsString())) {
                throw new IOException("Sidecar model bundle fingerprint mismatch");
            }
        }
        return effective;
    }

    /**
     * Compares the configured DirectML session with CPU. False after a deviation under device=auto, which closes the
     * slot and arms the CPU fallback; any other device refuses bulk work.
     */
    private boolean directMLMatchesCpu(Slot slot, BooleanSupplier stop) throws IOException {
        double min;
        try { min = crossDeviceCanaries(slot, stop); }
        catch (SidecarProtocol.RemoteError e) {
            if (TOKENIZE_FAILED.equals(e.code())) {
                throw new CpuCanaryFailure(e);
            }
            throw e;
        }
        launchLog.accept(String.format(Locale.ROOT, "DirectML/CPU canary min cosine %.9f", min));
        if (min < EmbeddingProvider.CANARY_COSINE) {
            String reason = String.format(Locale.ROOT, "DirectML vectors deviate from CPU (cosine %.9f)", min);
            if (!"auto".equals(configuredDevice)) {
                bulkRefusal = reason + "; set device=auto or cpu";
                throw new BulkRefused(bulkRefusal);
            }
            slot.close();
            armFallback(reason);
            return false;
        }
        return true;
    }

    // The bulk lock owns this unpublished process. The query slot never
    // takes the bulk lock; CPU calibration uses its normal serialized path.
    private double crossDeviceCanaries(Slot slot, BooleanSupplier stop) throws IOException {
        double min = 1;
        for (int i = 0; i < VectorSession.CANARIES.size(); i++) {
            Role role = i == 0 ? Role.QUERY : Role.DOCUMENT;
            String text = VectorSession.CANARIES.get(i);
            String prefix = role == Role.QUERY ? descriptor.queryTemplate() : descriptor.documentTemplate();
            var texts = new ArrayList<String>();
            texts.add(prefix + text);
            if (role == Role.DOCUMENT) {
                var fillers = List.of("Short.", "Procedure CalculateTotal() Export\nEndProcedure",
                    "Calculate the total of the selected items, including the applicable taxes and discounts. ".repeat(8));
                for (int j = 1; j < bulkBatch.get(); j++) { texts.add(prefix + fillers.get((j - 1) % fillers.size())); }
            }
            float[] gpu = SidecarProtocol.decode(slot.process.get().call(EMBED,
                Map.of("texts", texts, "role", role.name().toLowerCase(Locale.ROOT)),
                Duration.ofSeconds(120), stop), descriptor.outputDim(), texts.size()).get(0);
            float[] cpu;
            try { cpu = cpuCanary(text, role, stop); }
            catch (IOException e) { throw new CpuCanaryFailure(e); }
            min = Math.min(min, EmbeddingProvider.cosine(gpu, cpu));
        }
        return min;
    }

    // Publish the same startup future as beginQuery before the CPU slot
    // starts configuring. Its owner has an independent cancellation budget.
    private float[] cpuCanary(String text, Role role, BooleanSupplier stop) throws IOException {
        try {
            return cpuCanaryOnQuerySlot(text, role, stop);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped(EMBEDDING_STOPPED, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) { throw io; }
            throw new IOException("CPU canary startup failed", e.getCause());
        }
    }

    private float[] cpuCanaryOnQuerySlot(String text, Role role, BooleanSupplier stop)
        throws IOException, InterruptedException, ExecutionException {
        while (true) {
            ModelStore.checkCancelled(stop);
            var startup = queryStartup.get();
            if (isSettled(startup)) {
                if (!query.lock.tryLock(100, TimeUnit.MILLISECONDS)) { continue; }
                CanaryStep step;
                try {
                    step = canaryStep(text, role);
                } finally { query.lock.unlock(); }
                if (step.vector != null) { return step.vector; }
                startup = step.startup;
            }
            do { ModelStore.checkCancelled(stop); } while (!startupDone(startup));
        }
    }

    /** The CPU canary vector, or else the query startup to wait for. */
    private static final class CanaryStep {
        final float[] vector;
        final CompletableFuture<Void> startup;
        CanaryStep(float[] vector, CompletableFuture<Void> startup) { this.vector = vector; this.startup = startup; }
    }

    /** Under the query lock: embeds on a live query slot, or starts one when no startup is pending. */
    private CanaryStep canaryStep(String text, Role role) throws IOException {
        var startup = queryStartup.get();
        if (isSettled(startup)) {
            if (query.alive()) {
                return new CanaryStep(embedOn(List.of(text), role, true, false).get(0), null);
            }
            startup = startQueryIfNeeded("canary", true);
        }
        return new CanaryStep(null, startup);
    }

    /** Waits up to 100 ms for the query startup; true once it has completed. */
    private static boolean startupDone(Future<?> startup) throws InterruptedException, ExecutionException {
        try { startup.get(100, TimeUnit.MILLISECONDS); return true; }
        catch (TimeoutException e) { return false; /* Wait without holding the query lock. */ }
    }

    static String validateDevice(com.google.gson.JsonObject info, String requested, int pool, int threads, int batch) throws IOException {
        String actual = info.get(DEVICE).getAsString();
        boolean gpu = "dml".equals(actual);
        String fallback = optionalString(info, "fallback_reason");
        if (deviceRejected(requested, actual, gpu, fallback) || sizesMismatch(info, gpu, pool, threads, batch)) {
            throw new IOException("Sidecar device configuration mismatch");
        }
        String result;
        if (gpu) {
            String name = optionalString(info, "adapter_name");
            long vram = info.get("dedicated_vram").getAsLong();
            if (name.isBlank() || vram < 0) { throw new IOException("Invalid DirectML adapter details"); }
            result = String.format(Locale.ROOT, "GPU (DirectML): %s, %.1f GB", name, vram / 1073741824.0);
        } else { result = "CPU, " + threads + " threads"; }
        String clamp = optionalString(info, "sessions_reason");
        if (gpu && pool > 1 && clamp.isBlank()) { throw new IOException("Missing DirectML session clamp reason"); }
        return result + (fallback.isEmpty() ? "" : "; fallback: " + fallback)
            + (clamp.isEmpty() ? "" : "; " + clamp);
    }
    /** True when the reported device or fallback reason contradicts the requested device. */
    private static boolean deviceRejected(String requested, String actual, boolean gpu, String fallback) {
        return !(gpu || "cpu".equals(actual)) || (!"auto".equals(requested) && !requested.equals(actual))
            || ((!"auto".equals(requested) || gpu) && !fallback.isEmpty()) || ("auto".equals(requested) && !gpu && fallback.isBlank());
    }

    /** True when the reported sessions, threads or batch sizes differ from the launch on that device. */
    private static boolean sizesMismatch(com.google.gson.JsonObject info, boolean gpu, int pool, int threads, int batch) {
        return info.get("sessions").getAsInt() != (gpu ? 1 : pool)
            || info.get("intra_threads").getAsInt() != threads
            || info.get("inference_batch_size").getAsInt() != (gpu ? batch : 1)
            || info.get("query_batch_size").getAsInt() != 1;
    }

    private static String optionalString(com.google.gson.JsonObject info, String key) {
        var value = info.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private SidecarProcess spawn(BooleanSupplier stop, String slot, String trigger) throws IOException {
        var future = new CompletableFuture<SidecarProcess>();
        boolean handedOff = false;
        try {
            spawner.execute(() -> launchSidecar(future, stop, slot, trigger));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (true) {
                ModelStore.checkCancelled(stop);
                if (System.nanoTime() >= deadline) { throw new TimeoutException(); }
                SidecarProcess result = pollSpawn(future);
                if (result != null) {
                    handedOff = true;
                    return result;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new Stopped(EMBEDDING_STOPPED, e);
        } catch (ExecutionException | RejectedExecutionException | TimeoutException e) {
            if (e.getCause() instanceof Error fatal) { throw fatal; }
            if (e.getCause() instanceof ModelStore.ModelUnavailable unavailable) { throw unavailable; }
            throw new IOException("Cannot launch sidecar; check app-local runtime DLLs, antivirus quarantine, AppLocker/WDAC, or glibc >= 2.28", e);
        } finally {
            if (!handedOff) {
                future.thenAccept(SidecarProcess::close);
                future.cancel(false);
            }
        }
    }

    /** Runs on the spawner thread: launches the sidecar process and completes {@code future} with it. */
    private void launchSidecar(CompletableFuture<SidecarProcess> future, BooleanSupplier stop, String slot, String trigger) {
        try {
            ModelStore.checkCancelled(stop);
            launchLog.accept("Launching sidecar slot=" + slot + " trigger=" + trigger);
            // Acquire before checking the installed executable and
            // keep the lease until the actual process exits (also on
            // cancelled/late spawn, close or idle eviction).
            Runnable release = acquireSidecarUse();
            try { // NOSONAR the lease is released only when not handed to the process
                if (sidecarStore != null) { ensureSidecarInstalled(stop); }
                var executable = sidecarStore == null ? command : List.of(sidecarStore.executable().toString());
                Runnable processLease = release;
                release = null; // The constructor owns this lease, including launch failure.
                var child = new SidecarProcess(executable, windows, log, processLease);
                if (!future.complete(child)) { child.close(); }
            } finally { if (release != null) { release.run(); } }
        } catch (Throwable e) { // NOSONAR fail the future for its waiters; an Error is rethrown
            future.completeExceptionally(e);
            if (e instanceof Error fatal) { throw fatal; }
        }
    }

    /** Takes a use lease on the installed sidecar; an install problem makes the model unavailable. */
    private Runnable acquireSidecarUse() throws ModelStore.ModelUnavailable {
        try { return sidecarStore == null ? () -> {} : sidecarStore.acquireUse(); }
        catch (IOException e) { throw new ModelStore.ModelUnavailable(e.getMessage(), e); }
    }

    /** Ensures the sidecar executable is installed; an install problem makes the model unavailable. */
    private void ensureSidecarInstalled(BooleanSupplier stop) throws ModelStore.ModelUnavailable {
        try { sidecarStore.ensure(false, stop, s -> state = s); }
        catch (IOException e) { throw new ModelStore.ModelUnavailable(e.getMessage(), e); }
    }

    /** Waits up to 100 ms for the spawned process; null while it is not ready. */
    private static SidecarProcess pollSpawn(Future<SidecarProcess> future) throws InterruptedException, ExecutionException {
        try { return future.get(100, TimeUnit.MILLISECONDS); }
        catch (TimeoutException e) { return null; /* Check stop and the deadline. */ }
    }

    private synchronized void refreshBreaker() {
        long now = clock.getAsLong();
        if (breaker != null && now - breakerOpened >= BREAKER_WINDOW) {
            breaker = null;
            failures.clear();
        }
        while (!failures.isEmpty() && now - failures.peek() > BREAKER_WINDOW) { failures.remove(); }
    }

    synchronized int recentFailureCount() {
        refreshBreaker();
        return failures.size();
    }

    synchronized void failure(String reason) {
        refreshBreaker();
        failures.add(clock.getAsLong());
        if (failures.size() >= 3 && breaker == null) {
            breakerOpened = clock.getAsLong();
            breaker = reason;
            warn("3 failures within 5 minutes; launches pause for 5 minutes: " + reason);
        }
    }

    private void warn(String message) {
        try { log.accept(message); }
        catch (RuntimeException e) { /* Logging must not change the failure being handled. */ }
    }

    private final ScheduledExecutorService idleExecutor = Executors.newSingleThreadScheduledExecutor(
        r -> SidecarProcess.daemon(r, "EDT sidecar idle unload"));

    void unloadIdle() {
        for (Slot slot : List.of(bulk, query)) {
            if (!slot.lock.tryLock()) { continue; }
            try {
                pollPending(slot);
                if (slot.pending == null && slot.process.get() != null && clock.getAsLong() - slot.last >= idle.toMillis()) {
                    slot.unload();
                    if (slot == query) { querySlow = ""; }
                }
            } finally { slot.lock.unlock(); }
        }
        if (bulk.process.get() == null && query.process.get() == null && READY.equals(state)) { state = IDLE_UNLOADED; }
    }

    /** Under the slot lock: settles a pending reply that has landed, or fails a stalled one. */
    private void pollPending(Slot slot) {
        if (slot.pending == null) { return; }
        try {
            // Poll even without a new query. A timeout only counts if the send-time
            // bound elapsed, not because the caller left or the idle TTL expired.
            if (slot.pending.stalled()) { throw new SidecarProcess.RequestTimeout(); }
            if (slot.pending.reply.isDone()) {
                drain(slot, nanoClock.getAsLong() + MIN_QUERY_STALL.toNanos(), () -> closed);
                slot.last = clock.getAsLong();
            }
        } catch (IOException e) { processFailure(slot, () -> closed, e); }
    }

    @Override public void close() {
        closed = true;
        idleExecutor.shutdownNow();
        for (Slot slot : List.of(bulk, query)) {
            slot.lock.lock();
            try { slot.close(); } finally { slot.lock.unlock(); }
        }
        queryStarter.shutdown();
        spawner.shutdown();
    }
    private static boolean isSettled(CompletableFuture<Void> startup) {
        return startup == null || startup.isDone();
    }
    private static final class Slot {
        final AtomicReference<SidecarProcess> process = new AtomicReference<>();
        SidecarProcess.Request pending; // guarded by lock
        boolean directML; // guarded by lock, set only after configure validation
        boolean autoConfiguring; // guarded by lock, auto bulk configure not yet validated
        volatile long last;
        final AtomicLong generation = new AtomicLong(1);
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        boolean alive() {
            var child = process.get();
            return child != null && child.alive();
        }
        String phase() {
            var child = process.get();
            if (child == null) { return "not resident"; }
            return child.alive() ? "resident" : "exited";
        }
        void close() {
            pending = null;
            directML = autoConfiguring = false;
            var child = process.get();
            if (child != null) { process.set(null); generation.incrementAndGet(); child.close(); }
        }
        void unload() {
            directML = autoConfiguring = false;
            var child = process.get();
            if (child != null) { child.idleClose(); process.set(null); generation.incrementAndGet(); }
        }
    }
}

