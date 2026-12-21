// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.AllowedRoots.Config;
import com.ditrix.edt.mcp.server.utils.AllowedRoots.Location;
import com.ditrix.edt.mcp.server.utils.AllowedRoots.Root;

/** {@link AllowedRoots}: the configuration, the one resolution of {@code <root>/<path>}, and answers without folders. */
public class AllowedRootsTest
{
    private static final boolean WINDOWS = File.separatorChar == '\\';

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @After
    public void restoreEnvironment()
    {
        AllowedRoots.environment = System::getenv;
        AllowedRoots.anyPath = () -> com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS;
    }

    // ==================== configuration ====================

    @Test
    public void namedEntriesParseAndSerializeBack() throws IOException
    {
        Path a = temporary.newFolder("a").toPath();
        Path b = temporary.newFolder("b").toPath();
        Config config = AllowedRoots.parse("logs=" + a + " ; dumps=" + b, null);
        assertEquals(List.of(), config.problems());
        assertFalse(config.generated());
        assertEquals(List.of(new Root("logs", a), new Root("dumps", b)), config.roots());
        assertEquals("logs=" + a + ";dumps=" + b, AllowedRoots.serialize(config.roots()));
        assertEquals(config.roots(), AllowedRoots.parse(AllowedRoots.serialize(config.roots()), null).roots());
    }

    @Test
    public void unnamedEntriesGetStableUniqueNames() throws IOException
    {
        Path first = temporary.newFolder("one", "My Dumps").toPath();
        Path second = temporary.newFolder("two", "My Dumps").toPath();
        Path taken = temporary.newFolder("three", "x").toPath();
        Config config = AllowedRoots.parse(first + ";" + second + ";My-Dumps=" + taken, null);
        assertTrue(config.generated());
        assertEquals(List.of("My-Dumps-2", "My-Dumps-3", "My-Dumps"),
            config.roots().stream().map(Root::name).toList());
        // The same stored list always yields the same names.
        assertEquals(config.roots(), AllowedRoots.parse(first + ";" + second + ";My-Dumps=" + taken, null).roots());
    }

    @Test
    public void anyBadEntryMakesTheWholeConfigurationUnusable() throws IOException
    {
        Path a = temporary.newFolder("a").toPath();
        for (String stored : List.of("x=relative/folder", "x=" + a + ";X=" + a, "x=" + a + File.separator + ".."
            + File.separator + "a", ";;"))
        {
            Config config = AllowedRoots.parse(stored, null);
            assertEquals(stored, List.of(), config.roots());
            assertFalse(stored, config.problems().isEmpty());
        }
    }

    @Test
    public void blankSelectsTheWorkspaceAndItsParent() throws IOException
    {
        Path workspace = temporary.newFolder("parent", "ws").toPath();
        Config config = AllowedRoots.parse(" ", workspace);
        assertEquals(List.of(new Root(AllowedRoots.WORKSPACE, workspace),
            new Root(AllowedRoots.WORKSPACE_PARENT, workspace.getParent())), config.roots());
    }

    @Test
    public void theLaunchOverrideWinsAndIsNeverStored() throws IOException
    {
        Path a = temporary.newFolder("a").toPath();
        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "ci=" + a : null;
        assertEquals(List.of("ci"), AllowedRoots.names());
        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "bad" : null;
        assertEquals(List.of(), AllowedRoots.names());
        assertTrue(AllowedRoots.advice(), AllowedRoots.advice().contains(AllowedRoots.ENV));
    }

    @Test
    public void namesAreLettersDigitsDashAndUnderscore()
    {
        assertTrue(AllowedRoots.isName("dumps_2"));
        assertTrue(AllowedRoots.isName("\u0432\u044b\u0433\u0440\u0443\u0437\u043a\u0438"));
        for (String bad : new String[] {"", "a b", "a/b", "a.b", "~", "x".repeat(65)})
        {
            assertFalse(bad, AllowedRoots.isName(bad));
        }
    }

    @Test
    public void aWindowsDeviceNameIsNeverARootName()
    {
        for (String device : List.of("CON", "nul", "Com1", "LPT9", "aux"))
        {
            assertFalse(device, AllowedRoots.isName(device));
            Config config = AllowedRoots.parse(device + "=" + temporary.getRoot(), null);
            assertEquals(device, List.of(), config.roots());
            assertTrue(config.problems().toString(), config.problems().stream().anyMatch(p -> p.contains("Windows device name")));
        }
        // An unnamed folder called like a device gets a usable generated name.
        Config generated = AllowedRoots.parse(temporary.getRoot().toPath().resolve("NUL").toString(), null);
        assertEquals(generated.problems().toString(), List.of("NUL-root"),
            generated.roots().stream().map(Root::name).toList());
    }

