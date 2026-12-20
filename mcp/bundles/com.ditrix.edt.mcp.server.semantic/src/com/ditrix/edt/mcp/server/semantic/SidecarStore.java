// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.*;
import java.util.function.*;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;

final class SidecarStore {
    private static final String INVALID = ".invalid-";
    private static final String UNSAFE_ARCHIVE_ENTRY = "Unsafe archive entry: ";

    static final String UNPUBLISHED_SIDECAR_RELEASE_TAG = "UNPUBLISHED";
    static final String SIDECAR_RELEASE_TAG = "semantic-sidecar-rcore-0.1.1";
    static final String VERSION = "0.1.1";
    // BUILD-INFO commit of the pinned artifacts (distinct from the later pins commit).
    static final String SIDECAR_BUILD_COMMIT = "a0127e9d65fe80d0bf7319b6cfc54d68ccbb9498";
    static final List<ModelStore.Asset> ASSETS = List.of(
        new ModelStore.Asset("rcore-sidecar-windows-x86_64.zip", 18029868, "ad1b15570ad29a7b2b77d98e9daebbd8274cc122e5e4b8f1199486fe8b3bad84"),
        new ModelStore.Asset("rcore-sidecar-linux-x86_64.tar.gz", 17705590, "b5222e8716441cfcb5b5b1b77f035e80dc9c338b1c892a350b22beaa33435d69"));
    private final Path directory;
    private final boolean supplied, windows;
    private final String tag, mirror;
    private final ModelStore.Asset asset;
    private final PinnedDownload downloader;
    private volatile String failure;
    private record VerifiedFile(java.nio.file.attribute.BasicFileAttributes attrs, String sha) {}
    private final Map<Path, VerifiedFile> verified = new HashMap<>();

