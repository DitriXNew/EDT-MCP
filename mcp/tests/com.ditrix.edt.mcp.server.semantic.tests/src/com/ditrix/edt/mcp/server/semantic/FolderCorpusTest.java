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

    @Test public void nonRedirectingOtherAttributeIsNotALink() throws Exception {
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
        assertEquals("content", FolderCorpus.read(scan.files().get(0)).text());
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
}
