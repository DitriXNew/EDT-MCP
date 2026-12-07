// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.NIOFSDirectory;

final class VectorCache {
    private static final long EXPIRY = Duration.ofDays(30).toMillis();
    private static final Object JVM_LOCK = new Object();
    private final Path root;
    private final java.util.function.LongSupplier clock;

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

    record Header(long epoch, List<float[]> canaries) { }
    private Path identity(String identity) { return root.resolve(identity); }
    static String key(String text, String identity, long epoch) {
        return MethodExtractor.hash(identity + ":" + epoch + ":" + text);
    }
    private Path entry(String identity, long epoch, String key) { return identity(identity).resolve(Long.toString(epoch)).resolve(key + ".vec"); }

    Header header(String id) throws IOException {
        return locked(() -> readHeader(id));
    }
    private Header readHeader(String id) throws IOException {
        Path p = identity(id).resolve("header");
        if (!Files.exists(p)) { return new Header(0, List.of()); }
        try (var input = new DataInputStream(Files.newInputStream(p))) {
            return readHeader(input);
        }
    }
    private static Header readHeader(DataInputStream input) throws IOException {
        if (!input.readUTF().equals("EDT-MCP-vector-cache-v1")) { throw new IOException("Invalid cache header version"); }
        long epoch = input.readLong();
        int count = input.readInt();
        if ((count != 0 && count != 2) || epoch < 0) { throw new IOException("Invalid canary header"); }
        var vectors = new ArrayList<float[]>();
        for (String text : VectorSession.CANARIES.subList(0, count)) {
            if (!text.equals(input.readUTF())) { throw new IOException("Cache canary text mismatch"); }
            vectors.add(readVector(input));
        }
        return new Header(epoch, vectors);
    }
    private static void writeHeader(DataOutputStream out, Header header) throws IOException {
        out.writeUTF("EDT-MCP-vector-cache-v1");
        out.writeLong(header.epoch());
        out.writeInt(header.canaries().size());
        for (int i = 0; i < header.canaries().size(); i++) {
            out.writeUTF(VectorSession.CANARIES.get(i));
            writeVector(out, header.canaries().get(i));
        }
    }
    Header establish(String id, Header expected, List<float[]> vectors, boolean mismatch) throws IOException {
        return locked(() -> {
            Header actual = readHeader(id);
            if (actual.epoch() != expected.epoch() || !actual.canaries().isEmpty() && expected.canaries().isEmpty()) {
                return actual;
            }
            Header next = new Header(actual.epoch() + (mismatch ? 1 : 0), vectors);
            atomic(identity(id).resolve("header"), out -> writeHeader(out, next));
            return next;
        });
    }

    float[] get(String id, long epoch, String key, int dim) throws IOException {
        return locked(() -> {
            if (readHeader(id).epoch() != epoch) { throw new IOException("Embedding epoch changed; restart indexing"); }
            Path p = entry(id, epoch, key);
            if (!Files.exists(p)) { return null; }
            try (var in = new DataInputStream(Files.newInputStream(p))) {
                float[] vector = readVector(in);
                EmbeddingProvider.validate(vector, dim);
                return vector;
            } catch (IOException e) { Files.deleteIfExists(p); return null; }
        });
    }

