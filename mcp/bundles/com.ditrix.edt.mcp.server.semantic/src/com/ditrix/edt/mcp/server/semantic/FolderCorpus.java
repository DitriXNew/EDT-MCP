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
    record Scan(List<FileEntry> files, List<String> searched, List<String> missing, String stamp) {}
    record Content(String hash, String text, String problem) {}
    static Scan scan(SemanticHost host, List<String> projects, Source source, List<String> folders) throws IOException {
        var roots = new LinkedHashMap<Path, String>();
        var missing = new ArrayList<String>();
        for (String folder : folders) {
            Path path;
            try { path = Path.of(folder); }
            catch (InvalidPathException e) { missing.add(folder + " (invalid path)"); continue; }
            for (String project : projects) {
                Path root = path.isAbsolute() ? path : host.projectRoot(project).resolve(path);
                roots.putIfAbsent(root.toAbsolutePath().normalize(), project);
                if (path.isAbsolute()) { break; }
            }
        }
        var searched = new ArrayList<String>();
        var files = new LinkedHashMap<Path, FileEntry>();
        for (var entry : roots.entrySet()) {
            Path folder = entry.getKey();
            if (unsafe(folder) || Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
                missing.add(folder + " (missing or excluded)");
                continue;
            }
            if (!Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory()) {
                missing.add(folder + " (not a directory)");
                continue;
            }
            if (!folder.equals(folder.toRealPath())) {
                missing.add(folder + " (linked folder)");
                continue;
            }
            searched.add(folder.toString());
            Files.walkFileTree(folder, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    return excluded(dir) || attrs.isSymbolicLink() || attrs.isOther() || !dir.equals(dir.toRealPath())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    boolean allowed = source == Source.documentation ? name.endsWith(".md") || name.endsWith(".markdown")
                        : name.endsWith(".feature");
                    if (allowed && attrs.isRegularFile() && !attrs.isSymbolicLink() && !attrs.isOther()) {
                        files.putIfAbsent(file, new FileEntry(source, entry.getValue(), folder, file, attrs.size(),
                            attrs.lastModifiedTime()));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        var sorted = files.values().stream().sorted(Comparator.comparing(f -> f.file().toString())).toList();
        String stamp = SemanticHash.text(searched + "\n" + missing + "\n" + sorted.stream().map(FileEntry::stamp).toList());
        return new Scan(sorted, List.copyOf(searched), List.copyOf(missing), stamp);
    }
    private static boolean excluded(Path dir) throws IOException {
        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
        return name.startsWith(".") || name.equalsIgnoreCase("node_modules") || Files.isHidden(dir);
    }
    private static boolean unsafe(Path folder) throws IOException {
        for (Path p = folder; p != null; p = p.getParent()) {
            if (Files.isSymbolicLink(p)) { return true; }
            if (Files.exists(p, LinkOption.NOFOLLOW_LINKS) && Files.readAttributes(p, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS).isOther()) { return true; }
        }
        return Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && excluded(folder);
    }
    static Content read(FileEntry entry) throws IOException {
        if (entry.size() > MAX_BYTES) { return new Content("", "", "oversize"); }
        if (unsafe(entry.file().getParent()) || Files.isSymbolicLink(entry.file())) {
            throw new IOException("Folder entry changed during indexing: " + entry.file());
        }
        byte[] bytes;
        try (var in = Files.newInputStream(entry.file(), LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) { return new Content("", "", "oversize"); }
        var attrs = Files.readAttributes(entry.file(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.size() != entry.size() || !attrs.lastModifiedTime().equals(entry.mtime()) || bytes.length != entry.size()) {
            throw new IOException("Folder entry changed during indexing: " + entry.file());
        }
        String hash;
        try { hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            return new Content(hash, text.startsWith("\uFEFF") ? text.substring(1) : text, "");
        } catch (java.nio.charset.CharacterCodingException e) { return new Content(hash, "", "decode failure"); }
    }
}
