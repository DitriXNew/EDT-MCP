// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import com.google.gson.JsonParser;

final class ModelStore {
    static final String REVISION = "b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4";
    static final String UNPUBLISHED_MODEL_RELEASE_TAG = "semantic-user2-1c-onnx-int8-v1";
    static final String MIRROR = "https://github.com/DitriXNew/EDT-MCP/releases/download/" + UNPUBLISHED_MODEL_RELEASE_TAG;
    static final String MODEL = "model-int8.onnx";
    record Asset(String name, long size, String sha256) {}
    static final List<Asset> ASSETS = List.of(
        new Asset(MODEL, 150616329, "ebe09d5019c837861cf75d609c79483ec62f4dc479e08a7a1c6c72ed1799102d"),
        new Asset("tokenizer.json", 4753520, "80d0433a2cfc55a4561b0e98b6f822decc48c9d457db498837223f9385ef3aff"),
        new Asset("tokenizer_config.json", 594, "6704427deaeea92491c59a391728c046474824d6d91be3dab596163e0d4bc9e6"),
        new Asset("special_tokens_map.json", 112, "303df45a03609e4ead04bc3dc1536d0ab19b5358db685b6f3da123d05ec200e3"),
        new Asset("config.json", 2924, "a84134d42eeed46243e8aef0cd7e19b3f6039a389eb5b57f24ef13b0080b54cd"),
        new Asset("modules.json", 277, "e4068aab8a95663636c4c28044a95eafdb6492387397ec8283d8f8b31078d645"),
        new Asset("1_Pooling/config.json", 90, "8759bdf7c77efc7df7723f64856a593c8943b71ee38baf2a88771fbaf78438f9"));
    final Path directory;
    final boolean supplied;
    private final String mirror;
    private final HttpClient http;
    private final List<Asset> assets;
    static final class ModelUnavailable extends IOException {
        ModelUnavailable(String message) { super(message); }
        ModelUnavailable(String message, Throwable cause) { super(message, cause); }
    }
    private record FileHash(long size, java.nio.file.attribute.FileTime modified, Object key, String hash) {}
    private final Map<Path, FileHash> fingerprints = new HashMap<>();

    String missingReason() {
        if (supplied) { return "Model bundle missing; repair EDT_MCP_SEMANTIC_MODEL_DIR"; }
        if (!supplied && MIRROR.equals(mirror)) { return "Model not published yet; set EDT_MCP_SEMANTIC_MODEL_DIR or EDT_MCP_SEMANTIC_MODEL_MIRROR"; }
        return "Model missing; start indexing to download or set EDT_MCP_SEMANTIC_MODEL_DIR";
    }

    private synchronized String fingerprint(Path file) throws IOException {
        var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        var old = fingerprints.get(file);
        if (old != null && old.size() == attrs.size() && old.modified().equals(attrs.lastModifiedTime())
            && Objects.equals(old.key(), attrs.fileKey())) { return old.hash(); }
        String hash = sha256(file);
        var after = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
        if (attrs.size() != after.size() || !attrs.lastModifiedTime().equals(after.lastModifiedTime())
            || !Objects.equals(attrs.fileKey(), after.fileKey())) { throw new IOException("Model changed while hashing: " + file.getFileName()); }
        fingerprints.put(file, new FileHash(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey(), hash));
        return hash;
    }

    ModelStore(Path directory, boolean supplied, String mirror, HttpClient http, List<Asset> assets) {
        this.directory = directory.toAbsolutePath(); this.supplied = supplied;
        this.mirror = mirror.replaceAll("/+$", ""); this.http = http;
        this.assets = List.copyOf(assets);
    }

    boolean present() {
        return assets.stream().allMatch(a -> Files.isRegularFile(directory.resolve(a.name())));
    }

    Map<String, String> expectedHashes() {
        var hashes = new TreeMap<String, String>();
        assets.forEach(a -> hashes.put(a.name(), a.sha256()));
        return hashes;
    }

    Map<String, String> hashes() throws ModelUnavailable {
        try { return readHashes(); }
        catch (IOException e) { throw unavailable(e); }
        catch (RuntimeException e) { throw new ModelUnavailable("Cannot read model: " + e.getMessage(), e); }
    }

