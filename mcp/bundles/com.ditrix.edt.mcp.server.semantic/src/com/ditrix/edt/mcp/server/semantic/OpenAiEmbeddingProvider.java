// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import com.google.gson.Gson;
import com.google.gson.JsonParser;

final class OpenAiEmbeddingProvider implements EmbeddingProvider {
    interface Delay { void waitMillis(long millis) throws InterruptedException; }
    private final ProviderDescriptor descriptor;
    private final URI endpoint;
    private final String key;
    private final HttpClient client;
    private final int batch;
    private final Duration timeout;
    private final Delay delay;

    OpenAiEmbeddingProvider(ProviderDescriptor descriptor, String url, String key, int batch,
        HttpClient client, Duration timeout, Delay delay) {
        this.descriptor = descriptor;
        this.key = key;
        this.batch = batch;
        this.client = client;
        this.timeout = timeout;
        this.delay = delay;
        try {
            endpoint = URI.create(url.replaceAll("/+$", "") + "/embeddings");
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !List.of("http", "https").contains(endpoint.getScheme())) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid embeddings base URL"); }
        if (batch < 1 || batch > 256) { throw new IllegalArgumentException("Embedding batch must be 1..256"); }
    }

    @Override public ProviderDescriptor descriptor() { return descriptor; }
    @Override public boolean remote() {
        return !List.of("localhost", "127.0.0.1", "::1", "[::1]").contains(endpoint.getHost().toLowerCase(Locale.ROOT));
    }
    @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
        var result = new ArrayList<float[]>();
        for (int i = 0; i < texts.size(); i += batch) {
            result.addAll(request(texts.subList(i, Math.min(texts.size(), i + batch))));
        }
        return result;
    }

    private List<float[]> request(List<String> texts) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                var request = HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type", "application/json");
                if (!key.isBlank()) { request.header("Authorization", "Bearer " + key); }
                var body = new Gson().toJson(Map.of("model", descriptor.model(), "input", texts));
                var response = send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build());
                int status = response.statusCode();
                if ((status == 429 || status >= 500) && attempt < 2) {
                    long pause = Math.max(250L << attempt, retryAfter(response));
                    if (pause > timeout.toMillis()) { throw new IOException("Embedding endpoint rate limited; retry later"); }
                    delay.waitMillis(pause);
                    continue;
                }
                if (status != 200) { throw new IOException("Embedding endpoint HTTP " + status); }
                try {
                    var data = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("data");
                    if (data.size() != texts.size()) { throw new IOException("Embedding count mismatch"); }
                    float[][] vectors = new float[texts.size()][];
                    for (var item : data) {
                        var object = item.getAsJsonObject();
                        int index = object.get("index").getAsInt();
                        if (index < 0 || index >= vectors.length || vectors[index] != null) {
                            throw new IOException("Embedding response index mismatch");
                        }
                        var values = object.getAsJsonArray("embedding");
                        var vector = new float[values.size()];
                        for (int j = 0; j < vector.length; j++) { vector[j] = values.get(j).getAsFloat(); }
                        vectors[index] = vector;
                    }
                    return java.util.Arrays.asList(vectors);
                } catch (RuntimeException e) { throw new IOException("Invalid embedding response"); }
            } catch (java.net.http.HttpTimeoutException e) {
                throw new IOException("Embedding endpoint timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Embedding request interrupted");
            } catch (IOException e) {
                // Never propagate endpoint response bodies, request details or credentials.
                if (e.getMessage() != null && (e.getMessage().startsWith("Embedding ") || e.getMessage().equals("Invalid embedding response"))) {
                    throw e;
                }
                if (attempt >= 2) { throw new IOException("Embedding endpoint unavailable"); }
                try { delay.waitMillis(250L << attempt); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Embedding request interrupted"); }
            } catch (RuntimeException e) { throw new IOException("Invalid embedding request"); }
        }
    }

    private HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return future.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new java.net.http.HttpTimeoutException("Embedding endpoint timed out");
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof IOException failure) { throw failure; }
            throw new IOException("Embedding endpoint unavailable");
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        }
    }

    private static long retryAfter(HttpResponse<?> response) {
        String value = response.headers().firstValue("Retry-After").orElse("0");
        try { return Math.max(0, Math.multiplyExact(Long.parseLong(value), 1000)); }
        catch (RuntimeException e) {
            try { return Math.max(0, Duration.between(ZonedDateTime.now(), ZonedDateTime.parse(value,
                DateTimeFormatter.RFC_1123_DATE_TIME)).toMillis()); }
            catch (RuntimeException ignored) { return 0; }
        }
    }
}