    void put(String id, long epoch, Map<String, float[]> vectors) throws IOException {
        locked(() -> {
            if (readHeader(id).epoch() != epoch) { throw new IOException("Embedding epoch changed; restart indexing"); }
            for (var v : vectors.values()) { EmbeddingProvider.validate(v, v.length); }
            for (var e : vectors.entrySet()) { atomic(entry(id, epoch, e.getKey()), out -> writeVector(out, e.getValue())); }
            return null;
        });
    }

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
    private static void atomic(Path target, Write write) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), "write-", ".tmp");
        try {
            try (var out = new DataOutputStream(Files.newOutputStream(tmp))) { write.write(out); }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    void register(Path workspace) throws IOException {
        locked(() -> {
            var path = workspace.toAbsolutePath().normalize();
            atomic(root.resolve("registry").resolve(MethodExtractor.hash(path.toString())), out -> {
                out.writeUTF(path.toString()); out.writeLong(clock.getAsLong());
            });
            return null;
        });
    }
    private List<Path> workspaces() throws IOException {
        Path registry = root.resolve("registry");
        var result = new ArrayList<Path>();
        if (!Files.isDirectory(registry)) { return result; }
        try (var paths = Files.list(registry)) {
            for (Path entry : paths.toList()) {
                try (var in = new DataInputStream(Files.newInputStream(entry))) {
                    Path workspace = Path.of(in.readUTF());
                    long seen = in.readLong();
                    if (Files.isDirectory(workspace) && clock.getAsLong() - seen < EXPIRY) { result.add(workspace); continue; }
                }
                Files.deleteIfExists(entry);
            }
        }
        return result;
    }
    int registeredWorkspaces() throws IOException { return locked(() -> workspaces().size()); }

    private List<Path> entries() throws IOException {
        try (var paths = Files.walk(root, 3)) {
            return paths.filter(p -> p.getFileName().toString().endsWith(".vec")).toList();
        }
    }
    long size() throws IOException {
        return locked(() -> {
            long total = 0;
            for (var p : entries()) { total += Files.size(p); }
            return total;
        });
    }
    int clear() throws IOException {
        return locked(() -> {
            var files = entries();
            for (Path p : files) { Files.delete(p); }
            return files.size();
        });
    }
    int prune(Duration grace) throws IOException {
        return locked(() -> {
            Set<String> referenced = new HashSet<>();
            for (Path workspace : workspaces()) {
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
                                            if (key != null) { referenced.add(key + ".vec"); }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            int removed = 0;
            for (Path p : entries()) {
                if (!referenced.contains(p.getFileName().toString())
                    && clock.getAsLong() - Files.getLastModifiedTime(p).toMillis() >= grace.toMillis()) {
                    Files.delete(p); removed++;
                }
            }
            return removed;
        });
    }

    void exportTo(String id, Path file) throws IOException {
        locked(() -> {
            Header header = readHeader(id);
            if (header.canaries().isEmpty()) { throw new IOException("No embedding identity header"); }
            var files = entries().stream().filter(p -> p.getParent().equals(identity(id).resolve(Long.toString(header.epoch())))).toList();
            atomic(file.toAbsolutePath(), out -> {
                out.writeUTF(id); writeHeader(out, header); out.writeInt(files.size());
                for (Path p : files) {
                    out.writeUTF(p.getFileName().toString().replace(".vec", ""));
                    try (var in = new DataInputStream(Files.newInputStream(p))) { writeVector(out, readVector(in)); }
                }
            });
            return null;
        });
    }
    record ImportResult(int imported, int skipped) { }
    ImportResult importFrom(String id, Path file, int dim) throws IOException {
        return locked(() -> {
            Header expected = readHeader(id);
            try (var in = new DataInputStream(Files.newInputStream(file))) {
                String incoming = in.readUTF(); Header header = readHeader(in);
                int count = in.readInt();
                if (count < 0) { throw new IOException("Invalid cache entry count"); }
                if (!id.equals(incoming) || expected.epoch() != header.epoch()
                    || !EmbeddingProvider.matches(expected.canaries(), header.canaries())) { return new ImportResult(0, count); }
                int imported = 0, skipped = 0;
                for (int i = 0; i < count; i++) {
                    String key = in.readUTF();
                    int length = in.readInt();
                    if (length < 0) { throw new IOException("Invalid cache entry dimension"); }
                    if (length != dim) { in.skipNBytes(4L * length); skipped++; continue; }
                    float[] v = new float[length];
                    for (int j = 0; j < length; j++) { v[j] = in.readFloat(); }
                    try { EmbeddingProvider.validate(v, dim); }
                    catch (IOException e) { skipped++; continue; }
                    if (!key.matches("[a-f0-9]{64}")) { skipped++; continue; }
                    double norm = EmbeddingProvider.validate(v, dim);
                    for (int j = 0; j < v.length; j++) { v[j] /= norm; }
                    atomic(entry(id, expected.epoch(), key), out -> writeVector(out, v)); imported++;
                }
                return new ImportResult(imported, skipped);
            }
        });
    }
}


