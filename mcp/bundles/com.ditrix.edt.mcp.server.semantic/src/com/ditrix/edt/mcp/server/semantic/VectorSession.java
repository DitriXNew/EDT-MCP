// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicReference;

final class VectorSession {
    static final List<String> CANARIES = List.of("Find the value of an object attribute", "Получить значение реквизита объекта");
    final EmbeddingProvider provider;
    final VectorCache cache;
    final String identity;
    private VectorCache.Header header;
    private int batches;
    private volatile String queryValidated;
    private final AtomicReference<QueryFailure> queryFailure = new AtomicReference<>();
    private record QueryFailure(String identity, long at, String reason) { }
    private final java.util.function.LongSupplier clock;
    private final java.time.Duration queryTimeout;

    VectorSession(EmbeddingProvider provider, VectorCache cache) {
        this(provider, cache, System::currentTimeMillis, java.time.Duration.ofSeconds(3));
    }
    VectorSession(EmbeddingProvider provider, VectorCache cache, java.util.function.LongSupplier clock, java.time.Duration queryTimeout) {
        this.provider = provider; this.cache = cache;
        this.clock = clock; this.queryTimeout = queryTimeout;
        identity = provider.descriptor().identity();
    }
    private List<float[]> canaries(boolean forQuery) throws IOException {
        return List.of(provider.canary(List.of(CANARIES.get(0)), EmbeddingProvider.Role.QUERY, forQuery).get(0),
            provider.canary(List.of(CANARIES.get(1)), EmbeddingProvider.Role.DOCUMENT, forQuery).get(0));
    }
    private List<float[]> sample(boolean forQuery) throws IOException {
        try { return canaries(forQuery); }
        catch (EmbeddingProvider.DimensionMismatch e) { return List.of(); }
    }

    void check() throws IOException {
        var previous = cache.header(identity);
        List<float[]> actual;
        try {
            provider.validateIdentity();
            actual = sample(false);
        }
        catch (IOException failure) {
            try { cache.recordCheckFailure(identity, previous); }
            catch (IOException cacheFailure) { failure.addSuppressed(cacheFailure); }
            synchronized (this) { header = null; }
            throw failure;
        }
        var next = cache.observe(identity, previous, actual);
        synchronized (this) {
            if (next.pending() || next.epoch() != previous.epoch() || next.canaries().isEmpty()
                || !EmbeddingProvider.matches(next.canaries(), actual)) {
                header = null;
                throw new IOException(next.pending() ? "Embedding model mismatch; awaiting next canary check"
                    : "Embedding model drift or epoch changed; restart indexing");
            }
            header = next;
            batches = 0;
        }
    }

    private synchronized VectorCache.Header snapshot() throws IOException {
        if (header == null) { throw new IOException("Embedding provider not validated"); }
        return header;
    }

    void requireCurrentEpoch(String generationIdentity) throws IOException {
        var persisted = cache.header(identity);
        if (persisted.pending() || !(identity + ":" + persisted.epoch()).equals(generationIdentity)) {
            throw new IOException("Vector generation belongs to another embedding identity or epoch");
        }
        boolean unvalidated;
        synchronized (this) { unvalidated = header == null; }
        if (unvalidated) { check(); }
        var current = snapshot();
        persisted = cache.header(identity);
        if (!(identity + ":" + current.epoch()).equals(generationIdentity)
            || persisted.epoch() != current.epoch() || persisted.pending() || persisted.canaries().isEmpty()) {
            throw new IOException("Vector generation belongs to another embedding identity or epoch");
        }
    }

    long epoch() throws IOException { return snapshot().epoch(); }
    String generationIdentity() throws IOException { return identity + ":" + epoch(); }
    String key(String text) throws IOException { return VectorCache.key(text, identity, epoch()); }

    boolean storedGenerationValid(String generationIdentity, String generationCanaries) throws IOException {
        var current = cache.header(identity);
        return !current.pending() && !current.canaries().isEmpty()
            && (identity + ":" + current.epoch()).equals(generationIdentity)
            && EmbeddingProvider.matches(current.canaries(), parseCanaries(generationCanaries));
    }

    float[] documentQuery(String text, String generationIdentity, String generationCanaries) throws IOException {
        return documentQuery(text, generationIdentity, generationCanaries, () -> false);
    }

