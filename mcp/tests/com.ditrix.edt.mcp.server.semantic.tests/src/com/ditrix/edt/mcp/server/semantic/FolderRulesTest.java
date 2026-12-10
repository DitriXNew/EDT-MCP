// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

public class FolderRulesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static SemanticHost host(Path project) {
        return (SemanticHost) java.lang.reflect.Proxy.newProxyInstance(SemanticHost.class.getClassLoader(),
            new Class<?>[] {SemanticHost.class}, (object, method, args) -> {
                if ("projectRoot".equals(method.getName())) { return project; }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    private static boolean ignored(String pattern, String relative, boolean directory) {
        var rules = FolderRules.parse(List.of("root", "-:" + pattern));
        Path root = Path.of("root").toAbsolutePath();
        return rules.ignoredBy(root, root.resolve(relative), directory) != null;
    }

    @Test public void gitignorePatternSemantics() {
        // No slash: a name at any depth.
        assertTrue(ignored("External", "External", true));
        assertTrue(ignored("External", "a/b/External", true));
        assertTrue(ignored("External", "a/External", false));
        assertFalse(ignored("External", "a/ExternalData", true));
        // A trailing slash: only a folder.
        assertTrue(ignored("External/", "a/External", true));
        assertFalse(ignored("External/", "a/External", false));
        // A leading or inner slash anchors at the indexed folder.
        assertTrue(ignored("/External", "External", true));
        assertFalse(ignored("/External", "a/External", true));
        assertTrue(ignored("Internal/_9600*", "Internal/_9600 Smoke", true));
        assertFalse(ignored("Internal/_9600*", "x/Internal/_9600 Smoke", true));
        // * and ? stay within a name; ** crosses folders.
        assertTrue(ignored("Import*.feature", "External/ImportData.feature", false));
        assertFalse(ignored("a/*.feature", "a/b/c.feature", false));
        assertTrue(ignored("a/**/c.feature", "a/b/x/c.feature", false));
        assertTrue(ignored("a/**/c.feature", "a/c.feature", false));
        assertTrue(ignored("**/c.feature", "a/b/c.feature", false));
        assertTrue(ignored("a/**", "a/b/c.feature", false));
        assertTrue(ignored("file?.md", "file1.md", false));
        assertFalse(ignored("file?.md", "file12.md", false));
        assertTrue(ignored("file[0-9].md", "file7.md", false));
        assertFalse(ignored("file[!0-9].md", "file7.md", false));
        assertEquals(java.io.File.separatorChar == '\\', ignored("external", "a/External", true));
        // Class members are literals for the regex engine, and a class never matches '/'.
        assertTrue(ignored("test[[]1].feature", "test[1].feature", false));
        assertTrue(ignored("a[]x]b", "a]b", false));
        assertTrue(ignored("a[&&]b", "a&b", false));
        assertTrue(ignored("a[!x]b.feature", "ayb.feature", false));
        assertFalse(ignored("a[!x]b.feature", "a/b.feature", false));
        assertFalse(ignored("a[/]b", "a/b", false));
    }

    private static boolean escaped(String glob, String path) {
        return java.util.regex.Pattern.matches(FolderRules.regex(glob, true), path);
    }

    @Test public void aBackslashEscapesWhereItIsNoSeparator() {
        assertTrue(escaped("test[a\\-z].feature", "test-.feature"));
        assertTrue(escaped("test[a\\-z].feature", "testz.feature"));
        assertFalse(escaped("test[a\\-z].feature", "testb.feature"));
        assertTrue(escaped("a[\\]x]b", "a]b"));
        assertTrue(escaped("a[\\d]", "ad"));
        assertFalse(escaped("a[\\d]", "a1"));
        assertTrue(escaped("\\*.md", "*.md"));
        assertFalse(escaped("\\*.md", "a.md"));
        // Without escapes (Windows) the same pattern keeps its range.
        assertTrue(java.util.regex.Pattern.matches(FolderRules.regex("file[0-9].md", false), "file7.md"));
    }

    @Test public void aWildcardUnderADriveRootKeepsTheRoot() {
        assertEquals("D:/", FolderRules.parse(List.of("+:D:/*")).includes.get(0).base());
        // A backslash separates folders only on Windows; elsewhere it is an escape.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\');
        var rules = FolderRules.parse(List.of("+:D:\\*", "+:D:\\**\\Smoke", "+:D:\\a\\*"));
        assertEquals(List.of("D:/", "D:/", "D:/a"),
            rules.includes.stream().map(FolderRules.Include::base).collect(Collectors.toList()));
    }

    @Test public void theEditorShowsEachStoredLineWhole() {
        String separator = java.io.File.pathSeparator;
        assertEquals("docs\n+:wiki\n-:External/",
            FolderRules.editorText("docs" + separator + "+:wiki" + separator + "-:External/"));
    }

    @Test public void linesAreFoldersOrIgnoresAndBarePathsStayFolders() {
        var rules = FolderRules.parse(List.of(" docs ", "+: D:\\wiki ", "-:External/", "-:", "+:features/*/Smoke*"));
        assertEquals(List.of("docs", "D:\\wiki", "features"),
            rules.includes.stream().map(FolderRules.Include::base).collect(Collectors.toList()));
        assertFalse(rules.includes.get(0).wildcard());
        assertTrue(rules.includes.get(2).wildcard());
        assertEquals(2, rules.includes.get(2).depth());
        assertEquals(List.of("-:External/"), rules.ignores.stream().map(FolderRules.Ignore::line).collect(Collectors.toList()));
    }

    @Test public void storedLinesKeepTheirPrefixOnEveryPathSeparator() {
        String separator = java.io.File.pathSeparator;
        assertEquals(List.of("docs", "-:External", "+:a"), FolderRules.split("docs" + separator + "-:External" + separator + "+:a"));
        if (":".equals(separator)) {
            assertEquals(List.of("/srv/docs", "-:External"), FolderRules.split("/srv/docs:-:External"));
        }
    }

    @Test public void scanSkipsIgnoredFilesAndFoldersButKeepsAnExplicitFolder() throws Exception {
        Path root = temp.newFolder("features").toPath();
        Files.createDirectories(root.resolve("External/Landed"));
        Files.createDirectories(root.resolve("Internal/_9600 Old"));
        Files.writeString(root.resolve("External/Data.feature"), "Feature: a");
        Files.writeString(root.resolve("External/Landed/Cost.feature"), "Feature: b");
        Files.writeString(root.resolve("Internal/_9600 Old/Old.feature"), "Feature: c");
        Files.writeString(root.resolve("Internal/ImportItems.feature"), "Feature: d");
        Files.writeString(root.resolve("Internal/Sales.feature"), "Feature: e");
        var scan = FolderCorpus.scan(host(null), List.of("P"), Source.tests, List.of(root.toString(), "-:External/",
            "-:Internal/_9600*", "-:**/Import*.feature", "+:" + root.resolve("External/Landed")));
        assertEquals(List.of("Cost.feature", "Sales.feature"),
            scan.files().stream().map(f -> f.file().getFileName().toString()).sorted().collect(Collectors.toList()));
        assertEquals("External/, _9600 Old/ and ImportItems.feature", 3, scan.ignored());
        assertTrue(scan.missing().toString(), scan.missing().isEmpty());
    }

    @Test public void wildcardFolderLinesAddEveryMatchingFolder() throws Exception {
        Path project = temp.newFolder("project").toPath();
        for (String dir : List.of("features/A/Smoke", "features/B/Smoke", "features/B/Other", "features/.hidden/Smoke")) {
            Files.createDirectories(project.resolve(dir));
            Files.writeString(project.resolve(dir).resolve("t.feature"), "Feature: x");
        }
        var scan = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features/*/Smoke", "-:B/"));
        assertEquals(List.of(project.resolve("features/A/Smoke").toString()), scan.searched());
        assertEquals("B is ignored while expanding the wildcard", 1, scan.ignored());
        var deep = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("features/**/Other"));
        assertEquals(List.of(project.resolve("features/B/Other").toString()), deep.searched());
        var none = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("features/*/Nothing"));
        assertTrue(none.missing().toString(), none.missing().stream().anyMatch(m -> m.contains("no matching folder")));
    }

    @Test public void aWildcardBaseThatIsHiddenOrIgnoredIsNotEntered() throws Exception {
        Path project = temp.newFolder("based").toPath();
        for (String dir : List.of(".hidden/Smoke", "features/Smoke")) {
            Files.createDirectories(project.resolve(dir));
            Files.writeString(project.resolve(dir).resolve("t.feature"), "Feature: x");
        }
        var hidden = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:.hidden/*"));
        assertTrue(hidden.searched().toString(), hidden.searched().isEmpty());
        assertTrue(hidden.missing().toString(), hidden.missing().stream().anyMatch(m -> m.contains("hidden or excluded directory")));
        String features = project.resolve("features").toString();
        var ignoredBase = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features/*", "-:" + features + "/"));
        assertTrue(ignoredBase.searched().toString(), ignoredBase.searched().isEmpty());
        assertTrue(ignoredBase.missing().toString(), ignoredBase.missing().stream().anyMatch(m -> m.contains("ignored by -:")));
        // A plain +: line still beats a -: line above it.
        var plain = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features", "-:" + features + "/"));
        assertEquals(List.of(features), plain.searched());
    }

    @Test public void aBackslashInANameIsMatchedAsItselfWhereItIsNoSeparator() throws Exception {
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        Path root = temp.newFolder("names").toPath();
        Files.writeString(root.resolve("a\\b.feature"), "Feature: a");
        Files.writeString(root.resolve("c.feature"), "Feature: c");
        var scan = FolderCorpus.scan(host(null), List.of("P"), Source.tests, List.of(root.toString(), "-:a\\\\b.feature"));
        assertEquals(List.of("c.feature"), scan.files().stream().map(f -> f.file().getFileName().toString()).collect(Collectors.toList()));
        assertEquals(1, scan.ignored());
        // The indexed location keeps the name, so a hit opens the right file.
        var kept = FolderCorpus.scan(host(null), List.of("P"), Source.tests, List.of(root.toString()));
        assertTrue(kept.files().stream().map(FolderCorpus.FileEntry::relative).collect(Collectors.toList()).contains("a\\b.feature"));
        // A wildcard line's literal base decodes its escapes.
        Files.createDirectories(root.resolve("x\\y/Smoke"));
        Files.writeString(root.resolve("x\\y/Smoke/t.feature"), "Feature: t");
        var based = FolderCorpus.scan(host(null), List.of("P"), Source.tests, List.of("+:" + root.resolve("x\\\\y") + "/*"));
        assertEquals(List.of(root.resolve("x\\y/Smoke").toString()), based.searched());
    }

    @Test public void theCheckSummaryCountsWhatTheLinesSelect() throws Exception {
        Path root = temp.newFolder("checked").toPath();
        Files.createDirectories(root.resolve("External"));
        Files.writeString(root.resolve("a.feature"), "Feature: a");
        Files.writeString(root.resolve("b.feature"), "Feature: b");
        Files.writeString(root.resolve("External/c.feature"), "Feature: c");
        String absent = root.resolve("absent").toString();
        var scan = FolderCorpus.scan(host(null), List.of("P"), Source.tests, List.of(root.toString(), absent, "-:External/"));
        assertEquals(UiMessages.text("checkFound", 2, 1) + "; " + UiMessages.text("briefIgnored", 1) + "; "
            + UiMessages.text("checkProblems", 1, scan.missing().get(0)), SemanticPreferencePage.checkSummary(scan, Source.tests));
        assertTrue(scan.missing().get(0), scan.missing().get(0).startsWith(absent));
    }

    @Test public void aDeletedWildcardBaseIsGoneNotIncomplete() throws Exception {
        Path project = temp.newFolder("gone").toPath();
        Files.createDirectories(project.resolve("features/A"));
        Files.writeString(project.resolve("features/A/t.feature"), "Feature: x");
        assertEquals(1, FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features/*")).files().size());
        Files.delete(project.resolve("features/A/t.feature"));
        Files.delete(project.resolve("features/A"));
        Files.delete(project.resolve("features"));
        var scan = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features/*"));
        assertTrue(scan.incomplete().toString(), scan.incomplete().isEmpty());
        assertTrue(scan.missing().toString(), scan.missing().stream().anyMatch(m -> m.contains("no matching folder")));
    }

    @Test public void anUnreadableFolderDuringExpansionMarksItsSubtreeIncomplete() throws Exception {
        Path project = temp.newFolder("denied").toPath();
        Path locked = project.resolve("features/A");
        Files.createDirectories(locked.resolve("Smoke"));
        Files.writeString(locked.resolve("Smoke/t.feature"), "Feature: x");
        Runnable restore = deny(locked);
        try {
            org.junit.Assume.assumeFalse("the folder stays readable here", Files.isReadable(locked) && canList(locked));
            var scan = FolderCorpus.scan(host(project), List.of("P"), Source.tests, List.of("+:features/*/Smoke"));
            assertTrue(scan.incomplete().toString(), scan.incomplete().stream().anyMatch(p -> locked.toAbsolutePath().normalize().startsWith(p)));
            assertTrue(scan.missing().toString(), scan.missing().stream().anyMatch(m -> m.startsWith(locked.toString())));
        } finally {
            restore.run();
        }
    }

    private static boolean canList(Path dir) {
        try (var entries = Files.list(dir)) { entries.count(); return true; } catch (Exception e) { return false; }
    }

    /** Denies listing {@code dir}; the returned action restores it. */
    private static Runnable deny(Path dir) throws Exception {
        var acl = Files.getFileAttributeView(dir, java.nio.file.attribute.AclFileAttributeView.class);
        if (acl != null) {
            var before = acl.getAcl();
            var owner = Files.getOwner(dir);
            var denied = java.nio.file.attribute.AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.DENY)
                .setPrincipal(owner).setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA).build();
            var entries = new java.util.ArrayList<java.nio.file.attribute.AclEntry>();
            entries.add(denied);
            entries.addAll(before);
            acl.setAcl(entries);
            return () -> { try { acl.setAcl(before); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); } };
        }
        var posix = Files.getPosixFilePermissions(dir);
        Files.setPosixFilePermissions(dir, java.util.Set.of());
        return () -> { try { Files.setPosixFilePermissions(dir, posix); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); } };
    }
}
