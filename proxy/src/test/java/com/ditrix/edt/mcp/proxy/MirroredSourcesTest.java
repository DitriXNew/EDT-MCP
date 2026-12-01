/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * The proxy does not compile against the EDT plugin, so the classes both must agree on - which request an id
 * names, and what becomes of a cancellation that arrives before its call - exist twice. This makes a drift
 * between the two copies fail a build: each mirrored file must equal its original in everything but the package
 * line and the note above it. Where only a part of a class is shared - how a refused request body is read off -
 * that part stands between two marker lines in both sources and must be the same text, and the bounds it is
 * called with must be the same values. Skipped when the plugin's sources are not next to the proxy's (a checkout
 * or an archive of the proxy alone).
 */
public class MirroredSourcesTest
{
    private static final Path PROXY = Path.of("").toAbsolutePath(); //$NON-NLS-1$
    private static final Path PLUGIN_MAIN =
        PROXY.resolveSibling("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    private static final Path PLUGIN_TEST =
        PROXY.resolveSibling("mcp/tests/com.ditrix.edt.mcp.server.tests/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    private static final Path PROXY_MAIN = PROXY.resolve("src/main/java/com/ditrix/edt/mcp/proxy"); //$NON-NLS-1$
    private static final Path PROXY_TEST = PROXY.resolve("src/test/java/com/ditrix/edt/mcp/proxy"); //$NON-NLS-1$

    private static final Path PLUGIN_TRANSPORT = PLUGIN_MAIN.resolve("transport/HttpTransport.java"); //$NON-NLS-1$
    private static final Path PROXY_HANDLER = PROXY_MAIN.resolve("McpProxyHandler.java"); //$NON-NLS-1$
    private static final String REGION_START = "// <mirrored region: refused-body drain>"; //$NON-NLS-1$
    private static final String REGION_END = "// </mirrored region>"; //$NON-NLS-1$

    @Test
    public void wireIdsIsThePluginsWireIds() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("protocol/WireIds.java"), PROXY_MAIN.resolve("WireIds.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationSlotsIsThePluginsCancellationSlots() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("transport/CancellationSlots.java"), //$NON-NLS-1$
            PROXY_MAIN.resolve("CancellationSlots.java")); //$NON-NLS-1$
    }

    @Test
    public void wireIdsIsPinnedByThePluginsVectors() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("protocol/WireIdsTest.java"), PROXY_TEST.resolve("WireIdsTest.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationSlotsIsPinnedByThePluginsCases() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("transport/CancellationSlotsTest.java"), //$NON-NLS-1$
            PROXY_TEST.resolve("CancellationSlotsTest.java")); //$NON-NLS-1$
    }

    @Test
    public void theRefusedBodyDrainIsThePluginsRegion() throws IOException
    {
        assumePluginSources(PLUGIN_TRANSPORT);
        assertEquals("the refused-body drain of " + PROXY_HANDLER.getFileName() + " has drifted from " //$NON-NLS-1$ //$NON-NLS-2$
            + PLUGIN_TRANSPORT, region(PLUGIN_TRANSPORT), region(PROXY_HANDLER));
    }

    @Test
    public void theRefusedBodyDrainHasThePluginsBounds() throws IOException
    {
        assumePluginSources(PLUGIN_TRANSPORT);
        for (String constant : List.of("MAX_BODY_BYTES", "DRAIN_MAX_BYTES", "DRAIN_MAX_MILLIS")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertEquals(constant + " of " + PROXY_HANDLER.getFileName() + " has drifted from " + PLUGIN_TRANSPORT, //$NON-NLS-1$ //$NON-NLS-2$
                initialiser(PLUGIN_TRANSPORT, constant), initialiser(PROXY_HANDLER, constant));
        }
    }

    private static void assertMirrors(Path original, Path mirror) throws IOException
    {
        assumePluginSources(original);
        assertEquals(mirror.getFileName() + " has drifted from " + original, comparable(original), comparable(mirror)); //$NON-NLS-1$
    }

    private static void assumePluginSources(Path original)
    {
        assumeTrue("the plugin's sources are not in this checkout: " + original, Files.isRegularFile(original)); //$NON-NLS-1$
    }

    /** The lines of the one mirrored region of a source file, its two marker lines included. */
    private static List<String> region(Path source) throws IOException
    {
        List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
        List<String> marks = lines.stream().map(String::strip).toList();
        int start = marks.indexOf(REGION_START);
        assertTrue(source + " has no line '" + REGION_START + "'", start >= 0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(source + " opens the region more than once", start, marks.lastIndexOf(REGION_START)); //$NON-NLS-1$
        int length = marks.subList(start, marks.size()).indexOf(REGION_END);
        assertTrue(source + " has no line '" + REGION_END + "' after the region opens", length > 0); //$NON-NLS-1$ //$NON-NLS-2$
        return lines.subList(start, start + length + 1);
    }

    /** What a constant of a source file is declared to be: the text between its {@code =} and its {@code ;}. */
    private static String initialiser(Path source, String constant) throws IOException
    {
        Matcher declaration = Pattern.compile("static final \\w+ " + constant + "\\s*=\\s*([^;]+);") //$NON-NLS-1$ //$NON-NLS-2$
            .matcher(Files.readString(source, StandardCharsets.UTF_8));
        assertTrue(source + " does not declare " + constant, declaration.find()); //$NON-NLS-1$
        return declaration.group(1).strip();
    }

    /** The lines of a source file without its package line and the mirror note, which starts its lines with "//". */
    private static List<String> comparable(Path source) throws IOException
    {
        return Files.readAllLines(source, StandardCharsets.UTF_8).stream()
            .filter(line -> !line.startsWith("package ") && !line.startsWith("//")).toList(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