    private synchronized String fingerprint(Path file) throws IOException {
        var before = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()) { throw new IOException("Not a regular sidecar file: " + file); }
        var cached = verified.get(file);
        if (cached != null && same(before, cached.attrs())) { return cached.sha(); }
        String sha = ModelStore.sha256(file);
        var after = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!same(before, after)) { throw new IOException("Sidecar file changed while hashing: " + file); }
        verified.put(file, new VerifiedFile(after, sha));
        return sha;
    }
    private static boolean same(java.nio.file.attribute.BasicFileAttributes a, java.nio.file.attribute.BasicFileAttributes b) {
        return a.size() == b.size() && a.lastModifiedTime().equals(b.lastModifiedTime()) && Objects.equals(a.fileKey(), b.fileKey());
    }
    // Derive the receipt only from the size/SHA-pinned archive, never from
    // unverified extracted bytes. The receipt is local integrity metadata,
    // not independent authentication against a writer who can change both it and the install.
    private String verifiedArchiveHash;
    private Map<String, String> expectedFiles = Map.of();
    private synchronized Map<String, String> archiveHashes() throws IOException {
        Path archive = archives().resolve(asset.name());
        if (Files.size(archive) != asset.size() || !fingerprint(archive).equals(asset.sha256())) {
            throw new IOException("Sidecar archive SHA-256/size mismatch");
        }
        if (asset.sha256().equals(verifiedArchiveHash)) { return expectedFiles; }
        var hashes = new TreeMap<String, String>();
        walkArchive(archive, windows, (name, isDirectory, input, size) -> {
            entry(this.directory, name);
            if (!isDirectory && hashes.putIfAbsent(name, digest(input, size)) != null) {
                throw new IOException("Duplicate sidecar archive entry: " + name);
            }
        });
        if (!hashes.containsKey(executable().getFileName().toString())) {
            throw new IOException("No sidecar executable in pinned archive");
        }
        verifiedArchiveHash = asset.sha256(); expectedFiles = Map.copyOf(hashes);
        return expectedFiles;
    }
    private void checkFiles(Path root, Map<String, String> hashes) throws IOException {
        var remaining = new HashSet<>(hashes.keySet());
        try (var paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) { continue; }
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Not a regular sidecar file: " + path);
                }
                if (!path.equals(root.resolve(RECEIPT))) {
                    String name = root.relativize(path).toString().replace(File.separatorChar, '/');
                    if (!remaining.remove(name) || !fingerprint(path).equals(hashes.get(name))) {
                        throw new IOException("Extracted sidecar differs from pinned archive: " + name);
                    }
                }
            }
        }
        if (!remaining.isEmpty()) { throw new IOException("Missing sidecar files: " + remaining); }
    }
    private static String digest(InputStream input, long size) throws IOException {
        if (size < 0 || size > 1024L * 1024 * 1024) { throw new IOException("Invalid executable size"); }
        try {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            while (size > 0) {
                int n = input.read(buf, 0, (int)Math.min(size, buf.length));
                if (n < 0) { throw new EOFException("Truncated executable in archive"); }
                sha.update(buf, 0, n); size -= n;
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static final String RECEIPT = ".verified";

    private String receipt(Map<String, String> hashes) {
        var result = new StringBuilder(asset.sha256()).append('\n');
        new TreeMap<>(hashes).forEach((name, sha) -> result.append(sha).append("  ").append(name).append('\n'));
        return result.toString();
    }

    private Map<String, String> receiptHashes() throws IOException {
        var file = directory.resolve(RECEIPT);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { throw new IOException("Missing sidecar receipt"); }
        var lines = Files.readAllLines(file);
        if (lines.size() < 2 || !asset.sha256().equals(lines.get(0))) { throw new IOException("Invalid sidecar receipt"); }
        var hashes = new TreeMap<String, String>();
        var paths = new HashSet<Path>();
        for (String line : lines.subList(1, lines.size())) {
            if (!line.matches("[0-9a-f]{64} {2}.+")) { throw new IOException("Invalid sidecar receipt entry"); }
            String name = line.substring(66);
            if (name.endsWith("/") || !paths.add(entry(directory, name))
                || hashes.putIfAbsent(name, line.substring(0, 64)) != null) {
                throw new IOException("Duplicate or invalid sidecar receipt file: " + name);
            }
        }
        if (!hashes.containsKey(executable().getFileName().toString())) { throw new IOException("Missing executable hash"); }
        return hashes;
    }

    static boolean supported(String os, String arch) {
        return Set.of("win32", "linux").contains(os) && "x86_64".equals(arch);
    }

    static SidecarStore create(SemanticSettings settings, String os, String arch, HttpClient http) throws IOException {
        if (!supported(os, arch)) { throw new IOException("Built-in engine not available on " + os + "/" + arch); }
        boolean windows = "win32".equals(os);
        String name = windows ? "rcore-sidecar-windows-x86_64.zip" : "rcore-sidecar-linux-x86_64.tar.gz";
        String path = settings.environment().get("EDT_MCP_SEMANTIC_SIDECAR_DIR");
        var asset = ASSETS.stream().filter(a -> name.equals(a.name())).findFirst().orElse(null);
        return new SidecarStore(path == null ? Path.of(System.getProperty("user.home"), ".edt-mcp", "sidecar",
            VERSION, os + "-x86_64") : Path.of(path), path != null, windows, SIDECAR_RELEASE_TAG,
            asset, settings.environment().getOrDefault("EDT_MCP_SEMANTIC_SIDECAR_MIRROR",
                "https://github.com/DitriXNew/EDT-MCP/releases/download/" + SIDECAR_RELEASE_TAG), http);
    }

    SidecarStore(Path directory, boolean supplied, boolean windows, String tag, ModelStore.Asset asset, String mirror, HttpClient http) {
        this.directory = directory.toAbsolutePath(); this.supplied = supplied; this.windows = windows;
        this.tag = tag; this.asset = asset; this.mirror = mirror;
        downloader = new PinnedDownload(mirror, http, "Sidecar", "EDT_MCP_SEMANTIC_SIDECAR_DIR or EDT_MCP_SEMANTIC_SIDECAR_MIRROR");
    }

    // Keep lock files beside (not inside) version directories. Their inode
    // must survive retirement; Windows need not rename an open lock file.
    // A single version-wide lease protects both OS installations.
    private static final Map<Path, UseLock> IN_USE = new HashMap<>();

    private static Path useLock(Path version) throws IOException {
        return version.getParent().toRealPath().resolve(version.getFileName() + ".in-use");
    }

    private static FileChannel openUseLock(Path path) throws IOException {
        return FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private static final class UseLock {
        final FileChannel channel;
        final FileLock lock;
        int references = 1;
        UseLock(FileChannel channel, FileLock lock) { this.channel = channel; this.lock = lock; }
    }

    // JVM file locks cannot overlap even in shared mode. Ref-count one
    // shared OS lock across the bulk/query slots and all local providers.
    Runnable acquireUse() throws IOException {
        if (supplied) { return () -> {}; }
        Path path = useLock(directory.getParent());
        synchronized (IN_USE) {
            UseLock current = IN_USE.get(path);
            if (current != null) { current.references++; }
            else { lockShared(path); }
        }
        var released = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (!released.compareAndSet(false, true)) { return; }
            releaseUse(path);
        };
    }

    // Called holding IN_USE: takes the shared OS lock of a version not yet in use and registers it.
    private static void lockShared(Path path) throws IOException {
        var channel = openUseLock(path);
        try {
            var lock = channel.tryLock(0, Long.MAX_VALUE, true);
            if (lock == null) { throw new IOException("Sidecar version is being retired; retry indexing"); }
            IN_USE.put(path, new UseLock(channel, lock));
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw new IOException("Cannot acquire sidecar version lease: " + path, e);
        }
    }

    // Drops one reference to a version's lease; the last one releases the OS lock and closes its file.
    private static void releaseUse(Path path) {
        synchronized (IN_USE) {
            UseLock current = IN_USE.get(path);
            if (--current.references == 0) {
                IN_USE.remove(path);
                try { current.lock.release(); }
                catch (IOException e) { /* Closing the channel also releases the lock. */ }
                try { current.channel.close(); }
                catch (IOException e) { /* Best effort during process teardown. */ }
            }
        }
    }

    static String executableName(boolean windows) { return windows ? "rcore-sidecar.exe" : "rcore-sidecar"; }
    Path executable() { return directory.resolve(executableName(windows)); }
    Path archives() { return directory.resolveSibling(directory.getFileName() + ".download"); }
    boolean published() {
        return !UNPUBLISHED_SIDECAR_RELEASE_TAG.equals(tag) && asset != null && asset.size() > 0
            && asset.sha256().matches("[0-9a-f]{64}");
    }
    /** The archive a start would download first, or null when there is nothing to download. */
    ModelStore.Asset pendingDownload() {
        // A verified cached archive is extracted, not downloaded again.
        return supplied || !published() || present() || cachedArchive() ? null : asset;
    }
    /** True when the pinned archive is already cached with its pinned size and SHA-256. */
    boolean cachedArchive() {
        Path cached = archives().resolve(asset.name());
        try {
            return Files.isRegularFile(cached, LinkOption.NOFOLLOW_LINKS) && Files.size(cached) == asset.size()
                && asset.sha256().equals(ModelStore.sha256(cached));
        } catch (IOException | RuntimeException e) { return false; }
    }
    Path directory() { return directory; }
    String source() { return ModelStore.host(mirror); }
    boolean present() {
        if (!Files.isRegularFile(executable(), LinkOption.NOFOLLOW_LINKS) || (!windows && !Files.isExecutable(executable()))) { return false; }
        if (supplied) { return true; }
        if (!published()) { return false; }
        try {
            checkFiles(directory, receiptHashes());
            return true;
        } catch (IOException | RuntimeException e) { return false; }
    }
    String missingReason() {
        if (supplied) { return "Self-provided sidecar missing or not executable; correct EDT_MCP_SEMANTIC_SIDECAR_DIR"; }
        if (!published()) { return "Sidecar release not yet published; set EDT_MCP_SEMANTIC_SIDECAR_DIR"; }
        if (failure != null) { return "Sidecar download failed: " + failure; }
        return "Built-in engine not downloaded yet: start indexing in EDT and confirm the download";
    }

    /** Checks the installation; with {@code download} also installs it, fetching what the cache lacks. */
    void ensure(boolean download, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        ensure(download, download, cancelled, progress);
    }

    /**
     * {@code installCached}: install a verified cached archive without the network. Only model preparation passes
     * it, after closing the residents; a search or refresh merely checks.
     */
    void ensure(boolean download, boolean installCached, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        if (present()) { return; }
        if (supplied || !published() || !download && !(installCached && cachedArchive())) { throw new IOException(missingReason()); }
        try {
            // One lock across all platforms and versions: cleanup cannot race
            // another downloader's extraction or publication.
            downloader.locked(directory.getParent().getParent(), cancelled, progress,
                () -> install(download, cancelled, progress));
            failure = null;
        } catch (IOException | RuntimeException e) {
            // Only a fetch can fail as a download; a local install keeps the not-downloaded reason.
            if (download) { failure = String.valueOf(e.getMessage()); }
            throw new IOException(missingReason(), e);
        }
    }

    // Under the download lock: fetches the archive if needed, then extracts, verifies and publishes it.
    private void install(boolean download, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        if (present()) { return; }
        cleanup(progress);
        var archive = archives().resolve(asset.name());
        if (!cachedArchive()) {
            if (!download) { throw new IOException(missingReason()); }
            downloader.download(asset, archive, cancelled, progress);
        }
        progress.accept("extracting verified sidecar " + asset.name());
        var stage = Files.createTempDirectory(directory.getParent(), ".sidecar-");
        try {
            extract(archive, stage, windows, cancelled);
            var exe = stage.resolve(executable().getFileName());
            if (!Files.isRegularFile(exe, LinkOption.NOFOLLOW_LINKS)) { throw new IOException("Archive lacks " + exe.getFileName()); }
            if (!windows && !exe.toFile().setExecutable(true, true)) { throw new IOException("Cannot make sidecar executable"); }
            var hashes = archiveHashes();
            checkFiles(stage, hashes);
            synchronized (this) { verified.keySet().removeIf(path -> path.startsWith(stage)); }
            Files.writeString(stage.resolve(RECEIPT), receipt(hashes), StandardOpenOption.CREATE_NEW);
            publish(stage, progress);
        } finally { bestEffortDelete(stage, progress); }
    }

    // Never publish a partly extracted directory. Move a corrupt old installation out of the way.
    private void publish(Path stage, Consumer<String> progress) throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Path retired = directory.resolveSibling(directory.getFileName() + INVALID + UUID.randomUUID());
            retryMove(() -> Files.move(directory, retired, StandardCopyOption.ATOMIC_MOVE));
            try { retryMove(() -> Files.move(stage, directory, StandardCopyOption.ATOMIC_MOVE)); }
            catch (IOException e) {
                try { retryMove(() -> Files.move(retired, directory, StandardCopyOption.ATOMIC_MOVE)); }
                catch (IOException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
            bestEffortDelete(retired, progress);
        } else { retryMove(() -> Files.move(stage, directory, StandardCopyOption.ATOMIC_MOVE)); }
    }

    static void retryMove(PinnedDownload.Action move) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try { move.run(); return; }
            catch (FileSystemException e) {
                if (attempt == 5 || e instanceof AtomicMoveNotSupportedException) { throw e; }
                try { Thread.sleep(200); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Sidecar publication interrupted", interrupted);
                }
            }
        }
    }

    private static final String SEMVER = "(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)";

    private void cleanup(Consumer<String> progress) {
        Path version = directory.getParent(), root = version.getParent();
        cleanChildren(version, false, progress);
        cleanChildren(root, version.getFileName().toString().matches(SEMVER), progress);
    }

    private void cleanChildren(Path parent, boolean oldVersions, Consumer<String> progress) {
        try (var paths = Files.list(parent)) {
            for (Path child : paths.toList()) {
                if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) { continue; }
                String name = child.getFileName().toString();
                if (name.startsWith(".sidecar-") || name.startsWith(INVALID)
                    || name.matches("(win32|linux)-x86_64\\.invalid-.+")) {
                    bestEffortDelete(child, progress);
                } else if (oldVersions && name.matches(SEMVER)
                    && strictlyOlder(name, directory.getParent().getFileName().toString())) {
                    retireUnused(child, progress);
                }
            }
        } catch (IOException | RuntimeException e) { progress.accept("Sidecar cleanup skipped: " + parent); }
    }

    private static boolean strictlyOlder(String candidate, String pinned) {
        String[] old = candidate.split("\\."), current = pinned.split("\\.");
        for (int i = 0; i < 3; i++) {
            int cmp = new java.math.BigInteger(old[i]).compareTo(new java.math.BigInteger(current[i]));
            if (cmp != 0) { return cmp < 0; }
        }
        return false;
    }

    private static void retireUnused(Path version, Consumer<String> progress) {
        try {
            Path path = useLock(version);
            synchronized (IN_USE) {
                if (IN_USE.containsKey(path)) { throw new IOException("Version is in use"); }
                try (var channel = openUseLock(path); var exclusive = channel.tryLock()) {
                    if (exclusive == null) { throw new IOException("Version is in use"); }
                    // Retire atomically, then delete; never unlink individual
                    // DLLs from a still-published version directory.
                    Path retired = version.resolveSibling(INVALID + UUID.randomUUID());
                    Files.move(version, retired, StandardCopyOption.ATOMIC_MOVE);
                    bestEffortDelete(retired, progress);
                }
            }
        } catch (IOException | RuntimeException e) {
            progress.accept("Old sidecar directory retained: " + version);
        }
    }

    private static void bestEffortDelete(Path path, Consumer<String> progress) {
        try { deleteTree(path); }
        catch (IOException | RuntimeException e) { progress.accept("Old sidecar directory still in use: " + path); }
    }

    static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { return; }
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                if (!FolderCorpus.linked(dir, attrs)) { return FileVisitResult.CONTINUE; }
                Files.delete(dir);
                return FileVisitResult.SKIP_SUBTREE;
            }
            @Override public FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) { throw error; }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static Path entry(Path root, String name) throws IOException {
        // Disallow aliases (including Windows drive paths, ADS, backslashes and trailing spaces/dots).
        if (name.endsWith("/")) { name = name.substring(0, name.length()-1); }
        if (name.isEmpty() || !name.matches("[A-Za-z0-9._/-]+")) { throw new IOException(UNSAFE_ARCHIVE_ENTRY + name); }
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.endsWith(".") || part.equalsIgnoreCase(RECEIPT)
                || part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")) {
                throw new IOException(UNSAFE_ARCHIVE_ENTRY + name);
            }
        }
        Path result = root.resolve(name).normalize();
        if (!result.startsWith(root)) { throw new IOException(UNSAFE_ARCHIVE_ENTRY + name); }
        return result;
    }

    @FunctionalInterface
    private interface ArchiveVisitor {
        void visit(String name, boolean directory, InputStream data, long size) throws IOException;
    }

    // Use the archive reader from the EDT target platform, including Unix mode
    // bits for ZIP and link/type/checksum information for TAR. Never materialize
    // links, devices or special entries.
    private static void walkArchive(Path archive, boolean windows, ArchiveVisitor visitor) throws IOException {
        if (windows) { walkZip(archive, visitor); }
        else { walkTar(archive, visitor); }
    }

    private static void walkZip(Path archive, ArchiveVisitor visitor) throws IOException {
        try (var zip = ZipFile.builder().setPath(archive).get()) {
            var entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                var e = entries.nextElement();
                int mode = e.getUnixMode() & 0170000;
                if (e.isUnixSymlink() || (mode != 0 && mode != 0100000 && mode != 0040000)
                    || !zip.canReadEntryData(e)) {
                    throw new IOException("Unsupported ZIP entry (links are forbidden): " + e.getName());
                }
                try (var input = zip.getInputStream(e)) {
                    visitor.visit(e.getName(), e.isDirectory(), input, e.getSize());
                }
            }
        }
    }

    private static void walkTar(Path archive, ArchiveVisitor visitor) throws IOException {
        try (var tar = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archive)))) {
            for (var e = tar.getNextEntry(); e != null; e = tar.getNextEntry()) {
                if (!e.isCheckSumOK() || e.isLink() || e.isSymbolicLink() || e.isSparse()
                    || !(e.isFile() || e.isDirectory()) || !tar.canReadEntryData(e)) {
                    throw new IOException("Unsupported TAR entry (links are forbidden): " + e.getName());
                }
                visitor.visit(e.getName(), e.isDirectory(), tar, e.getSize());
            }
        }
    }

    static void extract(Path archive, Path root, boolean windows, BooleanSupplier cancelled) throws IOException {
        Set<String> seen = new HashSet<>();
        walkArchive(archive, windows, (name, directory, input, size) -> {
            ModelStore.checkCancelled(cancelled);
            var path = entry(root, name);
            if (!seen.add(windows ? path.toString().toLowerCase(Locale.ROOT) : path.toString())) {
                throw new IOException("Duplicate archive entry: " + name);
            }
            if (directory) {
                if (size != 0) { throw new IOException("Nonempty archive directory: " + name); }
                Files.createDirectories(path);
            } else {
                writeEntry(path, name, input, size, cancelled);
            }
        });
    }

    // Copies one file entry of a known size to a new file, checking for cancellation between reads.
    private static void writeEntry(Path path, String name, InputStream input, long size, BooleanSupplier cancelled) throws IOException {
        if (size < 0 || size > 1024L * 1024 * 1024) { throw new IOException("Invalid archive entry size"); }
        Files.createDirectories(path.getParent());
        try (var out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
            byte[] buffer = new byte[65536];
            long remaining = size;
            while (remaining > 0) {
                ModelStore.checkCancelled(cancelled);
                int n = input.read(buffer, 0, (int)Math.min(remaining, buffer.length));
                if (n < 0) { throw new EOFException("Truncated archive entry: " + name); }
                out.write(buffer, 0, n);
                remaining -= n;
            }
        }
    }
}
