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
import java.util.ArrayList;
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
 * called with must be the same values. Constants the two modules are sized against each other by, and the wire
 * names, codes and refusal texts the proxy repeats from the plugin, are checked by value, and every message the
 * plugin's refusal table answers must be a row of the proxy's. Skipped only when the
 * plugin's module is not next to the proxy's (a checkout or an archive of the proxy alone) and never in CI; with it
 * there, a file or a marker that is missing fails.
 */
public class MirroredSourcesTest
{
    private static final Path PROXY = Path.of("").toAbsolutePath(); //$NON-NLS-1$
    private static final Path PLUGIN_MODULE = PROXY.resolveSibling("mcp"); //$NON-NLS-1$
    private static final Path PLUGIN_MAIN =
        PROXY.resolveSibling("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    private static final Path PLUGIN_TEST =
        PROXY.resolveSibling("mcp/tests/com.ditrix.edt.mcp.server.tests/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    private static final Path PROXY_MAIN = PROXY.resolve("src/main/java/com/ditrix/edt/mcp/proxy"); //$NON-NLS-1$
    private static final Path PROXY_TEST = PROXY.resolve("src/test/java/com/ditrix/edt/mcp/proxy"); //$NON-NLS-1$

    private static final Path PLUGIN_TRANSPORT = PLUGIN_MAIN.resolve("transport/HttpTransport.java"); //$NON-NLS-1$
    private static final Path PLUGIN_SERVER = PLUGIN_MAIN.resolve("McpServer.java"); //$NON-NLS-1$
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

    @Test
    public void theProxyWaitsForTheBackendsOwnResponseDeadline() throws IOException
    {
        assumePluginSources(PLUGIN_SERVER);
        long timeoutSeconds = Long.parseLong(initialiser(PLUGIN_SERVER, "RESPONSE_TIMEOUT_S").replace("L", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String deadline = initialiser(PLUGIN_SERVER, "DEFERRED_RESPONSE_DEADLINE_MS"); //$NON-NLS-1$
        Matcher margin = Pattern.compile("\\(RESPONSE_TIMEOUT_S - (\\d+)L?\\) \\* 1000L?").matcher(deadline); //$NON-NLS-1$
        assertTrue("the plugin's response deadline is no longer (RESPONSE_TIMEOUT_S - margin) * 1000: " + deadline //$NON-NLS-1$
            + " - check it against ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS and update this test", //$NON-NLS-1$
            margin.matches());
        assertEquals("ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS is the plugin's response deadline", //$NON-NLS-1$
            timeoutSeconds - Long.parseLong(margin.group(1)), ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS);
    }

    @Test
    public void thePluginsListProjectsLaneTakesEveryRequestTheProxyCanWaitOn() throws IOException
    {
        assumePluginSources(PLUGIN_SERVER);
        // Each request the proxy waits on can be a list_projects of its own (a workspace check above all); the
        // plugin's lane for that tool must take them all, running or queued, or the proxy reads "not started".
        int lane = Integer.parseInt(initialiser(PLUGIN_SERVER, "LIST_PROJECTS_PERMITS")) //$NON-NLS-1$
            + Integer.parseInt(initialiser(PLUGIN_SERVER, "LIST_PROJECTS_QUEUE_LIMIT")); //$NON-NLS-1$
        assertTrue("the plugin's list_projects lane (" + lane + ") is smaller than the proxy's " //$NON-NLS-1$ //$NON-NLS-2$
            + McpProxyHandler.MAX_BACKEND_REQUESTS + " backend requests", lane >= McpProxyHandler.MAX_BACKEND_REQUESTS); //$NON-NLS-1$
    }

    @Test
    public void daemonThreadsIsThePluginsDaemonThreads() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("utils/DaemonThreads.java"), PROXY_MAIN.resolve("DaemonThreads.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final Path PLUGIN_CONSTANTS = PLUGIN_MAIN.resolve("protocol/McpConstants.java"); //$NON-NLS-1$
    private static final Path PLUGIN_KEYS = PLUGIN_MAIN.resolve("protocol/McpKeys.java"); //$NON-NLS-1$
    private static final Path PLUGIN_REQUEST = PLUGIN_MAIN.resolve("protocol/jsonrpc/JsonRpcRequest.java"); //$NON-NLS-1$
    private static final Path PLUGIN_JSON_UTILS = PLUGIN_MAIN.resolve("protocol/JsonUtils.java"); //$NON-NLS-1$
    private static final Path PLUGIN_OUTPUT_GUARD = PLUGIN_MAIN.resolve("utils/OutputSizeGuard.java"); //$NON-NLS-1$
    private static final Path PROXY_WIRE = PROXY_MAIN.resolve("McpWire.java"); //$NON-NLS-1$

    /** Each row: the proxy's source, its constant, the plugin's source, its constant - the two must be declared alike. */
    private static final Object[][] MIRRORED_CONSTANTS = {
        { PROXY_WIRE, "JSONRPC_VERSION", PLUGIN_CONSTANTS, "JSONRPC_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_INITIALIZE", PLUGIN_CONSTANTS, "METHOD_INITIALIZE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_TOOLS_CALL", PLUGIN_CONSTANTS, "METHOD_TOOLS_CALL" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_TOOLS_LIST", PLUGIN_CONSTANTS, "METHOD_TOOLS_LIST" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_PING", PLUGIN_CONSTANTS, "METHOD_PING" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "NOTIFICATION_PREFIX", PLUGIN_CONSTANTS, "NOTIFICATION_PREFIX" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_INITIALIZED", PLUGIN_CONSTANTS, "METHOD_INITIALIZED" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "METHOD_CANCELLED", PLUGIN_CONSTANTS, "METHOD_CANCELLED" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "ERROR_PARSE", PLUGIN_CONSTANTS, "ERROR_PARSE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "ERROR_INVALID_REQUEST", PLUGIN_CONSTANTS, "ERROR_INVALID_REQUEST" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "ERROR_METHOD_NOT_FOUND", PLUGIN_CONSTANTS, "ERROR_METHOD_NOT_FOUND" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "ERROR_INTERNAL", PLUGIN_CONSTANTS, "ERROR_INTERNAL" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "MESSAGE_INVALID_JSON", PLUGIN_CONSTANTS, "REFUSAL_INVALID_JSON" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "MESSAGE_INVALID_REQUEST", PLUGIN_CONSTANTS, "REFUSAL_INVALID_REQUEST" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "MESSAGE_METHOD_NOT_FOUND", PLUGIN_CONSTANTS, "REFUSAL_METHOD_NOT_FOUND" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_JSONRPC", PLUGIN_KEYS, "JSONRPC" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_ID", PLUGIN_KEYS, "ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_METHOD", PLUGIN_KEYS, "METHOD" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_PARAMS", PLUGIN_KEYS, "PARAMS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_RESULT", PLUGIN_KEYS, "RESULT" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_ERROR", PLUGIN_KEYS, "ERROR" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_CODE", PLUGIN_KEYS, "CODE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_MESSAGE", PLUGIN_KEYS, "MESSAGE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_REQUEST_ID", PLUGIN_REQUEST, "PARAM_REQUEST_ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_MAIN.resolve("Backend.java"), "PROTOCOL_VERSION", PLUGIN_CONSTANTS, "PROTOCOL_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEADER_PROTOCOL_VERSION", PLUGIN_CONSTANTS, "HEADER_PROTOCOL_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_KEY_STATUS", PLUGIN_JSON_UTILS, "KEY_STATUS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_OK", PLUGIN_JSON_UTILS, "HEALTH_STATUS_OK" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_STARTING", PLUGIN_JSON_UTILS, "HEALTH_STATUS_STARTING" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_DEGRADED", PLUGIN_JSON_UTILS, "HEALTH_STATUS_DEGRADED" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "MAX_CONTENT_CHARS", PLUGIN_OUTPUT_GUARD, "MAX_CONTENT_CHARS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    };

    @Test
    public void theProxysWireConstantsAreThePlugins() throws IOException
    {
        for (Object[] row : MIRRORED_CONSTANTS)
        {
            Path plugin = (Path)row[2];
            assumePluginSources(plugin);
            assertEquals(row[1] + " of " + ((Path)row[0]).getFileName() + " has drifted from " + row[3] + " of " + plugin, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                initialiser(plugin, (String)row[3]), initialiser((Path)row[0], (String)row[1]));
        }
        // HTTP header names are case-insensitive; the two modules spell this one differently.
        assumePluginSources(PLUGIN_CONSTANTS);
        assertTrue("HEADER_SESSION_ID has drifted from the plugin's", //$NON-NLS-1$
            initialiser(PLUGIN_CONSTANTS, "HEADER_SESSION_ID").equalsIgnoreCase(initialiser(PROXY_WIRE, "HEADER_SESSION_ID"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theTruncationMarkerIsTheOnePluginsOutputGuardWrites() throws IOException
    {
        assumePluginSources(PLUGIN_OUTPUT_GUARD);
        String marker = initialiser(PROXY_MAIN.resolve("ProjectListing.java"), "TRUNCATION_MARKER"); //$NON-NLS-1$ //$NON-NLS-2$
        String text = marker.substring(1, marker.length() - 1);
        assertTrue("the plugin's OutputSizeGuard no longer writes " + marker + ": the proxy would call a cut list an old plugin", //$NON-NLS-1$ //$NON-NLS-2$
            Files.readString(PLUGIN_OUTPUT_GUARD, StandardCharsets.UTF_8).contains("\"" + text)); //$NON-NLS-1$
    }

    private static final Path PLUGIN_REFUSALS = PLUGIN_TEST.resolve("transport/JsonRpcWireBytesTest.java"); //$NON-NLS-1$

    @Test
    public void everyMessageThePluginRefusesIsAnsweredByTheProxysRefusalTable() throws IOException
    {
        assumePluginSources(PLUGIN_REFUSALS);
        List<String> proxyRows = refusalInputs(PROXY_TEST.resolve("JsonRpcRefusalIT.java")); //$NON-NLS-1$
        List<String> missing = refusalInputs(PLUGIN_REFUSALS).stream().filter(row -> !proxyRows.contains(row)).toList();
        assertTrue("rows of " + PLUGIN_REFUSALS.getFileName() + " missing from JsonRpcRefusalIT: " + missing, //$NON-NLS-1$ //$NON-NLS-2$
            missing.isEmpty());
    }

    /** The message column of a {@code REFUSALS} table: the first string of each row, unescaped. */
    private static List<String> refusalInputs(Path source) throws IOException
    {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        int start = text.indexOf(" REFUSALS = {"); //$NON-NLS-1$
        assertTrue(source + " has no REFUSALS table", start >= 0); //$NON-NLS-1$
        int end = text.indexOf("\n    };", start); //$NON-NLS-1$
        assertTrue(source + " has no end to its REFUSALS table", end > start); //$NON-NLS-1$
        Matcher row = Pattern.compile("(?m)^\\s*\\{\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(text.substring(start, end)); //$NON-NLS-1$
        List<String> inputs = new ArrayList<>();
        while (row.find())
        {
            inputs.add(row.group(1).replaceAll("\\\\(.)", "$1")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertTrue(source + " has no rows in its REFUSALS table", !inputs.isEmpty()); //$NON-NLS-1$
        return inputs;
    }

    private static void assertMirrors(Path original, Path mirror) throws IOException
    {
        assumePluginSources(original);
        assertEquals(mirror.getFileName() + " has drifted from " + original, comparable(original), comparable(mirror)); //$NON-NLS-1$
    }

    /**
     * Skips when the plugin's module is not in this checkout at all - but never in CI, where the whole repository
     * is checked out and a skip would hide a moved module; with it there, a missing original - moved, renamed -
     * fails rather than turning the comparison into a silent skip.
     */
    private static void assumePluginSources(Path original)
    {
        String why = "the plugin's module is not in this checkout: " + PLUGIN_MODULE; //$NON-NLS-1$
        if (System.getenv("GITHUB_ACTIONS") != null) //$NON-NLS-1$
        {
            assertTrue(why, Files.isDirectory(PLUGIN_MODULE));
        }
        assumeTrue(why, Files.isDirectory(PLUGIN_MODULE));
        assertTrue("the plugin's module is here, but not " + original + " - update this test if it moved", //$NON-NLS-1$ //$NON-NLS-2$
            Files.isRegularFile(original));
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

    /**
     * The lines of a source file without its package line and the mirror note: the lines starting with "//" right
     * above the package line. Every other line counts - one commented out in only one copy too.
     */
    private static List<String> comparable(Path source) throws IOException
    {
        List<String> lines = new ArrayList<>(Files.readAllLines(source, StandardCharsets.UTF_8));
        int packageLine = 0;
        while (packageLine < lines.size() && !lines.get(packageLine).startsWith("package ")) //$NON-NLS-1$
        {
            packageLine++;
        }
        assertTrue(source + " has no package line", packageLine < lines.size()); //$NON-NLS-1$
        int noteStart = packageLine;
        while (noteStart > 0 && lines.get(noteStart - 1).startsWith("//")) //$NON-NLS-1$
        {
            noteStart--;
        }
        lines.subList(noteStart, packageLine + 1).clear();
        return lines;
    }
}
