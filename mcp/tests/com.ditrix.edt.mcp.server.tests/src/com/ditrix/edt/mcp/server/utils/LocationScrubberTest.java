/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

/** What {@link LocationScrubber} removes from forwarded text, and what it keeps. */
public class LocationScrubberTest
{
    private static final String WORKSPACE = "C:\\Users\\Ivan\\ws"; //$NON-NLS-1$
    private static final String PROJECT = "C:\\Users\\Ivan\\ws\\Trade"; //$NON-NLS-1$
    private static final String HOME = "C:\\Users\\Ivan"; //$NON-NLS-1$
    private static final String TEMP = "C:\\Users\\Ivan\\AppData\\Local\\Temp"; //$NON-NLS-1$

    private static LocationScrubber scrubber()
    {
        return new LocationScrubber(List.of(LocationScrubber.Root.project("Trade", PROJECT), //$NON-NLS-1$
            LocationScrubber.Root.of(WORKSPACE, LocationScrubber.WORKSPACE),
            LocationScrubber.Root.of(TEMP + "\\", LocationScrubber.TEMP), //$NON-NLS-1$
            LocationScrubber.Root.of(HOME, LocationScrubber.HOME)));
    }

    @Test
    public void testAModuleFileInsideAProjectBecomesItsAddress()
    {
        String text = "Cannot read " + PROJECT + "\\src\\CommonModules\\Calc\\Module.bsl: access denied"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Cannot read CommonModule.Calc Module in project Trade: access denied", //$NON-NLS-1$
            scrubber().scrub(text));
    }

    @Test
    public void testAnObjectModuleInForwardSlashesBecomesItsAddress()
    {
        String text = "C:/Users/Ivan/ws/Trade/src/Catalogs/Goods/ObjectModule.bsl"; //$NON-NLS-1$
        assertEquals("Catalog.Goods ObjectModule in project Trade", scrubber().scrub(text)); //$NON-NLS-1$
    }

    @Test
    public void testOtherFilesInsideAProjectStayProjectRelative()
    {
        String text = "Bad XML in " + PROJECT + "\\src\\Catalogs\\Goods\\Goods.mdo, line 3"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Bad XML in Trade\\src\\Catalogs\\Goods\\Goods.mdo, line 3", scrubber().scrub(text)); //$NON-NLS-1$
    }

    @Test
    public void testJsonEscapedSpellingsAreScrubbed()
    {
        String json = "{\"error\":\"Cannot open C:\\\\Users\\\\Ivan\\\\ws\\\\Trade\\\\src\\\\CommonModules\\\\Calc\\\\Module.bsl" //$NON-NLS-1$
            + " and C:\\\\Users\\\\Ivan\\\\ws\\\\.metadata\\\\.log\"}"; //$NON-NLS-1$
        String scrubbed = scrubber().scrub(json);
        assertEquals("{\"error\":\"Cannot open CommonModule.Calc Module in project Trade and {workspace}\\\\.metadata" //$NON-NLS-1$
            + "\\\\.log\"}", scrubbed); //$NON-NLS-1$
    }

    @Test
    public void testWorkspaceTempAndHomeAreReplacedCaseInsensitively()
    {
        String text = "c:\\users\\ivan\\ws\\.metadata; " + TEMP + "\\edt123\\x.zip; C:/Users/Ivan/Documents"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("{workspace}\\.metadata; {temp}\\edt123\\x.zip; {user home}/Documents", //$NON-NLS-1$
            scrubber().scrub(text));
    }

    @Test
    public void testASiblingWithALongerNameIsNotTheLocation()
    {
        String text = "C:\\Users\\Ivan2\\file and C:\\Users\\Ivan.bak\\file and D:\\Data\\Trade"; //$NON-NLS-1$
        assertSame(text, scrubber().scrub(text));
    }

    @Test
    public void testALocationThatEndsASentenceIsReplaced()
    {
        assertEquals("The workspace is {workspace}.", scrubber().scrub("The workspace is " + WORKSPACE + ".")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAPathTheCallerPassedIsKept()
    {
        String target = TEMP + "\\export-1"; //$NON-NLS-1$
        String text = "Directory " + target + "\\Configuration.xml is not writable; log in " + TEMP + "\\edt.log"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Directory " + target + "\\Configuration.xml is not writable; log in {temp}\\edt.log", //$NON-NLS-1$ //$NON-NLS-2$
            scrubber().scrub(text, List.of(target)));
    }

    @Test
    public void testACallerPathIsKeptInItsOtherSpellings()
    {
        String target = "C:/Users/Ivan/out"; //$NON-NLS-1$
        String text = "Cannot write C:\\\\Users\\\\Ivan\\\\out\\\\a.xml"; //$NON-NLS-1$
        assertSame(text, scrubber().scrub(text, List.of(target)));
    }

    @Test
    public void testAShortCallerValueDoesNotProtectALongerLocation()
    {
        String text = "Opened " + WORKSPACE + "\\x"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Opened {workspace}\\x", scrubber().scrub(text, List.of("C:\\", "C:\\Users"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testNamesFqnsAndRelativePathsAreKept()
    {
        String text = "Catalog.Goods in project Trade; src/CommonModules/Calc/Module.bsl; DT-INF/PROJECT.PMF"; //$NON-NLS-1$
        assertSame(text, scrubber().scrub(text));
    }

    @Test
    public void testAFileSystemRootIsNeverAPrivateLocation()
    {
        LocationScrubber scrubber = new LocationScrubber(List.of(LocationScrubber.Root.of("C:\\", "<x>"), //$NON-NLS-1$ //$NON-NLS-2$
            LocationScrubber.Root.of("/", "<y>"))); //$NON-NLS-1$ //$NON-NLS-2$
        String text = "C:\\data and /usr/lib"; //$NON-NLS-1$
        assertSame(text, scrubber.scrub(text));
    }

    @Test
    public void testUnixLocationsAreCaseSensitive()
    {
        LocationScrubber scrubber = new LocationScrubber(List.of(LocationScrubber.Root.of("/home/ivan", //$NON-NLS-1$
            LocationScrubber.HOME)));
        assertEquals("{user home}/ws and /home/Ivan/ws", scrubber.scrub("/home/ivan/ws and /home/Ivan/ws")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAWorkTreeThatIsAProjectFolderStaysTheProject()
    {
        LocationScrubber scrubber = new LocationScrubber(List.of(LocationScrubber.Root.project("Trade", PROJECT), //$NON-NLS-1$
            LocationScrubber.Root.of(PROJECT, LocationScrubber.REPOSITORY),
            LocationScrubber.Root.of("D:\\repos\\shop", LocationScrubber.REPOSITORY))); //$NON-NLS-1$
        assertEquals("Trade and {repository}\\.git", scrubber.scrub(PROJECT + " and D:\\repos\\shop\\.git")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCallerValuesAreReadAtAnyDepth()
    {
        List<String> values = LocationScrubber.stringsOf(Map.of("a", "x", "b", List.of("y", Map.of("c", "z")), "n", 1)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        assertEquals(3, values.size());
        assertTrue(values.containsAll(List.of("x", "y", "z"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTheHostScrubberRemovesTheTemporaryFolderAndTheHome()
    {
        String temp = System.getProperty("java.io.tmpdir"); //$NON-NLS-1$
        String home = System.getProperty("user.home"); //$NON-NLS-1$
        String scrubbed = LocationScrubber.current().scrub("t=" + temp + " h=" + home); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(scrubbed, scrubbed.contains(home));
        assertTrue(scrubbed, scrubbed.contains(LocationScrubber.HOME) || scrubbed.contains(LocationScrubber.TEMP));
    }

    @Test
    public void testMixedSeparatorsInsideOneRootAreScrubbed()
    {
        assertEquals("CommonModule.Calc Module in project Trade", //$NON-NLS-1$
            scrubber().scrub("C:\\Users/Ivan\\ws/Trade/src\\CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertEquals("open {user home}/notes.txt", scrubber().scrub("open C:\\Users/Ivan/notes.txt")); //$NON-NLS-1$ //$NON-NLS-2$
        // JSON-escaped backslashes mixed with forward slashes.
        assertEquals("\"{user home}/x\"", scrubber().scrub("\"C:\\\\Users/Ivan/x\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testACallersValueIsKeptOnlyWhole()
    {
        LocationScrubber scrubber = new LocationScrubber(List.of(LocationScrubber.Root.of("/home/ivan", //$NON-NLS-1$
            LocationScrubber.HOME)));
        // A shell-quoted spelling is no value of the text: nothing is unquoted into a keep word.
        assertEquals("{user home}/x", scrubber.scrub("/home/ivan/x", List.of("/home/i'v'an"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // A decoded operand holding a blank is one value: its leading word exempts nothing else.
        String text = "/home/ivan/private/config.xml and /home/ivan exports/file"; //$NON-NLS-1$
        assertEquals("{user home}/private/config.xml and /home/ivan exports/file", //$NON-NLS-1$
            scrubber.scrub(text, List.of("/home/ivan exports/file"))); //$NON-NLS-1$
        // A whole command is one value too: an operand inside it is kept only where the text spells the command.
        assertEquals("{user home}/private/config.xml", //$NON-NLS-1$
            scrubber.scrub("/home/ivan/private/config.xml", List.of("diff /home/ivan"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOperandsAddedByTheCallLastUntilItsScopeCloses()
    {
        LocationScrubber.keepAsCaller(List.of("outside")); //$NON-NLS-1$
        assertEquals(List.of(), LocationScrubber.callerValues());
        try (var caller = LocationScrubber.asCaller(List.of("command"))) //$NON-NLS-1$
        {
            LocationScrubber.keepAsCaller(List.of("/home/ivan exports/file")); //$NON-NLS-1$
            assertEquals(List.of("command", "/home/ivan exports/file"), LocationScrubber.callerValues()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(List.of(), LocationScrubber.callerValues());
    }

    @Test
    public void testAProjectOpenedThroughALinkIsScrubbedByBothSpellings() throws Exception
    {
        java.nio.file.Path target = java.nio.file.Files.createTempDirectory("scrub-target").toRealPath(); //$NON-NLS-1$
        java.nio.file.Path link = target.resolveSibling(target.getFileName() + "-link"); //$NON-NLS-1$
        try
        {
            try
            {
                java.nio.file.Files.createSymbolicLink(link, target);
            }
            catch (UnsupportedOperationException | java.io.IOException e)
            {
                org.junit.Assume.assumeNoException("symbolic links are not available here", e); //$NON-NLS-1$
            }
            // Only the project is registered: its target lies outside every other root.
            LocationScrubber scrubber = new LocationScrubber(
                LocationScrubber.withRealPaths(List.of(LocationScrubber.Root.project("Linked", link.toString())))); //$NON-NLS-1$
            assertEquals("Linked/a.txt and Linked/b.txt", scrubber.scrub( //$NON-NLS-1$
                link + "/a.txt and " + target + "/b.txt")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(link);
            java.nio.file.Files.deleteIfExists(target);
        }
    }

    @Test
    public void testARealPathIsResolvedAgainAfterItsLifetimeAndAFailureIsNotKept() throws Exception
    {
        java.nio.file.Path base = java.nio.file.Files.createTempDirectory("scrub-ttl").toRealPath(); //$NON-NLS-1$
        java.nio.file.Path first = java.nio.file.Files.createDirectory(base.resolve("first")); //$NON-NLS-1$
        java.nio.file.Path second = java.nio.file.Files.createDirectory(base.resolve("second")); //$NON-NLS-1$
        java.nio.file.Path link = base.resolve("link"); //$NON-NLS-1$
        List<LocationScrubber.Root> roots = List.of(LocationScrubber.Root.project("Linked", link.toString())); //$NON-NLS-1$
        try
        {
            // Not there yet: no alias, and the failure is not remembered.
            assertEquals(1, LocationScrubber.withRealPaths(roots, 0L).size());
            try
            {
                java.nio.file.Files.createSymbolicLink(link, first);
            }
            catch (UnsupportedOperationException | java.io.IOException e)
            {
                org.junit.Assume.assumeNoException("symbolic links are not available here", e); //$NON-NLS-1$
            }
            assertEquals(first.toString(), LocationScrubber.withRealPaths(roots, 1L).get(1).location());

            java.nio.file.Files.delete(link);
            java.nio.file.Files.createSymbolicLink(link, second);
            assertEquals("reused within its lifetime", first.toString(), //$NON-NLS-1$
                LocationScrubber.withRealPaths(roots, 2L).get(1).location());
            assertEquals("resolved again after it", second.toString(), //$NON-NLS-1$
                LocationScrubber.withRealPaths(roots, 2L + LocationScrubber.REAL_PATH_TTL_NANOS).get(1).location());
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(link);
            java.nio.file.Files.deleteIfExists(first);
            java.nio.file.Files.deleteIfExists(second);
            java.nio.file.Files.deleteIfExists(base);
        }
    }

    @Test
    public void testAConfiguredFolderIsNamedByItsName()
    {
        LocationScrubber scrubber = new LocationScrubber(List.of(LocationScrubber.Root.folder("/srv/manuals"))); //$NON-NLS-1$
        assertEquals("{folder manuals}/guide.md", scrubber.scrub("/srv/manuals/guide.md")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testNullAndEmptyPassThrough()
    {
        assertEquals(null, scrubber().scrub(null));
        assertEquals("", scrubber().scrub("")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