    private Map<String, String> readHashes() throws IOException {
        var hashes = new TreeMap<String, String>();
        for (Asset asset : assets) {
            Path file = directory.resolve(asset.name());
            if (!Files.isRegularFile(file)) { throw new IOException("Model missing: " + asset.name() + "; configure EDT_MCP_SEMANTIC_MODEL_DIR"); }
            hashes.put(asset.name(), fingerprint(file));
        }
        if (!supplied && !hashes.equals(expectedHashes())) { throw new IOException("Model SHA-256 mismatch; repair model folder"); }
        return hashes;
    }

    static String sha256(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) != -1;) { digest.update(buffer, 0, n); }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    void checkBundle() throws ModelUnavailable {
        try { readBundle(); }
        catch (IOException e) { throw unavailable(e); }
        catch (RuntimeException e) { throw new ModelUnavailable("Invalid model bundle", e); }
    }

    private void readBundle() throws IOException {
        if (!present()) { throw new IOException("Model bundle missing; configure EDT_MCP_SEMANTIC_MODEL_DIR or start indexing to download"); }
        try {
            var config = JsonParser.parseString(Files.readString(directory.resolve("tokenizer_config.json"))).getAsJsonObject();
            if (!config.has("pad_token") || config.get("pad_token").isJsonNull()
                || config.get("model_max_length").getAsLong() < 512) {
                throw new IOException("Model tokenizer_config.json requires pad_token and model_max_length >= 512");
            }
            var pool = JsonParser.parseString(Files.readString(directory.resolve("1_Pooling/config.json"))).getAsJsonObject();
            if (!"mean".equals(pool.get("pooling_mode").getAsString()) || !pool.get("include_prompt").getAsBoolean()) {
                throw new IOException("Model requires mean pooling including prompts");
            }
            JsonParser.parseString(Files.readString(directory.resolve("special_tokens_map.json"))).getAsJsonObject();
        } catch (RuntimeException e) { throw new IOException("Invalid model tokenizer or pooling config", e); }
    }

    private static ModelUnavailable unavailable(IOException e) {
        return e instanceof ModelUnavailable m ? m : new ModelUnavailable(e.getMessage(), e);
    }

    void ensure(boolean download, BooleanSupplier cancelled, Consumer<String> progress) throws ModelUnavailable {
        try { ensureFiles(download, cancelled, progress); }
        catch (IOException e) { throw unavailable(e); }
        catch (RuntimeException e) { throw new ModelUnavailable("Model download failed: " + e.getMessage(), e); }
    }

    private void ensureFiles(boolean download, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        if (supplied || !download) {
            if (!present()) { throw new ModelUnavailable(missingReason()); }
            checkBundle(); hashes(); return;
        }
        Files.createDirectories(directory);
        try (var channel = FileChannel.open(directory.resolve(".download.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lock = null;
            while (lock == null) {
                checkCancelled(cancelled);
                try { lock = channel.tryLock(); }
                catch (java.nio.channels.OverlappingFileLockException e) { /* Another workspace is downloading. */ }
                if (lock == null) {
                    progress.accept("downloading: waiting for model lock");
                    try { Thread.sleep(100); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Model download stopped"); }
                }
            }
            try {
                for (Asset asset : assets) {
                    checkCancelled(cancelled);
                    Path file = directory.resolve(asset.name());
                    if (Files.isRegularFile(file) && Files.size(file) == asset.size() && fingerprint(file).equals(asset.sha256())) { continue; }
                    if (MIRROR.equals(mirror)) { throw new ModelUnavailable(missingReason()); }
                    download(asset, file, cancelled, progress);
                }
                checkBundle();
            } finally { lock.release(); }
        }
    }

    private void download(Asset asset, Path file, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        Files.createDirectories(file.getParent());
        Path partial = file.resolveSibling(file.getFileName() + ".part");
        long offset = Files.exists(partial) ? Files.size(partial) : 0;
        if (offset > asset.size()) { Files.delete(partial); offset = 0; }
        long start = System.nanoTime();
        if (offset < asset.size()) {
            var request = HttpRequest.newBuilder(URI.create(mirror + "/" + asset.name().replace('/', '-')))
                .timeout(Duration.ofMinutes(30));
            if (offset > 0) { request.header("Range", "bytes=" + offset + "-"); }
            progress.accept("downloading " + asset.name() + ": " + offset + "/" + asset.size() + " bytes");
            var future = http.sendAsync(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> response;
            try {
                while (true) {
                    checkCancelled(cancelled);
                    try { response = future.get(100, java.util.concurrent.TimeUnit.MILLISECONDS); break; }
                    catch (java.util.concurrent.TimeoutException e) { /* Check cancellation. */ }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); throw new IOException("Model download stopped");
            } catch (java.util.concurrent.ExecutionException e) {
                for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                    if (cause instanceof ProviderFactory.ProxyConfigurationException proxy) { throw new IOException(proxy.getMessage()); }
                }
                throw new IOException("Model download failed; check Eclipse proxy, JVM truststore or EDT_MCP_SEMANTIC_MODEL_MIRROR", e);
            } finally { if (!future.isDone()) { future.cancel(true); } }
            try (var in = response.body()) {
                if (response.statusCode() == 404 && MIRROR.equals(mirror)) {
                    throw new IOException("Model not published yet; set EDT_MCP_SEMANTIC_MODEL_DIR or EDT_MCP_SEMANTIC_MODEL_MIRROR");
                }
                if (response.statusCode() == 200) { offset = 0; }
                else if (response.statusCode() == 206 && !response.headers().firstValue("Content-Range")
                    .orElse("").equals("bytes " + offset + "-" + (asset.size() - 1) + "/" + asset.size()) && offset > 0) {
                    Files.deleteIfExists(partial);
                    progress.accept("Unexpected Content-Range; restarting model download from 0");
                    in.close();
                    download(asset, file, cancelled, progress);
                    return;
                } else if (response.statusCode() != 206 || !response.headers().firstValue("Content-Range")
                    .orElse("").equals("bytes " + offset + "-" + (asset.size() - 1) + "/" + asset.size())) {
                    throw new IOException("Model download HTTP " + response.statusCode() + "; check mirror and range support");
                }
                transfer(in, partial, asset, offset, start, cancelled, progress);
            }
        }
        if (Files.size(partial) != asset.size()) { throw new IOException("Incomplete model download; retry to resume"); }
        if (!sha256(partial).equals(asset.sha256())) {
            Files.delete(partial); throw new IOException("Model SHA-256 mismatch; check mirror");
        }
        try (var channel = FileChannel.open(partial, StandardOpenOption.WRITE)) { channel.force(true); }
        Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        synchronized (this) { fingerprints.remove(file); }
    }

    private static void transfer(InputStream in, Path partial, Asset asset, long offset, long start,
        BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        var executor = Executors.newSingleThreadExecutor(r -> SidecarProcess.daemon(r, "EDT model download"));
        var transfer = executor.submit(() -> {
            long done = offset;
            try (var out = Files.newOutputStream(partial, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                offset == 0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1;) {
                    checkCancelled(cancelled);
                    done += n;
                    if (done > asset.size()) { throw new IOException("Model download exceeds pinned size"); }
                    out.write(buffer, 0, n);
                    long rate = (long)((done - offset) / Math.max(0.001, (System.nanoTime() - start) / 1e9));
                    progress.accept("downloading " + asset.name() + ": " + done + "/" + asset.size() + " bytes; "
                        + rate + " bytes/s; ETA " + ((asset.size() - done) / Math.max(1, rate)) + " s");
                }
            }
            return null;
        });
        try {
            while (true) {
                checkCancelled(cancelled);
                if (System.nanoTime() - start > Duration.ofMinutes(30).toNanos()) {
                    throw new IOException("Model download timed out; retry to resume");
                }
                try { transfer.get(100, TimeUnit.MILLISECONDS); return; }
                catch (TimeoutException e) { /* Check stop and timeout. */ }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IOException("Model download stopped");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) { throw new ModelUnavailable("Model download failed: " + failure.getMessage(), failure); }
            throw new IOException("Model download failed", e);
        } finally {
            if (!transfer.isDone()) {
                transfer.cancel(true);
                in.close();
            }
            executor.shutdownNow();
            try { executor.awaitTermination(2, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) { throw new IOException("Embedding stopped"); }
    }
}
