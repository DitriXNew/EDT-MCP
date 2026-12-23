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
import java.util.Optional;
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
    private final int parallelism;
    private final Object throttleLock = new Object();
    private int concurrency;
    private int streak;
    private long epoch;
    private final ThreadLocal<Long> queryDeadline = new ThreadLocal<>(); // NOSONAR removed by the Runnable beginQuery returns; callers run it in finally
    @Override public Runnable beginQuery(Duration budget) {
        queryDeadline.set(System.nanoTime() + budget.toNanos());
        return queryDeadline::remove;
    }
    private final ThreadLocal<java.util.function.BooleanSupplier> cancellation = new ThreadLocal<>(); // NOSONAR removed by the Runnable beginRun returns; callers run it in finally

    @Override public Runnable beginRun(java.util.function.BooleanSupplier cancelled) {
        cancellation.set(cancelled);
        return () -> { cancellation.remove(); salvaged.remove(); };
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

    /** The embeddings API base URL and the key sent to it; {@code toString} leaves the key out. */
    record Api(String url, String key) {
        @Override public String toString() { return "Api[url=" + url + "]"; }
    }

    /** The request timeout, and whether it scales with the batch because no override sets it. */
    record TimeoutPolicy(Duration timeout, boolean scale) {}

    OpenAiEmbeddingProvider(ProviderDescriptor descriptor, String url, String key, int batch,
        HttpClient client, Duration timeout, Delay delay) {
        this(descriptor, new Api(url, key), batch, client, new TimeoutPolicy(timeout, false), delay, 1);
    }

    OpenAiEmbeddingProvider(ProviderDescriptor descriptor, Api api, int batch,
        HttpClient client, TimeoutPolicy timeoutPolicy, Delay delay, int parallelism) {
        this.descriptor = descriptor;
        this.key = api.key();
        this.batch = batch;
        this.client = client;
        this.timeout = timeoutPolicy.timeout();
        this.scaleTimeout = timeoutPolicy.scale();
        this.delay = delay;
        try {
            endpoint = URI.create(withoutTrailingSlashes(api.url()) + "/embeddings");
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !List.of("http", "https").contains(endpoint.getScheme())) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid embeddings base URL"); }
        if (batch < 1 || batch > 256) { throw new IllegalArgumentException("Embedding batch must be 1..256"); }
        if (parallelism < 1 || parallelism > 32) { throw new IllegalArgumentException("Embedding parallelism must be 1..32"); }
        this.parallelism = parallelism;
        this.concurrency = parallelism;
    }

    /** The URL without its trailing slashes; a URL with a line terminator fails URI.create either way. */
    private static String withoutTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') { end--; }
        return url.substring(0, end);
    }

    @Override public ProviderDescriptor descriptor() { return descriptor; }
    @Override public boolean remote() {
        return !List.of("localhost", "127.0.0.1", "::1", "[::1]").contains(endpoint.getHost().toLowerCase(Locale.ROOT));
    }
    @Override public String status() {
        int current = concurrencyLimit();
        if (parallelism == 1) { return EmbeddingProvider.super.status(); }
        String reduced = current < parallelism ? " (reduced to " + current + " after rate limiting)" : "";
        return EmbeddingProvider.super.status() + "; parallel requests " + parallelism + reduced;
    }
    @Override public int bulkFanOut() { return parallelism; }
    int concurrencyLimit() { synchronized (throttleLock) { return concurrency; } }

    @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
        // A query has its own budget and one text: it never joins the bulk window. Every other call is bulk work,
        // so even a single batch gets the bulk retries and throttling.
        if (parallelism > 1 && queryDeadline.get() == null) { return parallelEmbed(texts); }
        var result = new ArrayList<float[]>();
        for (int i = 0; i < texts.size(); i += batch) {
            result.addAll(request(texts.subList(i, Math.min(texts.size(), i + batch))));
        }
        return result;
    }

    // Bulk retries per batch: 250 ms doubling, each wait capped; a longer Retry-After fails the call instead of sleeping.
    static final int BULK_RETRIES = 6;
    static final long MAX_BACKOFF_MILLIS = 30_000;
    static final long MAX_RETRY_AFTER_MILLIS = 60_000;

    /** One batch request in flight; only the coordinating thread reads it after the queue hands it over. */
    private static final class Call {
        final int index;
        final int size;
        final long deadline;
        final long epoch;
        java.util.concurrent.CompletableFuture<HttpResponse<String>> future;
        long completedAt;
        boolean timedOut;
        Call(int index, int size, long deadline, long epoch) {
            this.index = index; this.size = size; this.deadline = deadline; this.epoch = epoch;
        }
    }
    /** A retryable failure: what to report when retries run out, the server's Retry-After, and whether it is throttling. */
    private record Retry(IOException failure, long retryAfter, boolean throttled) { }
    private record Outcome(List<float[]> vectors, Retry retry) { }

    /**
     * The answered batches of this thread's last bulk call, if it failed, by their texts: only the thread's next call
     * may reuse them. The configuration is final, so the same texts embed to the same vectors.
     */
    private final ThreadLocal<Map<List<String>, List<float[]>>> salvaged = new ThreadLocal<>();

    // The calling thread coordinates: it keeps up to the adaptive limit of requests in flight on the
    // client's own async machinery, so no thread is created and a stop cancels every request.
    private List<float[]> parallelEmbed(List<String> texts) throws IOException {
        int count = (texts.size() + batch - 1) / batch;
        var vectors = new ArrayList<List<float[]>>(java.util.Collections.<List<float[]>>nCopies(count, null));
        int[] attempts = new int[count];
        var waiting = new java.util.ArrayDeque<Integer>();
        int done = reuseSalvaged(texts, vectors, waiting);
        var inFlight = new java.util.HashMap<Integer, Call>();
        var completed = new java.util.concurrent.LinkedBlockingQueue<Call>();
        long resumeAt = 0;
        boolean finished = false;
        try {
            while (done < count) {
                checkCancelled();
                done += settleDuringPause(resumeAt, inFlight, completed, vectors, attempts, waiting);
                resumeAt = 0;
                fillWindow(texts, waiting, inFlight, completed);
                if (done == count) { break; }
                var call = completed.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (call == null) {
                    expire(inFlight.values());
                } else {
                    long until = settle(call, inFlight, vectors, attempts, waiting);
                    if (until == 0) { done++; } else { resumeAt = laterResume(resumeAt, until); }
                }
            }
            finished = true;
        } catch (InterruptedException e) {
            throw interrupted();
        } finally {
            cancelAll(inFlight.values());
            if (!finished) { salvage(texts, vectors); }
        }
        return flatten(vectors, texts.size());
    }

    private static List<float[]> flatten(List<List<float[]>> parts, int size) {
        var result = new ArrayList<float[]>(size);
        for (var part : parts) { result.addAll(part); }
        return result;
    }

    /** Starts waiting batches while the adaptive limit leaves room in flight. */
    private void fillWindow(List<String> texts, java.util.Deque<Integer> waiting, java.util.Map<Integer, Call> inFlight,
        java.util.concurrent.BlockingQueue<Call> completed) throws IOException {
        while (!waiting.isEmpty() && inFlight.size() < concurrencyLimit()) {
            int index = waiting.poll();
            inFlight.put(index, start(index, batchOf(texts, index), completed));
        }
    }

    /** Takes this thread's salvaged batches into {@code vectors}, queues the rest, and returns how many were reused. */
    private int reuseSalvaged(List<String> texts, List<List<float[]>> vectors, java.util.Deque<Integer> waiting) {
        int reusedCount = 0;
        var kept = salvaged.get();
        salvaged.remove();
        for (int i = 0; i < vectors.size(); i++) {
            var reused = kept == null ? null : kept.get(batchOf(texts, i));
            if (reused != null) { vectors.set(i, reused); reusedCount++; } else { waiting.add(i); }
        }
        return reusedCount;
    }

    /**
     * Waits until {@code resumeAt} (no pause when 0) while settling answers that land; returns how many batches completed.
     */
    private int settleDuringPause(long resumeAt, java.util.Map<Integer, Call> inFlight,
        java.util.concurrent.BlockingQueue<Call> completed, List<List<float[]>> vectors, int[] attempts,
        java.util.Deque<Integer> waiting) throws IOException, InterruptedException {
        int settled = 0;
        if (resumeAt == 0) { return settled; }
        // The pause withholds new sends only: answers already in flight are still read as they land.
        long left = millisUntil(resumeAt);
        while (left > 0) {
            checkCancelled();
            long part = Math.min(100, left);
            delay.waitMillis(part);
            left -= part;
            expire(inFlight.values());
            for (Call call; (call = completed.poll()) != null; ) {
                long until = settle(call, inFlight, vectors, attempts, waiting);
                if (until == 0) { settled++; } else { left = Math.max(left, millisUntil(until)); }
            }
        }
        return settled;
    }

    /** The later of the current resume time (0 when none) and {@code until}, on the wrapping nanoTime scale. */
    private static long laterResume(long resumeAt, long until) {
        return resumeAt == 0 || until - resumeAt > 0 ? until : resumeAt;
    }

    private static void cancelAll(java.util.Collection<Call> calls) {
        for (var call : calls) { call.future.cancel(true); }
    }

    private List<String> batchOf(List<String> texts, int index) {
        return texts.subList(index * batch, Math.min(texts.size(), (index + 1) * batch));
    }

    /** Keeps the answered batches of a failed call for this thread's next call. */
    private void salvage(List<String> texts, List<List<float[]>> vectors) {
        var kept = new java.util.HashMap<List<String>, List<float[]>>();
        for (int i = 0; i < vectors.size(); i++) {
            if (vectors.get(i) != null) { kept.put(List.copyOf(batchOf(texts, i)), vectors.get(i)); }
        }
        if (!kept.isEmpty()) { salvaged.set(kept); }
    }

    /**
     * Takes one answered call: stores its vectors and returns 0, or requeues it and returns when new requests may resume.
     * A non-retryable answer throws at once.
     */
    private long settle(Call call, java.util.Map<Integer, Call> inFlight, List<List<float[]>> vectors, int[] attempts,
        java.util.Deque<Integer> waiting) throws IOException {
        inFlight.remove(call.index);
        var outcome = outcome(call);
        if (outcome.retry() == null) {
            vectors.set(call.index, outcome.vectors());
            recordSuccess();
            return 0;
        }
        long until = scheduleRetry(call, outcome.retry(), attempts);
        waiting.addFirst(call.index);
        return until == 0 ? 1 : until;
    }

    private static long millisUntil(long nanos) {
        long remaining = nanos - System.nanoTime();
        return remaining <= 0 ? 0 : java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining + 999_999);
    }

    /** Counts the retry and returns when new requests may resume, or throws once the batch has no retries left. */
    private long scheduleRetry(Call call, Retry retry, int[] attempts) throws IOException {
        if (attempts[call.index] >= BULK_RETRIES || retry.retryAfter() > MAX_RETRY_AFTER_MILLIS) { throw retry.failure(); }
        long pause = Math.max(Math.min(MAX_BACKOFF_MILLIS, 250L << attempts[call.index]), retry.retryAfter());
        attempts[call.index]++;
        if (retry.throttled()) { throttle(call.epoch); }
        // Measured from the response, so failures of one window share a single pause.
        return call.completedAt + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(pause);
    }

    private Call start(int index, List<String> texts, java.util.concurrent.BlockingQueue<Call> completed) throws IOException {
        Duration requestTimeout = requestTimeout(texts.size());
        var call = new Call(index, texts.size(), System.nanoTime() + requestTimeout.toNanos(), throttleEpoch());
        try {
            call.future = client.sendAsync(buildRequest(texts, requestTimeout), HttpResponse.BodyHandlers.ofString());
        } catch (ProviderFactory.ProxyConfigurationException e) { throw new IOException(e.getMessage()); }
        catch (RuntimeException e) { throw new IOException("Invalid embedding request"); }
        call.future.whenComplete((response, failure) -> {
            call.completedAt = System.nanoTime();
            completed.add(call);
        });
        return call;
    }

    private static void expire(java.util.Collection<Call> calls) {
        long now = System.nanoTime();
        for (var call : calls) {
            if (!call.timedOut && now - call.deadline > 0) {
                call.timedOut = true;
                call.future.cancel(true);
            }
        }
    }

    private static Outcome outcome(Call call) throws IOException {
        HttpResponse<String> response;
        try { response = call.future.getNow(null); }
        catch (java.util.concurrent.CancellationException | java.util.concurrent.CompletionException e) {
            return new Outcome(null, failure(call, e));
        }
        int status = response.statusCode();
        if (status == 429 || status >= 500) {
            IOException failure = status == 429 ? new RateLimited() : new IOException("Embedding endpoint HTTP " + status);
            return new Outcome(null, new Retry(failure, retryAfter(response), true));
        }
        if (status != 200) { throw new IOException("Embedding endpoint HTTP " + status); }
        return new Outcome(parseEmbeddings(response, call.size), null);
    }

    // Never propagate endpoint response bodies, request details or credentials.
    private static Retry failure(Call call, RuntimeException e) throws IOException {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ProviderFactory.ProxyConfigurationException proxy) { throw new IOException(proxy.getMessage()); }
        }
        boolean timeout = call.timedOut || e.getCause() instanceof java.net.http.HttpTimeoutException;
        return new Retry(new IOException(timeout ? "Embedding endpoint timed out" : "Embedding endpoint unavailable"), 0, false);
    }

    private long throttleEpoch() { synchronized (throttleLock) { return epoch; } }

    // Halve once per window of requests that saw throttling; restore one slot per limit-many successes.
    private void throttle(long callEpoch) {
        synchronized (throttleLock) {
            if (callEpoch == epoch) {
                concurrency = Math.max(1, concurrency / 2);
                epoch++;
            }
            streak = 0;
        }
    }

    private void recordSuccess() {
        synchronized (throttleLock) {
            if (concurrency < parallelism && ++streak >= concurrency) {
                concurrency++;
                streak = 0;
            }
        }
    }

    static final class RateLimited extends IOException {
        private static final long serialVersionUID = 1L;

        RateLimited() { super("Embedding endpoint rate limited; retry later"); }
    }

    private Duration requestTimeout(int size) { return scaleTimeout ? Duration.ofSeconds(10L + size) : timeout; }

    private HttpRequest buildRequest(List<String> texts, Duration requestTimeout) {
        var request = HttpRequest.newBuilder(endpoint).timeout(requestTimeout).header("Content-Type", "application/json");
        if (!key.isBlank()) { request.header("Authorization", "Bearer " + key); }
        var body = new Gson().toJson(Map.of("model", descriptor.model(), "input", texts));
        return request.POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private List<float[]> request(List<String> texts) throws IOException {
        Long deadline = queryDeadline.get();
        Duration requestTimeout = budgetedTimeout(requestTimeout(texts.size()), deadline);
        int retries = deadline == null ? 2 : 0;
        for (int attempt = 0; ; attempt++) {
            try {
                var vectors = requestOnce(texts, requestTimeout, attempt, retries);
                if (vectors.isPresent()) { return vectors.get(); }
            } catch (java.net.http.HttpTimeoutException e) {
                backOff(attempt, retries, "Embedding endpoint timed out");
            } catch (InterruptedException e) {
                throw interrupted();
            } catch (IOException e) {
                rethrowIfReportable(e);
                backOff(attempt, retries, "Embedding endpoint unavailable");
            } catch (RuntimeException e) { throw invalidRequest(e); }
        }
    }

    /** The request timeout cut to what is left of a query's budget; a spent budget fails the query. */
    private static Duration budgetedTimeout(Duration requestTimeout, Long deadline) throws IOException {
        if (deadline == null) { return requestTimeout; }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) { throw new IOException("Embedding query timed out"); }
        return Duration.ofNanos(Math.min(remaining, requestTimeout.toNanos()));
    }

    /** One attempt of {@link #request}: the vectors, or empty when a throttled or failed answer should be retried. */
    private Optional<List<float[]>> requestOnce(List<String> texts, Duration requestTimeout, int attempt, int retries)
        throws IOException, InterruptedException {
        checkCancelled();
        var response = send(buildRequest(texts, requestTimeout), requestTimeout);
        int status = response.statusCode();
        if ((status == 429 || status >= 500) && attempt < retries) {
            long pause = Math.max(250L << attempt, retryAfter(response));
            if (pause > requestTimeout.toMillis()) { throw new RateLimited(); }
            waitDelay(pause);
            return Optional.empty();
        }
        if (status == 429) { throw new RateLimited(); }
        if (status != 200) { throw new IOException("Embedding endpoint HTTP " + status); }
        return Optional.of(parseEmbeddings(response, texts.size()));
    }

    /** Fails with {@code exhausted} once the retries are spent, else waits before the next attempt. */
    private void backOff(int attempt, int retries, String exhausted) throws IOException {
        if (attempt >= retries) { throw new IOException(exhausted); }
        try { waitDelay(250L << attempt); }
        catch (InterruptedException interrupted) { throw interrupted(); }
    }

    /** Rethrows a proxy refusal or one of our own messages; any other failure is retried or reported generically. */
    private static void rethrowIfReportable(IOException e) throws IOException {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ProviderFactory.ProxyConfigurationException proxy) {
                throw new IOException(proxy.getMessage());
            }
        }
        // Never propagate endpoint response bodies, request details or credentials.
        if (e.getMessage() != null && (e.getMessage().startsWith("Embedding ") || e.getMessage().equals("Invalid embedding response"))) {
            throw e;
        }
    }

    private static IOException invalidRequest(RuntimeException e) {
        if (e instanceof ProviderFactory.ProxyConfigurationException) { return new IOException(e.getMessage()); }
        return new IOException("Invalid embedding request");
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
