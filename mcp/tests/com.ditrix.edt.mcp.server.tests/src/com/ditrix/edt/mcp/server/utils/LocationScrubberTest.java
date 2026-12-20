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
    public void testNullAndEmptyPassThrough()
    {
        assertEquals(null, scrubber().scrub(null));
        assertEquals("", scrubber().scrub("")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
