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
        final List<String> observed = Collections.synchronizedList(new ArrayList<>());
        float[] vector = {3, 4, 12};
        boolean failure;
        @Override public ProviderDescriptor descriptor() { return DESCRIPTOR; }
        @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
            if (failure) { throw new IOException("Offline"); }
            observed.addAll(texts);
            return texts.stream().map(t -> vector.clone()).toList();
        }
    }

    @Test public void pruneDoesNotHoldGlobalLockWhileCopyingPack() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath(), () -> 0L);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        var batch = session.documents(List.of("keep", "drop"));
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var referenced = new AbstractSet<String>() {
            @Override public Iterator<String> iterator() { return Set.of(batch.keys().get(0)).iterator(); }
            @Override public int size() { return 1; }
            @Override public boolean contains(Object key) {
                entered.countDown();
                try { release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return batch.keys().get(0).equals(key);
            }
        };
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var pruning = pool.submit(() -> cache.prune(Duration.ZERO, workspaces -> referenced));
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var anotherCacheOperation = pool.submit(() -> cache.locked(() -> true));
            try {
                assertTrue(anotherCacheOperation.get(3, java.util.concurrent.TimeUnit.SECONDS));
            } finally { release.countDown(); }
            assertEquals(1, pruning.get(5, java.util.concurrent.TimeUnit.SECONDS).intValue());
            assertNotNull(cache.get(session.identity, 0, batch.keys().get(0), 2));
        } finally { release.countDown(); pool.shutdownNow(); }
    }
    @Test public void pruneSkipsUnreadableRegisteredWorkspace() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath(), () -> 0L);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        var batch = session.documents(List.of("unreferenced"));
        var workspace = temp.newFolder().toPath();
        var corrupted = Files.createDirectory(workspace.resolve("broken"));
        Files.write(corrupted.resolve("segments_1"), new byte[]{1,2,3});
        cache.register(workspace);
        assertEquals(0, cache.prune(Duration.ZERO));
        assertEquals(1, cache.lastPruneSkipped());
        assertNotNull(cache.get(session.identity, 0, batch.keys().get(0), 2));
    }

    @Test public void unreadableWorkspaceRegistryEntryPreventsPruning() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root, () -> 0L);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        var batch = session.documents(List.of("keep"));
        cache.register(temp.newFolder().toPath());
        try (var entries = Files.list(root.resolve("registry"))) {
            var entry = entries.findFirst().orElseThrow();
            Files.write(entry, new byte[]{1});
            assertEquals(0, cache.prune(Duration.ZERO));
            assertEquals(1, cache.lastPruneSkipped());
            assertTrue(Files.exists(entry));
        }
        assertNotNull(cache.get(session.identity, 0, batch.keys().get(0), 2));
    }

    @Test public void failedRunCleanupStillReleasesRunFileLock() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root);
        var run = cache.beginRun();
        java.nio.file.Path lock = root.resolve("cache.lock");
        Files.delete(lock);
        Files.createDirectory(lock);
        assertThrows(IOException.class, run::close);
        Files.delete(lock);
        assertEquals(0, cache.clear());
    }
    @Test public void queryChecksNeverConfirmPendingMismatch() throws Exception {
        var cache = new VectorCache(temp.newFolder().toPath());
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        String id = session.generationIdentity(), canaries = session.canaryHeader();
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, session::check);
        assertThrows(IOException.class, () -> session.query("query", id, canaries));
        assertEquals(0, cache.header(session.identity).epoch());
        assertTrue(cache.header(session.identity).pending());
    }

    @Test public void restartedQueryProcessIsRevalidatedOnTheQueryProcess() throws Exception {
        var queryCanaries = new AtomicInteger();
        var generation = new java.util.concurrent.atomic.AtomicLong(1);
        var provider = new Provider() {
            @Override public long queryGeneration() { return generation.get(); }
            @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws IOException {
                if (forQuery) { queryCanaries.incrementAndGet(); }
                return super.canary(texts, role, forQuery);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        assertEquals(0, queryCanaries.get());
        String id = session.generationIdentity(), canaries = session.canaryHeader();
        session.query("a", id, canaries);
        session.query("b", id, canaries);
        assertEquals(2, queryCanaries.get());
        generation.set(2);
        session.query("c", id, canaries);
        assertEquals(4, queryCanaries.get());
        // A restarted query process with another model must not answer.
        generation.set(3);
        provider.vector = new float[]{4, -3, 12};
        assertThrows(IOException.class, () -> session.query("d", id, canaries));
        assertEquals(0, session.epoch());
    }

    @Test public void generationChangeDuringEmbedRequiresNewCanariesAndOneRetry() throws Exception {
        var generation = new AtomicLong(1);
        var validated = new ArrayList<Long>();
        var embeds = new AtomicInteger();
        var unstable = new AtomicInteger();
        var provider = new Provider() {
            @Override public long queryGeneration() { return generation.get(); }
            @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws IOException {
                if (forQuery) { validated.add(generation.get()); }
                return super.canary(texts, role, forQuery);
            }
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (texts.equals(List.of("q:unstable"))) {
                    unstable.incrementAndGet();
                    generation.incrementAndGet();
                }
                if (texts.equals(List.of("q:request")) && embeds.incrementAndGet() == 1) {
                    generation.incrementAndGet();
                    return List.of(new float[]{4, -3, 12});
                }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        assertArrayEquals(new float[]{0.6f, 0.8f}, session.query("request",
            session.generationIdentity(), session.canaryHeader()), 0.00001f);
        assertEquals(List.of(1L, 1L, 2L, 2L), validated);
        assertEquals(2, embeds.get());
        assertThrows(IOException.class, () -> session.query("unstable", session.generationIdentity(), session.canaryHeader()));
        assertEquals(2, unstable.get());
        assertEquals(List.of(1L, 1L, 2L, 2L, 3L, 3L), validated);
    }

    @Test public void queryTimeoutDoesNotDiscardSuccessfulCanaries() throws Exception {
        var now = new AtomicLong();
        var calls = new AtomicInteger();
        var budgets = new ArrayList<Duration>();
        var provider = new Provider() {
            @Override public Runnable beginQuery(Duration budget) { budgets.add(budget); return () -> {}; }
            @Override public List<float[]> canary(List<String> texts, Role role, boolean forQuery) throws IOException {
                if (forQuery) { calls.incrementAndGet(); }
                return super.canary(texts, role, forQuery);
            }
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (texts.equals(List.of("q:timeout"))) { throw new IOException("Transport timeout"); }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()), now::get, Duration.ofSeconds(3));
        session.check();
        String id = session.generationIdentity(), canaries = session.canaryHeader();
        assertThrows(IOException.class, () -> session.query("timeout", id, canaries));
        now.addAndGet(60_001);
        session.query("success", id, canaries);
        assertEquals(2, calls.get());
        assertEquals(List.of(Duration.ofSeconds(3), Duration.ofSeconds(3), Duration.ofSeconds(3)), budgets);
    }

    @Test public void automaticPruneFailureDoesNotClaimDailyMarker() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root, () -> 0L);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("doc"));
        var pack = root.resolve(session.identity).resolve("0/vectors.pack");
        try (var file = new java.io.RandomAccessFile(pack.toFile(), "rw")) { file.setLength(64L * 1024 * 1024); }
        var workspace = temp.newFolder().toPath();
        var broken = Files.createDirectory(workspace.resolve("broken"));
        Files.write(broken.resolve("segments_1"), new byte[]{1,2,3});
        cache.register(workspace);
        assertEquals(0, cache.automaticPrune());
        assertEquals(1, cache.lastPruneSkipped());
        assertFalse(Files.exists(root.resolve("last-prune")));
    }

    @Test public void pruneSweepsStaleCompactionFiles() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root, () -> 0L);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("doc"));
        var stale = root.resolve(session.identity).resolve("0/compact-123.tmp");
        Files.writeString(stale, "interrupted compaction");
        session.check();
        assertFalse(Files.exists(stale));
    }

    @Test public void repeatedQueryFailureUsesCooldown() throws Exception {
        var calls = new AtomicInteger();
        var provider = new Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (failure) { calls.incrementAndGet(); }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        String id = session.generationIdentity(), canaries = session.canaryHeader();
        provider.failure = true;
        assertThrows(IOException.class, () -> session.query("a", id, canaries));
        int before = calls.get();
        assertThrows(IOException.class, () -> session.query("b", id, canaries));
        assertEquals(before, calls.get());
    }

    @Test public void unavailableModelDoesNotArmQueryCooldown() throws Exception {
        var unavailable = new java.util.concurrent.atomic.AtomicBoolean();
        var provider = new Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (unavailable.get()) { throw new ModelStore.ModelUnavailable("Built-in engine not downloaded yet"); }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        String id = session.generationIdentity(), canaries = session.canaryHeader();
        unavailable.set(true);
        var e = assertThrows(IOException.class, () -> session.query("a", id, canaries));
        assertFalse(e.getMessage(), e.getMessage().contains("cooldown"));
        unavailable.set(false);
        assertNotNull(session.query("b", id, canaries));
    }

    @Test public void replacedPackWithNoFileKeyCannotReuseStaleOffsets() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("a", "b", "c"));
        var other = new VectorCache(root);
        other.clear();
        var writer = new VectorSession(new Provider(), other);
        writer.check();
        writer.documents(List.of("d"));
        writer.documents(List.of("e", "f", "g"));
        // The pack generation, not the filesystem's optional fileKey, invalidates offsets.
        session.documents(List.of("h"));
        for (String key : List.of("d","e","f","g","h")) {
            assertNotNull(key, cache.get(session.identity, 0, session.key(key), 2));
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
        var time = new AtomicLong(100_000);
        var second = new VectorSession(b, new VectorCache(path, time::get));
        second.check();
        assertEquals(1, second.documents(List.of("doc")).hits());
        b.failure = true;
        assertThrows(IOException.class, second::check);
        assertEquals(0, new VectorCache(path).header(second.identity).epoch());
        b.failure = false;
        b.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, second::check);
        assertEquals(0, new VectorCache(path).header(second.identity).epoch());
        assertThrows(IOException.class, second::check);
        assertEquals(0, new VectorCache(path).header(second.identity).epoch());
        time.addAndGet(5000);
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
            // A child JVM can print startup diagnostics (e.g. JAVA_TOOL_OPTIONS) before the sentinel.
            assertEquals("locked", executor.submit(() -> reader.lines().filter("locked"::equals).findFirst().orElse(null))
                .get(30, java.util.concurrent.TimeUnit.SECONDS));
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

    @Test public void competingCanaryRecoveryCannotAdmitAnotherModel() throws Exception {
        var root = temp.newFolder().toPath();
        var a = new VectorSession(new Provider(), new VectorCache(root));
        a.check();
        var cache = new VectorCache(root);
        var provider = new Provider() {
            boolean recover;
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                var sample = super.rawEmbed(texts);
                if (recover) {
                    recover = false;
                    a.check();
                }
                return sample;
            }
        };
        provider.vector = new float[]{-3,-4,-12};
        var b = new VectorSession(provider, cache);
        assertThrows(IOException.class, b::check);
        assertTrue(cache.header(b.identity).pending());
        provider.recover = true;
        assertThrows("Caller sample must match adopted header", IOException.class, b::check);
        assertFalse(cache.header(b.identity).pending());
        assertThrows(IOException.class, () -> b.documents(List.of("wrong model")));
        assertEquals(0, cache.size());
    }

    @Test public void corruptedTransferDoesNotImportAnyVectors() throws Exception {
        var a = new VectorCache(temp.newFolder().toPath());
        var session = new VectorSession(new Provider(), a);
        session.check();
        session.documents(java.util.stream.IntStream.range(0, 257).mapToObj(i -> "doc " + i).toList());
        var file = temp.getRoot().toPath().resolve("damaged");
        a.exportTo(session.identity, file);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 8] ^= (byte) 0x80;
        Files.write(file, bytes);
        var b = new VectorCache(temp.newFolder().toPath());
        new VectorSession(new Provider(), b).check();
        assertThrows("Sign flip must be rejected", IOException.class, () -> b.importFrom(session.identity, file, 2));
        assertEquals(0, b.size());
    }

    @Test public void legacyUnversionedTransferRequiresReexport() throws Exception {
        var file = temp.newFile().toPath();
        try (var out = new java.io.DataOutputStream(Files.newOutputStream(file))) {
            out.writeUTF(DESCRIPTOR.identity());
        }
        var cache = new VectorCache(temp.newFolder().toPath());
        var failure = assertThrows(IOException.class, () -> cache.importFrom(DESCRIPTOR.identity(), file, 2));
        assertTrue(failure.getMessage(), failure.getMessage().contains("export again"));
        assertEquals(0, cache.size());
    }

    @Test public void exportImportAndPrune() throws Exception {
        var a = new VectorCache(temp.newFolder().toPath());
        var session = new VectorSession(new Provider(), a);
        session.check();
        session.documents(List.of("doc"));
        var original = session.documents(List.of("doc"));
        assertEquals(1, original.hits());
        var file = temp.getRoot().toPath().resolve("export");
        a.exportTo(session.identity, file);
        var b = new VectorCache(temp.newFolder().toPath());
        assertEquals(1, b.importFrom(session.identity, file, 2).skipped());
        var second = new VectorSession(new Provider(), b); second.check();
        assertEquals(1, b.importFrom(session.identity, file, 2).imported());
        var restored = second.documents(List.of("doc"));
        assertEquals(1, restored.hits());
        assertArrayEquals(original.vectors().get(0), restored.vectors().get(0), 1e-6f);
        assertEquals(0, b.prune(Duration.ofDays(1)));
        assertEquals(1, b.prune(Duration.ZERO));
    }

    @Test public void periodicCanariesStopIngestionAndTolerateSmallDrift() throws Exception {
        var time = new AtomicLong(100_000);
        var cache = new VectorCache(temp.newFolder().toPath(), time::get);
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{3.001f,4,12};
        session.check();
        assertEquals(0, session.epoch());
        for (int i = 0; i < 15; i++) { session.documents(List.of("document " + i)); }
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, () -> session.documents(List.of("not cached")));
        assertEquals(0, cache.header(session.identity).epoch());
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        time.addAndGet(5000);
        assertThrows(IOException.class, session::check);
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
        var time = new AtomicLong(100_000);
        var cache = new VectorCache(temp.newFolder().toPath(), time::get);
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{1,2};
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        time.addAndGet(5000);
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

    @Test public void slowRemoteCanariesAndEmbeddingGetSeparateBudgets() throws Exception {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (calls.incrementAndGet() > 2) {
                    try { Thread.sleep(1150); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
                byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[3,4,12]}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", 64, HttpClient.newHttpClient(), Duration.ofSeconds(10), ignored -> {});
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
            session.check();
            String identity = session.generationIdentity(), canaries = session.canaryHeader();
            assertEquals(2, session.query("first", identity, canaries).length);
            assertEquals(5, calls.get());
            assertEquals(2, session.query("second", identity, canaries).length);
            assertEquals(6, calls.get());
        } finally { server.stop(0); }
    }

    @Test public void queryHttpFailureDoesNotRetryOrDelay() throws Exception {
        var calls = new AtomicInteger();
        var delays = new ArrayList<Long>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (calls.incrementAndGet() > 2) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[3,4,12]}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", 64, HttpClient.newHttpClient(), Duration.ofSeconds(10), delays::add);
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
            session.check();
            String identity = session.generationIdentity(), canaries = session.canaryHeader();
            assertThrows(IOException.class, () -> session.query("first", identity, canaries));
            assertEquals(3, calls.get());
            assertTrue(delays.isEmpty());
            assertThrows(IOException.class, () -> session.query("second", identity, canaries));
            assertEquals(3, calls.get());
        } finally { server.stop(0); }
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
                    rows.add("{\"index\":" + i + ",\"embedding\":" + (i == 0 ? "[3,4,12]" : "[4,-3,12]") + "}");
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
            var result = provider.embed(List.of("one", "two", "three"), EmbeddingProvider.Role.DOCUMENT);
            assertEquals(3, result.size());
            assertArrayEquals(new float[]{0.6f, 0.8f}, result.get(0), 0.0001f);
            assertArrayEquals(new float[]{0.8f, -0.6f}, result.get(1), 0.0001f);
            assertArrayEquals(new float[]{0.6f, 0.8f}, result.get(2), 0.0001f);
            assertEquals(List.of("d:one", "d:two", "d:three"), observed);
            assertEquals(List.of(2000L), delays);
            assertEquals(3, calls.get());
            var bad = new OpenAiEmbeddingProvider(DESCRIPTOR, url + "/missing", "secret", 2, client, Duration.ofSeconds(5), delays::add);
            assertFalse(assertThrows(IOException.class, () -> bad.embed(List.of("x"), EmbeddingProvider.Role.QUERY)).getMessage().contains("secret"));
            assertEquals(provider.descriptor().identity(), bad.descriptor().identity());
        } finally { server.stop(0); }
    }

    @Test public void queryDoesNotWaitForBlockedDocumentBatch() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var provider = new Provider() {
            @Override public List<float[]> rawEmbed(List<String> texts) throws IOException {
                if (texts.contains("d:blocked")) {
                    entered.countDown();
                    try { release.await(); }
                    catch (InterruptedException e) { throw new IOException(e); }
                }
                return super.rawEmbed(texts);
            }
        };
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        String identity = session.generationIdentity(), canaries = session.canaryHeader();
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var batch = executor.submit(() -> session.documents(List.of("blocked")));
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var query = executor.submit(() -> session.query("find", identity, canaries));
            assertArrayEquals(new float[]{0.6f, 0.8f}, query.get(3, java.util.concurrent.TimeUnit.SECONDS), 0.0001f);
            assertFalse(batch.isDone());
            release.countDown();
            assertEquals(1, batch.get(5, java.util.concurrent.TimeUnit.SECONDS).embedded());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test public void pendingMismatchPersistsAndFlapDoesNotChangeEpoch() throws Exception {
        var root = temp.newFolder().toPath();
        var provider = new Provider();
        var session = new VectorSession(provider, new VectorCache(root));
        session.check();
        var batch = session.documents(List.of("before"));
        String key = session.key("before");
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, session::check);
        assertTrue(new VectorCache(root).header(session.identity).pending());
        assertEquals(key, batch.keys().get(0));
        assertThrows(IOException.class, session::epoch);
        assertThrows(IOException.class, () -> session.key("before"));
        assertThrows(IOException.class, session::generationIdentity);
        provider.vector = new float[]{3,4,12};
        var restarted = new VectorSession(provider, new VectorCache(root));
        restarted.check();
        assertEquals(0, restarted.epoch());
        assertEquals(1, restarted.documents(List.of("before")).hits());
    }

    @Test public void headerlessPackMigrationPreservesEntries() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("a", "b"));
        var pack = root.resolve(session.identity).resolve("0/vectors.pack");
        byte[] original = Files.readAllBytes(pack);
        int legacyLength = 2 * (78 + 4);
        Files.write(pack, Arrays.copyOfRange(original, original.length - legacyLength, original.length));
        assertEquals(2, session.documents(List.of("a", "b")).hits());
        session.documents(List.of("c"));
        assertEquals(24 + 3 * (78 + 4), Files.size(pack));
        assertEquals(3, session.documents(List.of("a", "b", "c")).hits());
    }
    @Test public void packedFloat16CacheRecoversTailAndCorruptHeader() throws Exception {
        var root = temp.newFolder().toPath();
        var session = new VectorSession(new Provider(), new VectorCache(root));
        session.check();
        var batch = session.documents(List.of("a", "b", "c"));
        var directory = root.resolve(session.identity);
        var pack = directory.resolve("0/vectors.pack");
        assertTrue(Files.isRegularFile(pack));
        assertEquals(24 + 3 * (78 + 4), Files.size(pack));
        Files.write(pack, new byte[]{1,2,3}, java.nio.file.StandardOpenOption.APPEND);
        var restarted = new VectorSession(new Provider(), new VectorCache(root));
        restarted.check();
        assertEquals(3, restarted.documents(List.of("a", "b", "c")).hits());
        assertEquals(1, restarted.documents(List.of("d")).embedded());
        assertEquals(24 + 4 * (78 + 4), Files.size(pack));
        Files.write(directory.resolve("header"), new byte[0]);
        Files.write(directory.resolve("write-123.tmp"), new byte[]{1});
        var staleImport = Files.write(root.resolve("import-123.tmp"), new byte[]{1});
        Files.setLastModifiedTime(staleImport, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - java.time.Duration.ofDays(2).toMillis()));
        var liveImport = Files.write(root.resolve("import-456.tmp"), new byte[]{1});
        var repaired = new VectorSession(new Provider(), new VectorCache(root));
        repaired.check();
        assertEquals(1, repaired.epoch());
        assertEquals(1, repaired.documents(List.of("a")).embedded());
        assertFalse(Files.exists(directory.resolve("write-123.tmp")));
        assertFalse(Files.exists(staleImport));
        assertTrue(Files.exists(liveImport));
        assertArrayEquals(batch.vectors().get(0), repaired.documents(List.of("a")).vectors().get(0), 0.0005f);
    }

    @Test public void onlyMarkedCacheLayoutIsClearedAndActiveRunsPreventPrune() throws Exception {
        var root = temp.newFolder().toPath();
        var unrelated = root.resolve("unrelated.vec");
        Files.writeString(unrelated, "preserve");
        var cache = new VectorCache(root);
        assertThrows(IOException.class, cache::clear);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        try (var run = cache.beginRun()) {
            session.documents(List.of("in flight"));
            assertEquals(0, new VectorCache(root).prune(Duration.ZERO));
            assertThrows(IOException.class, cache::clear);
        }
        assertEquals(1, cache.prune(Duration.ZERO));
        session.documents(List.of("second"));
        assertEquals(1, cache.clear());
        assertEquals("preserve", Files.readString(unrelated));
    }

    @Test public void retryAfterClampsHugeSecondsAndParsesHttpDate() {
        var now = java.time.ZonedDateTime.parse("2026-12-07T10:00:00Z");
        assertEquals(Long.MAX_VALUE, OpenAiEmbeddingProvider.retryAfter("99999999999999999999999999", now));
        assertEquals(5000, OpenAiEmbeddingProvider.retryAfter("Mon, 7 Dec 2026 10:00:05 GMT", now));
        assertEquals(0, OpenAiEmbeddingProvider.retryAfter("Mon, 7 Dec 2026 09:59:59 GMT", now));
        assertEquals(Duration.ofSeconds(74), SemanticSettings.from(Map.of()).embeddingTimeout());
        assertEquals(Duration.ofSeconds(11), SemanticSettings.from(Map.of()).embeddingTimeout(1));
        assertEquals(Duration.ofSeconds(25), SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_TIMEOUT_SECONDS", "25")).embeddingTimeout());
    }

    @Test public void cancelledInFlightHttpDoesNotWaitForRequestTimeout() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                entered.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", 64, HttpClient.newHttpClient(), Duration.ofMinutes(1), Thread::sleep);
            var request = executor.submit(() -> {
                var done = provider.beginRun(stopped::get);
                try { return assertThrows(IOException.class, () -> provider.embed(List.of("doc"), EmbeddingProvider.Role.DOCUMENT)); }
                finally { done.run(); }
            });
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            stopped.set(true);
            assertTrue(request.get(3, java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("interrupted"));
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }

    @Test public void timeoutRetriesAndSecondRequestCanRecover() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = java.util.concurrent.Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                if (requests.incrementAndGet() == 1) {
                    entered.countDown();
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[3,4,12]}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", 64, HttpClient.newHttpClient(), Duration.ofSeconds(2), millis -> {});
            var result = provider.embed(List.of("x"), EmbeddingProvider.Role.QUERY);
            assertArrayEquals(new float[]{0.6f,0.8f}, result.get(0), 0.0001f);
            assertEquals(2, requests.get());
            assertEquals(0, entered.getCount());
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }

    @Test public void enormousRetryAfterDoesNotCauseImmediateRetry() throws Exception {
        var requests = new AtomicInteger();
        var delays = new ArrayList<Long>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getResponseHeaders().set("Retry-After", "99999999999999999999999999");
                exchange.sendResponseHeaders(429, -1);
            }
        });
        server.start();
        try {
            var provider = new OpenAiEmbeddingProvider(DESCRIPTOR, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "", 64, HttpClient.newHttpClient(), Duration.ofSeconds(5), delays::add);
            assertTrue(assertThrows(IOException.class, () -> provider.embed(List.of("x"), EmbeddingProvider.Role.QUERY))
                .getMessage().contains("rate limited"));
            assertEquals(1, requests.get());
            assertTrue(delays.isEmpty());
        } finally { server.stop(0); }
    }

    @Test public void cachedReadAndThrottledRegistrationDoNotTakeGlobalLock() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("cached"));
        var workspace = temp.newFolder().toPath();
        cache.register(workspace);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> cache.locked(() -> {
                entered.countDown();
                try { release.await(); } catch (InterruptedException e) { throw new IOException(e); }
                return null;
            }));
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var read = executor.submit(() -> {
                cache.register(workspace);
                return session.documents(List.of("cached")).hits();
            });
            assertEquals(Integer.valueOf(1), read.get(3, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            holder.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test public void pruneReleasesGlobalLockWhileScanningAndDetectsNewWorkspace() throws Exception {
        var root = temp.newFolder().toPath();
        var cache = new VectorCache(root);
        var session = new VectorSession(new Provider(), cache);
        session.check();
        session.documents(List.of("keep until next prune"));
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var prune = executor.submit(() -> cache.prune(Duration.ZERO, workspaces -> {
                entered.countDown();
                try { release.await(); } catch (InterruptedException e) { throw new IOException(e); }
                return Set.of();
            }));
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var workspace = temp.newFolder().toPath();
            executor.submit(() -> { new VectorCache(root).register(workspace); return null; })
                .get(3, java.util.concurrent.TimeUnit.SECONDS);
            release.countDown();
            assertEquals(Integer.valueOf(0), prune.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, session.documents(List.of("keep until next prune")).hits());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    private static org.eclipse.core.net.proxy.IProxyData proxy(String type, boolean auth) {
        return (org.eclipse.core.net.proxy.IProxyData) java.lang.reflect.Proxy.newProxyInstance(
            org.eclipse.core.net.proxy.IProxyData.class.getClassLoader(),
            new Class<?>[]{org.eclipse.core.net.proxy.IProxyData.class}, (object, method, args) -> switch (method.getName()) {
                case "getHost" -> "proxy.example";
                case "getPort" -> 3128;
                case "getType" -> type;
                case "isRequiresAuthentication" -> auth;
                default -> null;
            });
    }

    @Test public void socksProxyIsRefusedAndHttpsAuthHasActionableConfiguration() {
        var uri = java.net.URI.create("https://embeddings.example/v1");
        var socks = proxy(org.eclipse.core.net.proxy.IProxyData.SOCKS_PROXY_TYPE, false);
        assertTrue(assertThrows(ProviderFactory.ProxyConfigurationException.class,
            () -> ProviderFactory.selectProxy(uri, new org.eclipse.core.net.proxy.IProxyData[]{socks})).getMessage().contains("SOCKS"));
        var https = proxy(org.eclipse.core.net.proxy.IProxyData.HTTPS_PROXY_TYPE, true);
        String property = "jdk.http.auth.tunneling.disabledSchemes";
        String before = System.getProperty(property);
        try {
            System.setProperty(property, "Basic");
            assertTrue(assertThrows(ProviderFactory.ProxyConfigurationException.class,
                () -> ProviderFactory.selectProxy(uri, new org.eclipse.core.net.proxy.IProxyData[]{https})).getMessage().contains(property));
            System.setProperty(property, "");
            assertEquals(java.net.Proxy.Type.HTTP, ProviderFactory.selectProxy(uri,
                new org.eclipse.core.net.proxy.IProxyData[]{https}).get(0).type());
        } finally {
            if (before == null) { System.clearProperty(property); } else { System.setProperty(property, before); }
        }
    }

    @Test public void binary16KnownBitPatternsAndRounding() {
        float[] values = {1, -1, 0, 0x1p-24f, 0x1p-14f, 0.5f, 1 + 0x1p-11f};
        byte[] expected = {0x3c, 0, (byte)0xbc, 0, 0, 0, 0, 1, 4, 0, 0x38, 0, 0x3c, 0};
        assertArrayEquals(expected, HalfVector.encode(values));
        assertArrayEquals(new float[]{1, -1, 0, 0x1p-24f, 0x1p-14f, 0.5f, 1}, HalfVector.decode(expected), 0);
    }

    @Test public void factoryDoesNotBypassEclipseSocksProxy() {
        var socks = proxy(org.eclipse.core.net.proxy.IProxyData.SOCKS_PROXY_TYPE, false);
        var type = org.eclipse.core.net.proxy.IProxyService.class;
        var mock = (org.eclipse.core.net.proxy.IProxyService)java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),
            new Class<?>[]{type}, (object, method, args) -> switch (method.getName()) {
                case "isProxiesEnabled" -> true;
                case "select", "getProxyData" -> new org.eclipse.core.net.proxy.IProxyData[]{socks};
                default -> null;
            });
        var context = org.osgi.framework.FrameworkUtil.getBundle(ProviderFactory.class).getBundleContext();
        var properties = new java.util.Hashtable<String, Object>();
        properties.put(org.osgi.framework.Constants.SERVICE_RANKING, Integer.MAX_VALUE);
        var registration = context.registerService(type, mock, properties);
        try {
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "openai",
                "EDT_MCP_SEMANTIC_URL", "http://embeddings.example/v1"));
            var selection = ProviderFactory.create(settings, com.ditrix.edt.mcp.server.semantic.api.SemanticHost.Kind.HEADLESS);
            assertNull(selection.provider());
            assertTrue(selection.reason().contains("SOCKS"));
        } finally { registration.unregister(); }
    }

    @Test public void missingSessionHeaderAccessThrowsIOExceptionNotNpe() throws Exception {
        var provider = new Provider();
        var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()));
        session.check();
        session.documents(List.of("doc"));
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, session::check);
        // Once a concurrent check invalidates the header, old callers must not dereference it.
        assertThrows(IOException.class, session::epoch);
        assertThrows(IOException.class, () -> session.key("doc"));
        assertThrows(IOException.class, session::generationIdentity);
    }

    @Test public void shortHeaderRebuildsRatherThanPoisoningIdentity() throws Exception {
        var root = temp.newFolder().toPath();
        var session = new VectorSession(new Provider(), new VectorCache(root));
        session.check();
        session.documents(List.of("doc"));
        Files.write(root.resolve(session.identity).resolve("header"), new byte[0]);
        var recovered = new VectorSession(new Provider(), new VectorCache(root));
        recovered.check();
        assertEquals(1, recovered.documents(List.of("doc")).embedded());
        assertEquals(1, recovered.epoch());
    }

    @Test public void failedScheduledCheckBreaksMismatchConfirmationButKeepsQuarantine() throws Exception {
        var time = new AtomicLong(100_000);
        var cache = new VectorCache(temp.newFolder().toPath(), time::get);
        var provider = new Provider();
        var session = new VectorSession(provider, cache);
        session.check();
        provider.vector = new float[]{4,-3,12};
        assertThrows(IOException.class, session::check);
        provider.failure = true;
        assertThrows(IOException.class, session::check);
        assertTrue(cache.header(session.identity).pending());
        assertFalse(cache.header(session.identity).confirmable());
        assertEquals(0, cache.header(session.identity).epoch());
        provider.failure = false;
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        assertThrows(IOException.class, session::check);
        assertEquals(0, cache.header(session.identity).epoch());
        time.addAndGet(5000);
        assertThrows(IOException.class, session::check);
        assertEquals(1, cache.header(session.identity).epoch());
    }

    @Test public void headerChecksumDetectsPlausibleButCorruptEpoch() throws Exception {
        var root = temp.newFolder().toPath();
        var session = new VectorSession(new Provider(), new VectorCache(root));
        session.check();
        session.documents(List.of("doc"));
        var header = root.resolve(session.identity).resolve("header");
        byte[] bytes = Files.readAllBytes(header);
        // A bit flip in the last byte of the epoch is structurally valid, but must not select that namespace.
        int magicLength = ((bytes[0] & 255) << 8) | (bytes[1] & 255);
        bytes[2 + magicLength + 7] ^= 16;
        Files.write(header, bytes);
        var recovered = new VectorSession(new Provider(), new VectorCache(root));
        recovered.check();
        assertEquals(1, recovered.epoch());
        assertEquals(1, recovered.documents(List.of("doc")).embedded());
    }
}
