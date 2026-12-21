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
        var missing = new ArrayList<String>();
        var incomplete = new ArrayList<Path>();
        var unreadable = new Unreadable(missing, incomplete);
        var rules = FolderRules.parse(folders);
        int[] ignored = {0};
        var roots = selectedRoots(host, projects, rules, stopping, unreadable, ignored);
        var searched = new ArrayList<String>();
        var files = new LinkedHashMap<Path, FileEntry>();
        var realRoots = new HashSet<Path>();
        int[] otherKind = {0};
        var walk = new WalkState(source, rules, stopping, unreadable, files, ignored, otherKind);
        // Stops before the next root once stopping is requested.
        for (var it = roots.entrySet().iterator(); it.hasNext() && !stopping.getAsBoolean();) {
            var entry = it.next();
            Path folder = entry.getKey();
            try {
                if (!walkableRoot(folder, missing, realRoots)) { continue; }
                searched.add(folder.toString());
                walker.walk(folder, new RootVisitor(walk, folder, entry.getValue()));
            } catch (NoSuchFileException e) { missing.add(folder + " (" + cause(e) + ")"); }
            catch (IOException | SecurityException e) { missing.add(folder + " (" + cause(e) + ")"); incomplete.add(folder); }
        }
        var sorted = files.values().stream().sorted(Comparator.comparing(f -> f.file().toString())).toList();
        missing.sort(String::compareTo);
        String stamp = scanStamp(searched, missing, sorted);
        return new Scan(sorted, List.copyOf(searched), List.copyOf(missing), List.copyOf(incomplete), stamp, otherKind[0], ignored[0]);
    }

    /** The folders the +: lines select, in order, each with its owning project ("" for an absolute folder outside the projects). */
    private static Map<Path, String> selectedRoots(SemanticHost host, List<String> projects, FolderRules rules,
        java.util.function.BooleanSupplier stopping, Unreadable unreadable, int[] ignored) {
        var roots = new LinkedHashMap<Path, String>();
        for (var include : rules.includes) {
            String folder = include.base();
            Path path;
            try { path = Path.of(folder); }
            catch (InvalidPathException e) { unreadable.missing().add(include.line() + " (invalid path)"); continue; }
            var candidates = path.isAbsolute() ? absoluteCandidate(host, projects, path)
                : projectCandidates(host, projects, folder, path, stopping, unreadable.missing());
            addRoots(roots, include, candidates, rules, stopping, ignored, unreadable);
        }
        return roots;
    }

    /** An absolute +: line's folder with the first project whose location holds it, or "" when none does. */
    private static Map<Path, String> absoluteCandidate(SemanticHost host, List<String> projects, Path path) {
        Path root = path.toAbsolutePath().normalize();
        var candidates = new LinkedHashMap<Path, String>();
        candidates.put(root, owner(host, projects, root));
        return candidates;
    }

    /** The first project whose location holds {@code root}, or "" when none does. */
    private static String owner(SemanticHost host, List<String> projects, Path root) {
        for (String project : projects) {
            try {
                Path location = host.projectRoot(project);
                if (location != null && root.startsWith(location.toAbsolutePath().normalize())) { return project; }
            } catch (RuntimeException unavailable) { /* Outside known project roots. */ }
        }
        return "";
    }

    /** A relative +: line's folder in each project that resolves it, until stopping is requested. */
    private static Map<Path, String> projectCandidates(SemanticHost host, List<String> projects, String folder, Path path,
        java.util.function.BooleanSupplier stopping, List<String> missing) {
        var candidates = new LinkedHashMap<Path, String>();
        for (String project : projects) {
            if (stopping.getAsBoolean()) { break; }
            Path root = projectFolder(host, project, folder, path, missing);
            if (root != null) { candidates.putIfAbsent(root.toAbsolutePath().normalize(), project); }
        }
        return candidates;
    }

    /** Adds a +: line's candidate folders to the roots: each one itself, or the folders its wildcard selects under it. */
    private static void addRoots(Map<Path, String> roots, FolderRules.Include include, Map<Path, String> candidates, FolderRules rules,
        java.util.function.BooleanSupplier stopping, int[] ignored, Unreadable unreadable) {
        for (var candidate : candidates.entrySet()) {
            if (!include.wildcard()) { roots.putIfAbsent(candidate.getKey(), candidate.getValue()); continue; }
            Path base = candidate.getKey();
            String refused = baseRefusal(base, rules);
            if (refused != null) {
                unreadable.missing().add(base + ": " + include.line() + " (" + refused + ")");
            } else if (expand(include, base, rules, stopping, ignored, unreadable,
                dir -> roots.putIfAbsent(dir, candidate.getValue())) == 0) {
                unreadable.missing().add(base + ": " + include.line() + " (no matching folder)");
            }
        }
    }

    /** What the walks of one scan share: the source and rules they apply, and where they record files, skips and failures. */
    private static final class WalkState {
        private final Source source;
        private final FolderRules rules;
        private final java.util.function.BooleanSupplier stopping;
        private final Unreadable unreadable;
        private final Map<Path, FileEntry> files;
        private final int[] ignored;
        private final int[] otherKind;

        WalkState(Source source, FolderRules rules, java.util.function.BooleanSupplier stopping, Unreadable unreadable,
            Map<Path, FileEntry> files, int[] ignored, int[] otherKind) {
            this.source = source;
            this.rules = rules;
            this.stopping = stopping;
            this.unreadable = unreadable;
            this.files = files;
            this.ignored = ignored;
            this.otherKind = otherKind;
        }
    }

    /** Walks one root: records its files of the source's kind and counts the other kind; ignored entries are skipped. */
    private static final class RootVisitor extends SimpleFileVisitor<Path> {
        private final WalkState walk;
        private final Path folder;
        private final String project;

        RootVisitor(WalkState walk, Path folder, String project) {
            this.walk = walk;
            this.folder = folder;
            this.project = project;
        }

        private FileVisitResult failed(Path path, Throwable e) {
            walk.unreadable.missing().add(path + " (" + cause(e) + ")");
            walk.unreadable.incomplete().add(path);
            return walk.stopping.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            if (walk.stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
            try {
                String reason = walkRefusal(dir, attrs);
                if (reason == null) {
                    // An indexed folder itself is never ignored: a +: line beats a -: line above it.
                    if (dir.equals(folder) || walk.rules.ignoredBy(folder, dir, true) == null) { return FileVisitResult.CONTINUE; }
                    walk.ignored[0]++;
                    return FileVisitResult.SKIP_SUBTREE;
                }
                walk.unreadable.missing().add(dir + " (" + reason + ")");
            } catch (IOException | SecurityException e) {
                failed(dir, e);
            }
            return FileVisitResult.SKIP_SUBTREE;
        }
        @Override public FileVisitResult visitFileFailed(Path path, IOException e) { return failed(path, e); }
        @Override public FileVisitResult postVisitDirectory(Path dir, IOException e) {
            if (e != null) { return failed(dir, e); }
            return walk.stopping.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            if (walk.stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean markdown = name.endsWith(".md") || name.endsWith(".markdown");
            boolean allowed = walk.source == Source.documentation ? markdown : name.endsWith(".feature");
            if (walk.source == Source.documentation ? name.endsWith(".feature") : markdown) { walk.otherKind[0]++; }
            if (allowed && walk.rules.ignoredBy(folder, file, false) != null) { walk.ignored[0]++; return FileVisitResult.CONTINUE; }
            try {
                if (linked(file, attrs)) { walk.unreadable.missing().add(file + " (linked entry)"); }
                else if (allowed && readable(attrs)) { addFile(file, attrs); }
            } catch (IOException | SecurityException e) { return failed(file, e); }
            return FileVisitResult.CONTINUE;
        }
        /** Why the walk does not enter a directory: hidden or excluded, or linked; null when it does. */
        private static String walkRefusal(Path dir, BasicFileAttributes attrs) throws IOException {
            if (excluded(dir)) { return "hidden or excluded directory"; }
            return linked(dir, attrs) ? "linked directory" : null;
        }
        /** Records an allowed file by the attributes read through its path. */
        private void addFile(Path file, BasicFileAttributes attrs) throws IOException {
            // Windows directory enumeration can return stale hard-link size/mtime.
            // Use the same path-based attributes as all later checks.
            var current = attributes(file);
            if (linked(file, current)) { walk.unreadable.missing().add(file + " (linked entry)"); }
            else if (readable(current)) {
                walk.files.putIfAbsent(file, new FileEntry(walk.source, project, folder, file,
                    current.size(), current.lastModifiedTime(), attrs.isOther() || current.isOther()));
            }
        }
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
        var visitor = new ExpandVisitor(include, base, rules, stopping, ignored, unreadable, add);
        try {
            Files.walkFileTree(base, visitor);
        } catch (NoSuchFileException e) { /* A missing base finds nothing; reported as no matching folder. */ }
        catch (IOException | SecurityException e) {
            unreadable.missing().add(base + " (" + cause(e) + ")");
            unreadable.incomplete().add(base.toAbsolutePath().normalize());
        }
        return visitor.found;
    }

    /** Walks a wildcard base and adds the folders its +: line matches, down to the line's depth; counts the matches. */
    private static final class ExpandVisitor extends SimpleFileVisitor<Path> {
        private final FolderRules.Include include;
        private final Path base;
        private final FolderRules rules;
        private final java.util.function.BooleanSupplier stopping;
        private final int[] ignored;
        private final Unreadable unreadable;
        private final java.util.function.Consumer<Path> add;
        private final int depth;
        private int found;

        ExpandVisitor(FolderRules.Include include, Path base, FolderRules rules, java.util.function.BooleanSupplier stopping,
            int[] ignored, Unreadable unreadable, java.util.function.Consumer<Path> add) {
            this.include = include;
            this.base = base;
            this.rules = rules;
            this.stopping = stopping;
            this.ignored = ignored;
            this.unreadable = unreadable;
            this.add = add;
            this.depth = include.depth();
        }

        private FileVisitResult failed(Path path, IOException e) {
            unreadable.missing().add(path + " (" + cause(e) + ")");
            unreadable.incomplete().add(path.toAbsolutePath().normalize());
            return FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
            if (stopping.getAsBoolean()) { return FileVisitResult.TERMINATE; }
            if (dir.equals(base)) { return FileVisitResult.CONTINUE; }
            if (excluded(dir) || linked(dir, attrs)) { return FileVisitResult.SKIP_SUBTREE; }
            if (rules.ignoredBy(base, dir, true) != null) { ignored[0]++; return FileVisitResult.SKIP_SUBTREE; }
            String relative = FolderRules.separators(base.relativize(dir).toString());
            if (include.below().matcher(relative).matches()) { add.accept(dir.toAbsolutePath().normalize()); found++; return FileVisitResult.SKIP_SUBTREE; }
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
    /** Whether the bytes are a non-empty run of NULs: an unreadable placeholder. */
    private static boolean placeholder(byte[] bytes) {
        if (bytes.length == 0) { return false; }
        for (byte b : bytes) {
            if (b != 0) { return false; }
        }
        return true;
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
        if (placeholder(bytes)) { return new Content("", "", "unreadable placeholder"); }
        String hash;
        try { hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            return new Content(hash, text.startsWith("\uFEFF") ? text.substring(1) : text, "");
        } catch (java.nio.charset.CharacterCodingException e) { return new Content(hash, "", "decode failure"); }
    }
}
