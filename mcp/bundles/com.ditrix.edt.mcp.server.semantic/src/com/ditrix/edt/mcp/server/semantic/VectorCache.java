// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.NIOFSDirectory;

final class VectorCache {
    private static final String HEADER = "header";
    private static final String S_0_1_9_0_9 = "0|[1-9]\\d*";
    private static final String REGISTRY = "registry";
    private static final String LAST_PRUNE = "last-prune";

    private static final long EXPIRY = Duration.ofDays(30).toMillis();
    private static final Object JVM_LOCK = new Object();
    private static final String MARKER = "EDT-MCP-vector-cache-v2";
    private static final String HEADER_VERSION = "EDT-MCP-vector-header-v3";
    private static final String TRANSFER_VERSION = "EDT-MCP-vector-transfer-v1";
    static final long CONFIRMATION_INTERVAL_MS = 5_000;
    private final Path root;
    private final java.util.function.LongSupplier clock;
    private final Map<Path, PackIndex> indexes = new HashMap<>();
    private final Map<Path, Long> registered = new HashMap<>();

    VectorCache(Path root) { this(root, System::currentTimeMillis); }
    VectorCache(Path root, java.util.function.LongSupplier clock) { this.root = root; this.clock = clock; }

    interface Operation<T> { T run() throws IOException; }
    <T> T locked(Operation<T> operation) throws IOException {
        synchronized (JVM_LOCK) {
            Files.createDirectories(root);
            try (var channel = FileChannel.open(root.resolve("cache.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.lock()) {
                return operation.run();
            }
        }
    }

    private void mark() throws IOException {
        Path marker = root.resolve("semantic-cache.marker");
        if (!Files.exists(marker)) { atomic(marker, out -> out.writeUTF(MARKER)); }
        else if (!marked()) { throw new IOException("Invalid semantic cache marker"); }
    }

    private boolean marked() throws IOException {
        Path marker = root.resolve("semantic-cache.marker");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) { return false; }
        try (var in = new DataInputStream(Files.newInputStream(marker))) { return MARKER.equals(in.readUTF()); }
    }

    record Header(long epoch, List<float[]> canaries, boolean pending, boolean confirmable, long observedAt) {
        Header(long epoch, List<float[]> canaries) { this(epoch, canaries, false, false, 0); }
        Header(long epoch, List<float[]> canaries, boolean pending, boolean confirmable) {
            this(epoch, canaries, pending, confirmable, 0);
        }
    }
    private static boolean hash(String key) { return key.matches("[a-f0-9]{64}"); }
    private static Path ownedDirectory(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Unexpected file or symbolic link in semantic cache layout");
        }
        return path;
    }
    private Path identity(String identity) throws IOException {
        if (!hash(identity)) { throw new IllegalArgumentException("Invalid cache identity"); }
        return ownedDirectory(root.resolve(identity));
    }
    static String key(String text, String identity, long epoch) {
        return MethodExtractor.hash(identity + ":" + epoch + ":" + text);
    }
    private Path pack(String identity, long epoch) throws IOException {
        Path file = ownedDirectory(identity(identity).resolve(Long.toString(epoch))).resolve("vectors.pack");
        if (Files.isSymbolicLink(file)) { throw new IOException("Unexpected symbolic link in semantic cache layout"); }
        return file;
    }

    Header header(String id) throws IOException { return readHeader(id); }

    private Header readHeader(String id) throws IOException {
        Path dir = identity(id);
        Path p = dir.resolve(HEADER);
        if (!Files.exists(p)) { return new Header(nextUnusedEpoch(dir), List.of()); }
        try (var input = new DataInputStream(Files.newInputStream(p))) {
            return readHeader(input);
        } catch (IOException e) {
            // Never trust vectors under a header whose epoch or canaries were lost.
            return new Header(nextUnusedEpoch(dir), List.of());
        }
    }

