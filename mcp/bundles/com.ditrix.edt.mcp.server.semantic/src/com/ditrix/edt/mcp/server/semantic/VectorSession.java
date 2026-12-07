// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;

final class VectorSession {
    static final List<String> CANARIES = List.of("Find the value of an object attribute", "Получить значение реквизита объекта");
    final EmbeddingProvider provider;
    final VectorCache cache;
    final String identity;
    private VectorCache.Header header;
    private int batches;
    private boolean queryChecked;

    VectorSession(EmbeddingProvider provider, VectorCache cache) {
        this.provider = provider; this.cache = cache;
        identity = provider.descriptor().identity();
    }
    private List<float[]> canaries() throws IOException {
        return List.of(provider.embed(List.of(CANARIES.get(0)), EmbeddingProvider.Role.QUERY).get(0),
            provider.embed(List.of(CANARIES.get(1)), EmbeddingProvider.Role.DOCUMENT).get(0));
    }
    private List<float[]> sample() throws IOException {
        try { return canaries(); }
        catch (EmbeddingProvider.DimensionMismatch e) { return List.of(); }
    }

    synchronized void check() throws IOException {
        var previous = cache.header(identity);
        var actual = sample();
        if (previous.canaries().isEmpty()) {
            if (actual.isEmpty()) { throw new EmbeddingProvider.DimensionMismatch(); }
            previous = cache.establish(identity, previous, actual, false);
        }
        if (!EmbeddingProvider.matches(previous.canaries(), actual)) {
            var confirmation = sample();
            if (!EmbeddingProvider.matches(previous.canaries(), confirmation)) {
                cache.establish(identity, previous, confirmation, true);
                header = null;
                queryChecked = false;
                throw new IOException("Confirmed embedding model drift; epoch changed; restart indexing");
            }
        }
        if (cache.header(identity).epoch() != previous.epoch()) {
            throw new IOException("Embedding epoch changed; restart indexing");
        }
        header = previous;
        batches = 0;
    }

    synchronized void requireCurrentEpoch(String generationIdentity) throws IOException {
        if (header == null || !generationIdentity().equals(generationIdentity)
            || cache.header(identity).epoch() != epoch()) {
            throw new IOException("Vector generation belongs to another embedding identity or epoch");
        }
    }

    synchronized long epoch() { return header.epoch(); }
    synchronized String generationIdentity() { return identity + ":" + epoch(); }
    synchronized String key(String text) { return VectorCache.key(text, identity, epoch()); }
    synchronized float[] query(String text, String generationIdentity, String generationCanaries) throws IOException {
        try {
            if (header == null || !queryChecked) { check(); queryChecked = true; }
            requireCurrentEpoch(generationIdentity);
            if (!EmbeddingProvider.matches(header.canaries(), parseCanaries(generationCanaries))) {
                throw new IOException("Vector generation canaries differ; restart indexing");
            }
            float[] result = provider.embed(List.of(text), EmbeddingProvider.Role.QUERY).get(0);
            requireCurrentEpoch(generationIdentity);
            return result;
        } catch (IOException e) {
            queryChecked = false;
            throw e;
        }
    }
    record Batch(List<float[]> vectors, int hits, int embedded) { }
    synchronized Batch documents(List<String> texts) throws IOException {
        if (header == null) { throw new IOException("Embedding provider not validated"); }
        if (++batches >= 16) {
            long oldEpoch = epoch();
            check();
            if (oldEpoch != epoch()) { throw new IOException("Embedding epoch changed; restart indexing"); }
        }
        var result = new ArrayList<float[]>();
        var missing = new LinkedHashMap<String, String>();
        for (String text : texts) {
            String key = key(text);
            float[] vector = cache.get(identity, epoch(), key, provider.descriptor().truncateDim());
            result.add(vector);
            if (vector == null) { missing.put(key, text); }
        }
        var fresh = new LinkedHashMap<String, float[]>();
        if (!missing.isEmpty()) {
            var vectors = provider.embed(List.copyOf(missing.values()), EmbeddingProvider.Role.DOCUMENT);
            int i = 0;
            for (String key : missing.keySet()) { fresh.put(key, vectors.get(i++)); }
            cache.put(identity, epoch(), fresh);
        }
        int hits = 0;
        var counted = new java.util.HashSet<String>();
        for (int i = 0; i < result.size(); i++) {
            if (result.get(i) == null) {
                String key = key(texts.get(i));
                result.set(i, fresh.get(key));
                if (!counted.add(key)) { hits++; }
            }
            else { hits++; }
        }
        return new Batch(result, hits, fresh.size());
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

    synchronized String canaryHeader() {
        var out = new StringBuilder();
        for (float[] vector : header.canaries()) {
            for (float f : vector) { out.append(Float.toHexString(f)).append(','); }
            out.append(';');
        }
        return out.toString();
    }
}
