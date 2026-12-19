// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public class OpenAiParallelEmbeddingTest {
    static final ProviderDescriptor DESCRIPTOR = new ProviderDescriptor("test", "q:", "d:", "mean", 3, 2, "r", "");

    interface Handler { void handle(List<String> input, HttpExchange exchange) throws IOException; }

    /** A stub /v1/embeddings endpoint that tracks concurrent requests and records every request body in arrival order. */
    static final class Stub implements AutoCloseable {
        final HttpServer server;
        final ExecutorService executor = Executors.newCachedThreadPool();
        final AtomicInteger requests = new AtomicInteger();
        final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch release = new CountDownLatch(1);

        Stub(Handler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/v1/embeddings", exchange -> {
                try (exchange) {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    bodies.add(exchange.getRequestHeaders().getFirst("Authorization") + " " + body);
                    requests.incrementAndGet();
                    var input = new ArrayList<String>();
                    for (var text : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("input")) {
                        input.add(text.getAsString());
                    }
                    handler.handle(input, exchange);
                }
            });
            server.start();
        }
        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1"; }
        void await(CountDownLatch latch) {
            try { latch.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        @Override public void close() { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }

    /** Text "tK" embeds as [K, 1, 1]; rows come back in reverse index order to exercise the index mapping. */
    static void ok(List<String> input, HttpExchange exchange) throws IOException {
        var rows = new ArrayList<String>();
        for (int i = input.size() - 1; i >= 0; i--) {
            rows.add("{\"index\":" + i + ",\"embedding\":[" + input.get(i).substring(1) + ",1,1]}");
        }
        byte[] body = ("{\"data\":[" + String.join(",", rows) + "]}").getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    static void status(HttpExchange exchange, int status, String retryAfter) throws IOException {
        if (retryAfter != null) { exchange.getResponseHeaders().set("Retry-After", retryAfter); }
        exchange.sendResponseHeaders(status, -1);
    }

    static List<String> texts(int count) {
        var texts = new ArrayList<String>();
        for (int i = 0; i < count; i++) { texts.add("t" + i); }
        return texts;
    }

    /** Delegates to a real client, keeps every future it hands out and the most requests outstanding at once. */
    static final class RecordingClient extends HttpClient {
        final HttpClient delegate = HttpClient.newHttpClient();
        final List<CompletableFuture<?>> futures = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger maxInFlight = new AtomicInteger();
        @Override public java.util.Optional<java.net.CookieHandler> cookieHandler() { return delegate.cookieHandler(); }
        @Override public java.util.Optional<Duration> connectTimeout() { return delegate.connectTimeout(); }
        @Override public Redirect followRedirects() { return delegate.followRedirects(); }
        @Override public java.util.Optional<java.net.ProxySelector> proxy() { return delegate.proxy(); }
        @Override public javax.net.ssl.SSLContext sslContext() { return delegate.sslContext(); }
        @Override public javax.net.ssl.SSLParameters sslParameters() { return delegate.sslParameters(); }
        @Override public java.util.Optional<java.net.Authenticator> authenticator() { return delegate.authenticator(); }
        @Override public Version version() { return delegate.version(); }
        @Override public java.util.Optional<java.util.concurrent.Executor> executor() { return delegate.executor(); }
        @Override public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException { return delegate.send(request, handler); }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            var future = delegate.sendAsync(request, handler);
            synchronized (futures) {
                futures.add(future);
                maxInFlight.accumulateAndGet((int) futures.stream().filter(f -> !f.isDone()).count(), Math::max);
            }
            return future;
        }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
            HttpResponse.PushPromiseHandler<T> push) { return sendAsync(request, handler); }
        // The client reports an aborted exchange as an exceptional completion.
        long aborted() { synchronized (futures) { return futures.stream().filter(CompletableFuture::isCompletedExceptionally).count(); } }
        boolean allDone() { synchronized (futures) { return futures.stream().allMatch(CompletableFuture::isDone); } }
    }

    private final List<AutoCloseable> resources = new ArrayList<>();
    @After public void close() throws Exception { for (var resource : resources) { resource.close(); } }
    private Stub stub(Handler handler) throws IOException { var stub = new Stub(handler); resources.add(stub); return stub; }

    private static OpenAiEmbeddingProvider provider(Stub stub, int batch, HttpClient client, OpenAiEmbeddingProvider.Delay delay,
        int parallelism) {
        return new OpenAiEmbeddingProvider(DESCRIPTOR, new OpenAiEmbeddingProvider.Api(stub.url(), "secret"), batch, client,
            new OpenAiEmbeddingProvider.TimeoutPolicy(Duration.ofSeconds(20), false), delay, parallelism);
    }

    private static void assertOrdered(List<float[]> vectors, int count) {
        assertEquals(count, vectors.size());
        for (int i = 0; i < count; i++) { assertEquals("vector " + i, i, vectors.get(i)[0], 0f); }
    }

    @Test public void parallelRequestsOverlapUpToTheLimitAndKeepInputOrder() throws Exception {
        var allArrived = new CountDownLatch(3);
        var othersAnswered = new CountDownLatch(2);
        var holder = new AtomicReference<Stub>();
        var stub = stub((input, exchange) -> {
            allArrived.countDown();
            holder.get().await(allArrived);
            // The first batch answers last, so completion order differs from input order.
            if (input.contains("t0")) { holder.get().await(othersAnswered); }
            ok(input, exchange);
            othersAnswered.countDown();
        });
        holder.set(stub);
        var client = new RecordingClient();
        var provider = provider(stub, 2, client, millis -> fail("no backoff expected"), 3);
        var vectors = provider.rawEmbed(texts(12));
        assertOrdered(vectors, 12);
        assertEquals(3, client.maxInFlight.get());
        assertEquals(6, stub.requests.get());
        assertEquals(3, provider.bulkFanOut());
    }

    @Test public void parallelismOneSendsTheSameRequestsInTheSameOrderAsBefore() throws Exception {
        var stub = stub(OpenAiParallelEmbeddingTest::ok);
        var legacy = new OpenAiEmbeddingProvider(DESCRIPTOR, stub.url(), "secret", 2, HttpClient.newHttpClient(),
            Duration.ofSeconds(20), millis -> { });
        assertOrdered(legacy.rawEmbed(texts(5)), 5);
        var before = List.copyOf(stub.bodies);
        stub.bodies.clear();
        var client = new RecordingClient();
        var one = provider(stub, 2, client, millis -> { }, 1);
        assertOrdered(one.rawEmbed(texts(5)), 5);
        assertEquals(3, before.size());
        assertEquals(before, stub.bodies);
        assertEquals(1, client.maxInFlight.get());
        assertEquals(1, one.bulkFanOut());
        assertFalse(one.status().contains("parallel"));
    }

    @Test public void queriesDoNotUseTheBulkWindowAndASingleBatchSendsOneRequest() throws Exception {
        var stub = stub(OpenAiParallelEmbeddingTest::ok);
        var client = new RecordingClient();
        var provider = provider(stub, 2, client, millis -> { }, 4);
        var done = provider.beginQuery(Duration.ofSeconds(20));
        try { assertOrdered(provider.rawEmbed(texts(5)), 5); }
        finally { done.run(); }
        assertEquals(1, client.maxInFlight.get());
        assertEquals(3, stub.requests.get());
        assertOrdered(provider.rawEmbed(texts(2)), 2);
        assertEquals(4, stub.requests.get());
        assertEquals(1, client.maxInFlight.get());
    }

    @Test public void aSingleBulkBatchGetsTheBulkRetriesAndThrottling() throws Exception {
        var failures = new AtomicInteger(3);
        var stub = stub((input, exchange) -> {
            if (failures.getAndDecrement() > 0) { status(exchange, 503, null); return; }
            ok(input, exchange);
        });
        var limits = Collections.synchronizedList(new ArrayList<Integer>());
        var self = new AtomicReference<OpenAiEmbeddingProvider>();
        var provider = provider(stub, 2, HttpClient.newHttpClient(), millis -> limits.add(self.get().concurrencyLimit()), 2);
        self.set(provider);
        // One batch of indexing work: three 503s exceed the query path's two retries but not the bulk six.
        assertOrdered(provider.rawEmbed(texts(2)), 2);
        assertEquals(4, stub.requests.get());
        assertEquals(1, (int) limits.get(0));
    }

    @Test public void aNonRetryableAnswerDuringAPauseFailsWithoutWaitingItOut() throws Exception {
        var paused = new CountDownLatch(1);
        var holder = new AtomicReference<Stub>();
        var stub = stub((input, exchange) -> {
            if (input.contains("t0")) { status(exchange, 429, "30"); return; }
            holder.get().await(paused);
            status(exchange, 400, null);
        });
        holder.set(stub);
        var client = new RecordingClient();
        var delays = Collections.synchronizedList(new ArrayList<Long>());
        var provider = provider(stub, 1, client, millis -> {
            delays.add(millis);
            paused.countDown();
            // Let the second batch's 400 land while the 30 s pause is still running.
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (client.futures.size() < 2 || !client.futures.get(1).isDone()) {
                if (System.nanoTime() > until) { break; }
                Thread.onSpinWait();
            }
        }, 2);
        var failure = assertThrows(IOException.class, () -> provider.rawEmbed(texts(2)));
        assertEquals("Embedding endpoint HTTP 400", failure.getMessage());
        assertTrue(delays.toString(), delays.stream().mapToLong(Long::longValue).sum() < 1_000);
        // The throttled batch was not resent.
        assertEquals(2, stub.requests.get());
    }

    @Test public void failedBatchFailsTheCallAndCancelsTheRest() throws Exception {
        var holder = new AtomicReference<Stub>();
        var stub = stub((input, exchange) -> {
            if (input.contains("t1")) { status(exchange, 400, null); return; }
            holder.get().await(holder.get().release);
            ok(input, exchange);
        });
        holder.set(stub);
        var client = new RecordingClient();
        var provider = provider(stub, 1, client, millis -> fail("a 400 is not retried"), 4);
        var failure = assertThrows(IOException.class, () -> provider.rawEmbed(texts(8)));
        assertEquals("Embedding endpoint HTTP 400", failure.getMessage());
        // Four were in flight: the failed one answered, the other three were cancelled; nothing new was sent.
        assertEquals(4, client.futures.size());
        assertEquals(3, client.aborted());
        assertTrue(client.allDone());
        assertFalse(failure.getMessage().contains("secret"));
    }

    @Test public void theRetryOfAFailedCallResendsOnlyTheBatchesThatFailed() throws Exception {
        // t2 fails past its bulk retries; the caller then retries the whole call, as indexing does.
        var t2Failures = new AtomicInteger(OpenAiEmbeddingProvider.BULK_RETRIES + 1);
        var othersAnswered = new CountDownLatch(3);
        var holder = new AtomicReference<Stub>();
        var sent = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        var stub = stub((input, exchange) -> {
            input.forEach(text -> sent.computeIfAbsent(text, t -> new AtomicInteger()).incrementAndGet());
            if (input.contains("d:t2") && t2Failures.getAndDecrement() > 0) {
                holder.get().await(othersAnswered);
                status(exchange, 503, null);
                return;
            }
            ok(input.stream().map(text -> text.substring(2)).toList(), exchange);
            othersAnswered.countDown();
        });
        holder.set(stub);
        var provider = provider(stub, 1, HttpClient.newHttpClient(), millis -> { }, 4);
        var texts = texts(4);

        var failure = assertThrows(IOException.class, () -> provider.embed(texts, EmbeddingProvider.Role.DOCUMENT));
        assertEquals("Embedding endpoint HTTP 503", failure.getMessage());
        var vectors = provider.embed(texts, EmbeddingProvider.Role.DOCUMENT);

        assertEquals(4, vectors.size());
        for (int i = 0; i < 4; i++) { assertEquals("vector " + i, i, vectors.get(i)[0] * Math.sqrt(i * i + 1), 1e-5); }
        for (String done : List.of("d:t0", "d:t1", "d:t3")) { assertEquals(done + " is sent once", 1, sent.get(done).get()); }
        assertEquals(OpenAiEmbeddingProvider.BULK_RETRIES + 2, sent.get("d:t2").get());
    }

    /** A stub that counts each text sent and fails the batch of each named text past its bulk retries, once. */
    private Stub failingPastRetries(Map<String, AtomicInteger> sent, String... failing) throws IOException {
        var failures = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        for (String text : failing) { failures.put(text, new AtomicInteger(OpenAiEmbeddingProvider.BULK_RETRIES + 1)); }
        return stub((input, exchange) -> {
            input.forEach(text -> sent.computeIfAbsent(text, t -> new AtomicInteger()).incrementAndGet());
            for (String text : input) {
                var left = failures.get(text);
                if (left != null && left.getAndDecrement() > 0) { status(exchange, 503, null); return; }
            }
            ok(input, exchange);
        });
    }

    private static List<String> texts(int from, int count) {
        var texts = new ArrayList<String>();
        for (int i = from; i < from + count; i++) { texts.add("t" + i); }
        return texts;
    }

    private static void assertVectorsOf(List<String> texts, List<float[]> vectors) {
        assertEquals(texts.size(), vectors.size());
        for (int i = 0; i < texts.size(); i++) {
            assertEquals(texts.get(i), Float.parseFloat(texts.get(i).substring(1)), vectors.get(i)[0], 0f);
        }
    }

    @Test public void theKeptBatchesServeOnlyTheNextCall() throws Exception {
        var sent = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        var provider = provider(failingPastRetries(sent, "t2"), 1, HttpClient.newHttpClient(), millis -> { }, 4);

        assertThrows(IOException.class, () -> provider.rawEmbed(texts(0, 4)));
        assertVectorsOf(texts(10, 4), provider.rawEmbed(texts(10, 4)));
        assertVectorsOf(texts(0, 4), provider.rawEmbed(texts(0, 4)));

        // The unrelated call in between ended the kept batches: the third call sends every batch again.
        assertEquals(sent.toString(), 2, sent.get("t0").get());
        assertEquals(sent.toString(), 2, sent.get("t1").get());
        assertEquals(sent.toString(), 2, sent.get("t3").get());
    }

    @Test public void concurrentCallsKeepTheirOwnBatches() throws Exception {
        var sent = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        var provider = provider(failingPastRetries(sent, "t2", "t6"), 1, HttpClient.newHttpClient(), millis -> { }, 4);
        var first = Executors.newSingleThreadExecutor();
        var second = Executors.newSingleThreadExecutor();
        resources.add(first::shutdownNow);
        resources.add(second::shutdownNow);
        var start = new CountDownLatch(1);
        // Both calls fail before either retries: each retry must still find its own call's batches.
        var bothFailed = new java.util.concurrent.CyclicBarrier(2);
        java.util.function.Function<List<String>, java.util.concurrent.Callable<List<float[]>>> failThenRetry = texts -> () -> {
            start.await(10, TimeUnit.SECONDS);
            assertThrows(IOException.class, () -> provider.rawEmbed(texts));
            bothFailed.await(10, TimeUnit.SECONDS);
            return provider.rawEmbed(texts);
        };
        var a = first.submit(failThenRetry.apply(texts(0, 4)));
        var b = second.submit(failThenRetry.apply(texts(4, 4)));
        start.countDown();

        assertVectorsOf(texts(0, 4), a.get(30, TimeUnit.SECONDS));
        assertVectorsOf(texts(4, 4), b.get(30, TimeUnit.SECONDS));
        for (String done : List.of("t0", "t1", "t3", "t4", "t5", "t7")) {
            assertEquals(done + " is sent once: " + sent, 1, sent.get(done).get());
        }
    }

    @Test public void anotherThreadDoesNotTakeTheBatchesKeptForARetry() throws Exception {
        var sent = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        var provider = provider(failingPastRetries(sent, "t2"), 1, HttpClient.newHttpClient(), millis -> { }, 4);
        var failing = Executors.newSingleThreadExecutor();
        var other = Executors.newSingleThreadExecutor();
        resources.add(failing::shutdownNow);
        resources.add(other::shutdownNow);

        failing.submit(() -> assertThrows(IOException.class, () -> provider.rawEmbed(texts(0, 4)))).get(30, TimeUnit.SECONDS);
        assertVectorsOf(texts(0, 4), other.submit(() -> provider.rawEmbed(texts(0, 4))).get(30, TimeUnit.SECONDS));
        assertEquals("the other thread sent every batch itself: " + sent, 2, sent.get("t0").get()); //$NON-NLS-1$
        assertVectorsOf(texts(0, 4), failing.submit(() -> provider.rawEmbed(texts(0, 4))).get(30, TimeUnit.SECONDS));

        // The other thread sent its own; the failed call's retry still reused what that call had answered.
        assertEquals(sent.toString(), 2, sent.get("t0").get());
        assertEquals(sent.toString(), OpenAiEmbeddingProvider.BULK_RETRIES + 3, sent.get("t2").get());
    }

    @Test public void retryAfterPausesNewRequestsAndThrottlingHalvesConcurrency() throws Exception {
        var first = new AtomicBoolean(true);
        var stub = stub((input, exchange) -> {
            if (first.getAndSet(false)) { status(exchange, 429, "3"); return; }
            ok(input, exchange);
        });
        var delays = Collections.synchronizedList(new ArrayList<Long>());
        var limits = Collections.synchronizedList(new ArrayList<Integer>());
        var self = new AtomicReference<OpenAiEmbeddingProvider>();
        var statuses = Collections.synchronizedList(new ArrayList<String>());
        var provider = provider(stub, 1, HttpClient.newHttpClient(), millis -> {
            delays.add(millis);
            limits.add(self.get().concurrencyLimit());
            statuses.add(self.get().status());
        }, 4);
        self.set(provider);
        assertOrdered(provider.rawEmbed(texts(8)), 8);
        // One pause, waited in slices so answers in flight are still read.
        long total = delays.stream().mapToLong(Long::longValue).sum();
        assertTrue(delays.toString(), total > 2_000 && total <= 3_000);
        assertTrue(delays.toString(), delays.stream().allMatch(d -> d <= 100));
        assertEquals(2, (int) limits.get(0));
        assertTrue(statuses.get(0), statuses.get(0).contains("reduced to 2"));
        assertEquals(9, stub.requests.get());
    }

    @Test public void retryAfterAsHttpDateIsHonoured() throws Exception {
        var first = new AtomicBoolean(true);
        var stub = stub((input, exchange) -> {
            if (first.getAndSet(false)) {
                status(exchange, 503, java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(3)
                    .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME));
                return;
            }
            ok(input, exchange);
        });
        var delays = Collections.synchronizedList(new ArrayList<Long>());
        var provider = provider(stub, 1, HttpClient.newHttpClient(), delays::add, 2);
        assertOrdered(provider.rawEmbed(texts(4)), 4);
        long total = delays.stream().mapToLong(Long::longValue).sum();
        assertTrue(delays.toString(), total >= 1_000 && total <= 3_000);
    }

    @Test public void throttledConcurrencyRecoversAfterSuccesses() throws Exception {
        var first = new AtomicBoolean(true);
        var stub = stub((input, exchange) -> {
            if (first.getAndSet(false)) { status(exchange, 429, null); return; }
            ok(input, exchange);
        });
        var limits = Collections.synchronizedList(new ArrayList<Integer>());
        var self = new AtomicReference<OpenAiEmbeddingProvider>();
        var provider = provider(stub, 1, HttpClient.newHttpClient(), millis -> limits.add(self.get().concurrencyLimit()), 2);
        self.set(provider);
        assertOrdered(provider.rawEmbed(texts(4)), 4);
        assertEquals(1, (int) limits.get(0));
        // The retried batch succeeds after the throttle: one success at limit 1 restores a slot.
        assertEquals(2, provider.concurrencyLimit());
        assertFalse(provider.status().contains("reduced"));
    }

    @Test public void retriesAreBoundedAndBackoffIsCapped() throws Exception {
        var stub = stub((input, exchange) -> status(exchange, 503, null));
        var delays = Collections.synchronizedList(new ArrayList<Long>());
        var provider = provider(stub, 1, HttpClient.newHttpClient(), delays::add, 2);
        var failure = assertThrows(IOException.class, () -> provider.rawEmbed(texts(2)));
        assertEquals("Embedding endpoint HTTP 503", failure.getMessage());
        assertFalse(delays.isEmpty());
        assertTrue(delays.toString(), delays.stream().allMatch(d -> d <= OpenAiEmbeddingProvider.MAX_BACKOFF_MILLIS));
        long backoffs = 0;
        for (int attempt = 0; attempt < OpenAiEmbeddingProvider.BULK_RETRIES; attempt++) {
            backoffs += Math.min(OpenAiEmbeddingProvider.MAX_BACKOFF_MILLIS, 250L << attempt);
        }
        assertTrue(delays.toString(), delays.stream().mapToLong(Long::longValue).sum() <= 2 * backoffs);
        assertTrue(stub.requests.get() <= 2 * (OpenAiEmbeddingProvider.BULK_RETRIES + 1));
    }

    @Test public void oversizedRetryAfterFailsInsteadOfSleeping() throws Exception {
        var stub = stub((input, exchange) -> status(exchange, 429, "120"));
        var client = new RecordingClient();
        var provider = provider(stub, 1, client, millis -> fail("must not sleep"), 2);
        assertThrows(OpenAiEmbeddingProvider.RateLimited.class, () -> provider.rawEmbed(texts(4)));
        assertTrue(client.futures.size() <= 2);
        assertTrue(client.allDone());
    }

    @Test public void cancellationDuringBackoffStopsPromptly() throws Exception {
        var stub = stub((input, exchange) -> status(exchange, 429, "30"));
        var client = new RecordingClient();
        var stopped = new AtomicBoolean();
        var delays = Collections.synchronizedList(new ArrayList<Long>());
        var provider = provider(stub, 1, client, millis -> { delays.add(millis); stopped.set(true); }, 2);
        var done = provider.beginRun(stopped::get);
        try {
            assertThrows(EmbeddingProvider.Stopped.class, () -> provider.rawEmbed(texts(4)));
        } finally { done.run(); }
        assertFalse(Thread.interrupted());
        // One 100 ms slice of the 30 s pause, then the stop: no retry was sent.
        assertEquals(List.of(100L), delays);
        assertTrue(client.futures.size() <= 2);
        assertTrue(client.allDone());
    }

    @Test public void cancellationWhileRequestsAreInFlightCancelsThem() throws Exception {
        var holder = new AtomicReference<Stub>();
        var arrived = new CountDownLatch(2);
        var stub = stub((input, exchange) -> {
            arrived.countDown();
            holder.get().await(holder.get().release);
        });
        holder.set(stub);
        var client = new RecordingClient();
        var stopped = new AtomicBoolean();
        var provider = provider(stub, 1, client, millis -> { }, 2);
        var executor = Executors.newSingleThreadExecutor();
        resources.add(executor::shutdownNow);
        var call = executor.submit(() -> {
            var done = provider.beginRun(stopped::get);
            try { return assertThrows(IOException.class, () -> provider.rawEmbed(texts(4))); }
            finally { done.run(); }
        });
        assertTrue(arrived.await(10, TimeUnit.SECONDS));
        stopped.set(true);
        assertTrue(call.get(10, TimeUnit.SECONDS) instanceof EmbeddingProvider.Stopped);
        assertEquals(2, client.futures.size());
        assertEquals(2, client.aborted());
    }

    @Test public void remoteParallelismSettingFollowsThePrecedenceChain() {
        assertEquals(1, SemanticSettings.from(Map.of()).remoteParallelism());
        var env = Map.of("EDT_MCP_SEMANTIC_PROVIDER", "openai", "EDT_MCP_SEMANTIC_REMOTE_PARALLELISM", "2");
        assertEquals(2, SemanticSettings.from(env, k -> null, Map.of(), 8).remoteParallelism());
        var property = SemanticSettings.from(env, Map.of("edt.mcp.semantic.remoteParallelism", "3")::get, Map.of(), 8);
        assertEquals(3, property.remoteParallelism());
        assertTrue(property.status(), property.status().contains(
            "Remote parallel requests: 3 (system property edt.mcp.semantic.remoteParallelism)"));
        var preference = SemanticSettings.from(env, Map.of("edt.mcp.semantic.remoteParallelism", "3")::get,
            Map.of("remoteParallelism", "5"), 8);
        assertEquals(5, preference.remoteParallelism());
        assertEquals("plugin preference remoteParallelism", preference.sources().get("EDT_MCP_SEMANTIC_REMOTE_PARALLELISM"));
        for (String invalid : List.of("0", "33", "x")) {
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_REMOTE_PARALLELISM", invalid), k -> null, Map.of(), 8);
            assertEquals(1, settings.remoteParallelism());
            assertTrue(settings.problems().toString(), settings.problems().stream()
                .anyMatch(p -> p.contains("EDT_MCP_SEMANTIC_REMOTE_PARALLELISM") && p.contains("integer 1..32")));
        }
        assertFalse(SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none")).status().contains("Remote parallel"));
        assertTrue(SemanticPreferences.KEYS.contains(SemanticPreferences.REMOTE_PARALLELISM));
        assertEquals("5", SemanticPreferencePage.hint(SemanticPreferences.REMOTE_PARALLELISM, preference));
        assertThrows(IllegalArgumentException.class, () -> new OpenAiEmbeddingProvider(DESCRIPTOR,
            new OpenAiEmbeddingProvider.Api("http://127.0.0.1:1/v1", ""), 2, HttpClient.newHttpClient(),
            new OpenAiEmbeddingProvider.TimeoutPolicy(Duration.ofSeconds(1), false), millis -> { }, 33));
    }
}
