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
 * line and the note above it. Where only a part of a class is shared - how a request body is read, and a refused
 * one read off -
 * that part stands between two marker lines in both sources and must be the same text, and the bounds it is
 * called with must be the same values. Constants the two modules are sized against each other by, and the wire
 * names, codes and texts for the agent the proxy repeats from the plugin, are checked by value, and the two refusal
 * tables must hold the same rows, each message with its exact answer bytes. The wire forms both write themselves - an SSE event,
 * an error envelope - are pinned to one file of vectors, input and exact answer bytes, which both modules hold. Skipped only when the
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
    private static final Path PLUGIN_TIMING = PLUGIN_MAIN.resolve("utils/ServerTiming.java"); //$NON-NLS-1$
    private static final Path PROXY_HANDLER = PROXY_MAIN.resolve("McpProxyHandler.java"); //$NON-NLS-1$
    private static final String REGION_START = "// <mirrored region: request body read>"; //$NON-NLS-1$
    private static final String REGION_END = "// </mirrored region>"; //$NON-NLS-1$

    @Test
    public void wireIdsIsThePluginsWireIds() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("protocol/WireIds.java"), PROXY_MAIN.resolve("WireIds.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationSlotsIsThePluginsCancellationSlots() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("execution/CancellationSlots.java"), //$NON-NLS-1$
            PROXY_MAIN.resolve("CancellationSlots.java")); //$NON-NLS-1$
    }

    @Test
    public void wireIdsIsPinnedByThePluginsVectors() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("protocol/WireIdsTest.java"), PROXY_TEST.resolve("WireIdsTest.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void workspaceIdIsThePluginsWorkspaceId() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("protocol/WorkspaceId.java"), PROXY_MAIN.resolve("WorkspaceId.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void workspaceIdIsPinnedByThePluginsVectors() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("protocol/WorkspaceIdTest.java"), PROXY_TEST.resolve("WorkspaceIdTest.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationSlotsIsPinnedByThePluginsCases() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("execution/CancellationSlotsTest.java"), //$NON-NLS-1$
            PROXY_TEST.resolve("CancellationSlotsTest.java")); //$NON-NLS-1$
    }

    @Test
    public void theRequestBodyReadIsThePluginsRegion() throws IOException
    {
        assumePluginSources(PLUGIN_TRANSPORT);
        assertEquals("the request body read of " + PROXY_HANDLER.getFileName() + " has drifted from " //$NON-NLS-1$ //$NON-NLS-2$
            + PLUGIN_TRANSPORT, region(PLUGIN_TRANSPORT), region(PROXY_HANDLER));
    }

    @Test
    public void theRequestBodyReadHasThePluginsBounds() throws IOException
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
        assumePluginSources(PLUGIN_TIMING);
        for (String constant : List.of("RESPONSE_TIMEOUT_S", "DEFERRED_RESPONSE_DEADLINE_MS", "TOOL_QUEUE_WAIT_MS")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertEquals("ServerTiming." + constant, initialiser(PLUGIN_SERVER, constant)); //$NON-NLS-1$
        }
        long timeoutSeconds = Long.parseLong(initialiser(PLUGIN_TIMING, "RESPONSE_TIMEOUT_S").replace("L", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String deadline = initialiser(PLUGIN_TIMING, "DEFERRED_RESPONSE_DEADLINE_MS"); //$NON-NLS-1$
        Matcher margin = Pattern.compile("\\(RESPONSE_TIMEOUT_S - (\\d+)L?\\) \\* 1000L?").matcher(deadline); //$NON-NLS-1$
        assertTrue("the plugin's response deadline is no longer (RESPONSE_TIMEOUT_S - margin) * 1000: " + deadline //$NON-NLS-1$
            + " - check it against ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS and update this test", //$NON-NLS-1$
            margin.matches());
        assertEquals("ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS is the plugin's response deadline", //$NON-NLS-1$
            timeoutSeconds - Long.parseLong(margin.group(1)), ProxyConfig.BACKEND_RESPONSE_DEADLINE_SECONDS);
    }

    @Test
    public void thePluginsListProjectsLaneTakesEveryListingTheProxyCanAskOneEdtFor() throws IOException
    {
        assumePluginSources(PLUGIN_SERVER);
        // At once, one EDT can be asked for list_projects by the workspace check of each of its calls, by each request
        // to every EDT and by one scan; the plugin's lane for that tool must take them all, running or queued, or
        // the proxy reads "not started".
        int lane = Integer.parseInt(initialiser(PLUGIN_SERVER, "LIST_PROJECTS_SLOTS")) //$NON-NLS-1$
            + Integer.parseInt(initialiser(PLUGIN_SERVER, "LIST_PROJECTS_QUEUE_LIMIT")); //$NON-NLS-1$
        int asked = Backend.MAX_CALLS + McpProxyHandler.FAN_OUTS + 1;
        assertTrue("the plugin's list_projects lane (" + lane + ") is smaller than the " + asked //$NON-NLS-1$ //$NON-NLS-2$
            + " listings the proxy can ask one EDT for", lane >= asked); //$NON-NLS-1$
    }

    @Test
    public void daemonThreadsIsThePluginsDaemonThreads() throws IOException
    {
        assertMirrors(PLUGIN_MAIN.resolve("host/DaemonThreads.java"), PROXY_MAIN.resolve("DaemonThreads.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theWireVectorsAreThePlugins() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("WireVectors.java"), PROXY_TEST.resolve("WireVectors.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theAgentTextGuardIsThePlugins() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("AgentTextWordings.java"), PROXY_TEST.resolve("AgentTextWordings.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theTestsWaitAsThePluginsDo() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("Poller.java"), PROXY_TEST.resolve("Poller.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theRawHttpConnectionIsThePlugins() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("transport/RawConnection.java"), PROXY_TEST.resolve("RawConnection.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theDocumentedNumbersCheckIsThePlugins() throws IOException
    {
        assertMirrors(PLUGIN_TEST.resolve("DocumentedNumbers.java"), PROXY_TEST.resolve("DocumentedNumbers.java")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final Path PLUGIN_CONSTANTS = PLUGIN_MAIN.resolve("protocol/McpConstants.java"); //$NON-NLS-1$
    private static final Path PLUGIN_KEYS = PLUGIN_MAIN.resolve("protocol/McpKeys.java"); //$NON-NLS-1$
    private static final Path PLUGIN_REQUEST = PLUGIN_MAIN.resolve("protocol/jsonrpc/JsonRpcRequest.java"); //$NON-NLS-1$
    private static final Path PLUGIN_SERVER_RESPONSES = PLUGIN_MAIN.resolve("protocol/ServerResponses.java"); //$NON-NLS-1$
    private static final Path PLUGIN_OUTPUT_GUARD = PLUGIN_MAIN.resolve("protocol/OutputSizeGuard.java"); //$NON-NLS-1$
    private static final Path PROXY_WIRE = PROXY_MAIN.resolve("McpWire.java"); //$NON-NLS-1$
    private static final Path PLUGIN_LIST_PROJECTS = PLUGIN_MAIN.resolve("tools/impl/ListProjectsTool.java"); //$NON-NLS-1$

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
        { PROXY_WIRE, "MESSAGE_METHOD_NOT_ALLOWED", PLUGIN_CONSTANTS, "REFUSAL_METHOD_NOT_ALLOWED" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "HEADER_SESSION_ID", PLUGIN_CONSTANTS, "HEADER_SESSION_ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "REFUSAL_MISSING_SESSION", PLUGIN_CONSTANTS, "REFUSAL_MISSING_SESSION" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "REFUSAL_UNKNOWN_SESSION", PLUGIN_CONSTANTS, "REFUSAL_UNKNOWN_SESSION" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "REFUSAL_BODY_TOO_LARGE", PLUGIN_CONSTANTS, "REFUSAL_BODY_TOO_LARGE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "REFUSAL_SESSION_LIMIT", PLUGIN_CONSTANTS, "REFUSAL_SESSION_LIMIT" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "REFUSAL_DUPLICATE_ID", PLUGIN_CONSTANTS, "REFUSAL_DUPLICATE_ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "SERVER_INSTRUCTIONS", PLUGIN_CONSTANTS, "SERVER_INSTRUCTIONS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_MAIN.resolve("SessionManager.java"), "MAX_SESSIONS", //$NON-NLS-1$ //$NON-NLS-2$
            PLUGIN_MAIN.resolve("protocol/McpSessionRegistry.java"), "MAX_SESSIONS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "ERROR_TOO_MANY_REQUESTS", PLUGIN_CONSTANTS, "ERROR_TOO_MANY_REQUESTS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "UNKNOWN_ERROR", PLUGIN_CONSTANTS, "UNKNOWN_ERROR" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "NOTHING_RAN", PLUGIN_CONSTANTS, "NOTHING_RAN" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "NOTHING_RAN_RETRY_IS_SAFE", PLUGIN_CONSTANTS, "NOTHING_RAN_RETRY_IS_SAFE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "OUTCOME_IS_UNKNOWN", PLUGIN_CONSTANTS, "OUTCOME_IS_UNKNOWN" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "OUTCOME_UNKNOWN_NO_TOOL", PLUGIN_CONSTANTS, "OUTCOME_UNKNOWN_NO_TOOL" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "OUTCOME_UNKNOWN", PLUGIN_CONSTANTS, "OUTCOME_UNKNOWN" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "TOOL_GET_MCP_HISTORY", PLUGIN_CONSTANTS, "TOOL_GET_MCP_HISTORY" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "SEE_HISTORY", PLUGIN_CONSTANTS, "SEE_HISTORY" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "OUTCOME_UNKNOWN_SEE_HISTORY", PLUGIN_CONSTANTS, "OUTCOME_UNKNOWN_SEE_HISTORY" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "RETRY_SAME_CALL", PLUGIN_CONSTANTS, "RETRY_SAME_CALL" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "RETRY_SAME_CALL_IN", PLUGIN_CONSTANTS, "RETRY_SAME_CALL_IN" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "RETRY_SAME_CALL_LATER", PLUGIN_CONSTANTS, "RETRY_SAME_CALL_LATER" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_JSONRPC", PLUGIN_KEYS, "JSONRPC" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_ID", PLUGIN_KEYS, "ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_METHOD", PLUGIN_KEYS, "METHOD" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_PARAMS", PLUGIN_KEYS, "PARAMS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_RESULT", PLUGIN_KEYS, "RESULT" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_ERROR", PLUGIN_KEYS, "ERROR" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_CODE", PLUGIN_KEYS, "CODE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_MESSAGE", PLUGIN_KEYS, "MESSAGE" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_NAME", PLUGIN_KEYS, "NAME" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_ARGUMENTS", PLUGIN_KEYS, "ARGUMENTS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_PROTOCOL_VERSION", PLUGIN_KEYS, "PROTOCOL_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_CAPABILITIES", PLUGIN_KEYS, "CAPABILITIES" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_TOOLS", PLUGIN_KEYS, "TOOLS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_WIRE, "KEY_REQUEST_ID", PLUGIN_REQUEST, "PARAM_REQUEST_ID" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_MAIN.resolve("McpRequests.java"), "KEY_REASON", PLUGIN_REQUEST, "PARAM_REASON" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("McpRequests.java"), "MAX_RELAYED_REASON_CHARS", PLUGIN_CONSTANTS, "MAX_RELAYED_REASON_CHARS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "CLIENT_NAME", PLUGIN_CONSTANTS, "PROXY_CLIENT_NAME" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "PROTOCOL_VERSION", PLUGIN_CONSTANTS, "PROTOCOL_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEADER_PROTOCOL_VERSION", PLUGIN_CONSTANTS, "HEADER_PROTOCOL_VERSION" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_KEY_STATUS", PLUGIN_SERVER_RESPONSES, "KEY_STATUS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_OK", PLUGIN_SERVER_RESPONSES, "HEALTH_STATUS_OK" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_STARTING", PLUGIN_SERVER_RESPONSES, "HEALTH_STATUS_STARTING" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "HEALTH_STATUS_DEGRADED", PLUGIN_SERVER_RESPONSES, "HEALTH_STATUS_DEGRADED" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "MAX_CONTENT_CHARS", PLUGIN_OUTPUT_GUARD, "MAX_CONTENT_CHARS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "TRUNCATION_NOTICE", PLUGIN_OUTPUT_GUARD, "TRUNCATION_NOTICE" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Backend.java"), "TOOL_QUEUE_WAIT_MS", PLUGIN_TIMING, "TOOL_QUEUE_WAIT_MS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("Main.java"), "REQUEST_READ_TIMEOUT_S", PLUGIN_SERVER, "REQUEST_READ_TIMEOUT_S" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // The list_projects the proxy asks every EDT for, and the members of the payload it reads.
        { PROXY_MAIN.resolve("ProjectRouter.java"), "TOOL_LIST_PROJECTS", PLUGIN_LIST_PROJECTS, "NAME" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("ProjectListing.java"), "ARG_FORMAT", PLUGIN_LIST_PROJECTS, "PARAM_FORMAT" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("ProjectListing.java"), "FORMAT_JSON", PLUGIN_LIST_PROJECTS, "FORMAT_JSON" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_WIRE, "KEY_SUCCESS", PLUGIN_MAIN.resolve("protocol/ToolResult.java"), "KEY_SUCCESS" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_WIRE, "KEY_PROJECTS", PLUGIN_LIST_PROJECTS, "KEY_PROJECTS" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_MAIN.resolve("WorkspaceRouting.java"), "WORKSPACE", PLUGIN_LIST_PROJECTS, "KEY_WORKSPACE" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_WIRE, "KEY_NAME", PLUGIN_LIST_PROJECTS, "KEY_NAME" }, //$NON-NLS-1$ //$NON-NLS-2$
        { PROXY_MAIN.resolve("FanOut.java"), "KEY_STATE", PLUGIN_LIST_PROJECTS, "KEY_STATE" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "KEY_OPEN", PLUGIN_LIST_PROJECTS, "KEY_OPEN" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "KEY_EDT_PROJECT", PLUGIN_LIST_PROJECTS, "KEY_EDT_PROJECT" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        { PROXY_MAIN.resolve("FanOut.java"), "KEY_NATURES", PLUGIN_LIST_PROJECTS, "KEY_NATURES" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    };

    @Test
    public void theProxysWireConstantsAreThePlugins() throws IOException
    {
        // Every row is checked: a drift reported alone would hide the ones after it.
        List<String> drifts = new ArrayList<>();
        for (Object[] row : MIRRORED_CONSTANTS)
        {
            Path plugin = (Path)row[2];
            assumePluginSources(plugin);
            String what = row[1] + " of " + ((Path)row[0]).getFileName() + " has drifted from " + row[3] + " of " + plugin; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            try
            {
                assertEquals(what, initialiser(plugin, (String)row[3]), initialiser((Path)row[0], (String)row[1]));
            }
            catch (AssertionError e)
            {
                drifts.add(e.getMessage());
            }
        }
        assertTrue(String.join(System.lineSeparator(), drifts), drifts.isEmpty());
    }

    /**
     * The versions the proxy accepts in {@code initialize} are the plugin's: a client must not be told a version
     * through the proxy that it would not be told directly.
     */
    @Test
    public void theProxysProtocolVersionsAreThePlugins() throws IOException
    {
        assumePluginSources(PLUGIN_CONSTANTS);
        String text = Files.readString(PLUGIN_CONSTANTS, StandardCharsets.UTF_8);
        Matcher declaration = Pattern.compile("SUPPORTED_VERSIONS\\s*=").matcher(text); //$NON-NLS-1$
        assertTrue(PLUGIN_CONSTANTS + " does not declare SUPPORTED_VERSIONS", declaration.find()); //$NON-NLS-1$
        String initialiser = text.substring(declaration.end(), text.indexOf(';', declaration.end()))
            .replaceAll("//[^\\n]*", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the plugin's SUPPORTED_VERSIONS is no longer McpVersions.LEGACY, which the proxy compiles", //$NON-NLS-1$
            "McpVersions.LEGACY", initialiser); //$NON-NLS-1$
        assertEquals("the proxy's SUPPORTED_PROTOCOL_VERSIONS have drifted from the plugin's SUPPORTED_VERSIONS", //$NON-NLS-1$
            List.copyOf(com.ditrix.edt.mcp.server.protocol.McpVersions.LEGACY), Backend.SUPPORTED_PROTOCOL_VERSIONS);
        assertEquals("the fallback version is the latest supported one", //$NON-NLS-1$
            Backend.PROTOCOL_VERSION, Backend.SUPPORTED_PROTOCOL_VERSIONS.get(0));
    }

    /**
     * The proxy tells a cut list from an old plugin's by the marker of the plugin's notice: the notice is the
     * plugin's ({@link #MIRRORED_CONSTANTS}), so the marker must be in it.
     */
    @Test
    public void theTruncationMarkerIsTheOnePluginsOutputGuardWrites()
    {
        assertTrue("the plugin's notice no longer holds " + ProjectListing.TRUNCATION_MARKER //$NON-NLS-1$
            + ": the proxy would call a cut list an old plugin", //$NON-NLS-1$
            FanOut.TRUNCATION_NOTICE.contains(ProjectListing.TRUNCATION_MARKER));
    }

    private static final Path PLUGIN_REFUSALS = PLUGIN_TEST.resolve("transport/JsonRpcWireBytesTest.java"); //$NON-NLS-1$

    @Test
    public void thePluginsRefusalTableIsTheProxysInputAndAnswerBytes() throws IOException
    {
        assumePluginSources(PLUGIN_REFUSALS);
        List<String> plugin = refusalRows(PLUGIN_REFUSALS);
        List<String> proxy = refusalRows(PROXY_TEST.resolve("JsonRpcRefusalIT.java")); //$NON-NLS-1$
        assertEquals("rows only the plugin's " + PLUGIN_REFUSALS.getFileName() + " has", List.of(), //$NON-NLS-1$ //$NON-NLS-2$
            plugin.stream().filter(row -> !proxy.contains(row)).toList());
        assertEquals("rows only the proxy's JsonRpcRefusalIT has", List.of(), //$NON-NLS-1$
            proxy.stream().filter(row -> !plugin.contains(row)).toList());
    }

    /**
     * The rows of a {@code REFUSALS} table, each as its message and its exact answer ({@code none} for no answer),
     * the constants a cell names resolved in the same file. A cell that is not a string, a constant or a
     * concatenation of those fails the comparison rather than being left out of it.
     */
    private static List<String> refusalRows(Path source) throws IOException
    {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        int start = text.indexOf(" REFUSALS = {"); //$NON-NLS-1$
        assertTrue(source + " has no REFUSALS table", start >= 0); //$NON-NLS-1$
        int end = text.indexOf("\n    };", start); //$NON-NLS-1$
        assertTrue(source + " has no end to its REFUSALS table", end > start); //$NON-NLS-1$
        List<String> rows = new ArrayList<>();
        List<String> cells = new ArrayList<>();
        List<String> cell = new ArrayList<>();
        for (String token : javaTokens(text.substring(text.indexOf('{', start) + 1, end)))
        {
            switch (token)
            {
                case "{" -> cells.clear(); //$NON-NLS-1$
                case "," -> //$NON-NLS-1$
                {
                    if (!cell.isEmpty())
                    {
                        cells.add(value(source, cell));
                        cell.clear();
                    }
                }
                case "}" -> //$NON-NLS-1$
                {
                    cells.add(value(source, cell));
                    cell.clear();
                    assertTrue(source + ": a row without a message and an answer: " + cells, cells.size() >= 2); //$NON-NLS-1$
                    rows.add(cells.get(0) + " => " + cells.get(1)); //$NON-NLS-1$
                }
                default -> cell.add(token);
            }
        }
        assertTrue(source + " has no rows in its REFUSALS table", !rows.isEmpty()); //$NON-NLS-1$
        return rows;
    }

    /**
     * The value of a cell: string literals, constants - of the same file, or {@code Type.NAME} of a type of the same
     * module - and {@code "x".repeat(n)} - {@code n} as {@link #number} reads it - joined by {@code +}; {@code null} is
     * {@code none}.
     */
    private static String value(Path source, List<String> tokens) throws IOException
    {
        String unreadable = source + ": a cell of its REFUSALS table this test cannot read: " + tokens; //$NON-NLS-1$
        assertTrue(unreadable, !tokens.isEmpty());
        if (tokens.equals(List.of("null"))) //$NON-NLS-1$
        {
            return "none"; //$NON-NLS-1$
        }
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++)
        {
            String token = tokens.get(i);
            if (token.startsWith("\"")) //$NON-NLS-1$
            {
                String term = token.substring(1, token.length() - 1).replaceAll("\\\\(.)", "$1"); //$NON-NLS-1$ //$NON-NLS-2$
                if (i + 3 < tokens.size() && tokens.subList(i + 1, i + 4).equals(List.of(".", "repeat", "("))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                {
                    int close = tokens.subList(i + 4, tokens.size()).indexOf(")") + i + 4; //$NON-NLS-1$
                    assertTrue(unreadable, close > i + 4);
                    term = term.repeat(number(source, tokens.subList(i + 4, close)));
                    i = close;
                }
                value.append(term);
            }
            else if (i + 2 < tokens.size() && ".".equals(tokens.get(i + 1))) //$NON-NLS-1$
            {
                Path type = typeSource(source, token);
                value.append(value(type, javaTokens(initialiser(type, tokens.get(i + 2)))));
                i += 2;
            }
            else
            {
                assertTrue(unreadable, token.matches("[A-Z][A-Z0-9_]*")); //$NON-NLS-1$
                value.append(value(source, javaTokens(initialiser(source, token))));
            }
            if (i + 1 < tokens.size())
            {
                i++;
                assertEquals(unreadable, "+", tokens.get(i)); //$NON-NLS-1$
                assertTrue(unreadable, i + 1 < tokens.size());
            }
        }
        return value.toString();
    }

    /**
     * The value of a whole number in a cell: number literals and constants - of the same file, or {@code Type.NAME}
     * of a type of the same module - joined by {@code +} and {@code -}.
     */
    private static int number(Path source, List<String> tokens) throws IOException
    {
        String unreadable = source + ": a number in its REFUSALS table this test cannot read: " + tokens; //$NON-NLS-1$
        assertTrue(unreadable, !tokens.isEmpty());
        int value = 0;
        int sign = 1;
        for (int i = 0; i < tokens.size(); i++)
        {
            String token = tokens.get(i);
            int term;
            if (token.matches("[0-9][0-9_]*")) //$NON-NLS-1$
            {
                term = Integer.parseInt(token.replace("_", "")); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if (i + 2 < tokens.size() && ".".equals(tokens.get(i + 1))) //$NON-NLS-1$
            {
                Path type = typeSource(source, token);
                term = number(type, javaTokens(initialiser(type, tokens.get(i + 2))));
                i += 2;
            }
            else
            {
                assertTrue(unreadable, token.matches("[A-Z][A-Z0-9_]*")); //$NON-NLS-1$
                term = number(source, javaTokens(initialiser(source, token)));
            }
            value += sign * term;
            if (i + 1 < tokens.size())
            {
                i++;
                assertTrue(unreadable, "+".equals(tokens.get(i)) || "-".equals(tokens.get(i))); //$NON-NLS-1$ //$NON-NLS-2$
                sign = "+".equals(tokens.get(i)) ? 1 : -1; //$NON-NLS-1$
                assertTrue(unreadable, i + 1 < tokens.size());
            }
        }
        return value;
    }

    /** The one source of a type of the module a source belongs to, main or test. */
    private static Path typeSource(Path source, String type) throws IOException
    {
        List<Path> found = new ArrayList<>();
        for (Path root : source.startsWith(PLUGIN_MODULE) ? List.of(PLUGIN_MAIN, PLUGIN_TEST) : List.of(PROXY_MAIN, PROXY_TEST))
        {
            try (var files = Files.walk(root))
            {
                files.filter(file -> file.getFileName().toString().equals(type + ".java")).forEach(found::add); //$NON-NLS-1$
            }
        }
        assertEquals(source + " names the type " + type + ": its sources", 1, found.size()); //$NON-NLS-1$ //$NON-NLS-2$
        return found.get(0);
    }

    /** The tokens of Java source text: string literals whole, words, numbers and single characters; comments dropped. */
    private static List<String> javaTokens(String text)
    {
        Matcher token = Pattern.compile("//[^\\n]*|/\\*.*?\\*/|\"(?:[^\"\\\\]|\\\\.)*\"|\\w+|\\S", Pattern.DOTALL) //$NON-NLS-1$
            .matcher(text);
        List<String> tokens = new ArrayList<>();
        while (token.find())
        {
            if (!token.group().startsWith("//") && !token.group().startsWith("/*")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                tokens.add(token.group());
            }
        }
        return tokens;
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

    /**
     * What a constant of a source file is declared to be: the text between its {@code =} and the {@code ;} that ends
     * the declaration - the first one outside a string, a character literal and a comment.
     */
    private static String initialiser(Path source, String constant) throws IOException
    {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        Matcher declaration = Pattern.compile("static final \\w+ " + constant + "\\s*=").matcher(text); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(source + " does not declare " + constant, declaration.find()); //$NON-NLS-1$
        Matcher token = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'|//[^\\n]*|/\\*.*?\\*/|;", //$NON-NLS-1$
            Pattern.DOTALL).matcher(text).region(declaration.end(), text.length());
        while (token.find())
        {
            if (";".equals(token.group())) //$NON-NLS-1$
            {
                return text.substring(declaration.end(), token.start()).strip();
            }
        }
        throw new AssertionError(source + " does not end the declaration of " + constant); //$NON-NLS-1$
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
