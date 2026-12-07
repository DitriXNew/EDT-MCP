// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

public class VectorLayerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    static final ProviderDescriptor DESCRIPTOR = new ProviderDescriptor("test", "q:", "d:", "mean", 3, 2, "r", "");

    static class Provider implements EmbeddingProvider {
        final List<String> observed = new ArrayList<>();
        float[] vector = {3, 4, 12};
        boolean failure;
        @Override public ProviderDescriptor descriptor() { return DESCRIPTOR; }
        @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
            if (failure) { throw new IOException("Offline"); }
            observed.addAll(texts);
            return texts.stream().map(t -> vector.clone()).toList();
        }
    }

    @Test public void templatesTruncationAndValidation() throws Exception {
        var provider = new Provider();
        assertArrayEquals(new float[]{0.6f, 0.8f}, provider.embed(List.of("a"), EmbeddingProvider.Role.QUERY).get(0), 0.00001f);
        provider.embed(List.of("b"), EmbeddingProvider.Role.DOCUMENT);
        assertEquals(List.of("q:a", "d:b"), provider.observed);
        for (float[] invalid : List.of(new float[]{1}, new float[]{0,0,0}, new float[]{Float.NaN,1,2},
            new float[]{1,Float.POSITIVE_INFINITY,2}, new float[]{0,0,1})) {
            provider.vector = invalid;
            assertThrows(IOException.class, () -> provider.embed(List.of("bad"), EmbeddingProvider.Role.DOCUMENT));
        }
    }

    @Test public void crossWorkspaceCacheAndConfirmedEpochChange() throws Exception {
        var path = temp.newFolder().toPath();
        var a = new Provider();
        var first = new VectorSession(a, new VectorCache(path));
        first.check();
        assertEquals(1, first.documents(List.of("doc")).embedded());
        var b = new Provider();
        var second = new VectorSession(b, new VectorCache(path));
        second.check();
        assertEquals(1, second.documents(List.of("doc")).hits());
        b.failure = true;
        assertThrows(IOException.class, second::check);
        assertEquals(0, new VectorCache(path).header(second.identity).epoch());
        b.failure = false;
        b.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, second::check);
        assertEquals(1, new VectorCache(path).header(second.identity).epoch());
        assertThrows(IOException.class, () -> first.documents(List.of("doc")));
        second.check();
        assertEquals(1, second.documents(List.of("doc")).embedded());
    }

    @Test public void rejectedBatchNeverCached() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath());
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        for (float[] invalid : List.of(new float[]{1}, new float[]{0,0,0}, new float[]{Float.NaN,1,2},
            new float[]{1, Float.POSITIVE_INFINITY, 2}, new float[]{0,0,1})) {
            provider.vector = invalid;
            assertThrows(IOException.class, () -> session.documents(List.of("bad")));
            assertEquals(0, cache.size());
        }
        var countProvider = new Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (texts.size() > 1) { return List.of(); }
                return super.rawEmbed(texts);
            }
        };
        var countSession = new VectorSession(countProvider, cache);
        countSession.check();
        assertThrows(IOException.class, () -> countSession.documents(List.of("bad", "other")));
        assertEquals(0, cache.size());
        provider.vector = new float[]{3,4,12};
        assertEquals(1, session.documents(List.of("bad")).embedded());
    }

    @Test public void identityAndRegistry() throws Exception {
        var d = DESCRIPTOR;
        for (var other : List.of(
            new ProviderDescriptor("other", d.queryTemplate(), d.documentTemplate(), d.chain(), 3, 2, "r", ""),
            new ProviderDescriptor("test", "other", d.documentTemplate(), d.chain(), 3, 2, "r", ""),
            new ProviderDescriptor("test", d.queryTemplate(), "other", d.chain(), 3, 2, "r", ""),
            new ProviderDescriptor("test", d.queryTemplate(), d.documentTemplate(), "other", 3, 2, "r", ""),
            new ProviderDescriptor("test", d.queryTemplate(), d.documentTemplate(), d.chain(), 4, 2, "r", ""),
            new ProviderDescriptor("test", d.queryTemplate(), d.documentTemplate(), d.chain(), 3, 1, "r", ""),
            new ProviderDescriptor("test", d.queryTemplate(), d.documentTemplate(), d.chain(), 3, 2, "other", ""),
            new ProviderDescriptor("test", d.queryTemplate(), d.documentTemplate(), d.chain(), 3, 2, "r", "file"))) {
            assertNotEquals(d.identity(), other.identity());
        }
        var clock = new AtomicLong(System.currentTimeMillis());
        var cache = new VectorCache(temp.newFolder().toPath(), clock::get);
        var one = temp.newFolder().toPath();
        var two = temp.newFolder().toPath();
        cache.register(one); cache.register(two);
        assertEquals(2, cache.registeredWorkspaces());
        Files.delete(two);
        assertEquals(1, cache.registeredWorkspaces());
        clock.addAndGet(Duration.ofDays(30).toMillis());
        assertEquals(0, cache.registeredWorkspaces());
    }

    @Test public void crossProcessLock() throws Exception {
        var root = temp.newFolder().toPath();
        var source = temp.getRoot().toPath().resolve("LockHolder.java");
        Files.writeString(source, """
            import java.nio.file.*;
            import java.nio.channels.*;
            class LockHolder {
                public static void main(String[] args) throws Exception {
                    try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                         var lock = channel.lock()) {
                        System.out.println("locked");
                        System.out.flush();
                        System.in.read();
                    }
                }
            }
            """);
        var javaCommand = java.nio.file.Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        var process = new ProcessBuilder(javaCommand.toString(), "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
            source.toString(), root.resolve("cache.lock").toString())
            .redirectErrorStream(true).start();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var reader = process.inputReader()) {
            assertEquals("locked", executor.submit(reader::readLine).get(30, java.util.concurrent.TimeUnit.SECONDS));
            var started = new java.util.concurrent.CountDownLatch(1);
            var operation = executor.submit(() -> {
                started.countDown();
                return new VectorCache(root).size();
            });
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> operation.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
            process.getOutputStream().write(1);
            process.getOutputStream().flush();
            assertEquals(Long.valueOf(0), operation.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
            executor.shutdownNow();
        }
    }

    @Test public void exportImportAndPrune() throws Exception {
        var a = new VectorCache(temp.newFolder().toPath());
        var session = new VectorSession(new Provider(), a);
        session.check();
        session.documents(List.of("doc"));
        var file = temp.getRoot().toPath().resolve("export");
        a.exportTo(session.identity, file);
        var b = new VectorCache(temp.newFolder().toPath());
        assertEquals(1, b.importFrom(session.identity, file, 2).skipped());
        var second = new VectorSession(new Provider(), b); second.check();
        assertEquals(1, b.importFrom(session.identity, file, 2).imported());
        assertEquals(1, second.documents(List.of("doc")).hits());
        assertEquals(0, b.prune(Duration.ofDays(1)));
        assertEquals(1, b.prune(Duration.ZERO));
    }

    @Test public void periodicCanariesStopIngestionAndTolerateSmallDrift() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath());
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{3.001f,4,12};
        session.check();
        assertEquals(0, session.epoch());
        for (int i = 0; i < 15; i++) { session.documents(List.of("document " + i)); }
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, () -> session.documents(List.of("not cached")));
        assertEquals(1, cache.header(session.identity).epoch());
        session.check();
        assertEquals(1, session.documents(List.of("document 0")).embedded());
        assertEquals(1, session.documents(List.of("not cached")).embedded());
    }

    @Test public void networkFailureBetweenMismatchesIsNotConfirmation() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath());
        var remaining = new AtomicInteger(Integer.MAX_VALUE);
        var provider = new Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (remaining.getAndDecrement() <= 0) { throw new IOException("Offline"); }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{4,-3,12};
        remaining.set(2);
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        remaining.set(Integer.MAX_VALUE);
        provider.vector = new float[]{3,4,12};
        session.check();
        assertEquals(0, session.epoch());
    }

    @Test public void dimensionChangeConfirmedAndThenRefused() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath());
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{1,2};
        assertThrows(IOException.class, session::check);
        assertEquals(1, cache.header(session.identity).epoch());
        assertThrows(IOException.class, session::check);
        assertEquals(1, cache.header(session.identity).epoch());
        provider.vector = new float[]{3,4,12};
        session.check();
        assertEquals(1, session.epoch());
    }

    @Test public void routingBoundary() {
        assertEquals("ru", KeywordIndex.queryScript("АB"));
        assertEquals("en", KeywordIndex.queryScript("АBC"));
        assertEquals("ru", KeywordIndex.queryScript("Поиск значения"));
        assertEquals("en", KeywordIndex.queryScript("Find value"));
    }

    @Test public void httpTimeoutIsActionable() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                try { release.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "secret", 64, HttpClient.newHttpClient(), Duration.ofMillis(200), millis -> { });
            var failure = assertThrows(IOException.class, () -> provider.embed(List.of("x"), EmbeddingProvider.Role.QUERY));
            assertEquals("Embedding endpoint timed out", failure.getMessage());
        } finally { release.countDown(); server.stop(0); }
    }

    @Test public void httpBatchRetryAndKeyRedaction() throws Exception {
        var calls = new AtomicInteger();
        var delays = new ArrayList<Long>();
        var observed = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                var json = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                var input = json.getAsJsonArray("input");
                if (calls.incrementAndGet() == 1) {
                    exchange.getResponseHeaders().set("Retry-After", "2");
                    exchange.sendResponseHeaders(429, -1);
                    return;
                }
                if (exchange.getRequestHeaders().getFirst("Authorization").equals("Bearer secret")) {
                    for (var text : input) { observed.add(text.getAsString()); }
                }
                var rows = new ArrayList<String>();
                for (int i = input.size()-1; i >= 0; i--) {
                    rows.add("{\"index\":" + i + ",\"embedding\":[3,4,12]}");
                }
                byte[] body = ("{\"data\":[" + String.join(",", rows) + "]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var client = HttpClient.newHttpClient();
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, url, "secret", 2, client, Duration.ofSeconds(5), delays::add);
            assertEquals(3, provider.embed(List.of("one", "two", "three"), EmbeddingProvider.Role.DOCUMENT).size());
            assertEquals(List.of("d:one", "d:two", "d:three"), observed);
            assertEquals(List.of(2000L), delays);
            assertEquals(3, calls.get());
            var bad = new OpenAiEmbeddingProvider(DESCRIPTOR, url + "/missing", "secret", 2, client, Duration.ofSeconds(5), delays::add);
            assertFalse(assertThrows(IOException.class, () -> bad.embed(List.of("x"), EmbeddingProvider.Role.QUERY)).getMessage().contains("secret"));
            assertEquals(provider.descriptor().identity(), bad.descriptor().identity());
        } finally { server.stop(0); }
    }
}
