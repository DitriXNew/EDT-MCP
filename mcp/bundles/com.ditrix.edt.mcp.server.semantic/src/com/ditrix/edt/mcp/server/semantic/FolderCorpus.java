// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/** Enumerate fully before publication. No paths originate in a tool request. */
final class FolderCorpus {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    record FileEntry(Source source, String project, Path folder, Path file, long size, java.nio.file.attribute.FileTime mtime) {
        String relative() { return folder.relativize(file).toString().replace('\\', '/'); }
        String address() { return source + ":" + file; }
        String stamp() { return address() + ":" + size + ":" + mtime; }
    }
    record Scan(List<FileEntry> files, List<String> searched, List<String> missing, List<Path> incomplete, String stamp) {
        boolean incomplete(String address, Source source) {
            Path path = Path.of(address.substring(source.name().length() + 1));
            return incomplete.stream().anyMatch(path::startsWith);
        }
    }
    record Content(String hash, String text, String problem) {}
    static Scan scan(SemanticHost host, List<String> projects, Source source, List<String> folders) throws IOException {
        return scan(host, projects, source, folders, () -> false);
    }
    @FunctionalInterface
    interface Walker { void walk(Path root, FileVisitor<Path> visitor) throws IOException; }
    static Scan scan(SemanticHost host, List<String> projects, Source source, List<String> folders,
        java.util.function.BooleanSupplier stopping) throws IOException {
        return scan(host, projects, source, folders, stopping, Files::walkFileTree);
    }
    static Scan scan(SemanticHost host, List<String> projects, Source source, List<String> folders,
        java.util.function.BooleanSupplier stopping, Walker walker) throws IOException {
        var roots = new LinkedHashMap<Path, String>();
        var missing = new ArrayList<String>();
        var incomplete = new ArrayList<Path>();
        for (String folder : folders) {
            Path path;
            try { path = Path.of(folder); }
            catch (InvalidPathException e) { missing.add(folder + " (invalid path)"); continue; }
            for (String project : projects) {
                if (stopping.getAsBoolean()) { break; }
                Path root;
                try {
                    Path location = path.isAbsolute() ? null : host.projectRoot(project);
                    if (!path.isAbsolute() && location == null) {
                        missing.add(project + "/" + folder + " (project location unavailable)");
                        continue;
                    }
                    root = path.isAbsolute() ? path : location.resolve(path);
                } catch (RuntimeException e) {
                    missing.add(project + "/" + folder + " (" + cause(e) + ")");
                    continue;
                }
                roots.putIfAbsent(root.toAbsolutePath().normalize(), project);
                if (path.isAbsolute()) { break; }
            }
        }
        var searched = new ArrayList<String>();
        var files = new LinkedHashMap<Path, FileEntry>();
        for (var entry : roots.entrySet()) {
            if (stopping.getAsBoolean()) { break; }
            Path folder = entry.getKey();
            try {
                String exclusion = exclusion(folder);
                if (exclusion != null) { missing.add(folder + " (" + exclusion + ")"); continue; }
                if (!Files.isDirectory(folder)) {
                    // readAttributes distinguishes denial from a missing/non-directory root.
                    Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    missing.add(folder + " (not a directory)");
                    continue;
                }
                searched.add(folder.toString());
                walker.walk(folder, new SimpleFileVisitor<Path>() {
                    private FileVisitResult failed(Path path, Throwable e) {
                        missing.add(path + " (" + cause(e) + ")");
                        incomplete.add(path);
                        return stopping.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
                        try {
                            String reason = excluded(dir) ? "hidden or excluded directory" : linked(dir, attrs) ? "linked directory" : null;
                            if (reason == null) { return FileVisitResult.CONTINUE; }
                            missing.add(dir + " (" + reason + ")");
                        } catch (IOException | SecurityException e) {
                            failed(dir, e);
                        }
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path path, IOException e) { return failed(path, e); }
                    @Override public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                        return e == null ? (stopping.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE) : failed(dir, e);
                    }
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
                        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                        boolean allowed = source == Source.documentation ? name.endsWith(".md") || name.endsWith(".markdown")
                            : name.endsWith(".feature");
                        try {
                            if (linked(file, attrs)) { missing.add(file + " (linked entry)"); }
                            else if (allowed && (attrs.isRegularFile() || attrs.isOther())) {
                                files.putIfAbsent(file, new FileEntry(source, entry.getValue(), folder, file, attrs.size(),
                                    attrs.lastModifiedTime()));
                            }
                        } catch (IOException | SecurityException e) { return failed(file, e); }
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (NoSuchFileException e) { missing.add(folder + " (" + cause(e) + ")"); }
            catch (IOException | SecurityException e) { missing.add(folder + " (" + cause(e) + ")"); incomplete.add(folder); }
        }
        var sorted = files.values().stream().sorted(Comparator.comparing(f -> f.file().toString())).toList();
        missing.sort(String::compareTo);
        String stamp = SemanticHash.text(searched + "\n" + missing + "\n" + sorted.stream().map(FileEntry::stamp).toList());
        return new Scan(sorted, List.copyOf(searched), List.copyOf(missing), List.copyOf(incomplete), stamp);
    }
    private static boolean excluded(Path dir) throws IOException {
        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
        return name.startsWith(".") || name.equalsIgnoreCase("node_modules") || Files.isHidden(dir);
    }
    private static boolean linked(Path path, BasicFileAttributes attrs) throws IOException {
        return attrs.isSymbolicLink() || attrs.isOther() &&
            !path.toRealPath(LinkOption.NOFOLLOW_LINKS).equals(path.toRealPath());
    }
    private static String exclusion(Path path) throws IOException {
        // Check ancestors without following a symlink or redirected reparse point.
        var ancestors = new ArrayList<Path>();
        for (Path p = path; p != null; p = p.getParent()) { ancestors.add(p); }
        Collections.reverse(ancestors);
        for (Path p : ancestors) {
            var attrs = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (linked(p, attrs)) { return "linked entry: " + p; }
        }
        return excluded(path) ? "hidden or excluded directory" : null;
    }
    static String cause(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
    static String recheck(FileEntry entry) {
        try {
            String exclusion = exclusion(entry.file().getParent());
            var attrs = Files.readAttributes(entry.file(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (exclusion != null || linked(entry.file(), attrs)) { return "entry changed to excluded or linked path"; }
            if (attrs.size() != entry.size() || !attrs.lastModifiedTime().equals(entry.mtime())) {
                return "file changed during indexing";
            }
            return "";
        } catch (IOException | SecurityException e) { return cause(e); }
    }
    static Content read(FileEntry entry) throws IOException {
        String problem = recheck(entry);
        if (!problem.isEmpty()) { return new Content("", "", problem); }
        if (entry.size() > MAX_BYTES) { return new Content("", "", "oversize"); }
        byte[] bytes;
        try (var in = Files.newInputStream(entry.file(), LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_BYTES + 1);
        } catch (IOException | SecurityException e) { return new Content("", "", cause(e)); }
        problem = recheck(entry);
        if (!problem.isEmpty()) { return new Content("", "", problem); }
        if (bytes.length != entry.size()) { return new Content("", "", "file changed during indexing"); }
        String hash;
        try { hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            return new Content(hash, text.startsWith("\uFEFF") ? text.substring(1) : text, "");
        } catch (java.nio.charset.CharacterCodingException e) { return new Content(hash, "", "decode failure"); }
    }
}