    // ==================== resolution ====================

    @Test
    public void aRootRelativeValueResolvesInsideItsRoot() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        Config config = config("dumps", root);
        Location nested = AllowedRoots.resolve("Dumps\\2026/new", "outputPath", config, FileProbe.SYSTEM);
        assertEquals(root.resolve("2026").resolve("new"), nested.path());
        assertEquals("dumps/2026/new", nested.display());
        Location bare = AllowedRoots.resolve("dumps", "outputPath", config, FileProbe.SYSTEM);
        assertEquals(root, bare.path());
        assertEquals("dumps", bare.display());
    }

    @Test
    public void everySpellingOutsideARootIsRefusedWithTheNamesOnly() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        Config config = config("dumps", root);
        List<String> refused = new java.util.ArrayList<>(List.of(root.toString(), "/etc/passwd", "\\\\server\\share\\x",
            "~/x", "~user/x", "file:///tmp/x", "dumps/../x", "dumps/a/../../x", "dumps/./..", "other/x", "",
            "dumps/a:stream", "dumps/a\u0000b"));
        if (WINDOWS)
        {
            refused.addAll(List.of("C:\\x", "C:x", "\\x", "\\\\?\\C:\\x", "dumps/CON", "dumps/nul.txt", "dumps/a.",
                "dumps/a ", "dumps/..."));
        }
        for (String value : refused)
        {
            IllegalArgumentException error = assertThrows(value, IllegalArgumentException.class,
                () -> AllowedRoots.resolve(value, "outputPath", config, FileProbe.SYSTEM));
            assertTrue(value + " -> " + error.getMessage(), error.getMessage().startsWith("outputPath "));
            assertTrue(error.getMessage(), error.getMessage().contains("Allowed roots: dumps."));
            assertFalse(error.getMessage(), error.getMessage().contains(root.toString()) && !value.equals(root.toString()));
        }
    }

    @Test
    public void anAbsolutePathUnderARootIsRefusedWithItsRootedSpelling() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        String absolute = root.resolve("a").resolve("b.cf").toString();
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> AllowedRoots.resolve(absolute, "outputPath", config("dumps", root), FileProbe.SYSTEM));
        assertTrue(error.getMessage(), error.getMessage().startsWith(
            "outputPath must be '<root>/<relative path>', not an absolute path, a home-relative path, a network share,"
                + " a device path or a URI; here that is 'dumps/a/b.cf'. "));
        assertFalse("the refused value is not echoed", error.getMessage().contains(absolute));
    }

    @Test
    public void anAbsoluteValueOutsideEveryRootIsNotEchoed() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        Path outside = temporary.newFolder("private-place").toPath();
        for (String value : List.of(outside.resolve("x.cf").toString(), "\\\\secret-host\\share\\x", "~/secret-home/x",
            "file:///secret-uri/x"))
        {
            IllegalArgumentException error = assertThrows(value, IllegalArgumentException.class,
                () -> AllowedRoots.resolve(value, "outputPath", config("dumps", root), FileProbe.SYSTEM));
            String message = error.getMessage();
            assertTrue(value + " -> " + message, message.startsWith("outputPath must be '<root>/<relative path>'"));
            assertFalse(message, message.contains("private-place") || message.contains("secret-"));
            assertFalse(message, message.contains("here that is"));
        }
    }

    @Test
    public void noRootFormIsOfferedThatTheOwnerWouldRefuse() throws IOException
    {
        Path root = temporary.newFolder("root").toPath();
        Path outside = temporary.newFolder("outside").toPath();
        FileProbe probe = new FakeProbe(Map.of(root.resolve("link"), outside));
        List<String> values = new java.util.ArrayList<>(List.of(root.resolve("link").resolve("file.cf").toString()));
        if (WINDOWS)
        {
            values.add(root + "\\file.");
        }
        for (String value : values)
        {
            IllegalArgumentException error = assertThrows(value, IllegalArgumentException.class,
                () -> AllowedRoots.resolve(value, "filePath", config("r", root), probe));
            assertFalse(value + " -> " + error.getMessage(), error.getMessage().contains("here that is"));
            assertFalse(error.getMessage(), error.getMessage().contains("'r/"));
        }
    }

    @Test
    public void headlessAcceptsAnyPathAndWindowedRefusesTheSameValues() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        Path outside = temporary.newFolder("elsewhere").toPath().resolve("x.cf");
        Path underRoot = root.resolve("a").resolve("b.cf");
        Config config = config("dumps", root);
        for (String value : List.of(outside.toString(), underRoot.toString()))
        {
            Location headless = AllowedRoots.resolve(value, "outputPath", config, FileProbe.SYSTEM, true);
            assertEquals(value, Path.of(value).normalize(), headless.path());
            assertEquals("a plain path is shown as the caller passed it", value, headless.display());
            assertThrows(value, IllegalArgumentException.class,
                () -> AllowedRoots.resolve(value, "outputPath", config, FileProbe.SYSTEM, false));
        }
        // A root address still resolves through its root in headless EDT.
        Location rooted = AllowedRoots.resolve("dumps/a/b.cf", "outputPath", config, FileProbe.SYSTEM, true);
        assertEquals(underRoot, rooted.path());
        assertEquals("dumps/a/b.cf", rooted.display());
        // Anything else relative is taken from the workspace folder.
        Path workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath();
        assertEquals(workspace.resolve("no-such-root").resolve("x.cf"),
            AllowedRoots.resolve("no-such-root/x.cf", "outputPath", config, FileProbe.SYSTEM, true).path());
        assertEquals(Path.of(System.getProperty("user.home")).resolve("x.cf"),
            AllowedRoots.resolve("~/x.cf", "outputPath", config, FileProbe.SYSTEM, true).path());
    }

    @Test
    public void headlessRechecksAndPreChecksAcceptAnyPathToo() throws IOException
    {
        Path outside = temporary.newFolder("elsewhere").toPath().resolve("repo");
        Path root = temporary.newFolder("only-root").toPath();
        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "r=" + root : null;
        AllowedRoots.anyPath = () -> true;
        assertNull(AllowedRoots.spellingProblem("The clone target", outside.toString()));
        assertTrue(AllowedRoots.contains(outside));
        AllowedRoots.anyPath = () -> false;
        assertTrue(AllowedRoots.spellingProblem("The clone target", outside.toString()) != null);
        assertFalse(AllowedRoots.contains(outside));
    }

    @Test
    public void aLinkInsideTheRootThatLeadsOutIsRefused() throws IOException
    {
        Path root = temporary.newFolder("root").toPath();
        Path outside = temporary.newFolder("outside").toPath();
        Path link = root.resolve("link");
        // The probe plays a link or junction 'root/link' -> 'outside'; 8.3 and case spellings resolve the same way.
        FileProbe probe = new FakeProbe(Map.of(link, outside));
        assertThrows(IllegalArgumentException.class,
            () -> AllowedRoots.resolve("r/link/file.cf", "filePath", config("r", root), probe));
        assertEquals(root.resolve("plain"),
            AllowedRoots.resolve("r/plain", "filePath", config("r", root), probe).path());
    }

    @Test
    public void aMissingRootFolderRefusesEverything()
    {
        Path gone = temporary.getRoot().toPath().resolve("gone");
        assertThrows(IllegalArgumentException.class,
            () -> AllowedRoots.resolve("g/x", "path", config("g", gone), FileProbe.SYSTEM));
    }

    @Test
    public void noRootsAdviseTheSettingsAndTheLaunchVariable()
    {
        Config none = new Config(List.of(), List.of("No root is listed"), false);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> AllowedRoots.resolve("x/y", "path", none, FileProbe.SYSTEM));
        assertTrue(error.getMessage(), error.getMessage().contains("EDT Preferences > MCP Server")
            && error.getMessage().contains(AllowedRoots.ENV));
    }

    // ==================== answers ====================

    @Test
    public void displayNamesTheDeepestRoot() throws IOException
    {
        Path outer = temporary.newFolder("outer").toPath();
        Path inner = temporary.newFolder("outer", "inner").toPath();
        Config config = new Config(List.of(new Root("outer", outer), new Root("inner", inner)), List.of(), false);
        assertEquals("inner/a/b", AllowedRoots.display(inner.resolve("a").resolve("b"), config));
        assertEquals("outer/c", AllowedRoots.display(outer.resolve("c"), config));
        assertEquals("outer", AllowedRoots.display(outer, config));
        assertNull(AllowedRoots.display(temporary.getRoot().toPath().resolve("elsewhere"), config));
    }

    @Test
    public void scrubReplacesRootFoldersInEverySpellingButNotLongerNames() throws IOException
    {
        Path root = temporary.newFolder("dumps").toPath();
        Config config = config("dumps", root);
        String folder = root.toString();
        String text = "at " + folder + File.separator + "x.cf; json \"" + folder.replace("\\", "\\\\")
            + "\\\\y\"; sibling " + folder + "-old; end " + folder + ".";
        String scrubbed = scrub(text, config);
        assertFalse(scrubbed, scrubbed.contains(folder + File.separator) || scrubbed.contains(folder.replace("\\", "\\\\")
            + "\\\\"));
        assertTrue(scrubbed, scrubbed.contains("at dumps/x.cf") && scrubbed.contains("json \"dumps/y\""));
        assertTrue(scrubbed, scrubbed.contains("sibling " + folder + "-old"));
        assertTrue(scrubbed, scrubbed.endsWith("end dumps."));
        if (WINDOWS)
        {
            assertEquals("dumps/z", scrub(folder.toUpperCase().replace('\\', '/') + "/z", config));
        }
    }

    @Test
    public void aRootReachedThroughALinkIsNamedInItsRealSpellingToo() throws IOException
    {
        Path real = temporary.newFolder("real-place").toPath();
        Path link = temporary.getRoot().toPath().resolve("linked");
        try
        {
            Files.createSymbolicLink(link, real);
        }
        catch (IOException | UnsupportedOperationException | SecurityException e)
        {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        Config config = config("r", link);
        Path inside = link.toRealPath().resolve("x").resolve("y.cf");
        assertEquals("r/x/y.cf", AllowedRoots.display(inside, config));
        String scrubbed = scrub("cloned into " + inside, config);
        assertEquals("cloned into r/x/y.cf", scrubbed);
        assertEquals(link.resolve("x").resolve("y.cf"),
            AllowedRoots.resolve("r/x/y.cf", "directory", config, FileProbe.SYSTEM).path());
    }

    @Test
    public void aRootLinkedToAHostFolderKeepsItsNameOverThatFolder() throws IOException
    {
        Path host = temporary.newFolder("host-folder").toPath();
        Path link = temporary.getRoot().toPath().resolve("root-link");
        try
        {
            Files.createSymbolicLink(link, host);
        }
        catch (IOException | UnsupportedOperationException | SecurityException e)
        {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        List<LocationScrubber.Root> roots = new java.util.ArrayList<>(LocationScrubber.rootsOf(config("r", link)));
        roots.add(LocationScrubber.Root.of(host.toRealPath().toString(), LocationScrubber.WORKSPACE));
        LocationScrubber scrubber = new LocationScrubber(LocationScrubber.withRealPaths(roots));
        assertEquals("at r/file.cf", scrubber.scrub("at " + host.toRealPath().resolve("file.cf")));
    }

    @Test
    public void theMostSpecificFolderWinsAndARootIsNamedOverTheHostFolders() throws IOException
    {
        Path host = temporary.newFolder("host").toPath();
        Path root = temporary.newFolder("host", "shared").toPath();
        LocationScrubber scrubber = new LocationScrubber(java.util.stream.Stream.concat(
            LocationScrubber.rootsOf(config("shared", root)).stream(),
            java.util.stream.Stream.of(LocationScrubber.Root.of(host.toString(), LocationScrubber.WORKSPACE),
                LocationScrubber.Root.of(host.toString(), LocationScrubber.HOME))).toList());
        String text = root.resolve("a") + " and " + host.resolve("b");
        assertEquals("shared/a and " + LocationScrubber.WORKSPACE + File.separator + "b",
            scrubber.scrub(text));
        // A value the caller passed stays whole, even under a root.
        String passed = root.resolve("mine").toString();
        assertEquals("kept " + passed, scrubber.scrub("kept " + passed, List.of(passed)));
    }

    @Test
    public void theHostScrubberNamesARootOverTheWorkspaceItIsAndTheTempItIsIn() throws IOException
    {
        Path workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath();
        Path deep = temporary.newFolder("deep").toPath();
        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "ws=" + workspace + ";deep=" + deep : null;
        assertEquals("ws/x.cf", LocationScrubber.scrubCurrent(workspace.resolve("x.cf").toString(),
            List.of()));
        assertEquals("deep/y.cf", LocationScrubber.scrubCurrent(deep.resolve("y.cf").toString(),
            List.of()));
    }

    private static String scrub(String text, Config config)
    {
        return new LocationScrubber(LocationScrubber.withRealPaths(LocationScrubber.rootsOf(config))).scrub(text);
    }

    private static Config config(String name, Path folder)
    {
        return new Config(List.of(new Root(name, folder)), List.of(), false);
    }

    /** The real filesystem, with some entries playing links to another folder. */
    private static final class FakeProbe implements FileProbe
    {
        private final Map<Path, Path> links;

        FakeProbe(Map<Path, Path> links)
        {
            this.links = links;
        }

        @Override
        public boolean exists(Path path)
        {
            return links.containsKey(path) || Files.exists(path);
        }

        @Override
        public boolean entryExists(Path path) throws IOException
        {
            return links.containsKey(path) || FileProbe.SYSTEM.entryExists(path);
        }

        @Override
        public boolean isDirectory(Path path)
        {
            return links.containsKey(path) || Files.isDirectory(path);
        }

        @Override
        public Path realPath(Path path) throws IOException
        {
            Path target = links.get(path);
            return target != null ? target.toRealPath() : path.toRealPath();
        }
    }
}
