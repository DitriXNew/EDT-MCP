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
    private final boolean scaleTimeout;
    private final Delay delay;
    private final ThreadLocal<Long> queryDeadline = new ThreadLocal<>();
    @Override public Runnable beginQuery(Duration budget) {
        queryDeadline.set(System.nanoTime() + budget.toNanos());
        return queryDeadline::remove;
    }
    private final ThreadLocal<java.util.function.BooleanSupplier> cancellation = new ThreadLocal<>();

    @Override public Runnable beginRun(java.util.function.BooleanSupplier cancelled) {
        cancellation.set(cancelled);
        return cancellation::remove;
    }
    private void checkCancelled() throws InterruptedException {
        var token = cancellation.get();
        if (token != null && token.getAsBoolean()) { throw new InterruptedException("Embedding stopped"); }
    }
    private IOException interrupted() {
        if (cancellation.get() == null || !cancellation.get().getAsBoolean()) {
            Thread.currentThread().interrupt();
            return new IOException("Embedding request interrupted");
        }
        return new Stopped("Embedding request interrupted");
    }
    private void waitDelay(long millis) throws InterruptedException {
        if (cancellation.get() == null) { delay.waitMillis(millis); return; }
        while (millis > 0) {
            checkCancelled();
            long part = Math.min(100, millis);
            delay.waitMillis(part);
            millis -= part;
        }
    }

    OpenAiEmbeddingProvider(ProviderDescriptor descriptor, String url, String key, int batch,
        HttpClient client, Duration timeout, Delay delay) {
        this(descriptor, url, key, batch, client, timeout, false, delay);
    }

    OpenAiEmbeddingProvider(ProviderDescriptor descriptor, String url, String key, int batch,
        HttpClient client, Duration timeout, boolean scaleTimeout, Delay delay) {
        this.descriptor = descriptor;
        this.key = key;
        this.batch = batch;
        this.client = client;
        this.timeout = timeout;
        this.scaleTimeout = scaleTimeout;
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

    static final class RateLimited extends IOException {
        private static final long serialVersionUID = 1L;

        RateLimited() { super("Embedding endpoint rate limited; retry later"); }
    }

    private List<float[]> request(List<String> texts) throws IOException {
        Duration requestTimeout = scaleTimeout ? Duration.ofSeconds(10L + texts.size()) : timeout;
        Long deadline = queryDeadline.get();
        if (deadline != null) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) { throw new IOException("Embedding query timed out"); }
            requestTimeout = Duration.ofNanos(Math.min(remaining, requestTimeout.toNanos()));
        }
        int retries = deadline == null ? 2 : 0;
        for (int attempt = 0; ; attempt++) {
            try {
                checkCancelled();
                var request = HttpRequest.newBuilder(endpoint).timeout(requestTimeout).header("Content-Type", "application/json");
                if (!key.isBlank()) { request.header("Authorization", "Bearer " + key); }
                var body = new Gson().toJson(Map.of("model", descriptor.model(), "input", texts));
                var response = send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), requestTimeout);
                int status = response.statusCode();
                if ((status == 429 || status >= 500) && attempt < retries) {
                    long pause = Math.max(250L << attempt, retryAfter(response));
                    if (pause > requestTimeout.toMillis()) { throw new RateLimited(); }
                    waitDelay(pause);
                    continue;
                }
                if (status == 429) { throw new RateLimited(); }
                if (status != 200) { throw new IOException("Embedding endpoint HTTP " + status); }
                return parseEmbeddings(response, texts.size());
            } catch (java.net.http.HttpTimeoutException e) {
                if (attempt >= retries) { throw new IOException("Embedding endpoint timed out"); }
                try { waitDelay(250L << attempt); }
                catch (InterruptedException interrupted) { throw interrupted(); }
            } catch (InterruptedException e) {
                throw interrupted();
            } catch (IOException e) {
                for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                    if (cause instanceof ProviderFactory.ProxyConfigurationException proxy) {
                        throw new IOException(proxy.getMessage());
                    }
                }
                // Never propagate endpoint response bodies, request details or credentials.
                if (e.getMessage() != null && (e.getMessage().startsWith("Embedding ") || e.getMessage().equals("Invalid embedding response"))) {
                    throw e;
                }
                if (attempt >= retries) { throw new IOException("Embedding endpoint unavailable"); }
                try { waitDelay(250L << attempt); }
                catch (InterruptedException interrupted) { throw interrupted(); }
            } catch (ProviderFactory.ProxyConfigurationException e) { throw new IOException(e.getMessage()); }
            catch (RuntimeException e) { throw new IOException("Invalid embedding request"); }
        }
    }

    private static List<float[]> parseEmbeddings(HttpResponse<String> response, int count) throws IOException {
        try {
            var data = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("data");
            if (data.size() != count) { throw new IOException("Embedding count mismatch"); }
            float[][] vectors = new float[count][];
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
    }

    private HttpResponse<String> send(HttpRequest request, Duration requestTimeout) throws IOException, InterruptedException {
        var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return awaitResponse(future, requestTimeout);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new java.net.http.HttpTimeoutException("Embedding endpoint timed out");
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof IOException failure) { throw failure; }
            if (e.getCause() instanceof ProviderFactory.ProxyConfigurationException proxy) { throw proxy; }
            throw new IOException("Embedding endpoint unavailable");
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        }
    }

    private HttpResponse<String> awaitResponse(java.util.concurrent.CompletableFuture<HttpResponse<String>> future,
        Duration requestTimeout) throws InterruptedException, java.util.concurrent.ExecutionException,
        java.util.concurrent.TimeoutException {
        long deadline = System.nanoTime() + requestTimeout.toNanos();
        while (true) {
            checkCancelled();
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) { throw new java.util.concurrent.TimeoutException(); }
            try {
                return future.get(Math.min(remaining, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(100)),
                    java.util.concurrent.TimeUnit.NANOSECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                if (System.nanoTime() >= deadline) { throw e; }
            }
        }
    }

    private static long retryAfter(HttpResponse<?> response) {
        return retryAfter(response.headers().firstValue("Retry-After").orElse("0"), ZonedDateTime.now());
    }

    static long retryAfter(String value, ZonedDateTime now) {
        try {
            var seconds = new java.math.BigInteger(value.strip());
            return seconds.max(java.math.BigInteger.ZERO).multiply(java.math.BigInteger.valueOf(1000))
                .min(java.math.BigInteger.valueOf(Long.MAX_VALUE)).longValue();
        }
        catch (RuntimeException e) {
            try { return Math.max(0, Duration.between(now, ZonedDateTime.parse(value,
                DateTimeFormatter.RFC_1123_DATE_TIME)).toMillis()); }
            catch (RuntimeException ignored) { return 0; }
        }
    }
}
