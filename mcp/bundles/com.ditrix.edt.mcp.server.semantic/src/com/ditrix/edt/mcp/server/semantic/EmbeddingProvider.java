// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

interface EmbeddingProvider {
    enum Role { QUERY, DOCUMENT }
    double CANARY_COSINE = 0.999;
    ProviderDescriptor descriptor();
    List<float[]> rawEmbed(List<String> preparedTexts) throws IOException;
    default String status() { return "openai; model " + descriptor().model() + "; revision "
        + (descriptor().revision().isBlank() ? "not pinned" : descriptor().revision()) + "; identity validated by canaries"; }
    default void close() {}
    default void prewarmQuery() {}
    // Waits for a query process that is starting; false when none starts, it fails, the wait ends or the caller is superseded.
    default boolean awaitQueryReady(java.time.Duration wait, java.util.function.BooleanSupplier superseded) { return false; }
    default long queryGeneration() { return 0; }
    default String unavailableReason() { return null; }
    default void validateIdentity() throws IOException {}
    default List<float[]> embedDocumentQuery(List<String> texts) throws IOException { return embed(texts, Role.DOCUMENT); }
    default List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws IOException { return embed(texts, role); }
    default Runnable beginRun(java.util.function.BooleanSupplier cancelled, boolean download) { return beginRun(cancelled); }
    default boolean remote() { return false; }
    // How many provider batches one bulk call may embed concurrently; the indexer sizes its chunks by it.
    default int bulkFanOut() { return 1; }
    // A lifecycle lease shares the deadline across validation and embedding.
    // HTTP providers use separate budgets for the validation and embedding phases.
    default boolean queryLifecycleLease() { return false; }
    default Runnable beginQuery(java.time.Duration timeout) throws IOException { return () -> {}; }
    // A superseded caller gives up while waiting for the lease and before sending a request.
    default Runnable beginQuery(java.time.Duration timeout, java.util.function.BooleanSupplier superseded) throws IOException {
        return beginQuery(timeout);
    }

    // The failed bulk operation has armed a device-independent CPU retry.
    final class FallbackArmed extends IOException {
        private static final long serialVersionUID = 1L;

        FallbackArmed(String message, IOException cause) { super(message, cause); }
    }

    // A cooperative stop of the run, never a failed embedding attempt.
    final class Stopped extends IOException {
        private static final long serialVersionUID = 1L;

        Stopped(String message) { super(message); }
        Stopped(String message, Throwable cause) { super(message, cause); }
    }
    // A transient query deferral is not a failed embedding request. Only model startup
    // may be retried with a fresh inference budget, not a busy slot or expired query.
    final class QueryNotReady extends IOException {
        private static final long serialVersionUID = 1L;

        private final boolean startup;
        QueryNotReady(String message) { this(message, false); }
        private QueryNotReady(String message, boolean startup) { super(message); this.startup = startup; }
        QueryNotReady(String message, Throwable cause) { super(message, cause); this.startup = false; }
        static QueryNotReady starting(String message) { return new QueryNotReady(message, true); }
        boolean startup() { return startup; }
    }
    // Scope cancellation to the ingestion thread, never an unrelated query.
    default Runnable beginRun(java.util.function.BooleanSupplier cancelled) { return () -> {}; }

    default List<float[]> embed(List<String> texts, Role role) throws IOException {
        var descriptor = descriptor();
        String prefix = role == Role.QUERY ? descriptor.queryTemplate() : descriptor.documentTemplate();
        var vectors = rawEmbed(texts.stream().map(t -> prefix + t).toList());
        if (vectors == null || vectors.size() != texts.size()) { throw new IOException("Embedding count mismatch"); }
        var result = new ArrayList<float[]>();
        for (float[] vector : vectors) {
            validate(vector, descriptor.outputDim());
            float[] truncated = java.util.Arrays.copyOf(vector, descriptor.truncateDim());
            double norm = validate(truncated, truncated.length);
            for (int i = 0; i < truncated.length; i++) { truncated[i] /= norm; }
            result.add(truncated);
        }
        return result;
    }

    final class DimensionMismatch extends IOException {
        private static final long serialVersionUID = 1L;

        DimensionMismatch() { super("Embedding dimension mismatch"); }
    }

    static double validate(float[] vector, int dimension) throws IOException {
        if (vector == null || vector.length != dimension) { throw new DimensionMismatch(); }
        double squared = 0;
        for (float value : vector) {
            if (!Float.isFinite(value)) { throw new IOException("Embedding contains non-finite values"); }
            squared += (double)value * value;
        }
        if (squared == 0) { throw new IOException("Embedding has zero norm"); }
        return Math.sqrt(squared);
    }

    static double cosine(float[] x, float[] y) throws IOException {
        double nx = validate(x, x.length), ny = validate(y, x.length), dot = 0;
        for (int j = 0; j < x.length; j++) { dot += (double)x[j] * y[j]; }
        return dot / (nx * ny);
    }

    static boolean matches(List<float[]> a, List<float[]> b) {
        if (a.size() != b.size()) { return false; }
        for (int i = 0; i < a.size(); i++) {
            var x = a.get(i); var y = b.get(i);
            try {
                if (cosine(x, y) < CANARY_COSINE) { return false; }
            } catch (IOException e) { return false; }
        }
        return true;
    }
}
