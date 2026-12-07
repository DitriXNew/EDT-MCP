// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.*;
import java.util.zip.CRC32;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.NIOFSDirectory;

final class VectorCache {
    private static final long EXPIRY = Duration.ofDays(30).toMillis();
    private static final Object JVM_LOCK = new Object();
    private static final String MARKER = "EDT-MCP-vector-cache-v2";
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

    record Header(long epoch, List<float[]> canaries, boolean pending, boolean confirmable) {
        Header(long epoch, List<float[]> canaries) { this(epoch, canaries, false, false); }
        Header(long epoch, List<float[]> canaries, boolean pending) { this(epoch, canaries, pending, pending); }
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
        Path p = dir.resolve("header");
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
        String version = input.readUTF();
        if (!MARKER.equals(version) && !"EDT-MCP-vector-cache-v1".equals(version)) { throw new IOException("Invalid cache header"); }
        long epoch = input.readLong();
        int count = input.readInt();
        if ((count != 0 && count != 2) || epoch < 0) { throw new IOException("Invalid canary header"); }
        var vectors = new ArrayList<float[]>();
        for (String text : VectorSession.CANARIES.subList(0, count)) {
            if (!text.equals(input.readUTF())) { throw new IOException("Cache canary text mismatch"); }
            vectors.add(readVector(input));
        }
        if (!MARKER.equals(version)) { return new Header(epoch, vectors); }
        boolean pending = input.readBoolean(), confirmable = input.readBoolean();
        if (confirmable && !pending || pending && vectors.isEmpty()) { throw new IOException("Invalid canary state"); }
        var header = new Header(epoch, vectors, pending, confirmable);
        if (headerChecksum(headerPayload(header)) != input.readInt()) { throw new IOException("Corrupt cache header"); }
        return header;
    }
    private static byte[] headerPayload(Header header) throws IOException {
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
        }
        return bytes.toByteArray();
    }
    private static int headerChecksum(byte[] payload) {
        var crc = new CRC32(); crc.update(payload); return (int)crc.getValue();
    }
    private static void writeHeader(DataOutputStream out, Header header) throws IOException {
        byte[] payload = headerPayload(header);
        out.writeUTF(MARKER);
        out.write(payload);
        out.writeInt(headerChecksum(payload));
    }

    Header observe(String id, Header before, List<float[]> sample) throws IOException {
        return locked(() -> {
            mark();
            Header actual = readHeader(id);
            if (actual.epoch() != before.epoch() || actual.pending() != before.pending()
                || actual.confirmable() != before.confirmable()) { return actual; }
            Header next;
            if (actual.canaries().isEmpty()) {
                if (sample.isEmpty()) { throw new EmbeddingProvider.DimensionMismatch(); }
                next = new Header(actual.epoch(), sample);
            } else if (EmbeddingProvider.matches(actual.canaries(), sample)) {
                next = new Header(actual.epoch(), actual.canaries());
            } else if (actual.pending() && actual.confirmable()) {
                next = new Header(Math.addExact(actual.epoch(), 1), sample);
            } else {
                next = new Header(actual.epoch(), actual.canaries(), true);
            }
            if (actual.canaries().isEmpty() || next.epoch() != actual.epoch() || next.pending() != actual.pending()
                || next.confirmable() != actual.confirmable()) {
                atomic(identity(id).resolve("header"), out -> writeHeader(out, next));
            }
            cleanTemps(identity(id));
            try (var paths = Files.list(identity(id))) {
                for (Path epoch : paths.filter(p -> p.getFileName().toString().matches("0|[1-9][0-9]*")
                    && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) { cleanTemps(epoch); }
            }
            return next;
        });
    }

    // An outage cannot confirm a mismatch or make the old identity safe again.
    // Keep it quarantined, but require two further consecutive mismatching checks.
    void recordCheckFailure(String id, Header before) throws IOException {
        if (!before.pending() || !before.confirmable()) { return; }
        locked(() -> {
            var current = readHeader(id);
            if (current.epoch() == before.epoch() && current.pending() && current.confirmable()) {
                atomic(identity(id).resolve("header"), out -> writeHeader(out,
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
    private static final class PackIndex {
        Object fileKey;
        long modified, end;
        final Map<String, Entry> entries = new LinkedHashMap<>();
    }

    private PackIndex index(Path path, RandomAccessFile file) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class);
        var state = indexes.get(path);
        if (state == null || !Objects.equals(state.fileKey, attrs.fileKey()) || state.end > file.length()
            || state.end == file.length() && state.modified != attrs.lastModifiedTime().toMillis()) {
            state = new PackIndex();
            state.fileKey = attrs.fileKey();
            indexes.put(path, state);
        }
        file.seek(state.end);
        long length = file.length();
        while (length - file.getFilePointer() >= 78) {
            long start = file.getFilePointer();
            byte[] keyBytes = new byte[64]; file.readFully(keyBytes);
            String key = new String(keyBytes, java.nio.charset.StandardCharsets.US_ASCII);
            long timestamp = file.readLong();
            int dim = file.readUnsignedShort();
            if (!hash(key) || dim < 1 || dim > 1024 || length - file.getFilePointer() < dim * 2L + 4) { break; }
            long offset = file.getFilePointer();
            byte[] bytes = new byte[dim * 2]; file.readFully(bytes);
            if (checksum(keyBytes, timestamp, dim, bytes) == file.readInt()) { state.entries.put(key, new Entry(offset, timestamp, dim)); }
            state.end = file.getFilePointer();
            if (state.end <= start) { throw new IOException("Invalid vector pack"); }
        }
        state.modified = attrs.lastModifiedTime().toMillis();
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
        byte[] key = new byte[64]; file.readFully(key);
        long timestamp = file.readLong();
        int dim = file.readUnsignedShort();
        if (!expectedKey.equals(new String(key, java.nio.charset.StandardCharsets.US_ASCII))
            || timestamp != entry.timestamp() || dim != entry.dim()) {
            throw new IOException("Stale vector pack index");
        }
        byte[] bytes = new byte[dim * 2]; file.readFully(bytes);
        if (checksum(key, timestamp, dim, bytes) != file.readInt()) { throw new IOException("Corrupt cached vector"); }
        float[] result = HalfVector.decode(bytes);
        EmbeddingProvider.validate(result, dim);
        return result;
    }
    private static void append(RandomAccessFile file, String key, long timestamp, float[] vector) throws IOException {
        byte[] keyBytes = key.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        file.write(keyBytes);
        file.writeLong(timestamp);
        file.writeShort(vector.length);
        byte[] bytes = HalfVector.encode(vector);
        file.write(bytes);
        file.writeInt(checksum(keyBytes, timestamp, vector.length, bytes));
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
                try { result.put(key, readEntry(file, key, entry)); }
                catch (IOException e) { /* Corrupt or replaced entry is a cache miss. */ }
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
                try (var file = new RandomAccessFile(p.toFile(), "rw")) {
                    var state = index(p, file);
                    file.setLength(state.end);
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
    private static void cleanTemps(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) { return; }
        try (var paths = Files.list(dir)) {
            for (Path p : paths.filter(p -> p.getFileName().toString().matches("write-[0-9]+\\.tmp")).toList()) {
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
                atomic(ownedDirectory(root.resolve("registry")).resolve(MethodExtractor.hash(path.toString())), out -> {
                    out.writeUTF(path.toString()); out.writeLong(now);
                });
                cleanTemps(root.resolve("registry"));
                stamp();
                return null;
            });
            registered.put(path, now);
        }
    }
    private List<Path> workspaces() throws IOException {
        Path registry = root.resolve("registry");
        var result = new ArrayList<Path>();
        if (!Files.isDirectory(registry, LinkOption.NOFOLLOW_LINKS)) { return result; }
        try (var paths = Files.list(registry)) {
            for (Path entry : paths.filter(p -> hash(p.getFileName().toString())
                && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try (var in = new DataInputStream(Files.newInputStream(entry))) {
                    Path workspace = Path.of(in.readUTF());
                    long seen = in.readLong();
                    if (Files.isDirectory(workspace) && clock.getAsLong() - seen < EXPIRY) { result.add(workspace); continue; }
                } catch (IOException | InvalidPathException e) { /* Broken registry entry. */ }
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
                    for (Path epoch : epochs.filter(p -> p.getFileName().toString().matches("0|[1-9][0-9]*")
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
            locked(() -> {
                try { lock.close(); } finally { channel.close(); }
                Files.deleteIfExists(path);
                stamp();
                return null;
            });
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
    private record PruneSnapshot(List<Path> workspaces, String stamp) { }

    // Scan indexes outside the global lock. If an indexing run starts or finishes
    // during the scan, retry pruning later rather than dropping uncommitted keys.
    interface ReferenceScanner { Set<String> scan(List<Path> workspaces) throws IOException; }

    int prune(Duration grace) throws IOException { return prune(grace, VectorCache::references); }

    int prune(Duration grace, ReferenceScanner scanner) throws IOException {
        long cutoff = clock.getAsLong() - grace.toMillis();
        if (!marked()) { return 0; }
        var snapshot = locked(() -> !marked() || activeRuns() ? null : new PruneSnapshot(workspaces(), stampValue()));
        if (snapshot == null) { return 0; }
        Set<String> referenced = scanner.scan(snapshot.workspaces());
        return locked(() -> {
            synchronized (this) {
                if (!marked() || activeRuns() || !stampValue().equals(snapshot.stamp())) { return 0; }
                int removed = 0;
                for (Path p : entries()) {
                    Path tmp = Files.createTempFile(p.getParent(), "write-", ".tmp");
                    try {
                        int before, after = 0;
                        try (var file = new RandomAccessFile(p.toFile(), "r"); var output = new RandomAccessFile(tmp.toFile(), "rw")) {
                            var state = index(p, file);
                            before = state.entries.size();
                            for (var e : state.entries.entrySet()) {
                                if (referenced.contains(e.getKey()) || e.getValue().timestamp() > cutoff) {
                                    append(output, e.getKey(), e.getValue().timestamp(), readEntry(file, e.getKey(), e.getValue()));
                                    after++;
                                }
                            }
                            output.getChannel().force(true);
                        }
                        if (before != after || Files.size(tmp) < Files.size(p)) {
                            Files.move(tmp, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                            syncDirectory(p.getParent());
                            indexes.remove(p); removed += before - after;
                        }
                    } finally { Files.deleteIfExists(tmp); cleanTemps(p.getParent()); }
                }
                return removed;
            }
        });
    }

    private static Set<String> references(List<Path> workspaces) throws IOException {
        Set<String> referenced = new HashSet<>();
        for (Path workspace : workspaces) {
            try (var children = Files.list(workspace)) {
                for (Path path : children.filter(Files::isDirectory).toList()) {
                    try (var directory = new NIOFSDirectory(path)) {
                        if (!DirectoryReader.indexExists(directory)) { continue; }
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
            }
        }
        return referenced;
    }

    void exportTo(String id, Path file) throws IOException {
        locked(() -> {
            synchronized (this) {
                Header header = readHeader(id);
                if (header.canaries().isEmpty() || header.pending()) { throw new IOException("No validated embedding identity header"); }
                Path p = pack(id, header.epoch());
                atomic(file.toAbsolutePath(), out -> {
                    out.writeUTF(id); writeHeader(out, header);
                    if (!Files.exists(p)) { out.writeInt(0); return; }
                    try (var input = new RandomAccessFile(p.toFile(), "r")) {
                        var state = index(p, input);
                        out.writeInt(state.entries.size());
                        for (var e : state.entries.entrySet()) {
                            out.writeUTF(e.getKey()); writeVector(out, readEntry(input, e.getKey(), e.getValue()));
                        }
                    }
                });
                return null;
            }
        });
    }
    record ImportResult(int imported, int skipped) { }
    ImportResult importFrom(String id, Path file, int dim) throws IOException {
        Header expected = header(id);
        try (var in = new DataInputStream(Files.newInputStream(file))) {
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
                if (length != dim) { in.skipNBytes(4L * length); skipped++; continue; }
                float[] v = new float[length];
                for (int j = 0; j < length; j++) { v[j] = in.readFloat(); }
                try {
                    double norm = EmbeddingProvider.validate(v, dim);
                    for (int j = 0; j < v.length; j++) { v[j] /= norm; }
                } catch (IOException e) { skipped++; continue; }
                if (!hash(key)) { skipped++; continue; }
                batch.put(key, v); imported++;
                if (batch.size() >= 256) { put(id, expected.epoch(), batch); batch.clear(); }
            }
            if (!batch.isEmpty()) { put(id, expected.epoch(), batch); }
            return new ImportResult(imported, skipped);
        }
    }
}