    float[] documentQuery(String text, String generationIdentity, String generationCanaries,
        java.util.function.BooleanSupplier superseded) throws IOException {
        return embedQuery(text, generationIdentity, generationCanaries, EmbeddingProvider.Role.DOCUMENT, superseded);
    }

    float[] query(String text, String generationIdentity, String generationCanaries) throws IOException {
        return query(text, generationIdentity, generationCanaries, () -> false);
    }

    float[] query(String text, String generationIdentity, String generationCanaries,
        java.util.function.BooleanSupplier superseded) throws IOException {
        return embedQuery(text, generationIdentity, generationCanaries, EmbeddingProvider.Role.QUERY, superseded);
    }

    private float[] embedQuery(String text, String generationIdentity, String generationCanaries, EmbeddingProvider.Role role,
        java.util.function.BooleanSupplier superseded) throws IOException {
        checkQueryCooldown(generationIdentity);
        try {
            var current = validatedQueryHeader(generationIdentity, generationCanaries);
            boolean leased = provider.queryLifecycleLease();
            var release = leased ? provider.beginQuery(queryTimeout, superseded) : (Runnable) () -> {};
            try {
                // A generation must remain stable across both canaries and the returned vector.
                // Providers without a lifecycle lease get a separate budget per phase.
                for (int attempt = 0; attempt < 2; attempt++) {
                    String validated = generationIdentity + "#" + provider.queryGeneration();
                    if (!validateQueryGeneration(validated, generationIdentity, current, leased, superseded)) {
                        continue;
                    }
                    float[] result = embedOnce(text, role, leased, superseded);
                    validatedQueryHeader(generationIdentity, generationCanaries);
                    if ((generationIdentity + "#" + provider.queryGeneration()).equals(validated)) {
                        queryFailure.set(null);
                        return result;
                    }
                    queryValidated = null;
                }
                throw new IOException("Query embedding process changed during the request; retry");
            } finally { release.run(); }
        } catch (IOException e) {
            recordQueryFailure(generationIdentity, e);
            throw e;
        }
    }

    private void checkQueryCooldown(String generationIdentity) throws IOException {
        var failed = queryFailure.get();
        if (failed != null && generationIdentity.equals(failed.identity()) && clock.getAsLong() - failed.at() < 60_000) {
            throw new IOException(failed.reason() + "; query retry cooldown");
        }
    }

    // Checks the canaries unless this generation is already validated; false when the generation changed meanwhile.
    private boolean validateQueryGeneration(String validated, String generationIdentity, VectorCache.Header current,
        boolean leased, java.util.function.BooleanSupplier superseded) throws IOException {
        if (validated.equals(queryValidated)) { return true; }
        queryValidated = null;
        var validation = leased ? (Runnable) () -> {} : provider.beginQuery(queryTimeout, superseded);
        try {
            provider.validateIdentity();
            if (!EmbeddingProvider.matches(current.canaries(), sample(true))) {
                throw new IOException("Embedding model mismatch on query; restart indexing");
            }
        } finally { validation.run(); }
        if (!(generationIdentity + "#" + provider.queryGeneration()).equals(validated)) {
            return false;
        }
        queryValidated = validated;
        return true;
    }

    private float[] embedOnce(String text, EmbeddingProvider.Role role, boolean leased,
        java.util.function.BooleanSupplier superseded) throws IOException {
        var embedding = leased ? (Runnable) () -> {} : provider.beginQuery(queryTimeout, superseded);
        try {
            return (role == EmbeddingProvider.Role.DOCUMENT ? provider.embedDocumentQuery(List.of(text)) : provider.embed(List.of(text), role)).get(0);
        } finally { embedding.run(); }
    }

