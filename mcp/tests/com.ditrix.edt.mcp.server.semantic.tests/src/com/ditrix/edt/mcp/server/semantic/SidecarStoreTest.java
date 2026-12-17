// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class SidecarStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void retiredDirectoryDoesNotTraverseJunction() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        checkRetiredLink(true);
    }

    @Test public void retiredDirectoryDoesNotTraverseSymlink() throws Exception {
        checkRetiredLink(false);
    }

    private void checkRetiredLink(boolean junction) throws Exception {
        Path retired = temp.newFolder().toPath();
        Path target = temp.newFolder().toPath();
        Path keep = Files.writeString(target.resolve("keep.txt"), "keep");
        Path link = retired.resolve("link");
        try {
            if (junction) {
                var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
                assertEquals(new String(process.getInputStream().readAllBytes()), 0, process.waitFor());
            } else {
                try { Files.createSymbolicLink(link, target); }
                catch (IOException | UnsupportedOperationException e) { Assume.assumeNoException(e); }
            }
            var delete = SidecarStore.class.getDeclaredMethod("deleteTree", Path.class);
            delete.setAccessible(true);
            delete.invoke(null, retired);
            assertTrue("Retired link must not delete target contents", Files.exists(keep));
            assertEquals("keep", Files.readString(keep));
            assertFalse(Files.exists(retired));
        } finally { Files.deleteIfExists(link); }
    }

    private byte[] zip(String name) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write("sidecar".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            if (name.equals("rcore-sidecar.exe")) {
                zip.putNextEntry(new ZipEntry("DirectML.dll"));
                zip.write("runtime".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test public void aVerifiedCachedArchiveInstallsWithoutDownloadPermission() throws Exception {
        Path dest = Files.createDirectory(temp.newFolder().toPath().resolve("0.1.0")).resolve("win32-x86_64");
        var content = zip("rcore-sidecar.exe");
        Path fixture = temp.newFile().toPath();
        Files.write(fixture, content);
        var asset = new ModelStore.Asset("sidecar.zip", content.length, ModelStore.sha256(fixture));
        // The mirror is unreachable: anything that tried to fetch would fail.
        var store = new SidecarStore(dest, false, true, "test", asset, "http://127.0.0.1:1", HttpClient.newHttpClient());
        assertTrue(assertThrows(IOException.class, () -> store.ensure(false, () -> false, s -> {}))
            .getMessage().contains("confirm the download"));
        Files.createDirectories(store.archives());
        Files.write(store.archives().resolve("sidecar.zip"), content);
        assertNull("Nothing to announce for a verified cache", store.pendingDownload());
        assertThrows("A search or refresh only checks; it never installs", IOException.class,
            () -> store.ensure(false, () -> false, s -> {}));
        assertFalse(store.present());
        store.ensure(false, true, () -> false, s -> {});
        assertTrue("Model preparation installs the cached archive without the network", store.present());
        assertFalse("A local install is no failed download", store.missingReason().contains("download failed"));
        assertEquals("sidecar", Files.readString(store.executable()));
    }

    private void download(String name, boolean mismatch, boolean resume) throws Exception {
        Path root = temp.newFolder().toPath();
        Path dest = Files.createDirectory(root.resolve("0.1.0")).resolve("win32-x86_64");
        Path stale = Files.createDirectory(dest.getParent().resolve(".sidecar-stale"));
        Path invalid = Files.createDirectory(dest.resolveSibling("win32-x86_64.invalid-stale"));
        Path rootStale = Files.createDirectory(root.resolve(".invalid-stale"));
        Path retained = Files.createDirectory(dest.getParent().resolve("linux-x86_64"));
        Path old = Files.createDirectory(root.resolve("0.0.9"));
        Files.writeString(old.resolve("old"), "old");
        Path newer = Files.createDirectory(root.resolve("0.10.0"));
        Path locked = Files.createDirectory(root.resolve("0.0.8"));
        var content = zip(name);
        Path fixture = temp.newFile().toPath();
        Files.write(fixture, content);
        var sha = mismatch ? "0".repeat(64) : ModelStore.sha256(fixture);
        var asset = new ModelStore.Asset("sidecar.zip", content.length, sha);
        var requestedRange = new AtomicReference<String>();
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sidecar.zip", exchange -> {
            try {
                requests.incrementAndGet();
                String range = exchange.getRequestHeaders().getFirst("Range");
                requestedRange.set(range);
                int offset = range == null ? 0 : Integer.parseInt(range.substring(6, range.length()-1));
                if (range != null) { exchange.getResponseHeaders().set("Content-Range",
                    "bytes " + offset + "-" + (content.length-1) + "/" + content.length); }
                exchange.sendResponseHeaders(range == null ? 200 : 206, content.length-offset);
                exchange.getResponseBody().write(content, offset, content.length-offset);
            } finally { exchange.close(); }
        });
        server.start();
        try (var channel = java.nio.channels.FileChannel.open(root.resolve("0.0.8.in-use"),
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
             var lock = channel.lock(0, Long.MAX_VALUE, true)) {
            var store = new SidecarStore(dest, false, true, "test", asset,
                "http://127.0.0.1:" + server.getAddress().getPort(), HttpClient.newHttpClient());
            assertFalse(store.present());
            assertThrows(IOException.class, () -> store.ensure(false, () -> false, s -> {}));
            assertEquals(0, requests.get());
            if (resume) {
                Files.createDirectories(store.archives());
                Files.write(store.archives().resolve("sidecar.zip.part"), Arrays.copyOf(content, 5));
            }
            if (mismatch || !name.equals("rcore-sidecar.exe")) {
                var error = assertThrows(IOException.class, () -> store.ensure(true, () -> false, s -> {}));
                assertTrue(error.getMessage(), error.getMessage().contains(mismatch ? "SHA-256 mismatch" : "Unsafe archive entry"));
                assertFalse(store.present());
                assertFalse(Files.exists(dest));
                assertFalse(Files.exists(dest.getParent().resolve("outside")));
            } else {
                var progress = new ArrayList<String>();
                store.ensure(true, () -> false, progress::add);
                assertTrue(store.present());
                if (resume) {
                    assertFalse(Files.exists(stale));
                    assertFalse(Files.exists(invalid));
                    assertFalse(Files.exists(old));
                    assertTrue("Locked older installation retained", Files.exists(locked));
                    assertTrue("Newer installation retained", Files.exists(newer));
                    assertFalse(Files.exists(rootStale));
                    assertTrue(Files.isDirectory(retained));
                }
                assertEquals("sidecar", Files.readString(store.executable()));
                assertTrue(progress.stream().anyMatch(s -> s.contains("extracting verified sidecar")));
                store.ensure(true, () -> false, s -> {});
                assertEquals(1, requests.get());
                Files.delete(store.archives().resolve("sidecar.zip"));
                Files.delete(store.archives());
                var reopened = new SidecarStore(dest, false, true, "test", asset,
                    "http://127.0.0.1:" + server.getAddress().getPort(), HttpClient.newHttpClient());
                assertTrue("Receipt must suffice without archive", reopened.present());
                reopened.ensure(true, () -> false, s -> {});
                assertEquals(1, requests.get());
                Path runtime = dest.resolve("DirectML.dll");
                assertEquals("runtime", Files.readString(runtime));
                Files.writeString(runtime, "changed!");
                assertFalse(reopened.present());
                assertFalse(store.present());
                Files.writeString(runtime, "runtime");
                assertTrue(reopened.present());
                Path receipt = dest.resolve(".verified");
                String good = Files.readString(receipt);
                Files.writeString(receipt, good.lines().filter(line -> !line.endsWith("DirectML.dll"))
                    .collect(java.util.stream.Collectors.joining("\n", "", "\n")));
                assertFalse("Receipt cannot omit an installed file", reopened.present());
                Files.writeString(receipt, good);
                assertTrue(reopened.present());
                Files.writeString(store.executable(), "changed");
                assertFalse(reopened.present());
            }
            if (resume) { assertEquals("bytes=5-", requestedRange.get()); }
        } finally { server.stop(0); }
    }

    @Test public void versionLeaseReferenceCountsLocalUsers() throws Exception {
        Path root = temp.newFolder().toPath();
        Path version = Files.createDirectory(root.resolve("0.0.8"));
        var store = new SidecarStore(version.resolve("win32-x86_64"), false, true, "test", null,
            "", HttpClient.newHttpClient());
        Path lockPath = root.resolve("0.0.8.in-use");
        Runnable first = store.acquireUse();
        Runnable second = store.acquireUse();
        try {
            first.run();
            try (var channel = java.nio.channels.FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                assertThrows(java.nio.channels.OverlappingFileLockException.class, channel::tryLock);
            }
        } finally { first.run(); second.run(); }
        try (var channel = java.nio.channels.FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
             var exclusive = channel.tryLock()) {
            assertNotNull(exclusive);
        }
    }

    @Test public void downloadsAndExtracts() throws Exception { download("rcore-sidecar.exe", false, false); }
    @Test public void resumes() throws Exception { download("rcore-sidecar.exe", false, true); }
    @Test public void mismatchFailsClosed() throws Exception { download("rcore-sidecar.exe", true, false); }
    @Test public void traversalRejected() throws Exception { download("../outside", false, false); }

    @Test public void publishMoveRetriesTransientFilesystemFailures() throws Exception {
        var calls = new AtomicInteger();
        SidecarStore.retryMove(() -> {
            if (calls.incrementAndGet() < 3) { throw new AccessDeniedException("AV scan"); }
        });
        assertEquals(3, calls.get());
        calls.set(0);
        assertThrows(FileSystemException.class, () -> SidecarStore.retryMove(() -> {
            calls.incrementAndGet();
            throw new FileSystemException("busy");
        }));
        assertEquals(5, calls.get());
        calls.set(0);
        assertThrows(IOException.class, () -> SidecarStore.retryMove(() -> {
            calls.incrementAndGet();
            throw new IOException("non-filesystem error");
        }));
        assertEquals(1, calls.get());
    }

    @Test public void zipSymlinkModeRejected() throws Exception {
        byte[] bytes = zip("rcore-sidecar.exe");
        // Mark the central directory entry as a Unix symlink.
        for (int i = 0; i < bytes.length - 46; i++) {
            if (bytes[i] == 0x50 && bytes[i+1] == 0x4b && bytes[i+2] == 1 && bytes[i+3] == 2) {
                bytes[i+5] = 3;
                bytes[i+40] = (byte)0xff; bytes[i+41] = (byte)0xa1;
                break;
            }
        }
        Path archive = temp.newFile().toPath();
        Files.write(archive, bytes);
        Path output = temp.newFolder().toPath();
        assertThrows(IOException.class, () -> SidecarStore.extract(archive, output, true, () -> false));
        assertFalse(Files.exists(output.resolve("rcore-sidecar.exe")));
    }

    private Path tar(String name, byte type) throws IOException {
        byte[] header = new byte[512];
        putAscii(header, 0, name);
        putAscii(header, 124, "00000000003");
        header[156] = type;
        Arrays.fill(header, 148, 156, (byte)32);
        int sum = 0;
        for (byte b : header) { sum += Byte.toUnsignedInt(b); }
        putAscii(header, 148, String.format(Locale.ROOT, "%06o", sum));
        header[154] = 0;
        Path archive = temp.newFile().toPath();
        try (var out = new GZIPOutputStream(Files.newOutputStream(archive))) {
            out.write(header);
            out.write(new byte[]{1, 2, 3});
            out.write(new byte[509 + 1024]);
        }
        return archive;
    }
    private static void putAscii(byte[] bytes, int offset, String text) {
        byte[] value = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(value, 0, bytes, offset, value.length);
    }
    @Test public void linuxTarRegularFilesOnly() throws Exception {
        Path root = temp.newFolder().toPath();
        SidecarStore.extract(tar("rcore-sidecar", (byte)'0'), root, false, () -> false);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(root.resolve("rcore-sidecar")));
        assertThrows(IOException.class, () -> SidecarStore.extract(tar("link", (byte)'2'), root, false, () -> false));
        assertThrows(IOException.class, () -> SidecarStore.extract(tar("../outside", (byte)'0'), root, false, () -> false));
        assertFalse(Files.exists(root.resolve("link")));
    }

    @Test public void aStartAnnouncesOnlyTheDownloadsItWouldReallyMake() throws Exception {
        var archive = new ModelStore.Asset("rcore-sidecar-windows-x86_64.zip", 18028871, "a".repeat(64));
        var published = new SidecarStore(temp.newFolder().toPath(), false, true, "test", archive,
            "https://mirror.example/releases/download/test", HttpClient.newHttpClient());
        assertSame(archive, published.pendingDownload());
        assertEquals("mirror.example", published.source());
        // A verified cached archive is extracted, not downloaded: nothing to announce.
        Files.createDirectories(published.archives());
        Path cached = published.archives().resolve("cached.zip");
        Files.writeString(cached, "zip");
        var cachedAsset = new ModelStore.Asset("cached.zip", Files.size(cached), ModelStore.sha256(cached));
        var withCache = new SidecarStore(published.directory(), false, true, "test", cachedAsset,
            "https://mirror.example", HttpClient.newHttpClient());
        assertNull(withCache.pendingDownload());
        Files.writeString(cached, "bad");
        assertSame("A cached archive with other bytes is downloaded again", cachedAsset, withCache.pendingDownload());
        var unpublished = new SidecarStore(temp.newFolder().toPath(), false, true, SidecarStore.UNPUBLISHED_SIDECAR_RELEASE_TAG,
            archive, "https://mirror.example", HttpClient.newHttpClient());
        assertNull("Nothing to download while the release is unpublished", unpublished.pendingDownload());
        var supplied = new SidecarStore(temp.newFolder().toPath(), true, true, "test", archive,
            "https://mirror.example", HttpClient.newHttpClient());
        assertNull("A self-provided folder is never downloaded", supplied.pendingDownload());

        Path models = temp.newFolder().toPath();
        var store = new ModelStore(models, false, "https://github.com/DitriXNew/EDT-MCP/releases/download/x",
            HttpClient.newHttpClient(), ModelStore.ASSETS);
        assertEquals(ModelStore.ASSETS, store.missing());
        assertEquals("github.com", store.source());
        // A present file with the wrong bytes is downloaded again, so the question announces it.
        Files.writeString(models.resolve("config.json"), "{}");
        assertEquals(ModelStore.ASSETS, store.missing());
        Path good = models.resolve("good.json");
        Files.writeString(good, "{}");
        var pinned = List.of(new ModelStore.Asset("good.json", Files.size(good), ModelStore.sha256(good)),
            new ModelStore.Asset("absent.json", 2, "b".repeat(64)));
        assertEquals(List.of(pinned.get(1)), new ModelStore(models, false, "https://github.com", HttpClient.newHttpClient(), pinned).missing());
        assertEquals(List.of(), new ModelStore(models, true, "https://github.com", HttpClient.newHttpClient(), ModelStore.ASSETS).missing());
    }

    @Test public void gpuBundleSharesEverythingButTheGraph() throws Exception {
        int n = ModelStore.ASSETS.size();
        assertEquals(n, ModelStore.GPU_ASSETS.size());
        assertEquals(ModelStore.GPU_MODEL_ASSET, ModelStore.GPU_ASSETS.get(0));
        assertEquals(ModelStore.ASSETS.subList(1, n), ModelStore.GPU_ASSETS.subList(1, n));
        assertTrue(ModelStore.GPU_MIRROR.endsWith("/" + ModelStore.GPU_MODEL_RELEASE_TAG));
        assertNotEquals(ModelStore.MIRROR, ModelStore.GPU_MIRROR);
        Path models = temp.newFolder().toPath();
        assertEquals(ModelStore.MODEL, new ModelStore(models, false, "x", HttpClient.newHttpClient(), ModelStore.ASSETS).modelFile());
        assertEquals(ModelStore.GPU_MODEL, new ModelStore(models, false, "x", HttpClient.newHttpClient(), ModelStore.GPU_ASSETS).modelFile());
        // Over an installed CPU bundle, the GPU bundle downloads only its graph.
        var cpu = new ArrayList<ModelStore.Asset>();
        for (String name : List.of("model-int8.onnx", "tokenizer.json")) {
            Path file = models.resolve(name);
            Files.writeString(file, name);
            cpu.add(new ModelStore.Asset(name, Files.size(file), ModelStore.sha256(file)));
        }
        var graph = new ModelStore.Asset(ModelStore.GPU_MODEL, 9, "c".repeat(64));
        var gpu = List.of(graph, cpu.get(1));
        assertEquals(List.of(), new ModelStore(models, false, "x", HttpClient.newHttpClient(), cpu).missing());
        assertEquals(List.of(graph), new ModelStore(models, false, "x", HttpClient.newHttpClient(), gpu).missing());
    }

    @Test public void gpuModelFollowsTheDeviceTheSidecarWouldUse() {
        var big = new GpuProbe.Adapter("RTX", 32L << 30, false, true);
        var small = new GpuProbe.Adapter("Intel UHD", 128L << 20, false, true);
        assertTrue(ProviderFactory.gpuModel("dml", true, List::of));
        assertTrue(ProviderFactory.gpuModel("auto", true, () -> List.of(small, big)));
        assertFalse(ProviderFactory.gpuModel("auto", true, () -> List.of(small)));
        assertFalse(ProviderFactory.gpuModel("auto", true, List::of));
        assertFalse(ProviderFactory.gpuModel("auto", false, () -> List.of(big)));
        assertFalse(ProviderFactory.gpuModel("cpu", true, () -> List.of(big)));
        assertEquals(Optional.of(big), GpuProbe.autoAdapter(List.of(small, big)));
        assertEquals(Optional.empty(), GpuProbe.autoAdapter(List.of(small)));
    }

    @Test public void unpublishedOrSuppliedPrecedence() throws Exception {
        var absent = new SidecarStore(temp.newFolder().toPath(), false, true, SidecarStore.UNPUBLISHED_SIDECAR_RELEASE_TAG,
            null, "http://127.0.0.1:1", HttpClient.newHttpClient());
        assertFalse(absent.present());
        assertTrue(assertThrows(IOException.class, () -> absent.ensure(true, () -> false, s -> {}))
            .getMessage().contains("not yet published"));
        Path supplied = temp.newFolder().toPath();
        Files.writeString(supplied.resolve("rcore-sidecar.exe"), "supplied");
        var settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_SIDECAR_DIR", supplied.toString()));
        var store = SidecarStore.create(settings, "win32", "x86_64", HttpClient.newHttpClient());
        assertTrue(store.present());
        assertEquals(supplied.resolve("rcore-sidecar.exe"), store.executable());
        var inherited = Map.of("EDT_MCP_SEMANTIC_SIDECAR_DIR", temp.newFolder().toString());
        var property = temp.newFolder().toPath();
        settings = SemanticSettings.from(inherited, key -> key.endsWith(".sidecarDir") ? property.toString() : null,
            Map.of("sidecarDir", supplied.toString()), 8);
        assertEquals(supplied.resolve("rcore-sidecar.exe"), SidecarStore.create(settings, "win32", "x86_64", HttpClient.newHttpClient()).executable());
        settings = SemanticSettings.from(inherited, key -> key.endsWith(".sidecarDir") ? property.toString() : null, Map.of(), 8);
        assertEquals(property.resolve("rcore-sidecar.exe"), SidecarStore.create(settings, "win32", "x86_64", HttpClient.newHttpClient()).executable());
        assertFalse(SidecarStore.supported("macosx", "x86_64"));
    }

    @Test public void sidecarMirrorPrecedenceAndValidation() {
        String key = "EDT_MCP_SEMANTIC_SIDECAR_MIRROR";
        String property = "edt.mcp.semantic.sidecarMirror";
        var env = Map.of(key, "http://127.0.0.1:1234/sidecar/");
        var settings = SemanticSettings.from(env, k -> null, Map.of(), 8);
        assertEquals(env.get(key), settings.environment().get(key));
        assertEquals("environment variable " + key, settings.sources().get(key));
        String override = "https://localhost/sidecar";
        settings = SemanticSettings.from(env, Map.of(property, override)::get, Map.of(), 8);
        assertEquals(override, settings.environment().get(key));
        assertEquals("system property " + property, settings.sources().get(key));
        assertFalse(SemanticPreferences.KEYS.contains("SIDECAR_MIRROR"));
        for (String invalid : List.of("bad-mirror-value", "file:///sidecar", "https://user:secret@localhost/sidecar",
            "https://localhost/sidecar?secret=1", "https://localhost/sidecar#secret")) {
            settings = SemanticSettings.from(env, Map.of(property, invalid)::get, Map.of(), 8);
            assertFalse(settings.environment().containsKey(key));
            assertEquals(1, settings.problems().size());
            String problem = settings.problems().get(0);
            assertTrue(problem, problem.contains(key));
            assertTrue(problem, problem.contains("<redacted>"));
            assertFalse(problem, problem.contains(invalid));
            assertFalse(problem, problem.contains("secret"));
        }
    }

    @Test public void devicePrecedenceAndValidation() throws Exception {
        var env = Map.of("EDT_MCP_SEMANTIC_DEVICE", "cpu", "EDT_MCP_SEMANTIC_GPU_BATCH", "8");
        var settings = SemanticSettings.from(env, key -> key.endsWith(".device") ? "gpu" : null, Map.of("device", "auto"), 8);
        assertEquals("auto", settings.device());
        assertEquals(8, settings.gpuBatch());
        assertEquals("gpu", SemanticSettings.from(env, key -> key.endsWith(".device") ? "gpu" : null, Map.of(), 8).device());
        assertEquals("cpu", SemanticSettings.from(env, key -> null, Map.of(), 8).device());
        settings = SemanticSettings.from(Map.of("EDT_MCP_SEMANTIC_DEVICE", "bad", "EDT_MCP_SEMANTIC_GPU_BATCH", "33"), key -> null, Map.of(), 8);
        assertEquals("auto", settings.device());
        assertEquals(16, settings.gpuBatch());
        assertEquals(2, settings.problems().size());
        assertThrows(IOException.class, () -> ProviderFactory.sidecarDevice("gpu", false));
        assertEquals("dml", ProviderFactory.sidecarDevice("gpu", true));
        assertEquals("auto", ProviderFactory.sidecarDevice("auto", false));
    }

    @Test public void configureDeviceValidation() throws Exception {
        var info = new JsonObject();
        info.addProperty("device", "cpu"); info.addProperty("sessions", 4);
        info.addProperty("intra_threads", 2); info.addProperty("inference_batch_size", 1); info.addProperty("query_batch_size", 1);
        assertEquals("CPU, 2 threads", SidecarEmbeddingProvider.validateDevice(info, "cpu", 4, 2, 1));
        assertThrows(IOException.class, () -> SidecarEmbeddingProvider.validateDevice(info, "auto", 4, 2, 16));
        info.addProperty("fallback_reason", "No hardware");
        assertTrue(SidecarEmbeddingProvider.validateDevice(info, "auto", 4, 2, 16).contains("No hardware"));
        String lowMemory = "Intel(R) UHD Graphics has 128 MB dedicated video memory; auto requires 2 GB; set device=gpu to use it";
        info.addProperty("fallback_reason", lowMemory);
        assertEquals("CPU, 2 threads; fallback: " + lowMemory,
            SidecarEmbeddingProvider.validateDevice(info, "auto", 4, 2, 16));
        assertThrows(IOException.class, () -> SidecarEmbeddingProvider.validateDevice(info, "dml", 4, 2, 16));
        info.remove("fallback_reason"); info.addProperty("device", "dml");
        info.addProperty("sessions", 1); info.addProperty("inference_batch_size", 16);
        info.addProperty("adapter_name", "NVIDIA"); info.addProperty("dedicated_vram", 12L * 1073741824);
        info.addProperty("sessions_reason", "DirectML uses one session");
        assertTrue(SidecarEmbeddingProvider.validateDevice(info, "auto", 4, 2, 16).contains("GPU (DirectML): NVIDIA, 12.0 GB"));
        assertThrows(IOException.class, () -> SidecarEmbeddingProvider.validateDevice(info, "cpu", 4, 2, 1));
    }
    @Test public void stalledDownloadReplacesRateAndEtaAndResumes() throws Exception {
        byte[] bytes = new byte[8192];
        new Random(1129).nextBytes(bytes);
        Path reference = Files.write(temp.newFile().toPath(), bytes);
        var asset = new ModelStore.Asset("asset.bin", bytes.length, ModelStore.sha256(reference));
        var release = new java.util.concurrent.CountDownLatch(1);
        var progress = new java.util.concurrent.LinkedBlockingQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes, 0, 4096);
                exchange.getResponseBody().flush();
                if (release.await(25, java.util.concurrent.TimeUnit.SECONDS)) {
                    exchange.getResponseBody().write(bytes, 4096, 4096);
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        Path destination = temp.newFolder().toPath().resolve("asset.bin");
        var downloader = new PinnedDownload("http://127.0.0.1:" + server.getAddress().getPort(),
            HttpClient.newHttpClient(), "Sidecar", "mirror");
        var transfer = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try { downloader.download(asset, destination, () -> false, progress::add); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
        try {
            String initial = progress.poll(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("downloading asset.bin: 0/8192 bytes", initial);
            String advancing = progress.poll(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(advancing);
            assertTrue(advancing, advancing.startsWith("downloading asset.bin: 4096/8192 bytes;"));
            assertTrue(advancing, advancing.contains("ETA "));
            String stalled = progress.poll(8, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull("No stalled progress after receiving half the asset", stalled);
            assertTrue(stalled, stalled.matches("downloading asset.bin: 4096/8192 bytes; stalled [5-9] s"));
            String stillStalled = progress.poll(8, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull("No recurring stall progress", stillStalled);
            assertTrue(stillStalled, stillStalled.matches("downloading asset.bin: 4096/8192 bytes; stalled 1[0-9] s"));
            release.countDown();
            String resumed = progress.poll(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(resumed);
            assertTrue(resumed, resumed.startsWith("downloading asset.bin: 8192/8192 bytes;") && resumed.contains("ETA 0 s"));
            transfer.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertArrayEquals(bytes, Files.readAllBytes(destination));
        } finally {
            release.countDown();
            server.stop(0);
            try { transfer.get(10, java.util.concurrent.TimeUnit.SECONDS); }
            catch (java.util.concurrent.ExecutionException ignored) { /* Preserve assertion failure. */ }
        }
    }

    @Test public void cleanupBelowLinkedAncestorButNotThroughLinkedRoot() throws Exception {
        Path target = temp.newFolder().toPath();
        Path link = temp.getRoot().toPath().resolve("linked-ancestor");
        if (java.io.File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true).start();
            Assume.assumeTrue(process.waitFor() == 0);
        } else {
            try { Files.createSymbolicLink(link, target); }
            catch (IOException | UnsupportedOperationException e) { Assume.assumeNoException(e); }
        }
        try {
            Path retired = Files.createDirectory(target.resolve("retired"));
            Files.writeString(retired.resolve("old"), "old");
            Path keep = Files.writeString(target.resolve("keep"), "keep");
            SidecarStore.deleteTree(link.resolve("retired"));
            assertFalse(Files.exists(retired));
            SidecarStore.deleteTree(link);
            assertEquals("keep", Files.readString(keep));
        } finally { Files.deleteIfExists(link); }
    }
}
