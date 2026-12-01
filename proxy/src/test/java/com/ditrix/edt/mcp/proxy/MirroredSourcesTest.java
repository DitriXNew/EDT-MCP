/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

/**
 * The proxy does not compile against the EDT plugin, so the classes both must agree on - which request an id
 * names, and what becomes of a cancellation that arrives before its call - exist twice. This makes a drift
 * between the two copies fail a build: each mirrored file must equal its original in everything but the package
 * line and the note above it. Skipped when the plugin's sources are not next to the proxy's (a checkout or an
 * archive of the proxy alone).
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

    private static void assertMirrors(Path original, Path mirror) throws IOException
    {
        assumeTrue("the plugin's sources are not in this checkout: " + original, Files.isRegularFile(original)); //$NON-NLS-1$
        assertEquals(mirror.getFileName() + " has drifted from " + original, comparable(original), comparable(mirror)); //$NON-NLS-1$
    }

    /** The lines of a source file without its package line and the mirror note, which starts its lines with "//". */
    private static List<String> comparable(Path source) throws IOException
    {
        return Files.readAllLines(source, StandardCharsets.UTF_8).stream()
            .filter(line -> !line.startsWith("package ") && !line.startsWith("//")).toList(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
