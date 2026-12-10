// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

public class FolderCorpusTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static SemanticHost host() {
        return (SemanticHost) java.lang.reflect.Proxy.newProxyInstance(SemanticHost.class.getClassLoader(),
            new Class<?>[] {SemanticHost.class}, (object, method, args) -> {
                if ("projectRoot".equals(method.getName())) { return null; }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    @Test public void changedAndVanishedEntryArePerFileProblems() throws Exception {
        Path root = temp.newFolder().toPath();
        Path a = Files.writeString(root.resolve("a.md"), "old");
        Path b = Files.writeString(root.resolve("b.md"), "old");
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString()));
        assertEquals(2, scan.files().size());
        Files.writeString(a, "changed longer");
        Files.delete(b);
        assertTrue(FolderCorpus.read(scan.files().get(0)).problem().contains("changed"));
        assertTrue(FolderCorpus.read(scan.files().get(1)).problem().contains("NoSuchFileException"));
    }

    @Test public void nullLocationAndExcludedDirectoryAreCounted() throws Exception {
        Path root = temp.newFolder().toPath();
        Files.createDirectory(root.resolve("node_modules"));
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString(), "relative"));
        assertTrue(scan.missing().toString(), scan.missing().stream().anyMatch(s -> s.contains("project location unavailable")));
        assertTrue(scan.missing().toString(), scan.missing().stream().anyMatch(s -> s.contains("node_modules")));
    }

    @Test public void otherEntriesAreReadOnlyWhereTheyAreReparseFiles() throws Exception {
        Path file = Files.writeString(temp.newFile("pipe.md").toPath(), "content");
        var actual = Files.readAttributes(file, BasicFileAttributes.class);
        // A Linux FIFO/socket/device named *.md reports isOther; opening it can block forever.
        var other = (BasicFileAttributes) java.lang.reflect.Proxy.newProxyInstance(BasicFileAttributes.class.getClassLoader(),
            new Class<?>[] {BasicFileAttributes.class}, (object, method, args) -> {
                if ("isOther".equals(method.getName())) { return true; }
                if ("isRegularFile".equals(method.getName())) { return false; }
                return method.invoke(actual, args);
            });
        assertFalse(FolderCorpus.readable(other, false));
        assertTrue(FolderCorpus.readable(other, true));
        assertTrue(FolderCorpus.readable(actual, false));
        assertEquals(java.io.File.separatorChar == '\\', FolderCorpus.OTHER_FILES);
        if (!FolderCorpus.OTHER_FILES) {
            var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation,
                List.of(file.getParent().toString()), () -> false, (root, visitor) -> visitor.visitFile(file, other));
            assertEquals("a non-Windows special file is never enumerated", 0, scan.files().size());
        }
    }

    @Test public void nonRedirectingOtherAttributeIsNotALink() throws Exception {
        org.junit.Assume.assumeTrue("Reparse files exist only on Windows", FolderCorpus.OTHER_FILES);
        Path file = Files.writeString(temp.newFile("a.md").toPath(), "content");
        var actual = Files.readAttributes(file, BasicFileAttributes.class);
        var attrs = (BasicFileAttributes) java.lang.reflect.Proxy.newProxyInstance(BasicFileAttributes.class.getClassLoader(),
            new Class<?>[] {BasicFileAttributes.class}, (object, method, args) -> {
                if ("isOther".equals(method.getName())) { return true; }
                if ("isRegularFile".equals(method.getName())) { return false; }
                return method.invoke(actual, args);
            });
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation,
            List.of(file.getParent().toString()), () -> false, (root, visitor) -> visitor.visitFile(file, attrs));
        assertEquals(1, scan.files().size());
        var checked = FolderCorpus.checkedFile(Source.documentation, file,
            path -> path.equals(file) ? attrs : Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        assertNotNull("UI file check accepts nonredirecting reparse files", checked);
        assertTrue(checked.other());
        var options = new java.util.ArrayList<OpenOption>();
        assertEquals("content", FolderCorpus.read(scan.files().get(0), new FolderCorpus.Checks(), new FolderCorpus.Checks(),
            (path, opts) -> { options.addAll(List.of(opts)); return Files.newInputStream(path, opts); }).text());
        assertEquals("nonredirecting reparse file must be opened through the filter", List.of(), options);
        var regular = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(file.getParent().toString()));
        assertEquals("content", FolderCorpus.read(regular.files().get(0), new FolderCorpus.Checks(), new FolderCorpus.Checks(),
            (path, opts) -> { options.addAll(List.of(opts)); return Files.newInputStream(path, opts); }).text());
        assertEquals(List.of(LinkOption.NOFOLLOW_LINKS), options);
    }

    @Test public void windowsShortAliasIsNotAConnectionToAnotherDirectory() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temp.newFolder("long folder name").toPath();
        Files.writeString(root.resolve("a.md"), "short alias content");
        Process command = new ProcessBuilder("cmd.exe", "/c", "for %I in (\"" + root
            + "\") do @echo %~sI").redirectErrorStream(true).start();
        String shortName = new String(command.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset()).strip();
        org.junit.Assume.assumeTrue(command.waitFor() == 0 && shortName.contains("~") && Files.isDirectory(Path.of(shortName)));
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(shortName));
        assertEquals(scan.missing().toString(), 1, scan.files().size());
        assertEquals("short alias content", FolderCorpus.read(scan.files().get(0)).text());
    }

    @Test public void windowsJunctionIsExcludedWhenAvailable() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path root = temp.newFolder().toPath();
        Path outside = temp.newFolder().toPath();
        Files.writeString(outside.resolve("outside.md"), "must not read");
        Path junction = root.resolve("junction");
        Process command = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", junction.toString(),
            outside.toString()).redirectErrorStream(true).start();
        command.getInputStream().readAllBytes();
        org.junit.Assume.assumeTrue(command.waitFor() == 0);
        try {
            var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString()));
            assertTrue(scan.files().isEmpty());
            assertTrue(scan.missing().toString(), scan.missing().stream().anyMatch(s -> s.contains("junction") && s.contains("linked")));
        } finally { Files.delete(junction); }
    }

    @Test public void allNulFileIsAnUnreadablePlaceholder() throws Exception {
        Path file = Files.write(temp.newFile("stub.md").toPath(), new byte[1024]);
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(file.getParent().toString()));
        assertEquals("unreadable placeholder", FolderCorpus.read(scan.files().get(0)).problem());
    }

    @Test public void hardLinkUsesPathStampNotDirectoryListingStamp() throws Exception {
        Path root = temp.newFolder().toPath();
        Path original = Files.writeString(root.resolve("original.txt"), "old");
        Path link = root.resolve("link.md");
        try { Files.createLink(link, original); }
        catch (java.io.IOException | UnsupportedOperationException e) { org.junit.Assume.assumeNoException(e); }
        Files.writeString(original, "hard link content longer");
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString()));
        assertEquals(1, scan.files().size());
        assertEquals("hard link content longer", FolderCorpus.read(scan.files().get(0)).text());
        assertEquals(scan.stamp(), FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString())).stamp());
    }
    @Test public void directoryChecksAreCachedWithinPhaseAndBoundedByRoot() throws Exception {
        Path root = temp.newFolder().toPath();
        Path parent = Files.createDirectories(root.resolve("outer/inner"));
        for (int i = 0; i < 5; i++) { Files.writeString(parent.resolve(i + ".md"), "data"); }
        var scan = FolderCorpus.scan(host(), List.of("P"), Source.documentation, List.of(root.toString()));
        var calls = new java.util.HashMap<Path, Integer>();
        var checks = new FolderCorpus.Checks(path -> {
            calls.merge(path, 1, Integer::sum);
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        });
        for (var entry : scan.files()) { assertEquals("", checks.recheck(entry)); }
        assertEquals(Integer.valueOf(1), calls.get(parent));
        assertEquals(Integer.valueOf(1), calls.get(parent.getParent()));
        assertEquals(Integer.valueOf(1), calls.get(root));
        assertFalse(calls.containsKey(root.getParent()));
        assertEquals(8, calls.values().stream().mapToInt(Integer::intValue).sum());
    }
    @Test public void relativeFoldersResolvePerProjectAndSharedAbsoluteFoldersAreScannedOnce() throws Exception {
        Path workspace = temp.newFolder().toPath();
        for (String project : List.of("P", "Q")) {
            Path docs = Files.createDirectories(workspace.resolve(project).resolve("docs"));
            Files.writeString(docs.resolve("guide.md"), project);
        }
        Path shared = temp.newFolder().toPath();
        Files.writeString(shared.resolve("shared.md"), "shared");
        var host = (SemanticHost) java.lang.reflect.Proxy.newProxyInstance(SemanticHost.class.getClassLoader(),
            new Class<?>[] {SemanticHost.class}, (object, method, args) -> {
                if ("projectRoot".equals(method.getName())) { return workspace.resolve((String) args[0]); }
                throw new UnsupportedOperationException(method.getName());
            });
        var scan = FolderCorpus.scan(host, List.of("P", "Q"), Source.documentation,
            List.of("docs", shared.toString(), shared.resolve(".").toString()));
        assertEquals(3, scan.files().size());
        assertEquals(3, scan.searched().size());
        assertEquals(java.util.Set.of("", "P", "Q"), scan.files().stream().map(FolderCorpus.FileEntry::project)
            .collect(java.util.stream.Collectors.toSet()));
        assertEquals("", scan.files().stream().filter(file -> file.file().getFileName().toString().equals("shared.md"))
            .findFirst().orElseThrow().project());
        assertEquals(1, FolderCorpus.scan(host, List.of(), Source.documentation, List.of(shared.toString())).files().size());
    }
}
