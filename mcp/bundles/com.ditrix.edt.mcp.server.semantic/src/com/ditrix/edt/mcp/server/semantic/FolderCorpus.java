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
    private static final String FILE_CHANGED_DURING_INDEXING = "file changed during indexing";

    static final int MAX_BYTES = 2 * 1024 * 1024;
    /** A .feature keeps only its titles and comments, so a large file costs a read, not index size. */
    static final int MAX_FEATURE_BYTES = 32 * 1024 * 1024;
    static int maxBytes(Source source) { return source == Source.tests ? MAX_FEATURE_BYTES : MAX_BYTES; }
    // Only Windows reports cloud/dedup reparse files as "other"; elsewhere that is a FIFO, socket or device.
    static final boolean OTHER_FILES = java.io.File.separatorChar == '\\';
    static boolean readable(BasicFileAttributes attrs) { return readable(attrs, OTHER_FILES); }
    static boolean readable(BasicFileAttributes attrs, boolean otherFiles) {
        return attrs.isRegularFile() || otherFiles && attrs.isOther() && !attrs.isDirectory();
    }
    record FileEntry(Source source, String project, Path folder, Path file, long size, java.nio.file.attribute.FileTime mtime, boolean other) {
        String relative() { return FolderRules.separators(folder.relativize(file).toString()); }
        String address() { return source + ":" + file; }
        String stamp() { return address() + ":" + size + ":" + mtime; }
    }
    // otherKind: files of the other folder source (.feature under documentation folders, Markdown under test folders).
    // ignored: folders and files skipped by -: lines.
    record Scan(List<FileEntry> files, List<String> searched, List<String> missing, List<Path> incomplete, String stamp, int otherKind, int ignored) {
        String stampIgnoring(Set<String> addresses) {
            return scanStamp(searched, missing, files.stream().filter(f -> !addresses.contains(f.address())).toList());
        }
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
        var rules = FolderRules.parse(folders);
        int[] ignored = {0};
        for (var include : rules.includes) {
            String folder = include.base();
            var candidates = new LinkedHashMap<Path, String>();
            Path path;
            try { path = Path.of(folder); }
            catch (InvalidPathException e) { missing.add(include.line() + " (invalid path)"); continue; }
            if (path.isAbsolute()) {
                Path root = path.toAbsolutePath().normalize();
                String owner = "";
                for (String project : projects) {
                    try {
                        Path location = host.projectRoot(project);
                        if (location != null && root.startsWith(location.toAbsolutePath().normalize())) {
                            owner = project;
                            break;
                        }
                    } catch (RuntimeException unavailable) { /* Outside known project roots. */ }
                }
                candidates.put(root, owner);
            } else {
                for (String project : projects) {
                    if (stopping.getAsBoolean()) { break; }
                    Path root = projectFolder(host, project, folder, path, missing);
                    if (root != null) { candidates.putIfAbsent(root.toAbsolutePath().normalize(), project); }
                }
            }
            for (var candidate : candidates.entrySet()) {
                if (!include.wildcard()) { roots.putIfAbsent(candidate.getKey(), candidate.getValue()); continue; }
                Path base = candidate.getKey();
                String refused = baseRefusal(base, rules);
                if (refused != null) {
                    missing.add(base + ": " + include.line() + " (" + refused + ")");
                } else if (expand(include, base, rules, stopping, ignored, new Unreadable(missing, incomplete),
                    dir -> roots.putIfAbsent(dir, candidate.getValue())) == 0) {
                    missing.add(base + ": " + include.line() + " (no matching folder)");
                }
            }
        }
        var searched = new ArrayList<String>();
        var files = new LinkedHashMap<Path, FileEntry>();
        var realRoots = new HashSet<Path>();
        int[] otherKind = {0};
        // Stops before the next root once stopping is requested.
        for (var it = roots.entrySet().iterator(); it.hasNext() && !stopping.getAsBoolean();) {
            var entry = it.next();
            Path folder = entry.getKey();
            try {
                if (!walkableRoot(folder, missing, realRoots)) { continue; }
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
                            String reason = walkRefusal(dir, attrs);
                            if (reason == null) {
                                // An indexed folder itself is never ignored: a +: line beats a -: line above it.
                                if (dir.equals(folder) || rules.ignoredBy(folder, dir, true) == null) { return FileVisitResult.CONTINUE; }
                                ignored[0]++;
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            missing.add(dir + " (" + reason + ")");
                        } catch (IOException | SecurityException e) {
                            failed(dir, e);
                        }
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path path, IOException e) { return failed(path, e); }
                    @Override public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                        if (e != null) { return failed(dir, e); }
                        return stopping.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
                        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                        boolean markdown = name.endsWith(".md") || name.endsWith(".markdown");
                        boolean allowed = source == Source.documentation ? markdown : name.endsWith(".feature");
                        if (source == Source.documentation ? name.endsWith(".feature") : markdown) { otherKind[0]++; }
                        if (allowed && rules.ignoredBy(folder, file, false) != null) { ignored[0]++; return FileVisitResult.CONTINUE; }
                        try {
                            if (linked(file, attrs)) { missing.add(file + " (linked entry)"); }
                            else if (allowed && readable(attrs)) {
                                // Windows directory enumeration can return stale hard-link size/mtime.
                                // Use the same path-based attributes as all later checks.
                                var current = attributes(file);
                                if (linked(file, current)) { missing.add(file + " (linked entry)"); }
                                else if (readable(current)) {
                                    files.putIfAbsent(file, new FileEntry(source, entry.getValue(), folder, file,
                                        current.size(), current.lastModifiedTime(), attrs.isOther() || current.isOther()));
                                }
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
        String stamp = scanStamp(searched, missing, sorted);
        return new Scan(sorted, List.copyOf(searched), List.copyOf(missing), List.copyOf(incomplete), stamp, otherKind[0], ignored[0]);
    }

    /** The folder a relative +: line names in a project; null, with the reason added to missing, when it cannot be resolved. */
    private static Path projectFolder(SemanticHost host, String project, String folder, Path path, List<String> missing) {
        try {
            Path location = host.projectRoot(project);
            if (location == null) {
                missing.add(project + "/" + folder + " (project location unavailable)");
                return null;
            }
            return location.resolve(path);
        } catch (RuntimeException e) {
            missing.add(project + "/" + folder + " (" + cause(e) + ")");
            return null;
        }
    }

    /** Whether a root is walked: not excluded, a directory, and not already walked under another name; adds why not to missing. */
    private static boolean walkableRoot(Path folder, List<String> missing, Set<Path> realRoots) throws IOException {
        String exclusion = exclusion(folder);
        if (exclusion != null) { missing.add(folder + " (" + exclusion + ")"); return false; }
        if (!Files.isDirectory(folder)) {
            // readAttributes distinguishes denial from a missing/non-directory root.
            Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            missing.add(folder + " (not a directory)");
            return false;
        }
        return realRoots.add(folder.toRealPath());
    }

    /** Why a wildcard base is not entered: hidden, linked or ignored by an absolute -: line; null when it is. */
    private static String baseRefusal(Path base, FolderRules rules) {
        try {
            // A drive root carries the hidden attribute on Windows; it is never a hidden folder here.
            if (!Files.isDirectory(base) || base.getParent() == null) { return rulesRefusal(base, rules); }
            String exclusion = exclusion(base);
            if (exclusion != null) { return exclusion; }
        } catch (IOException | SecurityException e) { return null; }
        return rulesRefusal(base, rules);
    }
    private static String rulesRefusal(Path base, FolderRules rules) {
        String ignore = rules.rootIgnoredBy(base);
        return ignore == null ? null : "ignored by " + ignore;
    }

    /** Where a scan reports what it could not read: the reasons, and the folders whose results are incomplete. */
    private record Unreadable(List<String> missing, List<Path> incomplete) {}
    /** Adds the folders under {@code base} that a wildcard +: line selects; ignored and hidden folders are not entered.
     * An unreadable folder on the way is incomplete, so its earlier results are kept. */
    private static int expand(FolderRules.Include include, Path base, FolderRules rules, java.util.function.BooleanSupplier stopping,
        int[] ignored, Unreadable unreadable, java.util.function.Consumer<Path> add) {
        List<String> missing = unreadable.missing();
        List<Path> incomplete = unreadable.incomplete();
        int[] found = {0};
        int depth = include.depth();
        try {
            Files.walkFileTree(base, new SimpleFileVisitor<Path>() {
                private FileVisitResult failed(Path path, IOException e) {
                    missing.add(path + " (" + cause(e) + ")");
                    incomplete.add(path.toAbsolutePath().normalize());
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
                    if (dir.equals(base)) { return FileVisitResult.CONTINUE; }
                    if (excluded(dir) || linked(dir, attrs)) { return FileVisitResult.SKIP_SUBTREE; }
                    if (rules.ignoredBy(base, dir, true) != null) { ignored[0]++; return FileVisitResult.SKIP_SUBTREE; }
                    String relative = FolderRules.separators(base.relativize(dir).toString());
                    if (include.below().matcher(relative).matches()) { add.accept(dir.toAbsolutePath().normalize()); found[0]++; return FileVisitResult.SKIP_SUBTREE; }
                    return dir.getNameCount() - base.getNameCount() >= depth ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFileFailed(Path file, IOException e) {
                    // A deleted entry is gone, not unreadable; a file is never a match. Only an unreadable folder hides one.
                    if (e instanceof NoSuchFileException || Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { return FileVisitResult.CONTINUE; }
                    return failed(file, e);
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                    return e == null ? FileVisitResult.CONTINUE : failed(dir, e);
                }
            });
        } catch (NoSuchFileException e) { /* A missing base finds nothing; reported as no matching folder. */ }
        catch (IOException | SecurityException e) {
            missing.add(base + " (" + cause(e) + ")");
            incomplete.add(base.toAbsolutePath().normalize());
        }
        return found[0];
    }
    private static String scanStamp(List<String> searched, List<String> missing, List<FileEntry> files) {
        return SemanticHash.text(searched + "\n" + missing + "\n" + files.stream().map(FileEntry::stamp).toList());
    }
    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }
    private static boolean excluded(Path dir) throws IOException {
        String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
        return name.startsWith(".") || name.equalsIgnoreCase("node_modules") || Files.isHidden(dir);
    }
    /** Why the walk does not enter a directory: hidden or excluded, or linked; null when it does. */
    private static String walkRefusal(Path dir, BasicFileAttributes attrs) throws IOException {
        if (excluded(dir)) { return "hidden or excluded directory"; }
        return linked(dir, attrs) ? "linked directory" : null;
    }
    static boolean linked(Path path, BasicFileAttributes attrs) throws IOException {
        return attrs.isSymbolicLink() || attrs.isOther() &&
            !path.toRealPath(LinkOption.NOFOLLOW_LINKS).equals(path.toRealPath());
    }
    private static String exclusion(Path path) throws IOException {
        Path link = linkOnTheWay(path);
        if (link != null) { return "linked entry: " + link; }
        return excluded(path) ? "hidden or excluded directory" : null;
    }
    /** The first symlink or redirected reparse point from the root down to {@code path}, or null. */
    static Path linkOnTheWay(Path path) throws IOException {
        return linkOnTheWay(path, FolderCorpus::attributes);
    }
    private static Path linkOnTheWay(Path path, AttributeReader reader) throws IOException {
        var ancestors = new ArrayList<Path>();
        for (Path p = path; p != null; p = p.getParent()) { ancestors.add(p); }
        Collections.reverse(ancestors);
        for (Path p : ancestors) {
            if (linked(p, reader.read(p))) { return p; }
        }
        return null;
    }
    static FileEntry checkedFile(Source source, Path path) throws IOException {
        return checkedFile(source, path, FolderCorpus::attributes);
    }
    static FileEntry checkedFile(Source source, Path path, AttributeReader reader) throws IOException {
        Path file = path.toAbsolutePath().normalize();
        var attrs = reader.read(file);
        if (!readable(attrs) || linkOnTheWay(file, reader) != null) { return null; }
        return new FileEntry(source, "", file.getParent(), file, attrs.size(), attrs.lastModifiedTime(), attrs.isOther());
    }
    static String cause(Throwable e) {
        String prefix = "";
        if (e instanceof FileSystemException fs && fs.getReason() != null) {
            String reason = fs.getReason().toLowerCase(Locale.ROOT);
            if (reason.contains("sharing violation") || reason.contains("lock violation")
                || reason.contains("error_sharing_violation") || reason.contains("error_lock_violation")
                || reason.contains("being used by another process") || reason.contains("in use by another process")
                || reason.contains("locked by another process") || reason.contains("another process has locked")
                || reason.contains("\u0437\u0430\u043d\u044f\u0442 \u0434\u0440\u0443\u0433\u0438\u043c \u043f\u0440\u043e\u0446\u0435\u0441\u0441\u043e\u043c")
                || reason.contains("\u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u043d\u0430 \u0434\u0440\u0443\u0433\u0438\u043c \u043f\u0440\u043e\u0446\u0435\u0441\u0441\u043e\u043c")) {
                prefix = "sharing or lock violation: ";
            }
        }
        return prefix + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
    /** A separate directory cache per check phase; no cache survives a run.
     * The scan has already validated ancestors above the configured root. */
    @FunctionalInterface
    interface AttributeReader { BasicFileAttributes read(Path path) throws IOException; }

    static final class Checks {
        private final AttributeReader attrs;
        Checks() { this(FolderCorpus::attributes); }
        Checks(AttributeReader attrs) { this.attrs = attrs; }
        private record Directory(Path root, Path path) {}
        private final Map<Directory, String> directories = new HashMap<>();

        private String directoryProblem(Path root, Path path) {
            var key = new Directory(root, path);
            String cached = directories.get(key);
            if (cached != null) { return cached; }
            String problem = path.equals(root) ? "" : directoryProblem(root, path.getParent());
            if (problem.isEmpty()) {
                try {
                    var actual = attrs.read(path);
                    if (linked(path, actual) || excluded(path) || !actual.isDirectory()) {
                        problem = "entry changed to excluded or linked path: " + path;
                    }
                } catch (IOException | SecurityException e) { problem = cause(e); }
            }
            directories.put(key, problem);
            return problem;
        }
        String recheck(FileEntry entry) {
            String problem = directoryProblem(entry.folder(), entry.file().getParent());
            if (!problem.isEmpty()) { return problem; }
            try {
                var actual = attrs.read(entry.file());
                if (linked(entry.file(), actual) || !readable(actual)) {
                    return "entry changed to excluded or linked path";
                }
                if (actual.size() != entry.size() || !actual.lastModifiedTime().equals(entry.mtime())) {
                    return FILE_CHANGED_DURING_INDEXING;
                }
                return "";
            } catch (IOException | SecurityException e) { return cause(e); }
        }
    }
    static boolean transientProblem(String problem) {
        return problem.startsWith(FILE_CHANGED_DURING_INDEXING) || problem.startsWith("entry changed to ")
            || problem.startsWith("NoSuchFileException") || problem.startsWith("sharing or lock violation: ");
    }
    static boolean policyRejection(String problem) {
        return "oversize".equals(problem) || "decode failure".equals(problem);
    }
    @FunctionalInterface
    interface Opener {
        java.io.InputStream open(Path file, OpenOption... options) throws IOException;
    }
    static String recheck(FileEntry entry) { return new Checks().recheck(entry); }
    static Content read(FileEntry entry) throws IOException {
        return read(entry, new Checks(), new Checks(), Files::newInputStream);
    }
    static Content read(FileEntry entry, Checks before, Checks after, Opener opener) throws IOException {
        String problem = before.recheck(entry);
        if (!problem.isEmpty()) { return new Content("", "", problem); }
        int limit = maxBytes(entry.source());
        if (entry.size() > limit) { return new Content("", "", "oversize"); }
        byte[] bytes;
        // NOFOLLOW_LINKS opens the reparse point itself on Windows, bypassing
        // cloud/dedup filters. The accepted nonredirecting isOther entry needs
        // an ordinary open, with the same post-read link/stamp validation.
        try (var in = entry.other() ? opener.open(entry.file()) : opener.open(entry.file(), LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(limit + 1);
        } catch (IOException | SecurityException e) { return new Content("", "", cause(e)); }
        problem = after.recheck(entry);
        if (!problem.isEmpty()) { return new Content("", "", problem); }
        if (bytes.length != entry.size()) { return new Content("", "", FILE_CHANGED_DURING_INDEXING); }
        if (bytes.length > 0) {
            boolean allNul = true;
            for (byte b : bytes) {
                if (b != 0) { allNul = false; break; }
            }
            if (allNul) { return new Content("", "", "unreadable placeholder"); }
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
