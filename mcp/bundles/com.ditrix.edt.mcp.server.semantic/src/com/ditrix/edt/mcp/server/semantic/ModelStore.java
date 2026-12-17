// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import com.google.gson.JsonParser;

final class ModelStore {
    static final String REVISION = "b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4";
    static final String MODEL_RELEASE_TAG = "semantic-model-user2-1c-onnx-int8-1.0.0";
    static final String MIRROR = "https://github.com/DitriXNew/EDT-MCP/releases/download/" + MODEL_RELEASE_TAG;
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
    // DirectML cannot run the int8 graph (its fused MatMulIntegerToFloat fails, unfused vectors miss the canary),
    // so a GPU machine uses this fp16 graph for every slot. It shares the tokenizer and configs above.
    static final String GPU_MODEL_RELEASE_TAG = "semantic-model-user2-1c-onnx-fp16-1.0.0";
    static final String GPU_MIRROR = "https://github.com/DitriXNew/EDT-MCP/releases/download/" + GPU_MODEL_RELEASE_TAG;
    static final String GPU_MODEL = "model-fp16.onnx";
    static final Asset GPU_MODEL_ASSET = new Asset(GPU_MODEL, 298735217, "d2490b4031eaecbece9e4d59a0d30c121443aff76f288b4f0e6355e12ceb66e6");
    static final List<Asset> GPU_ASSETS = java.util.stream.Stream.concat(java.util.stream.Stream.of(GPU_MODEL_ASSET),
        ASSETS.stream().filter(a -> !a.name().equals(MODEL))).toList();
    /** The bundle a folder must hold: the GPU one when DirectML runs and, for a self-provided folder, it holds the GPU graph. */
    static List<Asset> bundle(boolean gpu, boolean supplied, Path directory) {
        return gpu && (!supplied || Files.isRegularFile(directory.resolve(GPU_MODEL))) ? GPU_ASSETS : ASSETS;
    }
    final Path directory;
    final boolean supplied;
    private final String mirrorUrl;
    private final HttpClient http;
    private final List<Asset> bundleAssets;
    static final class ModelUnavailable extends IOException {
        private static final long serialVersionUID = 1L;

        ModelUnavailable(String message) { super(message); }
        ModelUnavailable(String message, Throwable cause) { super(message, cause); }
    }
    private record FileHash(long size, java.nio.file.attribute.FileTime modified, Object key, String hash) {}
    private final Map<Path, FileHash> fingerprints = new HashMap<>();

    /** The ONNX graph this bundle runs. */
    String modelFile() {
        return bundleAssets.stream().map(Asset::name).filter(n -> n.endsWith(".onnx")).findFirst().orElse(MODEL);
    }

    String missingReason() {
        if (supplied) { return "Model bundle missing; repair EDT_MCP_SEMANTIC_MODEL_DIR"; }
        return "Model missing; start indexing in EDT and confirm the download, or set EDT_MCP_SEMANTIC_MODEL_DIR";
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
        this.mirrorUrl = mirror.replaceAll("(?<!/)/+$", ""); this.http = http; // NOSONAR one mirror URL setting, bounded length
        this.bundleAssets = List.copyOf(assets);
    }

    boolean present() {
        return bundleAssets.stream().allMatch(a -> Files.isRegularFile(directory.resolve(a.name())));
    }

    /** Pinned files a start would still download; none for a self-provided folder. */
    List<Asset> missing() {
        if (supplied) { return List.of(); }
        return bundleAssets.stream().filter(a -> !intact(a)).toList();
    }

    // The same rule ensureFiles uses to skip a file, so the question names exactly what will be fetched.
    private boolean intact(Asset asset) {
        Path file = directory.resolve(asset.name());
        try {
            return Files.isRegularFile(file) && Files.size(file) == asset.size() && fingerprint(file).equals(asset.sha256());
        } catch (IOException | RuntimeException e) { return false; }
    }

    String source() { return host(mirrorUrl); }

    static String host(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? url : host;
        } catch (IllegalArgumentException e) { return url; }
    }

    Map<String, String> expectedHashes() {
        var hashes = new TreeMap<String, String>();
        bundleAssets.forEach(a -> hashes.put(a.name(), a.sha256()));
        return hashes;
    }

    Map<String, String> hashes() throws ModelUnavailable {
        try { return readHashes(); }
        catch (IOException e) { throw unavailable(e); }
        catch (RuntimeException e) { throw new ModelUnavailable("Cannot read model: " + e.getMessage(), e); }
    }

    private Map<String, String> readHashes() throws IOException {
        var hashes = new TreeMap<String, String>();
        for (Asset asset : bundleAssets) {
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
        if (!present()) { throw new IOException("Model bundle missing; configure EDT_MCP_SEMANTIC_MODEL_DIR or start indexing in EDT and confirm the download"); }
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
        var downloader = new PinnedDownload(mirrorUrl, http, "Model", "EDT_MCP_SEMANTIC_MODEL_DIR or EDT_MCP_SEMANTIC_MODEL_MIRROR");
        downloader.locked(directory, cancelled, progress, () -> {
            for (Asset asset : bundleAssets) {
                checkCancelled(cancelled);
                Path file = directory.resolve(asset.name());
                if (intact(asset)) { continue; }
                downloader.download(asset, file, cancelled, progress);
                synchronized (this) { fingerprints.remove(file); }
            }
            checkBundle();
        });
    }

    static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) { throw new EmbeddingProvider.Stopped("Embedding stopped"); }
    }
}
