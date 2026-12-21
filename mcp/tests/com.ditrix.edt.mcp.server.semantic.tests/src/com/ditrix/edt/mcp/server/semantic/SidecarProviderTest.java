// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import com.google.gson.*;

public class SidecarProviderTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void framesAndChunksUseUtf8AndUnicodeScalars() {
        var notices = new ArrayList<String>();
        String large = "\ud83d\ude00".repeat(65537);
        var chunks = SidecarProtocol.chunks(Collections.nCopies(40, large), 1024, notices::add);
        assertEquals(40, notices.size());
        assertTrue(chunks.size() > 1);
        for (var chunk : chunks) {
            assertTrue(SidecarProtocol.request(123, "embed", Map.of("texts", chunk, "role", "query")).length < SidecarProtocol.MAX_LINE);
            assertEquals(65536, chunk.get(0).codePointCount(0, chunk.get(0).length()));
        }
        assertEquals(2, SidecarProtocol.chunks(Collections.nCopies(1025, "a"), 2048, notices::add).size());
    }

    @Test public void validatesResponseAndErrors() throws Exception {
        var result = SidecarProtocol.response("{\"id\":7,\"ok\":true,\"result\":{\"dim\":2,\"encoding\":\"base64-f32le\",\"vectors\":[]}}", 7);
        result.getAsJsonArray("vectors").add(encoded(1, 0));
        assertArrayEquals(new float[]{1, 0}, SidecarProtocol.decode(result, 2, 1).get(0), 0);
        result.getAsJsonArray("vectors").set(0, new JsonPrimitive(encoded(0, 0)));
        assertThrows(IOException.class, () -> SidecarProtocol.decode(result, 2, 1));
        assertThrows(IOException.class, () -> SidecarProtocol.response("{\"id\":8,\"ok\":true,\"result\":{}}", 7));
        assertTrue(SidecarProtocol.error("model_load_failed").contains("model files"));
        assertTrue(SidecarProtocol.error("request_too_large").contains("limits"));
    }

    private static String encoded(float... values) {
        var bytes = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : values) { bytes.putFloat(value); }
        return Base64.getEncoder().encodeToString(bytes.array());
    }

    ModelStore fixture() throws Exception { return fixture(ModelStore.ASSETS); }

    ModelStore fixture(List<ModelStore.Asset> pinned) throws Exception {
        var folder = temp.newFolder().toPath();
        var assets = new ArrayList<ModelStore.Asset>();
        for (var a : pinned) {
            Path file = folder.resolve(a.name());
            Files.createDirectories(file.getParent());
            String content = switch (a.name()) {
                case "tokenizer_config.json" -> "{\"pad_token\":\"pad\",\"model_max_length\":512}";
                case "1_Pooling/config.json" -> "{\"pooling_mode\":\"mean\",\"include_prompt\":true}";
                default -> "{}";
            };
            Files.writeString(file, content);
            assets.add(new ModelStore.Asset(a.name(), Files.size(file), ModelStore.sha256(file)));
        }
        return new ModelStore(folder, true, "", HttpClient.newHttpClient(), assets);
    }

    List<String> fake(ModelStore store, Path marker) throws Exception {
        var cfg = new Gson().toJson(Map.ofEntries(
            Map.entry("model_fingerprint", store.hashes().get(store.modelFile())), Map.entry("dim", 2),
            Map.entry("configured", true), Map.entry("model_dim", 768), Map.entry("device", "cpu"),
            Map.entry("max_length", 512), Map.entry("intra_threads", Math.min(2, Runtime.getRuntime().availableProcessors())),
            Map.entry("inference_batch_size", 1), Map.entry("query_batch_size", 1),
            Map.entry("module_chain", List.of("mean_pooling", "l2_normalize")),
            Map.entry("file_sha256", store.hashes()), Map.entry("query_prefix", ""), Map.entry("document_prefix", "")));
        Path config = temp.newFile("config.txt").toPath();
        Files.writeString(config, cfg);
        Path source = temp.newFile("FakeSidecar.java").toPath();
        Files.writeString(source, """
            import java.io.*;
            import java.nio.file.*;
            public class FakeSidecar {
                public static void main(String[] args) throws Exception {
                    Files.writeString(Path.of(args[1] + ".launches"), ProcessHandle.current().pid() + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    var in = new BufferedReader(new InputStreamReader(System.in));
                    boolean gpu = false;
                    for (String line; (line = in.readLine()) != null;) {
                        var m = java.util.regex.Pattern.compile("\\"id\\":([0-9]+)").matcher(line);
                        if (!m.find()) { throw new IllegalArgumentException(line); }
                        String prefix = "{\\"id\\":" + m.group(1) + ",\\"ok\\":true,\\"result\\":";
                        if (line.contains("\\"method\\":\\"configure\\"")) {
                            Files.writeString(Path.of(args[1] + ".configure"), line + System.lineSeparator(),
                                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                            Path gate = Path.of(args[1] + ".slow-start");
                            if (Files.exists(gate) || line.contains("\\"device\\":\\"cpu\\"") && Files.exists(Path.of(args[1] + ".slow-cpu"))) {
                                if (!Files.exists(gate)) { gate = Path.of(args[1] + ".slow-cpu"); }
                                Files.writeString(Path.of(args[1] + ".starting"), ProcessHandle.current().pid() + System.lineSeparator(),
                                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                                long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
                                while (Files.exists(gate) && System.nanoTime() < end) { Thread.sleep(20); }
                            }
                            if (!line.contains("\\"device\\":\\"cpu\\"") && Files.exists(Path.of(args[1] + ".dml-configure-crash"))) { System.exit(43); }
                            System.err.write(new byte[256 * 1024]);
                            System.err.flush();
                            var sessions = java.util.regex.Pattern.compile("\\"sessions\\":([0-9]+)").matcher(line);
                            sessions.find();
                            String cfg = Files.readString(Path.of(args[0]));
                            gpu = !line.contains("\\"device\\":\\"cpu\\"");
                            if (gpu) {
                                var batch = java.util.regex.Pattern.compile("\\"micro_batch\\":([0-9]+)").matcher(line);
                                batch.find();
                                cfg = cfg.replace("\\"device\\":\\"cpu\\"", "\\"device\\":\\"dml\\"")
                                    .replace("\\"inference_batch_size\\":1", "\\"inference_batch_size\\":" + batch.group(1));
                                cfg = cfg.substring(0, cfg.length()-1) + ",\\"adapter_name\\":\\"Fake GPU\\",\\"dedicated_vram\\":2147483648}";
                            }
                            System.out.println(prefix + cfg.substring(0, cfg.length()-1) + ",\\"sessions\\":" + sessions.group(1) + "}}");
                        } else {
                            Path delay = Path.of(args[1] + ".delay");
                            Files.writeString(Path.of(args[1] + ".calls"), ProcessHandle.current().pid() + System.lineSeparator(),
                                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                            if (Files.exists(delay)) { Thread.sleep(Long.parseLong(Files.readString(delay))); }
                            if (line.contains("CANCEL_TEST")) {
                                Path gate = Path.of(args[1] + ".query-gate");
                                Files.writeString(Path.of(args[1]), Long.toString(ProcessHandle.current().pid()));
                                while (Files.exists(gate)) { Thread.sleep(20); }
                            }
                            if (line.contains("BLOCK")) {
                                Files.writeString(Path.of(args[1]), Long.toString(ProcessHandle.current().pid()));
                                Thread.sleep(60000);
                            }
                            if (gpu && line.contains("DML_TIMEOUT")) { Thread.sleep(60000); }
                            if (gpu && line.contains("DML_CRASH")) { System.exit(42); }
                            if (gpu && Files.exists(Path.of(args[1] + ".fail-canary")) && line.contains("Find the value")) {
                                System.out.println("{\\"id\\":" + m.group(1) + ",\\"ok\\":false,\\"error\\":{\\"code\\":\\"embed_failed\\",\\"message\\":\\"device removed\\"}}");
                                continue;
                            }
                            if (line.contains("BAD_TOKEN")) { // tokenization fails on any device
                                System.out.println("{\\"id\\":" + m.group(1) + ",\\"ok\\":false,\\"error\\":{\\"code\\":\\"tokenize_failed\\",\\"message\\":\\"bad token\\"}}");
                                continue;
                            }
                            if (gpu && line.contains("DML_FAIL")) {
                                System.out.println("{\\"id\\":" + m.group(1) + ",\\"ok\\":false,\\"error\\":{\\"code\\":\\"embed_failed\\",\\"message\\":\\"device removed\\"}}");
                                continue;
                            }
                            String vector = line.contains("DISCARD") ? "AAAAAAAAgD8=" : "AACAPwAAAAA=";
                            if (gpu && Files.exists(Path.of(args[1] + ".strong"))) { vector = "AAAAAAAAgD8="; }
                            if (gpu && Files.exists(Path.of(args[1] + ".slight"))) { vector = "AACAPwrXIzw="; }
                            int count = 0;
                            boolean inText = false, escape = false;
                            for (int k = line.indexOf('[', line.indexOf("texts")) + 1; k < line.length(); k++) {
                                char c = line.charAt(k);
                                if (escape) { escape = false; continue; }
                                if (inText && c == 92) { escape = true; continue; }
                                if (c == 34) { inText = !inText; if (inText) { count++; } }
                                if (!inText && c == ']') { break; }
                            }
                            if (gpu && count == 4 && line.contains("\\"role\\":\\"document\\"") && Files.exists(Path.of(args[1] + ".batch-deviation"))) { vector = "AAAAAAAAgD8="; }
                            System.out.println(prefix + "{\\"dim\\":2,\\"encoding\\":\\"base64-f32le\\",\\"vectors\\":[\\"" + String.join("\\",\\"", java.util.Collections.nCopies(count, vector)) + "\\"]}}");
                            if (line.contains("CRASH")) { System.exit(42); }
                        }
                    }
                }
            }
            """);
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return List.of(Path.of(System.getProperty("java.home"), "bin", java).toString(), source.toString(), config.toString(), marker.toString());
    }

    private SidecarEmbeddingProvider deviceProvider(ModelStore store, List<String> command, String device, int batch) throws Exception {
        return deviceProvider(store, command, device, batch, s -> {});
    }

    private SidecarEmbeddingProvider deviceProvider(ModelStore store, List<String> command, String device, int batch,
        java.util.function.Consumer<String> log) throws Exception {
        return new SidecarEmbeddingProvider(command, true, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(5)),
            new SidecarEmbeddingProvider.Logs(log), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(null, device, batch));
    }

    @Test public void deviceIndependentIdentityAndCache() throws Exception {
        var store = fixture();
        var cache = new VectorCache(temp.newFolder().toPath());
        try (var cpu = deviceProvider(store, List.of(), "cpu", 1)) {
            String identity = cpu.descriptor().identity();
            assertEquals("mean+normalize;max_length=512;micro_batch=1", cpu.descriptor().chain());
            cache.observe(identity, cache.header(identity), List.of(new float[]{1, 0}, new float[]{0, 1}));
            cache.put(identity, 0, Map.of("a".repeat(64), new float[]{1, 0}));
            for (String device : List.of("cpu", "auto", "dml")) {
                for (int batch : List.of(1, 4, 16)) {
                    try (var switched = deviceProvider(store, List.of(), device, batch)) {
                        assertEquals(identity, switched.descriptor().identity());
                        assertArrayEquals(new float[]{1, 0},
                            cache.get(switched.descriptor().identity(), 0, "a".repeat(64), 2), 0);
                    }
                }
            }
        }
    }

    @Test public void queryAlwaysCpu() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        try (var provider = deviceProvider(store, fake(store, temp.getRoot().toPath().resolve("gpu")), "auto", 4)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            provider.embed(List.of("query"), EmbeddingProvider.Role.QUERY);
            assertTrue(provider.status(), provider.status().contains("bulk device GPU (DirectML)"));
            assertTrue(provider.status(), provider.status().contains("query device CPU"));
        }
    }

    @Test public void autoRuntimeFailureFallsBackWithoutBreaker() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var log = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        try (var provider = deviceProvider(store, fake(store, temp.getRoot().toPath().resolve("gpu")), "auto", 1, log::add)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertThrows(IOException.class, () -> provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT));
            assertEquals(log.toString(), 1, log.stream().filter(line -> line.startsWith("indexing session failed on DirectML: ")
                && line.contains("device removed")).count());
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
            provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
            assertTrue(provider.status(), provider.status().contains("device removed"));
            Runnable end = provider.beginRun(() -> false);
            try { provider.prepareModel(s -> {}); } finally { end.run(); }
            provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT);
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
        }
    }


    @Test public void dmlCanariesUseCpuAndAcceptSmallDeviation() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("gpu");
        Files.createFile(Path.of(marker + ".slight"));
        var info = new ArrayList<String>();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), true, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(5)),
            new SidecarEmbeddingProvider.Logs(s -> {}, info::add), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(null, "auto", 4))) {
            var cache = new VectorCache(temp.newFolder().toPath());
            var session = new VectorSession(provider, cache);
            session.check();
            session.check();
            assertArrayEquals(new float[]{1, 0}, cache.header(session.identity).canaries().get(0), 0);
            assertTrue(provider.status(), provider.status().contains("bulk device GPU"));
            assertEquals(1, info.stream().filter(line -> line.contains("DirectML/CPU canary min cosine")).count());
            assertArrayEquals(new float[]{1, 0}, session.query("query", session.generationIdentity(), session.canaryHeader()), 0);
        }
    }

    @Test public void dmlCanaryMismatchFallsBackAutomatically() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("gpu");
        Files.createFile(Path.of(marker + ".strong"));
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            var cache = new VectorCache(temp.newFolder().toPath());
            var session = new VectorSession(provider, cache);
            session.check();
            assertArrayEquals(new float[]{1, 0}, cache.header(session.identity).canaries().get(0), 0);
            assertTrue(provider.status(), provider.status().contains("DirectML vectors deviate from CPU (cosine"));
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
            assertEquals(0, provider.recentFailureCount());
        }
    }

    @Test public void explicitGpuCanaryMismatchFails() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("gpu");
        Files.createFile(Path.of(marker + ".strong"));
        try (var provider = deviceProvider(store, fake(store, marker), "dml", 4)) {
            assertTrue(assertThrows(IOException.class, () -> provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT))
                .getMessage().contains("DirectML vectors deviate from CPU (cosine"));
        }
    }

    @Test public void batchedDmlCanaryMismatchFallsBack() throws Exception {
        // windows=true binds a Windows Job Object at spawn; DirectML is Windows-only too.
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("batch");
        Files.createFile(Path.of(marker + ".batch-deviation"));
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            provider.embed(List.of("document"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk fallback to CPU"));
        }
    }

    @Test public void explicitGpuRefusalIsStickyAndDoesNotBlockQueries() throws Exception {
        // windows=true binds a Windows Job Object at spawn; DirectML is Windows-only too.
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("sticky");
        Files.createFile(Path.of(marker + ".strong"));
        try (var provider = deviceProvider(store, fake(store, marker), "dml", 4)) {
            for (int i = 0; i < 4; i++) {
                var e = assertThrows(IOException.class, () -> provider.embed(List.of("document"), EmbeddingProvider.Role.DOCUMENT));
                assertTrue(e.getMessage(), e.getMessage().contains("DirectML vectors deviate from CPU"));
                assertTrue(e.getMessage(), e.getMessage().contains("set device=auto or cpu"));
            }
            assertEquals(0, provider.recentFailureCount());
            assertEquals(2, Files.readAllLines(Path.of(marker + ".launches")).size());
            Runnable lease = warmLease(provider);
            try {
                assertArrayEquals(new float[]{1, 0}, provider.embed(List.of("query"), EmbeddingProvider.Role.QUERY).get(0), 0);
            } finally { lease.run(); }
        }
    }

    @Test public void cpuCanaryStartupIsVisibleToConcurrentQuery() throws Exception {
        // windows=true binds a Windows Job Object at spawn; DirectML is Windows-only too.
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("cpu-start");
        var gate = Path.of(marker + ".slow-cpu");
        Files.createFile(gate);
        var worker = Executors.newSingleThreadExecutor();
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            var bulk = worker.submit(() -> provider.embed(List.of("document"), EmbeddingProvider.Role.DOCUMENT));
            try {
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (!Files.exists(Path.of(marker + ".starting")) && System.nanoTime() < until) { Thread.sleep(20); }
                assertTrue(Files.exists(Path.of(marker + ".starting")));
                var e = assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.beginQuery(Duration.ofSeconds(3)));
                assertTrue(e.getMessage(), e.getMessage().contains("still starting; retry later"));
            } finally { Files.deleteIfExists(gate); }
            bulk.get(30, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
    }

    @Test public void autoCrashFallsBackWithoutBreaker() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        try (var provider = deviceProvider(store, fake(store, temp.getRoot().toPath().resolve("gpu")), "auto", 1)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertThrows(IOException.class, () -> provider.embed(List.of("DML_CRASH"), EmbeddingProvider.Role.DOCUMENT));
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
        }
    }

    @Test public void dmlConfigureCrashFallsBackOnlyForAuto() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("gpu");
        Files.writeString(Path.of(marker + ".dml-configure-crash"), "");
        var command = fake(store, marker);
        try (var provider = deviceProvider(store, command, "auto", 4)) {
            assertThrows(IOException.class, () -> provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT));
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
        }
        try (var provider = deviceProvider(store, command, "dml", 4)) {
            assertThrows(IOException.class, () -> provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT));
            assertEquals(1, provider.recentFailureCount());
            assertFalse(provider.status(), provider.status().contains("fallback to CPU"));
        }
    }

    @Test public void autoObservedCrashFallsBackWithoutBreaker() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("gpu");
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            provider.embed(List.of("CRASH"), EmbeddingProvider.Role.DOCUMENT);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!provider.status().contains("bulk exited") && System.nanoTime() < deadline) { Thread.sleep(10); }
            assertTrue(provider.status(), provider.status().contains("bulk exited"));
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("Sidecar crashed"));
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
        }
    }

    @Test public void autoTimeoutFallsBackWithoutBreaker() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        try (var provider = new SidecarEmbeddingProvider(fake(store, temp.getRoot().toPath().resolve("gpu")), true, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(5),
                Duration.ofSeconds(2)),
            new SidecarEmbeddingProvider.Logs(s -> {}, s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, System::nanoTime),
            new SidecarEmbeddingProvider.Placement(null, "auto", 1))) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertThrows(IOException.class, () -> provider.embed(List.of("DML_TIMEOUT"), EmbeddingProvider.Role.DOCUMENT));
            assertEquals(0, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk device CPU"));
        }
    }

    @Test public void dmlInferenceFailureHalvesTheBatchBeforeFallingBack() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("gpu");
        var log = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4, log::add)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            for (int batch : List.of(2, 1)) {
                assertThrows(EmbeddingProvider.FallbackArmed.class,
                    () -> provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT));
                assertTrue(provider.status(), provider.status().contains("DirectML batch reduced to " + batch));
                assertTrue(log.toString(), log.stream().anyMatch(line -> line.endsWith("uses DirectML batch " + batch)));
                provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
                assertTrue(provider.status(), provider.status().contains("bulk device GPU"));
                var configure = Files.readAllLines(Path.of(marker + ".configure"));
                assertTrue(configure.get(configure.size() - 1).contains("\"micro_batch\":" + batch));
            }
            assertFalse(provider.status(), provider.status().contains("fallback to CPU"));
            assertThrows(EmbeddingProvider.FallbackArmed.class,
                () -> provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT));
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
            assertEquals(0, provider.recentFailureCount());
        }
    }

    @Test public void dmlCanaryFailureDoesNotHalveTheBatch() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("gpu");
        Files.createFile(Path.of(marker + ".fail-canary"));
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            assertThrows(IOException.class, () -> provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT));
            assertFalse(provider.status(), provider.status().contains("DirectML batch reduced"));
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
        }
    }

    @Test public void dmlCanaryOnARunningSessionDoesNotHalveTheBatch() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        try (var provider = deviceProvider(store, fake(store, temp.getRoot().toPath().resolve("gpu")), "auto", 4)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertThrows(EmbeddingProvider.FallbackArmed.class,
                () -> provider.canary(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT, false));
            assertFalse(provider.status(), provider.status().contains("DirectML batch reduced"));
            assertTrue(provider.status(), provider.status().contains("fallback to CPU for this EDT session"));
        }
    }

    @Test public void gpuBundleConfiguresItsGraphUnderItsOwnIdentity() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var cpuStore = fixture();
        var gpuStore = fixture(ModelStore.GPU_ASSETS);
        assertEquals(ModelStore.GPU_MODEL, gpuStore.modelFile());
        var marker = temp.getRoot().toPath().resolve("gpu");
        try (var gpu = deviceProvider(gpuStore, fake(gpuStore, marker), "auto", 4);
             var cpu = deviceProvider(cpuStore, List.of(), "cpu", 1)) {
            // Vectors of different graphs never share an index or cache entry.
            assertNotEquals(cpu.descriptor().identity(), gpu.descriptor().identity());
            gpu.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            gpu.embed(List.of("query"), EmbeddingProvider.Role.QUERY);
            var configure = Files.readAllLines(Path.of(marker + ".configure"));
            assertEquals(configure.toString(), 2, configure.size());
            assertTrue(configure.stream().allMatch(line -> line.contains("\"model_file\":\"model-fp16.onnx\"")));
            assertTrue(gpu.status(), gpu.status().contains("file model-fp16.onnx"));
            assertTrue(gpu.status(), gpu.status().contains("bulk device GPU"));
        }
    }

    @Test public void tokenizerErrorDoesNotFallback() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("gpu");
        try (var provider = deviceProvider(store, fake(store, marker), "auto", 4)) {
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            var failed = assertThrows(IOException.class, () -> provider.embed(List.of("BAD_TOKEN"), EmbeddingProvider.Role.DOCUMENT));
            assertTrue(failed.getMessage(), failed.getMessage().contains("could not tokenize input"));
            assertEquals(0, provider.recentFailureCount());
            provider.embed(List.of("bulk"), EmbeddingProvider.Role.DOCUMENT);
            assertTrue(provider.status(), provider.status().contains("bulk device GPU"));
            assertEquals(2, Files.readAllLines(Path.of(marker + ".launches")).size());
        }
    }

    @Test public void managedVersionLeaseFollowsActualProcessLifetime() throws Exception {
        var model = fixture();
        Path root = temp.newFolder().toPath();
        Path version = Files.createDirectory(root.resolve("0.0.8"));
        var store = new SidecarStore(version.resolve("win32-x86_64"), false, true, "test", null,
            "", HttpClient.newHttpClient());
        Path lockPath = root.resolve("0.0.8.in-use");
        Runnable release = store.acquireUse();
        try (var child = new SidecarProcess(fake(model, temp.getRoot().toPath().resolve("leased")), false, s -> {}, release)) {
            try (var channel = java.nio.channels.FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                assertThrows(java.nio.channels.OverlappingFileLockException.class, channel::tryLock);
            }
            child.idleClose();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean unlocked = false;
            while (!unlocked && System.nanoTime() < deadline) {
                try (var channel = java.nio.channels.FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
                     var exclusive = channel.tryLock()) {
                    unlocked = exclusive != null;
                } catch (java.nio.channels.OverlappingFileLockException e) { Thread.sleep(20); }
            }
            assertTrue("Process exit releases managed-version lock", unlocked);
        } finally { release.run(); }
    }

    @Test public void explicitGpuRuntimeFailureRemainsVisible() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var store = fixture();
        try (var provider = deviceProvider(store, fake(store, temp.getRoot().toPath().resolve("gpu")), "dml", 1)) {
            for (int i = 0; i < 3; i++) {
                assertTrue(assertThrows(IOException.class, () -> provider.embed(List.of("DML_FAIL"), EmbeddingProvider.Role.DOCUMENT))
                    .getMessage().contains("device removed"));
            }
            assertEquals(3, provider.recentFailureCount());
            assertTrue(provider.status().contains("breaker open"));
        }
    }

    private static void awaitMarker(Path marker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while ((!Files.exists(marker) || Files.size(marker) == 0) && System.nanoTime() < deadline) { Thread.sleep(20); }
        assertTrue("Sidecar did not reach " + marker, Files.exists(marker) && Files.size(marker) > 0);
    }

    private static int failures(SidecarEmbeddingProvider provider) throws Exception {
        var field = SidecarEmbeddingProvider.class.getDeclaredField("failures");
        field.setAccessible(true);
        return ((java.util.Collection<?>) field.get(provider)).size();
    }

    private static void awaitFailures(SidecarEmbeddingProvider provider, int expected) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (failures(provider) < expected && System.nanoTime() < until) { Thread.sleep(20); }
        assertEquals(expected, failures(provider));
    }

    private static long pid(Path marker) throws Exception {
        return Long.parseLong(Files.readString(marker).trim());
    }

    private static void assertAlive(long pid) {
        assertTrue("Sidecar must still be alive", ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    private static void assertDead(long pid) throws Exception {
        var handle = ProcessHandle.of(pid);
        if (handle.isPresent()) { handle.get().onExit().get(5, TimeUnit.SECONDS); }
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    private static Runnable warmLease(SidecarEmbeddingProvider provider) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (true) {
            try { return provider.beginQuery(Duration.ofSeconds(15)); }
            catch (EmbeddingProvider.QueryNotReady e) {
                if (System.nanoTime() >= until) { throw e; }
            }
        }
    }

    private static void awaitQueued(SidecarEmbeddingProvider provider, Thread thread) throws Exception {
        var lock = queryLock(provider);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!lock.hasQueuedThread(thread) && System.nanoTime() < until) { Thread.sleep(10); }
        assertTrue("Query did not queue on the resident lock", lock.hasQueuedThread(thread));
    }

    private static java.util.concurrent.locks.ReentrantLock queryLock(SidecarEmbeddingProvider provider) throws Exception {
        var query = SidecarEmbeddingProvider.class.getDeclaredField("query");
        query.setAccessible(true);
        var slot = query.get(provider);
        var field = slot.getClass().getDeclaredField("lock");
        field.setAccessible(true);
        return (java.util.concurrent.locks.ReentrantLock) field.get(slot);
    }

    static void awaitStartup(SidecarEmbeddingProvider provider) throws Exception {
        var field = SidecarEmbeddingProvider.class.getDeclaredField("queryStartup");
        field.setAccessible(true);
        var future = (CompletableFuture<?>) ((AtomicReference<?>) field.get(provider)).get();
        assertNotNull(future);
        try { future.get(30, TimeUnit.SECONDS); }
        catch (ExecutionException e) { /* Caller asserts the resulting status / failure count. */ }
    }

    @Test public void slowQueriesKeepResidentAndDiscardOldReply() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("slow-query");
        Path delay = Path.of(marker + ".delay");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var release = warmLease(provider);
            try { provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY); }
            finally { release.run(); }
            long child = pid(marker), generation = provider.queryGeneration();
            Files.writeString(delay, "4500");
            for (int i = 0; i < 2; i++) {
                release = provider.beginQuery(Duration.ofSeconds(3));
                try { assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.embed(List.of("DISCARD"), EmbeddingProvider.Role.QUERY)); }
                finally { release.run(); }
                assertAlive(child);
                assertEquals(generation, provider.queryGeneration());
                assertEquals(0, failures(provider));
            }
            assertTrue(provider.status(), provider.status().contains("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS"));
            Files.delete(delay);
            release = provider.beginQuery(Duration.ofSeconds(15));
            try { assertArrayEquals(new float[]{1, 0}, provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY).get(0), 0); }
            finally { release.run(); }
            assertEquals(child, pid(marker));
            assertEquals(generation, provider.queryGeneration());
            assertEquals(0, failures(provider));
            assertFalse(provider.status(), provider.status().contains("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS"));
        }
    }

    @Test public void supersededQueryGivesUpOnTheLeaseAndBeforeSending() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("superseded");
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var hold = warmLease(provider);
            // The fake writes its pid on the first request.
            assertArrayEquals(new float[]{1, 0}, provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY).get(0), 0);
            long child = pid(marker), generation = provider.queryGeneration();
            var superseded = new AtomicBoolean();
            var waiting = new CountDownLatch(1);
            Future<EmbeddingProvider.QueryNotReady> waiter;
            try {
                waiter = executor.submit(() -> {
                    waiting.countDown();
                    return assertThrows(EmbeddingProvider.QueryNotReady.class,
                        () -> provider.beginQuery(Duration.ofSeconds(30), superseded::get));
                });
                assertTrue(waiting.await(5, TimeUnit.SECONDS));
                superseded.set(true);
                // Answered while the first lease is still held, long before the 30 s budget.
                assertTrue(waiter.get(10, TimeUnit.SECONDS).getMessage().contains("superseded"));
            } finally { hold.run(); }
            var late = new AtomicBoolean();
            var lease = provider.beginQuery(Duration.ofSeconds(15), late::get);
            try {
                late.set(true);
                var stale = assertThrows(EmbeddingProvider.QueryNotReady.class,
                    () -> provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY));
                assertTrue(stale.getMessage(), stale.getMessage().contains("superseded"));
            } finally { lease.run(); }
            lease = provider.beginQuery(Duration.ofSeconds(15));
            try { assertArrayEquals(new float[]{1, 0}, provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY).get(0), 0); }
            finally { lease.run(); }
            assertEquals(child, pid(marker));
            assertEquals(generation, provider.queryGeneration());
            assertEquals(0, failures(provider));
        } finally { executor.shutdownNow(); }
    }

    @Test public void fourSecondCallsFitTenSecondBudget() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("four-seconds");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var release = warmLease(provider); release.run();
            Files.writeString(Path.of(marker + ".delay"), "4000");
            for (int i = 0; i < 3; i++) {
                release = provider.beginQuery(Duration.ofSeconds(10));
                try { assertArrayEquals(new float[]{1,0}, provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY).get(0), 0); }
                finally { release.run(); }
                assertEquals(0, failures(provider));
            }
        }
    }

    @Test public void awaitQueryReadyWaitsForAStartingModel() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("await-start");
        Path gate = Path.of(marker + ".slow-start");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            assertFalse("Nothing is starting", provider.awaitQueryReady(Duration.ofSeconds(1), () -> false));
            Files.createFile(gate);
            assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.beginQuery(Duration.ofSeconds(3)));
            awaitMarker(Path.of(marker + ".starting"));
            assertFalse("A superseded caller stops waiting", provider.awaitQueryReady(Duration.ofSeconds(30), () -> true));
            assertFalse("The wait is bounded", provider.awaitQueryReady(Duration.ofMillis(300), () -> false));
            Files.delete(gate);
            assertTrue(provider.awaitQueryReady(Duration.ofSeconds(30), () -> false));
        } finally { Files.deleteIfExists(gate); }
    }
    @Test public void coldStartupOnlyPolls() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("poll-start");
        Path gate = Path.of(marker + ".slow-start");
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            Files.createFile(gate);
            var call = executor.submit(() -> assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.beginQuery(Duration.ofSeconds(15))));
            assertTrue(call.get(5, TimeUnit.SECONDS).getMessage().contains("starting"));
            awaitMarker(Path.of(marker + ".starting"));
            assertTrue(Files.exists(gate));
        } finally { Files.deleteIfExists(gate); executor.shutdownNow(); }
    }
    @Test public void coldStartupDoesNotSpendLeftoverBudget() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("late");
        Path gate = Path.of(marker + ".slow-start"), starting = Path.of(marker + ".starting");
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            Files.createFile(gate);
            var startup = executor.submit(() -> assertThrows(EmbeddingProvider.QueryNotReady.class,
                () -> provider.beginQuery(Duration.ofSeconds(8))));
            awaitMarker(starting);
            // Startup is still gated. The old caller must have returned before configure completes.
            assertTrue(startup.get(5, TimeUnit.SECONDS).getMessage().contains("starting"));
            Files.delete(gate);
            awaitStartup(provider);
            long child = pid(starting);
            assertAlive(child);
            assertEquals(0, failures(provider));
            var end = warmLease(provider);
            try { provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY); }
            finally { end.run(); }
            assertEquals(child, pid(marker));
            assertEquals(0, failures(provider));
        } finally { Files.deleteIfExists(gate); executor.shutdownNow(); }
    }

    @Test public void interruptStartupWaitPreservesQueryProcessAndNoCooldown() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("interrupt");
        Path slow = Path.of(marker + ".slow-start"), starting = Path.of(marker + ".starting");
        var executor = Executors.newSingleThreadExecutor();
        var thread = new AtomicReference<Thread>();
        var entered = new CountDownLatch(1);
        var interruptGate = new CountDownLatch(1);
        var pause = new AtomicBoolean(true);
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, () -> {
                if (Thread.currentThread() == thread.get() && pause.compareAndSet(true, false)) {
                    entered.countDown();
                    try { interruptGate.await(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                return System.nanoTime();
            }))) {
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()), System::currentTimeMillis, Duration.ofSeconds(15));
            session.check();
            String id = session.generationIdentity(), canaries = session.canaryHeader();
            Files.createFile(slow);
            assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.beginQuery(Duration.ofSeconds(15)));
            awaitMarker(starting);
            var waiting = executor.submit(() -> {
                thread.set(Thread.currentThread());
                assertThrows(EmbeddingProvider.QueryNotReady.class, () -> session.query("CANCEL_TEST", id, canaries));
                assertTrue(Thread.interrupted());
            });
            assertTrue(entered.await(15, TimeUnit.SECONDS));
            long child = pid(starting);
            thread.get().interrupt();
            interruptGate.countDown();
            waiting.get(5, TimeUnit.SECONDS);
            Files.delete(slow);
            var release = warmLease(provider);
            long generation = provider.queryGeneration();
            release.run();
            assertArrayEquals(new float[]{1, 0}, session.query("CANCEL_TEST", id, canaries), 0);
            assertEquals(child, pid(marker));
            assertEquals(generation, provider.queryGeneration());
            assertEquals(0, failures(provider));
        } finally { interruptGate.countDown(); Files.deleteIfExists(slow); executor.shutdownNow(); }
    }

    @Test public void lateContendedLeaseIsNotAdmitted() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("late-lock");
        var executor = Executors.newSingleThreadExecutor();
        var nano = new AtomicLong();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, nano::get))) {
            var release = warmLease(provider);
            try {
                var entered = new CountDownLatch(1);
                var thread = new AtomicReference<Thread>();
                var waiter = executor.submit(() -> {
                    thread.set(Thread.currentThread());
                    entered.countDown();
                    return assertThrows(EmbeddingProvider.QueryNotReady.class, () -> {
                        var end = provider.beginQuery(Duration.ofSeconds(2)); end.run();
                    });
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                awaitQueued(provider, thread.get());
                nano.set(TimeUnit.MILLISECONDS.toNanos(1650));
                release.run(); release = null;
                assertTrue(waiter.get(5, TimeUnit.SECONDS).getMessage().contains("budget"));
                assertEquals(0, failures(provider));
            } finally { if (release != null) { release.run(); } }
        } finally { executor.shutdownNow(); }
    }

    @Test public void interruptWaitingForResidentLeaseDoesNotStartCooldown() throws Exception { interruptResident(true); }
    @Test public void interruptSentRequestDrainsReplyAndReusesPid() throws Exception { interruptResident(false); }

    private void interruptResident(boolean holdingLock) throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("interrupt-resident");
        Path gate = Path.of(marker + ".query-gate");
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()), System::currentTimeMillis, Duration.ofSeconds(10));
            session.check();
            var release = warmLease(provider); release.run();
            String id = session.generationIdentity(), canaries = session.canaryHeader();
            assertArrayEquals(new float[]{1,0}, session.query("CANCEL_TEST", id, canaries), 0);
            long child = pid(marker), generation = provider.queryGeneration();
            Files.delete(marker);
            var thread = new AtomicReference<Thread>();
            var started = new CountDownLatch(1);
            Runnable hold = holdingLock ? warmLease(provider) : null;
            if (!holdingLock) { Files.createFile(gate); }
            try {
                var task = executor.submit(() -> {
                    thread.set(Thread.currentThread()); started.countDown();
                    try { assertThrows(EmbeddingProvider.QueryNotReady.class, () -> session.query("CANCEL_TEST", id, canaries)); }
                    finally { assertTrue(Thread.interrupted()); }
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                if (holdingLock) { awaitQueued(provider, thread.get()); } else { awaitMarker(marker); }
                thread.get().interrupt();
                if (!holdingLock) { Files.delete(gate); }
                task.get(5, TimeUnit.SECONDS);
            } finally { if (hold != null) { hold.run(); } }
            assertArrayEquals(new float[]{1,0}, session.query("CANCEL_TEST", id, canaries), 0);
            assertEquals(child, pid(marker));
            assertEquals(generation, provider.queryGeneration());
            assertEquals(0, failures(provider));
        } finally { Files.deleteIfExists(gate); executor.shutdownNow(); }
    }

    @Test public void shortCallerBudgetDoesNotStartVectorCooldown() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("short-budget");
        Path gate = Path.of(marker + ".query-gate");
        var nano = new AtomicLong();
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, nano::get))) {
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()), System::currentTimeMillis, Duration.ofSeconds(1));
            session.check();
            var release = warmLease(provider); release.run();
            String id = session.generationIdentity(), canaries = session.canaryHeader();
            assertArrayEquals(new float[]{1,0}, session.query("warm", id, canaries), 0);
            Files.createFile(gate);
            var task = executor.submit(() -> assertThrows(EmbeddingProvider.QueryNotReady.class,
                () -> session.query("CANCEL_TEST DISCARD", id, canaries)));
            awaitMarker(marker);
            long child = pid(marker);
            nano.addAndGet(TimeUnit.SECONDS.toNanos(1));
            assertTrue(task.get(15, TimeUnit.SECONDS).getMessage().contains("budget exhausted"));
            assertAlive(child);
            assertEquals(0, failures(provider));
            Files.delete(gate);
            assertArrayEquals(new float[]{1,0}, session.query("CANCEL_TEST", id, canaries), 0);
            assertEquals(child, pid(marker));
        } finally { Files.deleteIfExists(gate); executor.shutdownNow(); }
    }

    @Test public void onlySendTimeStallCountsOnceAtDefaultAndRaisedBudgets() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("stall");
        var nano = new AtomicLong();
        var executor = Executors.newSingleThreadExecutor();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis, nano::get))) {
            int count = 0;
            for (int seconds : new int[]{3, 30}) {
                var release = warmLease(provider); release.run();
                Files.deleteIfExists(marker);
                var task = executor.submit(() -> {
                    var end = provider.beginQuery(Duration.ofSeconds(seconds));
                    try { return assertThrows(EmbeddingProvider.QueryNotReady.class,
                        () -> provider.embed(List.of("BLOCK"), EmbeddingProvider.Role.QUERY)); }
                    finally { end.run(); }
                });
                awaitMarker(marker);
                long child = pid(marker);
                nano.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
                assertTrue(task.get(15, TimeUnit.SECONDS).getMessage().contains("budget exhausted"));
                provider.unloadIdle();
                assertAlive(child);
                assertEquals(count, failures(provider));
                int bound = Math.max(30, 3 * seconds);
                nano.addAndGet(TimeUnit.SECONDS.toNanos(bound - seconds - 1));
                provider.unloadIdle();
                assertAlive(child);
                assertEquals(count, failures(provider));
                assertTrue(provider.status(), provider.status().contains("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS"));
                nano.addAndGet(TimeUnit.SECONDS.toNanos(1));
                // The background idle task may take the slot first; either path counts exactly once.
                provider.unloadIdle();
                assertDead(child);
                awaitFailures(provider, ++count);
                provider.unloadIdle();
                assertEquals(count, failures(provider));
                assertFalse(provider.status(), provider.status().contains("EDT_MCP_SEMANTIC_QUERY_TIMEOUT_SECONDS"));
            }
        } finally { executor.shutdownNow(); }
    }

    @Test public void startupErrorCompletesFutureAndNextQueryStartsAgain() throws Exception {
        var real = fixture();
        var explode = new AtomicBoolean();
        Path path = (Path) java.lang.reflect.Proxy.newProxyInstance(Path.class.getClassLoader(), new Class<?>[]{Path.class},
            (proxy, method, args) -> {
                if (method.getName().equals("toAbsolutePath")) { return proxy; }
                if (method.getName().equals("resolve") && explode.compareAndSet(true, false)) {
                    throw new AssertionError("synthetic startup fatal");
                }
                try { return method.invoke(real.directory, args); }
                catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        var store = new ModelStore(path, true, "", HttpClient.newHttpClient(), ModelStore.ASSETS);
        Path marker = temp.getRoot().toPath().resolve("restart");
        try (var provider = new SidecarEmbeddingProvider(fake(real, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()), System::currentTimeMillis, Duration.ofSeconds(3));
            session.check();
            String id = session.generationIdentity(), canaries = session.canaryHeader();
            explode.set(true);
            assertThrows(EmbeddingProvider.QueryNotReady.class, () -> session.query("CANCEL_TEST", id, canaries));
            awaitStartup(provider);
            assertTrue(provider.status(), provider.status().contains("synthetic startup fatal"));
            assertEquals(1, failures(provider));
            // No query cooldown: startup may be immediately retried.
            assertThrows(EmbeddingProvider.QueryNotReady.class, () -> session.query("CANCEL_TEST", id, canaries));
            var release = warmLease(provider); release.run();
            assertArrayEquals(new float[]{1,0}, session.query("CANCEL_TEST", id, canaries), 0);
            assertAlive(pid(marker));
            assertEquals(1, failures(provider));
        }
    }

    @Test public void deterministicStartupErrorOpensBreaker() throws Exception {
        var real = fixture();
        var explode = new AtomicBoolean();
        var attempts = new AtomicInteger();
        Path path = (Path) java.lang.reflect.Proxy.newProxyInstance(Path.class.getClassLoader(), new Class<?>[]{Path.class},
            (proxy, method, args) -> {
                if (method.getName().equals("toAbsolutePath")) { return proxy; }
                if (method.getName().equals("resolve") && explode.get()) {
                    attempts.incrementAndGet();
                    throw new AssertionError("deterministic startup fatal");
                }
                try { return method.invoke(real.directory, args); }
                catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        var store = new ModelStore(path, true, "", HttpClient.newHttpClient(), ModelStore.ASSETS);
        var log = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        try (var provider = new SidecarEmbeddingProvider(fake(real, temp.getRoot().toPath().resolve("fatal")), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(log::add), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            explode.set(true);
            for (int i = 1; i <= 3; i++) {
                assertThrows(EmbeddingProvider.QueryNotReady.class, () -> provider.beginQuery(Duration.ofSeconds(10)));
                awaitStartup(provider);
                assertEquals(i, failures(provider));
                assertFalse(provider.status(), provider.status().contains("sidecar starting query"));
            }
            assertTrue(provider.status(), provider.status().contains("breaker open"));
            assertTrue(assertThrows(IOException.class, () -> provider.beginQuery(Duration.ofSeconds(10))).getMessage().contains("breaker open"));
            assertEquals(3, attempts.get());
            assertEquals(log.toString(), 3, log.stream().filter(line -> line.startsWith("query session failed on CPU: ")
                && line.contains("deterministic startup fatal")).count());
            assertEquals(log.toString(), 1, log.stream().filter(line -> line.startsWith("3 failures within 5 minutes")).count());
        }
    }

    @Test public void stderrKeepsEveryErrorLineAndThrottlesRoutineOnes() {
        var filter = new SidecarProcess.StderrFilter();
        long second = TimeUnit.SECONDS.toNanos(1);
        assertTrue(filter.accept("2026-12-10T10:00:00Z  WARN ort::logging: nodes not assigned", 0));
        assertFalse(filter.accept("2026-12-10T10:00:01Z  WARN ort::logging: another warning", second));
        assertTrue(filter.accept("2026-12-10T10:00:01Z ERROR rcore_sidecar: model_load_failed: Wqkv", second));
        assertFalse("A warning that mentions an error is routine", filter.accept(" WARN ort: error code 3", 2 * second));
        assertTrue(filter.accept("thread 'main' panicked at src/main.rs:10", 2 * second));
        assertTrue(filter.accept(" WARN ort::logging: after the quiet period", 6 * second));
        for (int i = 3; i <= 100; i++) { assertTrue("error " + i, filter.accept("ERROR again " + i, 7 * second)); }
        assertFalse("Errors are bounded per process", filter.accept("ERROR one too many", 7 * second));
    }

    @Test public void stderrLinesAreBoundedAndTheRestIsDrained() throws Exception {
        byte[] big = ("E".repeat(10_000) + "\nnext\r\nlast").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var in = new java.io.ByteArrayInputStream(big);
        String first = SidecarProcess.stderrLine(in);
        assertEquals("E".repeat(SidecarProcess.MAX_STDERR_LINE) + " [truncated]", first);
        assertEquals("next", SidecarProcess.stderrLine(in));
        assertEquals("last", SidecarProcess.stderrLine(in));
        assertNull(SidecarProcess.stderrLine(in));
    }

    @Test public void closeDuringStartupKillsChildAndCompletesWaiter() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("close-starting");
        Path gate = Path.of(marker + ".slow-start"), starting = Path.of(marker + ".starting");
        var executor = Executors.newSingleThreadExecutor();
        var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis));
        try {
            Files.createFile(gate);
            var waiter = executor.submit(() -> assertThrows(IOException.class, () -> provider.beginQuery(Duration.ofSeconds(15))));
            awaitMarker(starting);
            provider.close();
            waiter.get(5, TimeUnit.SECONDS);
            assertDead(pid(starting));
            assertFalse(provider.status().contains("query starting"));
        } finally { provider.close(); Files.deleteIfExists(gate); executor.shutdownNow(); }
    }

    @Test public void cancellingUiSearchKeepsResidentQuerySidecar() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("cancel-query");
        Path gate = Path.of(marker + ".query-gate");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(1)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var executor = Executors.newSingleThreadExecutor();
            try {
                Files.createFile(gate);
                var task = executor.submit(() -> {
                    var release = warmLease(provider);
                    try { return provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY); }
                    finally { release.run(); }
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while ((!Files.exists(marker) || Files.size(marker) == 0) && !task.isDone()
                    && System.nanoTime() < deadline) { Thread.sleep(20); }
                if (task.isDone()) { task.get(); }
                assertTrue("Query must reach sidecar before cancellation", Files.exists(marker) && Files.size(marker) > 0);
                String pid = Files.readString(marker);
                long generation = provider.queryGeneration();
                SemanticUi.cancelSearch(task);
                assertTrue(task.isCancelled());
                Files.delete(gate);
                var next = executor.submit(() -> {
                    var release = provider.beginQuery(Duration.ofSeconds(15));
                    try { return provider.embed(List.of("CANCEL_TEST"), EmbeddingProvider.Role.QUERY); }
                    finally { release.run(); }
                });
                assertArrayEquals(new float[]{1, 0}, next.get(20, TimeUnit.SECONDS).get(0), 0);
                assertEquals(pid, Files.readString(marker));
                assertEquals(generation, provider.queryGeneration());
            } finally { Files.deleteIfExists(gate); executor.shutdownNow(); }
        }
    }

    @Test public void processSplitStopAndIdle() throws Exception {
        var store = fixture();
        Path marker = temp.getRoot().toPath().resolve("blocked");
        var now = new AtomicLong();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 2, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofSeconds(20)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(now::get))) {
            var session = new VectorSession(provider, new VectorCache(temp.newFolder().toPath()),
                now::get, Duration.ofSeconds(10));
            session.check();
            String identity = session.generationIdentity();
            String canaries = session.canaryHeader();
            var executor = Executors.newSingleThreadExecutor();
            try {
                var stopped = new AtomicBoolean();
                var bulk = executor.submit(() -> {
                    var end = provider.beginRun(stopped::get);
                    try { return provider.embed(List.of("BLOCK"), EmbeddingProvider.Role.DOCUMENT); }
                    finally { end.run(); }
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (!Files.exists(marker) && !bulk.isDone() && System.nanoTime() < deadline) { Thread.sleep(50); }
                if (bulk.isDone()) { bulk.get(); }
                assertTrue("bulk did not reach blocked request", Files.exists(marker));
                var warm = warmLease(provider); warm.run();
                assertArrayEquals(new float[]{1,0}, session.query("query", identity, canaries), 0);
                assertFalse(bulk.isDone());
                stopped.set(true);
                assertThrows(ExecutionException.class, () -> bulk.get(5, TimeUnit.SECONDS));
                now.set(21000);
                provider.unloadIdle();
                assertTrue(provider.status(), provider.status().contains("idle-unloaded"));
                var rewarm = warmLease(provider); rewarm.run();
                assertArrayEquals(new float[]{1,0}, session.query("again", identity, canaries), 0);
            } finally { executor.shutdownNow(); }
        }
    }

    @Test public void breakerWindow() throws Exception {
        var store = fixture();
        var now = new AtomicLong();
        try (var provider = new SidecarEmbeddingProvider(List.of("absent"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(now::get))) {
            provider.failure("first");
            now.set(301000);
            provider.failure("second"); provider.failure("third");
            assertFalse(provider.status().contains("breaker open"));
            provider.failure("fourth");
            assertTrue(provider.status().contains("breaker open: fourth"));
            assertThrows(IOException.class, () -> provider.rawEmbed(List.of("x")));
            now.addAndGet(300_001);
            assertFalse(provider.status().contains("breaker open"));
            assertEquals(0, failures(provider));
        }
    }

    @Test public void threeSpawnFailuresOpenBreaker() throws Exception {
        var store = fixture();
        try (var provider = new SidecarEmbeddingProvider(List.of(temp.getRoot().toPath().resolve("absent-sidecar").toString()), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            for (int i = 0; i < 3; i++) {
                assertTrue(assertThrows(IOException.class, () -> provider.rawEmbed(List.of("x"))).getMessage()
                    .contains("Cannot launch sidecar"));
            }
            assertTrue(provider.status(), provider.status().contains("breaker open"));
            assertTrue(provider.status().contains("AppLocker/WDAC"));
        }
    }

    @Test public void localModelChangeCannotReuseIdentity() throws Exception {
        var store = fixture();
        try (var provider = new SidecarEmbeddingProvider(List.of("unused"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.validateIdentity();
            Files.writeString(store.directory.resolve(ModelStore.MODEL), "replacement");
            assertTrue(assertThrows(IOException.class, provider::validateIdentity).getMessage().contains("changed"));
            assertTrue(provider.unavailableReason().contains("restart EDT"));
            assertThrows(IOException.class, () -> provider.rawEmbed(List.of("x")));
        }
    }

    @Test public void bundleAndSettings() throws Exception {
        var store = fixture();
        store.checkBundle();
        Files.writeString(store.directory.resolve("tokenizer_config.json"), "{}");
        assertThrows(IOException.class, store::checkBundle);
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_BULK_SESSIONS", "1",
            "EDT_MCP_SEMANTIC_IDLE_MINUTES", "2", "EDT_MCP_SEMANTIC_MODEL_MIRROR", "invalid"));
        assertEquals(1, settings.bulkSessions());
        assertEquals(Duration.ofMinutes(2), settings.idleTimeout());
        assertEquals(1, settings.problems().size());
        int cores = Runtime.getRuntime().availableProcessors();
        var overBudget = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_BULK_SESSIONS", "4",
            "EDT_MCP_SEMANTIC_INTRA_THREADS", Integer.toString(cores)));
        assertEquals(Math.max(1, Math.min(4, cores / 2)), overBudget.bulkSessions());
        assertEquals(Math.min(2, cores), overBudget.intraThreads());
        assertTrue(overBudget.problems().get(0).contains("exceeds twice"));
    }

    @Test public void settingsSourcesPrecedenceAndValidation() {
        var env = Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none", "EDT_MCP_SEMANTIC_BULK_SESSIONS", "1",
            "EDT_MCP_SEMANTIC_INTRA_THREADS", "1");
        var properties = Map.of("edt.mcp.semantic.provider", "openai", "edt.mcp.semantic.bulkSessions", "2");
        var settings = SemanticSettings.from(env, properties::get, Map.of("provider", "builtin"), 8);
        assertEquals("builtin", settings.providerKind());
        assertEquals(2, settings.bulkSessions());
        assertEquals(1, settings.intraThreads());
        assertTrue(settings.status(), settings.status().contains("2 x 1"));
        assertTrue(settings.status().contains("plugin preference provider"));
        assertTrue(settings.status().contains("system property edt.mcp.semantic.bulkSessions"));
        assertTrue(settings.status().contains("environment variable EDT_MCP_SEMANTIC_INTRA_THREADS"));
        assertEquals("openai", SemanticSettings.from(env, properties::get, Map.of(), 8).providerKind());
        assertEquals("none", SemanticSettings.from(env, k -> null, Map.of(), 8).providerKind());
        var invalid = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_BATCH_SIZE", "300"),
            Map.of("edt.mcp.semantic.idleMinutes", "0", "edt.mcp.semantic.provider", "openai")::get,
            Map.of("provider", "unknown"), 8);
        assertEquals("builtin", invalid.providerKind()); // Invalid winning source falls back to default.
        assertEquals(Duration.ofMinutes(10), invalid.idleTimeout());
        assertEquals(64, invalid.embeddingBatchSize());
        assertEquals(3, invalid.problems().size());
        assertTrue(invalid.problems().stream().anyMatch(p -> p.contains("environment variable EDT_MCP_SEMANTIC_BATCH_SIZE")));
        assertTrue(invalid.problems().stream().anyMatch(p -> p.contains("system property edt.mcp.semantic.idleMinutes")));
        assertTrue(invalid.problems().stream().anyMatch(p -> p.contains("plugin preference provider")));
    }

    @Test public void settingsUseJvmPropertiesButRefusePlaintextApiKey() {
        String property = "edt.mcp.semantic.provider";
        String keyProperty = "edt.mcp.semantic.apiKey";
        String oldProvider = System.getProperty(property), oldKey = System.getProperty(keyProperty);
        try {
            System.setProperty(property, "openai");
            System.setProperty(keyProperty, "must-not-appear");
            var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_PROVIDER", "none"));
            assertEquals("openai", settings.providerKind());
            assertFalse(settings.environment().containsKey("EDT_MCP_SEMANTIC_API_KEY"));
            assertTrue(settings.problems().get(0).contains("IDE secure storage"));
            assertFalse(settings.problems().toString().contains("must-not-appear"));
            assertFalse(settings.status().contains("must-not-appear"));
            settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_API_KEY", "headless-token"),
                Map.of("apiKey", "plaintext-preference"));
            assertEquals("headless-token", settings.environment().get("EDT_MCP_SEMANTIC_API_KEY"));
            assertFalse(settings.problems().toString().contains("plaintext-preference"));
            assertFalse(settings.status().contains("headless-token"));
        } finally {
            if (oldProvider == null) { System.clearProperty(property); }
            else { System.setProperty(property, oldProvider); }
            if (oldKey == null) { System.clearProperty(keyProperty); }
            else { System.setProperty(keyProperty, oldKey); }
        }
    }

    @Test public void throughputFirstDefaultsAcrossCoreCounts() {
        int[][] expected = {{1,1,1}, {2,1,2}, {4,2,2}, {8,4,2}, {12,4,2}, {32,4,2}};
        for (int[] row : expected) {
            var settings = SemanticSettings.from(Map.of(), k -> null, Map.of(), row[0]);
            assertEquals(row[1], settings.bulkSessions());
            assertEquals(row[2], settings.intraThreads());
            assertTrue(settings.problems().isEmpty());
            assertTrue(settings.sources().isEmpty());
            assertEquals(Duration.ofSeconds(3), settings.queryTimeout());
        }
    }

    @Test public void resumableVerifiedDownloadAndLock() throws Exception {
        var fixture = fixture();
        var destination = temp.newFolder().toPath();
        var assets = new ArrayList<ModelStore.Asset>();
        for (var asset : ModelStore.ASSETS) {
            Path original = fixture.directory.resolve(asset.name());
            assets.add(new ModelStore.Asset(asset.name(), Files.size(original), ModelStore.sha256(original)));
        }
        var nonExact = new AtomicBoolean();
        var requestedRange = new AtomicReference<String>();
        var requests = new AtomicInteger();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            String name = exchange.getRequestURI().getPath().substring(1).replace("1_Pooling-", "1_Pooling/");
            byte[] content = Files.readAllBytes(fixture.directory.resolve(name));
            String range = exchange.getRequestHeaders().getFirst("Range");
            int offset = 0;
            if (range != null) {
                requestedRange.set(range);
                offset = Integer.parseInt(range.substring(6, range.length()-1));
                exchange.getResponseHeaders().set("Content-Range", "bytes " + offset + "-" + (content.length-1) + "/" + (nonExact.get() ? "*" : content.length));
            }
            exchange.sendResponseHeaders(offset == 0 ? 200 : 206, content.length-offset);
            try (var out = exchange.getResponseBody()) { out.write(content, offset, content.length-offset); }
        });
        server.start();
        try {
            var store = new ModelStore(destination, false, "http://127.0.0.1:" + server.getAddress().getPort(),
                HttpClient.newHttpClient(), assets);
            assertThrows(IOException.class, () -> store.ensure(false, () -> false, s -> {}));
            assertEquals(0, requests.get());
            Path model = destination.resolve(ModelStore.MODEL);
            Path partial = destination.resolve(ModelStore.MODEL + ".part");
            Files.writeString(partial, "{");
            var executor = Executors.newSingleThreadExecutor();
            try (var channel = java.nio.channels.FileChannel.open(destination.resolve(".download.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                var lock = channel.lock();
                var entered = new CountDownLatch(1);
                var future = executor.submit(() -> {
                    store.ensure(true, () -> false, s -> { if (s.contains("waiting")) { entered.countDown(); } });
                    return null;
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertFalse(Files.exists(model));
                lock.release();
                future.get(15, TimeUnit.SECONDS);
            } finally { executor.shutdownNow(); }
            assertEquals("bytes=1-", requestedRange.get());
            assertTrue(store.present());
            assertFalse(Files.exists(partial));
            assertEquals(store.expectedHashes(), store.hashes());
            Files.delete(model);
            Files.writeString(partial, "{");
            nonExact.set(true);
            var notices = new ArrayList<String>();
            store.ensure(true, () -> false, notices::add);
            assertTrue(notices.toString(), notices.stream().anyMatch(n -> n.contains("restarting model download from 0")));
            assertTrue(Files.isRegularFile(model));
            assertFalse(Files.exists(partial));
            Files.delete(model);
            Files.writeString(partial, "xx");
            assertThrows(IOException.class, () -> store.ensure(true, () -> false, s -> {}));
            assertFalse(Files.exists(model));
            assertFalse(Files.exists(partial));
        } finally { server.stop(0); }
    }

    @Test public void deadSidecarRespawnsInSameCall() throws Exception {
        var store = fixture();
        try (var provider = new SidecarEmbeddingProvider(fake(store, temp.getRoot().toPath().resolve("blocked")), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.rawEmbed(List.of("CRASH"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!provider.status().contains("bulk exited") && System.nanoTime() < deadline) { Thread.sleep(10); }
            assertTrue(provider.status(), provider.status().contains("bulk exited"));
            assertArrayEquals(new float[]{1,0}, provider.rawEmbed(List.of("next")).get(0), 0);
        }
    }

    @Test public void processExitIncludesCodeAndFirstStderr() throws Exception {
        var source = temp.newFile("ExitSidecar.java").toPath();
        Files.writeString(source, """
            public class ExitSidecar {
                public static void main(String[] args) throws Exception {
                    System.in.read();
                    System.err.println("first diagnostic");
                    System.exit(42);
                }
            }
            """);
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String exe = Path.of(System.getProperty("java.home"), "bin", java).toString();
        var log = new LinkedBlockingQueue<String>();
        try (var process = new SidecarProcess(List.of(exe, source.toString()), false, log::add)) {
            String message = assertThrows(IOException.class, () -> process.call("configure", Map.of(),
                Duration.ofSeconds(10), () -> false)).getMessage();
            assertTrue(message, message.contains("0x0000002A"));
            assertTrue(log.poll(5, TimeUnit.SECONDS).contains("first diagnostic"));
        }
    }

    @Test public void windowsRuntimeExitCodesExplainRedistributable() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var source = temp.newFile("ExitSidecar.java").toPath();
        Files.writeString(source, """
            public class ExitSidecar {
                public static void main(String[] args) throws Exception {
                    System.in.read();
                    System.exit(Integer.parseUnsignedInt(args[0], 16));
                }
            }
            """);
        String exe = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
        for (String code : List.of("C0000135", "C0000139")) {
            try (var process = new SidecarProcess(List.of(exe, source.toString(), code), false, s -> {})) {
                String message = assertThrows(IOException.class, () -> process.call("configure", Map.of(),
                    Duration.ofSeconds(10), () -> false)).getMessage();
                assertTrue(message, message.contains("0x" + code));
                assertTrue(message, message.contains("Microsoft Visual C++ x64 2015-2022 redistributable"));
            }
        }
    }

    @Test public void managedStoreFailuresDoNotTripBreaker() throws Exception {
        var fixture = fixture();
        var assets = new ArrayList<ModelStore.Asset>();
        for (var asset : ModelStore.ASSETS) {
            Path file = fixture.directory.resolve(asset.name());
            assets.add(new ModelStore.Asset(asset.name(), Files.size(file), ModelStore.sha256(file)));
        }
        var store = new ModelStore(fixture.directory, false, "http://unused", HttpClient.newHttpClient(), assets);
        try (var provider = new SidecarEmbeddingProvider(List.of("unused"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            Files.writeString(store.directory.resolve(ModelStore.MODEL), "bad");
            for (int i = 0; i < 3; i++) {
                assertThrows(IOException.class, () -> provider.rawEmbed(List.of("document")));
            }
            assertFalse(provider.status(), provider.status().contains("breaker open"));
        }
    }

    @Test public void closeClosesAllProcessPipes() throws Exception {
        var stdinClosed = new AtomicBoolean();
        var stdoutClosed = new AtomicBoolean();
        var stderrClosed = new AtomicBoolean();
        var process = new Process() {
            final java.io.OutputStream input = new java.io.ByteArrayOutputStream() {
                @Override public void close() { stdinClosed.set(true); }
            };
            final java.io.InputStream output = new java.io.ByteArrayInputStream(new byte[0]) {
                @Override public void close() { stdoutClosed.set(true); }
            };
            final java.io.InputStream error = new java.io.ByteArrayInputStream(new byte[0]) {
                @Override public void close() { stderrClosed.set(true); }
            };
            @Override public java.io.OutputStream getOutputStream() { return input; }
            @Override public java.io.InputStream getInputStream() { return output; }
            @Override public java.io.InputStream getErrorStream() { return error; }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() {}
        };
        // Use the same process owner and shutdown path as a real launch.
        var constructor = SidecarProcess.class.getDeclaredConstructor(Process.class, boolean.class, java.util.function.Consumer.class);
        try (var sidecar = constructor.newInstance(process, false, (java.util.function.Consumer<String>) s -> {})) {
            assertFalse(stdinClosed.get());
        }
        assertTrue(stdinClosed.get());
        assertTrue(stdoutClosed.get());
        assertTrue(stderrClosed.get());
    }

    @Test public void unsolicitedLinesStillLeaveEofForAWaitingRequest() throws Exception {
        var reader = new AtomicReference<Thread>();
        var process = new Process() {
            final java.io.OutputStream input = new java.io.ByteArrayOutputStream();
            final java.io.InputStream output = new java.io.ByteArrayInputStream(
                "first\nsecond\nthird\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            final java.io.InputStream error = new java.io.ByteArrayInputStream(new byte[0]);
            @Override public java.io.OutputStream getOutputStream() { return input; }
            // Only the stdout reader asks for stdout, so this records its thread.
            @Override public java.io.InputStream getInputStream() { reader.set(Thread.currentThread()); return output; }
            @Override public java.io.InputStream getErrorStream() { return error; }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() {}
        };
        try (var sidecar = new SidecarProcess(process, false, s -> {})) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (reader.get() == null && System.nanoTime() < deadline) { Thread.onSpinWait(); }
            assertNotNull(reader.get());
            reader.get().join(5_000L);
            assertFalse("the reader queued its EOF and ended", reader.get().isAlive());
            var stale = sidecar.send("embed", Map.of(), Duration.ofSeconds(5), System::nanoTime);
            var exited = sidecar.send("embed", Map.of(), Duration.ofSeconds(5), System::nanoTime);
            var staleFailure = assertThrows(ExecutionException.class, () -> stale.reply.get(5, TimeUnit.SECONDS));
            assertFalse(staleFailure.getCause() instanceof SidecarProcess.ProcessExited);
            var exitFailure = assertThrows(ExecutionException.class, () -> exited.reply.get(5, TimeUnit.SECONDS));
            assertTrue(String.valueOf(exitFailure.getCause()), exitFailure.getCause() instanceof SidecarProcess.ProcessExited);
        }
    }

    @Test public void changedFileAttributesInvalidateCachedFingerprint() throws Exception {
        var store = fixture();
        Path file = store.directory.resolve(ModelStore.MODEL);
        var original = Files.getLastModifiedTime(file);
        String expected = store.hashes().get(ModelStore.MODEL);
        // Observe the cache contract: unchanged metadata uses the last digest.
        Files.writeString(file, "[]");
        Files.setLastModifiedTime(file, original);
        assertEquals(expected, store.hashes().get(ModelStore.MODEL));
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(original.toMillis() + 2000));
        assertNotEquals(expected, store.hashes().get(ModelStore.MODEL));
    }

    @Test public void productAndSidecarReleasesAreIndependent() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve(".github/workflows/release.yml"))) { root = root.getParent(); }
        assertNotNull(root);
        String release = Files.readString(root.resolve(".github/workflows/release.yml"));
        String deploy = Files.readString(root.resolve(".github/workflows/deploy-update-site.yml"));
        assertFalse(release.contains("sidecar.yml"));
        assertFalse(release.contains("native-p2"));
        assertFalse(deploy.contains("native-p2"));
        assertTrue(deploy.contains("startsWith(github.event.release.tag_name, 'v')"));
        assertTrue(release.indexOf("Verify ordinary p2 metadata") < release.indexOf("Package archive"));
    }

    @Test public void pinnedAssetsMatchLocalModel() throws Exception {
        String directory = System.getenv("EDT_MCP_TEST_MODEL_DIR");
        Assume.assumeNotNull(directory);
        for (var asset : ModelStore.ASSETS) {
            Path file = Path.of(directory).resolve(asset.name());
            assertEquals(asset.name(), asset.size(), Files.size(file));
            assertEquals(asset.name(), asset.sha256(), ModelStore.sha256(file));
        }
    }

    @Test public void protocolErrorPreservesSanitizedDetail() throws Exception {
        String detail = "sessions must be <= 4\n\u2028\u202e" + "x".repeat(1000);
        String response = new Gson().toJson(Map.of("id", 1, "ok", false,
            "error", Map.of("code", "invalid_config", "message", detail)));
        String message = assertThrows(IOException.class, () -> SidecarProtocol.response(response, 1)).getMessage();
        assertTrue(message, message.contains("sessions must be <= 4"));
        assertFalse(message.contains("\n"));
        assertFalse(message.contains("\u2028"));
        assertFalse(message.contains("\u202e"));
        assertTrue(message.length() < 400);
    }

    @Test public void missingModelOffersExplicitDownload() throws Exception {
        var store = new ModelStore(temp.newFolder().toPath(), false, ModelStore.MIRROR,
            HttpClient.newHttpClient(), ModelStore.ASSETS);
        try (var provider = new SidecarEmbeddingProvider(List.of("unused"), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            assertTrue(provider.unavailableReason(), provider.unavailableReason().contains("start indexing in EDT and confirm the download"));
        }
    }

    @Test public void modelDownload404ReportsMissingReleaseOrAsset() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var requestPath = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            var store = new ModelStore(temp.newFolder().toPath(), false,
                "http://127.0.0.1:" + server.getAddress().getPort(),
                HttpClient.newHttpClient(), List.of(ModelStore.ASSETS.get(6)));
            assertEquals("semantic-model-user2-1c-onnx-int8-1.0.0", ModelStore.MODEL_RELEASE_TAG);
            assertTrue(ModelStore.MIRROR.endsWith("/" + ModelStore.MODEL_RELEASE_TAG));
            String message = assertThrows(ModelStore.ModelUnavailable.class,
                () -> store.ensure(true, () -> false, s -> {})).getMessage();
            assertEquals("/1_Pooling-config.json", requestPath.get());
            assertTrue(message, message.contains("Model release or asset missing"));
            assertTrue(message, message.contains("HTTP 404"));
            assertTrue(message, message.contains("EDT_MCP_SEMANTIC_MODEL_DIR"));
            assertTrue(message, message.contains("EDT_MCP_SEMANTIC_MODEL_MIRROR"));
        } finally { server.stop(0); }
    }

    @Test public void invalidManagedFilesDoNotLatchIdentityOrBreaker() throws Exception {
        var fixture = fixture();
        var assets = new ArrayList<ModelStore.Asset>();
        for (var asset : ModelStore.ASSETS) {
            Path file = fixture.directory.resolve(asset.name());
            assets.add(new ModelStore.Asset(asset.name(), Files.size(file), ModelStore.sha256(file)));
        }
        var store = new ModelStore(fixture.directory, false, "http://unused", HttpClient.newHttpClient(), assets);
        Path marker = temp.getRoot().toPath().resolve("blocked");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.validateIdentity();
            Path file = store.directory.resolve(ModelStore.MODEL);
            Files.writeString(file, "corrupt");
            for (int i = 0; i < 3; i++) {
                assertThrows(IOException.class, provider::validateIdentity);
                assertThrows(IOException.class, () -> provider.rawEmbed(List.of("document")));
            }
            assertFalse(provider.status(), provider.status().contains("breaker open"));
            Files.writeString(file, "{}");
            provider.validateIdentity();
            assertArrayEquals(new float[]{1,0}, provider.rawEmbed(List.of("document")).get(0), 0);
        }
    }

    @Test(timeout = 20_000) public void preSpawnModelStoreFailuresNeverOpenBreaker() throws Exception {
        var folder = temp.newFolder().toPath();
        byte[] expected = {1, 2, 3, 4};
        var original = temp.newFile().toPath();
        Files.write(original, expected);
        var assets = List.of(new ModelStore.Asset(ModelStore.MODEL, expected.length, ModelStore.sha256(original)));
        var body = new AtomicReference<>(new byte[]{1, 2});
        var requests = new AtomicInteger();
        var truncated = new AtomicBoolean(true);
        // HttpServer buffers an under-length response; use a loopback socket so
        // the client actually gets a declared length followed by premature EOF.
        var server = new java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"));
        var serverFailure = new AtomicReference<IOException>();
        var serverThread = SidecarProcess.daemon(() -> {
            while (!server.isClosed()) {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    var in = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),
                        java.nio.charset.StandardCharsets.US_ASCII));
                    for (String line; (line = in.readLine()) != null && !line.isEmpty();) { /* Request headers. */ }
                    requests.incrementAndGet();
                    byte[] content = body.get();
                    String headers = "HTTP/1.1 200 OK\r\nContent-Length: " + (truncated.get() ? expected.length : content.length)
                        + "\r\nConnection: close\r\n\r\n";
                    var out = socket.getOutputStream();
                    out.write(headers.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    out.write(content);
                    out.flush();
                } catch (IOException e) {
                    if (!server.isClosed()) { serverFailure.set(e); }
                    break;
                }
            }
        }, "test model mirror");
        serverThread.start();
        try {
            var store = new ModelStore(folder, false, "http://127.0.0.1:" + server.getLocalPort(),
                HttpClient.newHttpClient(), assets);
            try (var provider = new SidecarEmbeddingProvider(List.of("absent"), false, store,
                new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
                new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
                var release = provider.beginRun(() -> false);
                try {
                    for (int i = 0; i < 3; i++) {
                        assertTrue(assertThrows(ModelStore.ModelUnavailable.class, () -> provider.prepareModel(progress -> {}))
                            .getMessage().contains("Model download failed"));
                    }
                    truncated.set(false);
                    for (int i = 0; i < 3; i++) {
                        assertTrue(assertThrows(ModelStore.ModelUnavailable.class, () -> provider.prepareModel(progress -> {}))
                            .getMessage().contains("Incomplete model download"));
                    }
                    body.set(new byte[]{4, 3, 2, 1});
                    for (int i = 0; i < 3; i++) {
                        assertTrue(assertThrows(ModelStore.ModelUnavailable.class, () -> provider.prepareModel(progress -> {}))
                            .getMessage().contains("SHA-256"));
                    }
                    Files.createDirectory(folder.resolve(ModelStore.MODEL + ".part"));
                    for (int i = 0; i < 3; i++) {
                        assertThrows(ModelStore.ModelUnavailable.class, () -> provider.prepareModel(progress -> {}));
                        assertThrows(ModelStore.ModelUnavailable.class, () -> provider.rawEmbed(List.of("document")));
                    }
                    assertFalse(provider.status(), provider.status().contains("breaker open"));
                    assertTrue(requests.get() >= 9);
                } finally { release.run(); }
            }
        } finally {
            server.close();
            serverThread.join(5000);
        }
        assertNull(serverFailure.get());
    }

    @Test public void truncationNoticeClearsOnNextBatch() throws Exception {
        var store = fixture();
        try (var provider = new SidecarEmbeddingProvider(fake(store, temp.getRoot().toPath().resolve("blocked")), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.rawEmbed(List.of("x".repeat(65537)));
            assertTrue(provider.status(), provider.status().contains("Input truncated"));
            provider.rawEmbed(List.of("short"));
            assertFalse(provider.status(), provider.status().contains("Input truncated"));
        }
    }

    @Test public void realModel() throws Exception {
        var executable = System.getenv("EDT_MCP_TEST_SIDECAR");
        var directory = System.getenv("EDT_MCP_TEST_MODEL_DIR");
        Assume.assumeTrue("Set both real model test variables", executable != null && directory != null);
        assertNotNull(executable); assertNotNull(directory);
        assertTrue(Files.isRegularFile(Path.of(executable)));
        var store = new ModelStore(Path.of(directory), true, "", HttpClient.newHttpClient(), ModelStore.ASSETS);
        try (var provider = new SidecarEmbeddingProvider(List.of(executable), System.getProperty("os.name").startsWith("Windows"), store,
            new SidecarEmbeddingProvider.Engine(256, Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
                Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            var texts = List.of("Find a customer by code", "Read the object attribute", "Calculate the total amount");
            var query = provider.embed(texts, EmbeddingProvider.Role.QUERY);
            var bulk = provider.canary(texts, EmbeddingProvider.Role.QUERY, false);
            var documents = provider.embed(texts, EmbeddingProvider.Role.DOCUMENT);
            var queryDocuments = provider.canary(texts, EmbeddingProvider.Role.DOCUMENT, true);
            var url = getClass().getResource("/data/user2-reference-f32le.txt");
            assertNotNull(url);
            List<String> reference;
            try (var in = url.openStream()) {
                reference = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().toList();
            }
            assertEquals(3, reference.size());
            for (int i = 0; i < 3; i++) {
                assertEquals(256, query.get(i).length);
                assertEquals(1, EmbeddingProvider.validate(query.get(i), 256), 0.00001);
                assertEquals(1, EmbeddingProvider.validate(documents.get(i), 256), 0.00001);
                for (int j = 0; j < 256; j++) {
                    assertEquals(Float.floatToRawIntBits(query.get(i)[j]), Float.floatToRawIntBits(bulk.get(i)[j]));
                    assertEquals(Float.floatToRawIntBits(documents.get(i)[j]), Float.floatToRawIntBits(queryDocuments.get(i)[j]));
                }
                float[] expected = new float[256];
                ByteBuffer.wrap(Base64.getDecoder().decode(reference.get(i))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(expected);
                double dot = 0;
                for (int j = 0; j < 256; j++) { dot += (double)expected[j] * query.get(i)[j]; }
                double cosine = dot / (EmbeddingProvider.validate(expected, 256) * EmbeddingProvider.validate(query.get(i), 256));
                System.out.println("USER2 reference probe " + i + " cosine: " + cosine);
                assertTrue("reference cosine " + cosine, cosine >= 0.99);
            }
        }
    }

    @Test public void launchesAreLoggedWithSlotAndTrigger() throws Exception {
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("launch");
        var logs = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(logs::add), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.canary(List.of("canary"), EmbeddingProvider.Role.DOCUMENT, false);
            warmLease(provider).run();
            for (int i = 0; i < 5; i++) {
                provider.canary(List.of("canary"), EmbeddingProvider.Role.DOCUMENT, false);
                provider.canary(List.of("canary"), EmbeddingProvider.Role.QUERY, true);
                provider.status();
            }
            assertEquals(2, Files.readAllLines(Path.of(marker + ".launches")).size());
            assertEquals(2, logs.stream().filter(s -> s.startsWith("Launching sidecar")).count());
            assertTrue(logs.stream().anyMatch(s -> s.contains("slot=bulk") && s.contains("trigger=canary")));
            assertTrue(logs.stream().anyMatch(s -> s.contains("slot=query") && s.contains("trigger=query")));
        }
    }


    @Test public void prewarmCountsCrashOfResidentQuerySidecar() throws Exception {
        var store = fixture();
        var marker = temp.getRoot().toPath().resolve("prewarm-crash");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            provider.prewarmQuery();
            awaitStartup(provider);
            var lock = queryLock(provider);
            lock.lock(); lock.unlock();
            assertTrue(provider.status(), provider.status().contains("query resident"));
            // Kill and wait on the very Process owned by the resident slot,
            // not a PID observation which can complete before Process.isAlive().
            var queryField = SidecarEmbeddingProvider.class.getDeclaredField("query");
            queryField.setAccessible(true);
            var slot = queryField.get(provider);
            var sidecarField = slot.getClass().getDeclaredField("process");
            sidecarField.setAccessible(true);
            var sidecar = (SidecarProcess) ((AtomicReference<?>) sidecarField.get(slot)).get();
            var processField = SidecarProcess.class.getDeclaredField("process");
            processField.setAccessible(true);
            var child = (Process) processField.get(sidecar);
            child.destroyForcibly();
            assertTrue(child.waitFor(10, TimeUnit.SECONDS));
            assertFalse(sidecar.alive());
            assertTrue("dead resident query generation", provider.queryGeneration() < 0);
            // Guarantee that prewarm installs the new future before awaiting
            // it, rather than deferring dispatch on contention with idle unload.
            lock.lock();
            try { provider.prewarmQuery(); } finally { lock.unlock(); }
            awaitStartup(provider);
            assertEquals(2, Files.readAllLines(Path.of(marker + ".launches")).size());
            assertEquals(1, provider.recentFailureCount());
            assertTrue(provider.status(), provider.status().contains("query resident"));
        }
    }

    @Test public void failedSpeculativeStartupDoesNotCountAndIdleUnloadStillApplies() throws Exception {
        var store = fixture();
        var launches = new AtomicInteger();
        try (var provider = new SidecarEmbeddingProvider(List.of(temp.getRoot().toPath().resolve("absent").toString()), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, 1, Duration.ofMinutes(10)),
            new SidecarEmbeddingProvider.Logs(s -> {
                if (s.startsWith("Launching sidecar")) { launches.incrementAndGet(); }
            }), new SidecarEmbeddingProvider.Clocks(System::currentTimeMillis))) {
            for (int i = 0; i < 3; i++) {
                provider.prewarmQuery();
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (launches.get() < i + 1 && System.nanoTime() < until) { Thread.sleep(10); }
                assertEquals(i + 1, launches.get());
                awaitStartup(provider);
                var lock = queryLock(provider);
                lock.lock(); lock.unlock();
                assertEquals(i + 1, launches.get());
                assertEquals(0, provider.recentFailureCount());
            }
            assertFalse(provider.status(), provider.status().contains("breaker open"));
            assertThrows(IOException.class, () -> provider.beginQuery(Duration.ofSeconds(10)));
            awaitStartup(provider);
            assertEquals(1, provider.recentFailureCount());
        }
        var clock = new AtomicLong();
        var marker = temp.getRoot().toPath().resolve("prewarm-idle");
        try (var provider = new SidecarEmbeddingProvider(fake(store, marker), false, store,
            new SidecarEmbeddingProvider.Engine(2, 1, Math.min(2, Runtime.getRuntime().availableProcessors()), Duration.ofSeconds(20)),
            new SidecarEmbeddingProvider.Logs(s -> {}), new SidecarEmbeddingProvider.Clocks(clock::get))) {
            var lock = queryLock(provider);
            lock.lock();
            try {
                var worker = CompletableFuture.runAsync(provider::prewarmQuery);
                worker.get(3, TimeUnit.SECONDS);
            } finally { lock.unlock(); }
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (provider.status().contains("query not resident") && System.nanoTime() < until) { Thread.sleep(10); }
            awaitStartup(provider);
            provider.beginQuery(Duration.ofSeconds(10)).run();
            assertTrue(provider.status(), provider.status().contains("query resident"));
            clock.set(21000);
            provider.unloadIdle();
            assertTrue(provider.status(), provider.status().contains("query not resident"));
        }
    }

}