    // Starts the retry cooldown, unless the failure is one a retry may get past at once.
    private void recordQueryFailure(String generationIdentity, IOException e) {
        if (e instanceof EmbeddingProvider.DimensionMismatch) { queryValidated = null; }
        if (!(e instanceof EmbeddingProvider.QueryNotReady) && !(e instanceof ModelStore.ModelUnavailable)
            && !(e instanceof SidecarProtocol.RemoteError remote && "tokenize_failed".equals(remote.code()))
            && !Thread.currentThread().isInterrupted()) {
            queryFailure.set(new QueryFailure(generationIdentity, clock.getAsLong(), e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private VectorCache.Header validatedQueryHeader(String generationIdentity, String generationCanaries) throws IOException {
        try { return queryHeader(generationIdentity, generationCanaries); }
        catch (IOException e) { queryValidated = null; throw e; }
    }

    private VectorCache.Header queryHeader(String generationIdentity, String generationCanaries) throws IOException {
        var current = cache.header(identity);
        if (!(identity + ":" + current.epoch()).equals(generationIdentity) || current.pending()
            || current.canaries().isEmpty() || !EmbeddingProvider.matches(current.canaries(), parseCanaries(generationCanaries))) {
            throw new IOException("Vector generation belongs to another embedding identity or epoch; restart indexing");
        }
        return current;
    }
    record Batch(List<float[]> vectors, List<String> keys, int hits, int embedded) { }

    Batch documents(List<String> texts) throws IOException {
        boolean unvalidated;
        synchronized (this) { unvalidated = header == null; }
        if (unvalidated) { check(); }
        var current = snapshot();
        boolean due;
        synchronized (this) { due = ++batches >= 16; }
        if (due) {
            check();
            if (current.epoch() != epoch()) { throw new IOException("Embedding epoch changed; restart indexing"); }
        }
        long epoch = current.epoch();
        var keys = texts.stream().map(t -> VectorCache.key(t, identity, epoch)).toList();
        var stored = cache.getBatch(identity, epoch, keys, provider.descriptor().truncateDim());
        var missing = new LinkedHashMap<String, String>();
        for (int i = 0; i < keys.size(); i++) {
            if (!stored.containsKey(keys.get(i))) { missing.put(keys.get(i), texts.get(i)); }
        }
        var fresh = new LinkedHashMap<String, float[]>();
        if (!missing.isEmpty()) {
            embedDocuments(List.copyOf(missing.keySet()), List.copyOf(missing.values()), fresh);
            requireCurrentEpoch(identity + ":" + epoch);
            if (!fresh.isEmpty()) { cache.put(identity, epoch, fresh); }
        }
        requireCurrentEpoch(identity + ":" + epoch);
        stored.putAll(fresh);
        int hits = (int) keys.stream().filter(stored::containsKey).count() - fresh.size();
        return new Batch(keys.stream().map(stored::get).toList(), keys, hits, fresh.size());
    }

    // A tokenizer rejection identifies a bad input, not a failed provider.
    // Bisect only that error; retain batching for all successful subgroups.
    private void embedDocuments(List<String> keys, List<String> texts, java.util.Map<String, float[]> fresh) throws IOException {
        try {
            var values = provider.embed(texts, EmbeddingProvider.Role.DOCUMENT);
            for (int i = 0; i < keys.size(); i++) { fresh.put(keys.get(i), values.get(i)); }
        } catch (SidecarProtocol.RemoteError e) {
            if (!"tokenize_failed".equals(e.code())) { throw e; }
            if (texts.size() == 1) { return; }
            int middle = texts.size() / 2;
            embedDocuments(keys.subList(0, middle), texts.subList(0, middle), fresh);
            embedDocuments(keys.subList(middle, keys.size()), texts.subList(middle, texts.size()), fresh);
        }
    }

    List<Boolean> cached(List<String> texts) throws IOException {
        long epoch = epoch();
        var keys = texts.stream().map(t -> VectorCache.key(t, identity, epoch)).toList();
        var found = cache.getBatch(identity, epoch, keys, provider.descriptor().truncateDim());
        return keys.stream().map(found::containsKey).toList();
    }

    private static List<float[]> parseCanaries(String encoded) throws IOException {
        if (encoded == null || encoded.length() > 80_000) { throw new IOException("Missing or invalid generation canaries"); }
        try {
            var result = new ArrayList<float[]>();
            for (String row : encoded.split(";")) {
                String[] values = row.split(",");
                if (values.length > 1024) { throw new IOException("Invalid generation canary dimension"); }
                float[] vector = new float[values.length];
                for (int i = 0; i < values.length; i++) { vector[i] = Float.parseFloat(values[i]); }
                result.add(vector);
            }
            return result;
        } catch (NumberFormatException e) { throw new IOException("Invalid generation canaries"); }
    }

    String canaryHeader() throws IOException {
        var out = new StringBuilder();
        for (float[] vector : snapshot().canaries()) {
            for (float f : vector) { out.append(Float.toHexString(f)).append(','); }
            out.append(';');
        }
        return out.toString();
    }
}