    private static long nextUnusedEpoch(Path dir) throws IOException {
        long max = -1;
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try (var paths = Files.list(dir)) {
                for (Path path : paths.toList()) {
                    if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) { continue; }
                    try { max = Math.max(max, Long.parseLong(path.getFileName().toString())); }
                    catch (NumberFormatException e) { /* Not an epoch directory. */ }
                }
            }
        }
        return Math.addExact(max, 1);
    }

    private static Header readHeader(DataInputStream input) throws IOException {
        String version = readHeaderVersion(input);
        long epoch = input.readLong();
        int count = input.readInt();
        if ((count != 0 && count != 2) || epoch < 0) { throw new IOException("Invalid canary header"); }
        var vectors = readCanaries(input, count);
        if ("EDT-MCP-vector-cache-v1".equals(version)) { return new Header(epoch, vectors); }
        boolean pending = input.readBoolean(), confirmable = input.readBoolean();
        if (confirmable && !pending || pending && vectors.isEmpty()) { throw new IOException("Invalid canary state"); }
        boolean timed = HEADER_VERSION.equals(version);
        var header = new Header(epoch, vectors, pending, confirmable, timed ? input.readLong() : 0);
        if (headerChecksum(headerPayload(header, timed)) != input.readInt()) { throw new IOException("Corrupt cache header"); }
        // Legacy pending observations need a new timed observation.
        if (!timed && pending) { return new Header(epoch, vectors, true, false, 0); }
        return header;
    }
    private static String readHeaderVersion(DataInputStream input) throws IOException {
        String version = input.readUTF();
        if (!HEADER_VERSION.equals(version) && !MARKER.equals(version) && !"EDT-MCP-vector-cache-v1".equals(version)) { throw new IOException("Invalid cache header"); }
        return version;
    }
    // The first count canary vectors, each after the canary text it was embedded from.
    private static List<float[]> readCanaries(DataInputStream input, int count) throws IOException {
        var vectors = new ArrayList<float[]>();
        for (String text : VectorSession.CANARIES.subList(0, count)) {
            if (!text.equals(input.readUTF())) { throw new IOException("Cache canary text mismatch"); }
            vectors.add(readVector(input));
        }
        return vectors;
    }
    private static byte[] headerPayload(Header header, boolean timed) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeLong(header.epoch());
            out.writeInt(header.canaries().size());
            for (int i = 0; i < header.canaries().size(); i++) {
                out.writeUTF(VectorSession.CANARIES.get(i));
                writeVector(out, header.canaries().get(i));
            }
            out.writeBoolean(header.pending());
            out.writeBoolean(header.confirmable());
            if (timed) { out.writeLong(header.observedAt()); }
        }
        return bytes.toByteArray();
    }
    private static int headerChecksum(byte[] payload) {
        var crc = new CRC32(); crc.update(payload); return (int)crc.getValue();
    }
    private static void writeHeader(DataOutputStream out, Header header) throws IOException {
        byte[] payload = headerPayload(header, true);
        out.writeUTF(HEADER_VERSION);
        out.write(payload);
        out.writeInt(headerChecksum(payload));
    }

    Header observe(String id, Header before, List<float[]> sample) throws IOException {
        return locked(() -> {
            mark();
            Header actual = readHeader(id);
            if (actual.epoch() != before.epoch() || actual.pending() != before.pending()
                || actual.confirmable() != before.confirmable() || actual.observedAt() != before.observedAt()) { return actual; }
            Header next = nextHeader(actual, sample);
            if (actual.canaries().isEmpty() || next.epoch() != actual.epoch() || next.pending() != actual.pending()
                || next.confirmable() != actual.confirmable() || next.observedAt() != actual.observedAt()) {
                atomic(identity(id).resolve(HEADER), out -> writeHeader(out, next));
            }
            cleanTemps(identity(id));
            cleanStaleImports();
            sweepStaleCompactions(identity(id));
            try (var paths = Files.list(identity(id))) {
                for (Path epoch : paths.filter(p -> p.getFileName().toString().matches(S_0_1_9_0_9)
                    && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) { cleanTemps(epoch); }
            }
            return next;
        });
    }

    // The header after observing the canary sample against the current one.
    private Header nextHeader(Header actual, List<float[]> sample) throws IOException {
        if (actual.canaries().isEmpty()) {
            if (sample.isEmpty()) { throw new EmbeddingProvider.DimensionMismatch(); }
            return new Header(actual.epoch(), sample);
        } else if (EmbeddingProvider.matches(actual.canaries(), sample)) {
            return new Header(actual.epoch(), actual.canaries());
        } else if (actual.pending() && actual.confirmable() && clock.getAsLong() - actual.observedAt() >= CONFIRMATION_INTERVAL_MS) {
            return new Header(Math.addExact(actual.epoch(), 1), sample);
        } else if (actual.pending() && actual.confirmable()) {
            return actual;
        } else {
            return new Header(actual.epoch(), actual.canaries(), true, true, clock.getAsLong());
        }
    }

    // An outage cannot confirm a mismatch or make the old identity safe again.
    // Keep it quarantined, but require two further consecutive mismatching checks.
    void recordCheckFailure(String id, Header before) throws IOException {
        if (!before.pending() || !before.confirmable()) { return; }
        locked(() -> {
            var current = readHeader(id);
            if (current.epoch() == before.epoch() && current.pending() && current.confirmable()
                && current.observedAt() == before.observedAt()) {
                atomic(identity(id).resolve(HEADER), out -> writeHeader(out,
                    new Header(current.epoch(), current.canaries(), true, false)));
            }
            return null;
        });
    }

    private void validateEpoch(String id, long epoch) throws IOException {
        var header = readHeader(id);
        if (header.epoch() != epoch || header.pending() || header.canaries().isEmpty()) {
            throw new IOException("Embedding epoch changed or unvalidated; restart indexing");
        }
    }

    // Each record is independently checksummed. An interrupted append leaves at most one
    // incomplete tail; the next writer truncates that tail before appending.
    private record Entry(long offset, long timestamp, int dim) { }
    private static final long PACK_MAGIC = 0x4544544d43505633L; // EDTMCPV3
    private static final int PACK_HEADER = 24;
    private static final class PackIndex {
        UUID generation;
        long end;
        final Map<String, Entry> entries = new LinkedHashMap<>();
    }

    private static void writePackHeader(DataOutput out) throws IOException {
        UUID id = UUID.randomUUID();
        out.writeLong(PACK_MAGIC);
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static UUID packGeneration(RandomAccessFile file) throws IOException {
        file.seek(0);
        if (file.length() < 8 || file.readLong() != PACK_MAGIC) { return null; }
        if (file.length() < PACK_HEADER) { throw new IOException("Incomplete vector pack header"); }
        return new UUID(file.readLong(), file.readLong());
    }

    private PackIndex index(Path path, RandomAccessFile file) throws IOException {
        UUID generation = packGeneration(file);
        var state = indexes.get(path);
        // Legacy headerless packs are scanned from zero every time.
        if (state == null || generation == null || !generation.equals(state.generation) || state.end > file.length()) {
            state = new PackIndex();
            state.generation = generation;
            state.end = generation == null ? 0 : PACK_HEADER;
            indexes.put(path, state);
        }
        file.seek(state.end);
        long length = file.length();
        // The caller owns the RandomAccessFile. Buffer only the sequential scan of its handle.
        var input = new DataInputStream(new BufferedInputStream(java.nio.channels.Channels.newInputStream(file.getChannel()), 64 * 1024));
        while (length - state.end >= 78) {
            byte[] keyBytes = new byte[64]; input.readFully(keyBytes);
            String key = new String(keyBytes, java.nio.charset.StandardCharsets.US_ASCII);
            long timestamp = input.readLong();
            int dim = input.readUnsignedShort();
            long offset = state.end + 74;
            if (!hash(key) || dim < 1 || dim > 1024 || length - offset < dim * 2L + 4) { break; }
            byte[] bytes = new byte[dim * 2]; input.readFully(bytes);
            if (checksum(keyBytes, timestamp, dim, bytes) == input.readInt()) { state.entries.put(key, new Entry(offset, timestamp, dim)); }
            state.end = offset + dim * 2L + 4;
        }
        return state;
    }

    private static int checksum(byte[] key, long timestamp, int dim, byte[] vector) {
        var crc = new CRC32();
        crc.update(key);
        for (int i = 56; i >= 0; i -= 8) { crc.update((int)(timestamp >>> i)); }
        crc.update(dim >>> 8); crc.update(dim);
        crc.update(vector);
        return (int)crc.getValue();
    }

    private static float[] readEntry(RandomAccessFile file, String expectedKey, Entry entry) throws IOException {
        file.seek(entry.offset() - 74);
        byte[] record = new byte[78 + entry.dim() * 2];
        file.readFully(record);
        var input = java.nio.ByteBuffer.wrap(record);
        byte[] key = new byte[64]; input.get(key);
        long timestamp = input.getLong();
        int dim = Short.toUnsignedInt(input.getShort());
        if (!expectedKey.equals(new String(key, java.nio.charset.StandardCharsets.US_ASCII))
            || timestamp != entry.timestamp() || dim != entry.dim()) {
            throw new IOException("Stale vector pack index");
        }
        byte[] bytes = new byte[dim * 2]; input.get(bytes);
        if (checksum(key, timestamp, dim, bytes) != input.getInt()) { throw new IOException("Corrupt cached vector"); }
        float[] result = HalfVector.decode(bytes);
        EmbeddingProvider.validate(result, dim);
        return result;
    }
    /** Reads one entry; empty when it is corrupt or was replaced, which counts as a cache miss. */
    private static Optional<float[]> readEntryOrMiss(RandomAccessFile file, String key, Entry entry) {
        try { return Optional.of(readEntry(file, key, entry)); }
        catch (IOException e) { return Optional.empty(); /* Corrupt or replaced entry is a cache miss. */ }
    }
    private static void append(DataOutput file, String key, long timestamp, float[] vector) throws IOException {
        byte[] keyBytes = key.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] bytes = HalfVector.encode(vector);
        var record = java.nio.ByteBuffer.allocate(78 + bytes.length);
        record.put(keyBytes).putLong(timestamp).putShort((short) vector.length).put(bytes);
        record.putInt(checksum(keyBytes, timestamp, vector.length, bytes));
        file.write(record.array());
    }

    synchronized Map<String, float[]> getBatch(String id, long epoch, List<String> keys, int dim) throws IOException {
        validateEpoch(id, epoch);
        Path p = pack(id, epoch);
        Map<String, float[]> result = new HashMap<>();
        if (!Files.exists(p)) { return result; }
        try (var file = new RandomAccessFile(p.toFile(), "r")) {
            var state = index(p, file);
            for (String key : keys) {
                var entry = state.entries.get(key);
                if (entry == null || entry.dim() != dim) { continue; }
                readEntryOrMiss(file, key, entry).ifPresent(vector -> result.put(key, vector));
            }
        } catch (FileNotFoundException | NoSuchFileException e) {
            indexes.remove(p); // Pruned between opening the path and acquiring the handle.
        }
        validateEpoch(id, epoch);
        return result;
    }
    float[] get(String id, long epoch, String key, int dim) throws IOException {
        return getBatch(id, epoch, List.of(key), dim).get(key);
    }

    void put(String id, long epoch, Map<String, float[]> vectors) throws IOException {
        locked(() -> {
            synchronized (this) {
                validateEpoch(id, epoch);
                mark();
                for (var e : vectors.entrySet()) {
                    if (!hash(e.getKey())) { throw new IOException("Invalid cache key"); }
                    if (e.getValue() == null || e.getValue().length > 1024) { throw new IOException("Invalid cached vector dimension"); }
                    EmbeddingProvider.validate(e.getValue(), e.getValue().length);
                }
                Path p = pack(id, epoch);
                Files.createDirectories(p.getParent());
                // Invalidate any off-lock prune snapshot before modifying a pack.
                stamp();
                ensurePackHeader(p);
                try (var file = new RandomAccessFile(p.toFile(), "rw")) {
                    var state = index(p, file);
                    if (state.end < file.length()) {
                        // Recheck the entire damaged tail boundary in this write pass.
                        indexes.remove(p);
                        state = index(p, file);
                        file.setLength(state.end);
                    }
                    file.seek(state.end);
                    for (var e : vectors.entrySet()) { append(file, e.getKey(), clock.getAsLong(), e.getValue()); }
                    file.getChannel().force(true);
                    index(p, file);
                }
                syncDirectory(p.getParent());
                return null;
            }
        });
    }

    // Migrate old packs without discarding paid vectors. The header and existing
    // records are installed as one atomic replacement under the cache write lock.
    private static void ensurePackHeader(Path p) throws IOException {
        if (Files.exists(p)) {
            try (var input = new RandomAccessFile(p.toFile(), "r")) {
                if (packGeneration(input) != null) { return; }
            }
        }
        Path tmp = Files.createTempFile(p.getParent(), "write-", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                writePackHeader(out);
                if (Files.exists(p)) { Files.copy(p, out); }
            }
            try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(tmp, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    // Export headers retain full precision canaries; vectors in the pack are binary16.
    private static float[] readVector(DataInputStream in) throws IOException {
        int dim = in.readInt();
        if (dim < 1 || dim > 1024) { throw new IOException("Invalid cached vector dimension"); }
        float[] vector = new float[dim];
        for (int i = 0; i < dim; i++) { vector[i] = in.readFloat(); }
        EmbeddingProvider.validate(vector, dim);
        return vector;
    }
    private static void writeVector(DataOutputStream out, float[] vector) throws IOException {
        out.writeInt(vector.length);
        for (float v : vector) { out.writeFloat(v); }
    }
    interface Write { void write(DataOutputStream out) throws IOException; }
    static void atomic(Path target, Write write) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), "write-", ".tmp");
        try {
            try (var out = new DataOutputStream(Files.newOutputStream(tmp))) { write.write(out); }
            try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            syncDirectory(target.getParent());
        } finally { Files.deleteIfExists(tmp); }
    }
    private static void syncDirectory(Path dir) {
        try (var channel = FileChannel.open(dir, StandardOpenOption.READ)) { channel.force(true); }
        catch (IOException | UnsupportedOperationException e) { /* Not supported on every filesystem. */ }
    }
    private void cleanStaleImports() throws IOException {
        // Import verification runs outside the cache lock; leave recent transfers alone.
        long cutoff = System.currentTimeMillis() - Duration.ofDays(1).toMillis();
        try (var paths = Files.list(root)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().matches("import-\\d+\\.tmp")).toList()) {
                try {
                    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        && Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() < cutoff) {
                        Files.deleteIfExists(path);
                    }
                } catch (IOException ignored) { /* A concurrent transfer or locked file is not a cache failure. */ }
            }
        }
    }

    private static void cleanTemps(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) { return; }
        try (var paths = Files.list(dir)) {
            for (Path p : paths.filter(p -> p.getFileName().toString().matches("write-\\d+\\.tmp")).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    void register(Path workspace) throws IOException {
        var path = workspace.toAbsolutePath().normalize();
        synchronized (registered) {
            long now = clock.getAsLong();
            if (registered.containsKey(path) && now - registered.get(path) < Duration.ofHours(1).toMillis()) { return; }
            locked(() -> {
                mark();
                stamp();
                atomic(ownedDirectory(root.resolve(REGISTRY)).resolve(MethodExtractor.hash(path.toString())), out -> {
                    out.writeUTF(path.toString()); out.writeLong(now);
                });
                cleanTemps(root.resolve(REGISTRY));
                return null;
            });
            registered.put(path, now);
        }
    }
    private List<Path> workspaces() throws IOException {
        Path registry = root.resolve(REGISTRY);
        var result = new ArrayList<Path>();
        if (!Files.isDirectory(registry, LinkOption.NOFOLLOW_LINKS)) { return result; }
        try (var paths = Files.list(registry)) {
            for (Path entry : paths.filter(p -> hash(p.getFileName().toString())).toList()) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Unreadable cache workspace registry entry");
                }
                try (var in = new DataInputStream(Files.newInputStream(entry))) {
                    Path workspace = Path.of(in.readUTF());
                    long seen = in.readLong();
                    // A denied attribute lookup is not proof that the workspace was deleted.
                    if (clock.getAsLong() - seen < EXPIRY && !Files.notExists(workspace)) {
                        result.add(workspace); continue;
                    }
                } catch (IOException | InvalidPathException e) {
                    throw new IOException("Unreadable cache workspace registry entry", e);
                }
                Files.deleteIfExists(entry);
            }
        }
        return result;
    }
    int registeredWorkspaces() throws IOException { return locked(() -> marked() ? workspaces().size() : 0); }

    private List<Path> entries() throws IOException {
        var result = new ArrayList<Path>();
        try (var ids = Files.list(root)) {
            for (Path id : ids.filter(p -> hash(p.getFileName().toString()) && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try (var epochs = Files.list(id)) {
                    for (Path epoch : epochs.filter(p -> p.getFileName().toString().matches(S_0_1_9_0_9)
                        && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                        Path pack = epoch.resolve("vectors.pack");
                        if (Files.isRegularFile(pack, LinkOption.NOFOLLOW_LINKS)) { result.add(pack); }
                    }
                }
            }
        }
        return result;
    }
    long size() throws IOException {
        return locked(() -> {
            if (!marked()) { return 0L; }
            long total = 0;
            for (var p : entries()) { total += Files.size(p); }
            return total;
        });
    }
    int clear() throws IOException {
        if (!marked()) { throw new IOException("Refusing to clear a directory without the semantic cache marker"); }
        return locked(() -> {
            synchronized (this) {
                if (!marked()) { throw new IOException("Refusing to clear a directory without the semantic cache marker"); }
                if (activeRuns()) { throw new IOException("Cannot clear vector cache while indexing is running"); }
                stamp();
                int count = 0;
                for (Path p : entries()) {
                    try (var file = new RandomAccessFile(p.toFile(), "r")) { count += index(p, file).entries.size(); }
                    Files.delete(p); indexes.remove(p);
                }
                return count;
            }
        });
    }

    private Path runDirectory() throws IOException { return ownedDirectory(root.resolve("runs")); }
    private Path runStamp() throws IOException { return runDirectory().resolve("stamp"); }
    private void stamp() throws IOException {
        atomic(runStamp(), out -> out.writeUTF(UUID.randomUUID().toString()));
        cleanTemps(runDirectory());
    }

    final class Run implements AutoCloseable {
        private final Path path;
        private final FileChannel channel;
        private final java.nio.channels.FileLock lock;
        Run(Path path, FileChannel channel, java.nio.channels.FileLock lock) {
            this.path = path; this.channel = channel; this.lock = lock;
        }
        @Override public void close() throws IOException {
            try {
                locked(() -> {
                    try { lock.close(); } finally { channel.close(); }
                    Files.deleteIfExists(path);
                    stamp();
                    return null;
                });
            } finally {
                try { if (lock.isValid()) { lock.close(); } } finally { channel.close(); }
            }
        }
    }

    Run beginRun() throws IOException {
        return locked(() -> {
            mark();
            Files.createDirectories(runDirectory());
            Path path = runDirectory().resolve(UUID.randomUUID() + ".lock");
            var channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                var lock = channel.lock();
                stamp();
                return new Run(path, channel, lock);
            } catch (IOException | RuntimeException e) {
                channel.close(); Files.deleteIfExists(path); throw e;
            }
        });
    }

    // A process crash releases its lock; remove only exact run markers.
    private boolean activeRuns() throws IOException {
        if (!Files.isDirectory(runDirectory(), LinkOption.NOFOLLOW_LINKS)) { return false; }
        try (var files = Files.list(runDirectory())) {
            for (Path path : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.lock")
                    && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try (var channel = FileChannel.open(path, StandardOpenOption.WRITE);
                    var lock = channel.tryLock()) {
                    if (lock == null) { return true; }
                } catch (java.nio.channels.OverlappingFileLockException e) { return true; }
                Files.deleteIfExists(path);
            }
        }
        return false;
    }
    private String stampValue() throws IOException {
        if (!Files.exists(runStamp())) { return ""; }
        try (var in = new DataInputStream(Files.newInputStream(runStamp()))) { return in.readUTF(); }
    }
    private record PruneSnapshot(List<Path> workspaces, List<Path> packs, String stamp) { }
    private record Compacted(Path source, Path temp, long originalLength, int removed) { }
    private final AtomicInteger lastPruneSkipped = new AtomicInteger();
    int lastPruneSkipped() { return lastPruneSkipped.get(); }

    // Scan indexes outside the global lock. If an indexing run starts or finishes
    // during the scan, retry pruning later rather than dropping uncommitted keys.
    interface ReferenceScanner { Set<String> scan(List<Path> workspaces) throws IOException; }

    int prune(Duration grace) throws IOException {
        return prune(grace, false);
    }

    private int prune(Duration grace, boolean automatic) throws IOException {
        return prune(grace, workspaces -> {
            Set<String> result = new HashSet<>();
            for (Path workspace : workspaces) {
                try { result.addAll(references(List.of(workspace))); }
                catch (IOException | RuntimeException e) { lastPruneSkipped.incrementAndGet(); }
            }
            return result;
        }, automatic);
    }

    // Leave small caches alone; record the daily slot only after a successful swap.
    int automaticPrune() throws IOException {
        if (!marked()) { return 0; }
        boolean due = locked(() -> {
            Path marker = root.resolve(LAST_PRUNE);
            long now = clock.getAsLong();
            if (activeRuns() || Files.exists(marker) && now - Files.getLastModifiedTime(marker).toMillis() < Duration.ofDays(1).toMillis()) {
                return false;
            }
            long bytes = 0;
            for (Path p : entries()) { bytes += Files.size(p); }
            return bytes >= 64L * 1024 * 1024;
        });
        return due ? prune(Duration.ofDays(7), true) : 0;
    }

    int prune(Duration grace, ReferenceScanner scanner) throws IOException {
        return prune(grace, scanner, false);
    }

    private int prune(Duration grace, ReferenceScanner scanner, boolean automatic) throws IOException {
        if (!marked()) { return 0; }
        // Serialize the off-lock phase across cache instances and processes.
        try (var channel = FileChannel.open(root.resolve("prune.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lease;
            try { lease = channel.tryLock(); }
            catch (java.nio.channels.OverlappingFileLockException e) { return 0; }
            if (lease == null) { return 0; }
            try (lease) {
                lastPruneSkipped.set(0);
                return compact(grace, scanner, automatic);
            }
        }
    }

    private static void sweepCompactionTemps(Path identity) throws IOException {
        try (var epochs = Files.list(identity)) {
            for (Path epoch : epochs.filter(p -> p.getFileName().toString().matches(S_0_1_9_0_9)
                && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try (var paths = Files.list(epoch)) {
                    for (Path temp : paths.filter(p -> p.getFileName().toString().matches("compact-.+\\.tmp")).toList()) {
                        Files.deleteIfExists(temp);
                    }
                }
            }
        }
    }

    // Observe already holds the cache lock. Never wait for the off-lock prune lease here.
    private void sweepStaleCompactions(Path identity) throws IOException {
        try (var channel = FileChannel.open(root.resolve("prune.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lease;
            try { lease = channel.tryLock(); }
            catch (java.nio.channels.OverlappingFileLockException e) { return; }
            if (lease != null) {
                try (lease) { sweepCompactionTemps(identity); }
            }
        }
    }

    private int compact(Duration grace, ReferenceScanner scanner, boolean automatic) throws IOException {
        long cutoff = clock.getAsLong() - grace.toMillis();
        if (!marked()) { return 0; }
        var snapshot = locked(() -> pruneSnapshot(automatic));
        if (snapshot == null) { return 0; }
        Set<String> referenced = scanner.scan(snapshot.workspaces());
        if (lastPruneSkipped.get() > 0) { return 0; }
        var compacted = new ArrayList<Compacted>();
        try {
            for (Path p : snapshot.packs()) {
                Path tmp = Files.createTempFile(p.getParent(), "compact-", ".tmp");
                boolean saved = false;
                try {
                    var pack = compactPack(p, tmp, referenced, cutoff);
                    if (pack != null) {
                        compacted.add(pack);
                        saved = true;
                    }
                } catch (FileNotFoundException | NoSuchFileException e) {
                    // The snapshot is incomplete; do not claim successful maintenance.
                    return 0;
                } finally { if (!saved) { Files.deleteIfExists(tmp); } }
            }
            return locked(() -> commitCompaction(snapshot, compacted, automatic));
        } finally {
            for (var pack : compacted) { Files.deleteIfExists(pack.temp()); }
        }
    }

    // Under the cache lock: sweeps compaction leftovers and lists what to compact; null when pruning must not run now.
    private PruneSnapshot pruneSnapshot(boolean automatic) throws IOException {
        if (!marked() || activeRuns()) { return null; }
        Path marker = root.resolve(LAST_PRUNE);
        if (automatic && Files.exists(marker) && clock.getAsLong() - Files.getLastModifiedTime(marker).toMillis() < Duration.ofDays(1).toMillis()) {
            return null;
        }
        try (var ids = Files.list(root)) {
            for (Path id : ids.filter(p -> hash(p.getFileName().toString()) && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                sweepCompactionTemps(id);
            }
        }
        List<Path> workspaces;
        try { workspaces = workspaces(); }
        catch (IOException e) { lastPruneSkipped.incrementAndGet(); return null; }
        return new PruneSnapshot(workspaces, entries(), stampValue());
    }

    // Writes the retained entries of a pack to tmp; the compacted pack when that removed or shrank anything, else null.
    private Compacted compactPack(Path p, Path tmp, Set<String> referenced, long cutoff) throws IOException {
        // A separate offset index avoids touching the live reader's index.
        var scan = new VectorCache(root, clock);
        int before;
        int after = 0;
        long length;
        try (var file = new RandomAccessFile(p.toFile(), "r");
            var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            length = file.length();
            var state = scan.index(p, file);
            before = state.entries.size();
            writePackHeader(output);
            // Order by offset for sequential reads; each retained key is written once.
            var ordered = state.entries.entrySet().stream().sorted(Comparator.comparingLong(e -> e.getValue().offset())).toList();
            for (var e : ordered) {
                if (referenced.contains(e.getKey()) || e.getValue().timestamp() > cutoff) {
                    var vector = readEntryOrMiss(file, e.getKey(), e.getValue());
                    if (vector.isPresent()) {
                        append(output, e.getKey(), e.getValue().timestamp(), vector.get());
                        after++;
                    }
                }
            }
        }
        if (before != after || Files.size(tmp) < length) {
            try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) { channel.force(true); }
            return new Compacted(p, tmp, length, before - after);
        }
        return null;
    }

    // Under the cache lock: replaces the compacted packs unless the cache changed since the snapshot; the entries removed.
    private int commitCompaction(PruneSnapshot snapshot, List<Compacted> compacted, boolean automatic) throws IOException {
        synchronized (this) {
            if (!marked() || activeRuns() || !stampValue().equals(snapshot.stamp())) { return 0; }
            int removed = 0;
            boolean complete = true;
            if (!compacted.isEmpty()) { stamp(); }
            for (var pack : compacted) {
                if (replacePack(pack)) { removed += pack.removed(); } else { complete = false; }
            }
            if (automatic && complete) {
                Path marker = root.resolve(LAST_PRUNE);
                long now = clock.getAsLong();
                atomic(marker, out -> out.writeLong(now));
                Files.setLastModifiedTime(marker, java.nio.file.attribute.FileTime.fromMillis(now));
            }
            return removed;
        }
    }

    // Moves a compacted pack over its source when the source is unchanged; false when the source is left as it is.
    private boolean replacePack(Compacted pack) throws IOException {
        if (!Files.exists(pack.source()) || Files.size(pack.source()) != pack.originalLength()) { return false; }
        try {
            Files.move(pack.temp(), pack.source(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AccessDeniedException e) { return false; } // Another process may hold a Windows read handle.
        syncDirectory(pack.source().getParent());
        indexes.remove(pack.source());
        return true;
    }

    private static Set<String> references(List<Path> workspaces) throws IOException {
        Set<String> referenced = new HashSet<>();
        for (Path workspace : workspaces) {
            try (var children = Files.list(workspace)) {
                for (Path path : children.toList()) { addReferences(path, referenced); }
            }
        }
        return referenced;
    }

    // Adds the vector keys that a workspace child's index references; a child that holds no index adds none.
    private static void addReferences(Path path, Set<String> referenced) throws IOException {
        // isDirectory alone silently hides an inaccessible child.
        if (!Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class).isDirectory()) { return; }
        try (var directory = new NIOFSDirectory(path)) {
            if (!DirectoryReader.indexExists(directory)) { return; }
            try (var reader = DirectoryReader.open(directory)) {
                for (var leaf : reader.leaves()) {
                    var live = leaf.reader().getLiveDocs();
                    var fields = leaf.reader().storedFields();
                    for (int i = 0; i < leaf.reader().maxDoc(); i++) {
                        if (live == null || live.get(i)) {
                            String key = fields.document(i, Set.of("vectorKey")).get("vectorKey");
                            if (key != null) { referenced.add(key); }
                        }
                    }
                }
            }
        }
    }

    void exportTo(String id, Path file) throws IOException {
        locked(() -> {
            synchronized (this) {
                Header header = readHeader(id);
                if (header.canaries().isEmpty() || header.pending()) { throw new IOException("No validated embedding identity header"); }
                Path p = pack(id, header.epoch());
                atomic(file.toAbsolutePath(), out -> {
                    out.writeUTF(TRANSFER_VERSION);
                    var crc = new CRC32();
                    var payload = new DataOutputStream(new java.util.zip.CheckedOutputStream(out, crc));
                    payload.writeUTF(id); writeHeader(payload, header);
                    if (!Files.exists(p)) { payload.writeInt(0); }
                    else {
                        try (var input = new RandomAccessFile(p.toFile(), "r")) {
                            var state = index(p, input);
                            payload.writeInt(state.entries.size());
                            for (var e : state.entries.entrySet()) {
                                payload.writeUTF(e.getKey()); writeVector(payload, readEntry(input, e.getKey(), e.getValue()));
                            }
                        }
                    }
                    out.writeInt((int)crc.getValue());
                });
                return null;
            }
        });
    }
    record ImportResult(int imported, int skipped) { }
    ImportResult importFrom(String id, Path file, int dim) throws IOException {
        // Verify a private streaming snapshot before publishing even the first batch.
        Files.createDirectories(root);
        Path verified = Files.createTempFile(root, "import-", ".tmp");
        try {
            verifyTransfer(file, verified);
            return importVerified(id, verified, dim);
        } finally { Files.deleteIfExists(verified); }
    }

    private static void verifyTransfer(Path file, Path verified) throws IOException {
        try (var in = new RandomAccessFile(file.toFile(), "r");
             var out = new BufferedOutputStream(Files.newOutputStream(verified))) {
            if (!TRANSFER_VERSION.equals(in.readUTF())) {
                throw new IOException("Unsupported cache transfer format; export again with the current EDT-MCP version");
            }
            long remaining = in.length() - in.getFilePointer() - Integer.BYTES;
            if (remaining < 0) { throw new IOException("Incomplete cache transfer"); }
            var crc = new CRC32();
            byte[] buffer = new byte[64 * 1024];
            while (remaining > 0) {
                int count = (int)Math.min(remaining, buffer.length);
                in.readFully(buffer, 0, count);
                crc.update(buffer, 0, count);
                out.write(buffer, 0, count);
                remaining -= count;
            }
            if ((int)crc.getValue() != in.readInt() || in.read() != -1) {
                throw new IOException("Corrupt cache transfer; export the cache again");
            }
        }
    }

    // Reads an entry's vector and normalizes it; empty, with the entry consumed, when its dimension differs or it is invalid.
    private static Optional<float[]> readVector(DataInputStream in, int length, int dim) throws IOException {
        if (length != dim) { in.skipNBytes(4L * length); return Optional.empty(); }
        float[] v = new float[length];
        for (int j = 0; j < length; j++) { v[j] = in.readFloat(); }
        try {
            double norm = EmbeddingProvider.validate(v, dim);
            for (int j = 0; j < v.length; j++) { v[j] /= norm; }
        } catch (IOException e) { return Optional.empty(); }
        return Optional.of(v);
    }

    private ImportResult importVerified(String id, Path file, int dim) throws IOException {
        Header expected = header(id);
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            String incoming = in.readUTF(); Header header = readHeader(in);
            int count = in.readInt();
            if (count < 0) { throw new IOException("Invalid cache entry count"); }
            if (!id.equals(incoming) || expected.epoch() != header.epoch() || expected.pending() || header.pending()
                || !EmbeddingProvider.matches(expected.canaries(), header.canaries())) { return new ImportResult(0, count); }
            int imported = 0, skipped = 0;
            var batch = new LinkedHashMap<String, float[]>();
            for (int i = 0; i < count; i++) {
                String key = in.readUTF();
                int length = in.readInt();
                if (length < 0) { throw new IOException("Invalid cache entry dimension"); }
                var v = readVector(in, length, dim);
                if (v.isEmpty() || !hash(key)) { skipped++; continue; }
                batch.put(key, v.get()); imported++;
                if (batch.size() >= 256) { put(id, expected.epoch(), batch); batch.clear(); }
            }
            if (!batch.isEmpty()) { put(id, expected.epoch(), batch); }
            return new ImportResult(imported, skipped);
        }
    }
}
