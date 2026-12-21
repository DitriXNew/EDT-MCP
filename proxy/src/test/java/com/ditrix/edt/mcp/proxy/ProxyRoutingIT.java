/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.isToolError;
import static com.ditrix.edt.mcp.proxy.McpTestClient.projectArgs;
import static com.ditrix.edt.mcp.proxy.McpTestClient.structuredContent;
import static com.ditrix.edt.mcp.proxy.McpTestClient.toolNames;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.BindException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * End-to-end routing test: two {@link FakeBackend}s serving different projects behind one
 * in-process proxy. Verifies that {@code tools/call} is routed by {@code projectName}
 * (proven by the fake's {@code echo_port} tool), that {@code list_projects} fans out and
 * merges both backends in ascending port order, and that {@code tools/list} exposes the
 * backend tools plus the injected {@code router_*} tools.
 *
 * <p>This class also hosts shared integration-test support ({@link ProxyFixture} and the static
 * helpers) reused by the other ITs; the MCP client they share is {@link McpTestClient}.
 * {@link FakeBackend} contract relied on here (per the spec): {@code FakeBackend(int port,
 * List&lt;String&gt; projects)} with {@code start()}, {@code stop()} and {@code getPort()};
 * port {@code 0} means an ephemeral port.
 */
public class ProxyRoutingIT
{
    /** Project served by the backend on the lower scanned port. */
    static final String PROJECT_A = "ProjectA"; //$NON-NLS-1$
    /** Project served by the backend on the higher scanned port. */
    static final String PROJECT_B = "ProjectB"; //$NON-NLS-1$

    /** The fake's routing-proof tool: its result contains the owning backend's port. */
    static final String TOOL_ECHO_PORT = FakeBackend.TOOL_ECHO_PORT;
    /** The fanned-out tool: merged across every live backend. */
    static final String TOOL_LIST_PROJECTS = ProjectRouter.TOOL_LIST_PROJECTS;
    /** Proxy-self tool: registry snapshot. */
    static final String TOOL_ROUTER_STATUS = ProjectRouter.TOOL_ROUTER_STATUS;
    /** Proxy-self tool: forced registry rescan. */
    static final String TOOL_ROUTER_REFRESH = ProjectRouter.TOOL_ROUTER_REFRESH;

    /** Hard cap per test so a transport hang fails fast instead of wedging the build. */
    @Rule
    public final Timeout globalTimeout = Timeout.seconds(60);

    private FakeBackend backendA;
    private FakeBackend backendB;
    private ProxyFixture proxy;
    private McpTestClient client;
    private int portA;
    private int portB;

    /**
     * Starts backend A (lower port, {@link #PROJECT_A}) and backend B (higher port,
     * {@link #PROJECT_B}), then the proxy scanning exactly that port range, then performs
     * the client handshake. Everything is synchronous, so no readiness polling is needed.
     */
    @Before
    public void setUp() throws Exception
    {
        List<FakeBackend> started = FakeBackend.startAdjacent(port -> new FakeBackend(port, List.of(PROJECT_A)),
            port -> new FakeBackend(port, List.of(PROJECT_B)));
        backendA = started.get(0);
        backendB = started.get(1);
        portA = backendA.getPort();
        portB = backendB.getPort();
        proxy = new ProxyFixture(portA, portB);
        proxy.start();
        client = new McpTestClient(proxy.port());
        client.handshake();
    }

    /** Stops the proxy and both backends (null/double-stop safe). */
    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(backendA);
        stopQuietly(backendB);
    }

    /**
     * {@code tools/call echo_port} with {@code projectName} must reach exactly the owning
     * backend: the response carries that backend's port and not the other one's.
     */
    @Test
    public void testEchoPortRoutesByProjectName() throws Exception
    {
        JsonObject viaA = client.callTool(TOOL_ECHO_PORT, projectArgs(PROJECT_A));
        assertFalse("echo_port for " + PROJECT_A + " must succeed: " + viaA, isToolError(viaA)); //$NON-NLS-1$ //$NON-NLS-2$
        String bodyA = viaA.toString();
        assertTrue("call for " + PROJECT_A + " must reach backend :" + portA + ": " + bodyA, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            bodyA.contains(String.valueOf(portA)));
        assertFalse("call for " + PROJECT_A + " must NOT reach backend :" + portB + ": " + bodyA, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            bodyA.contains(String.valueOf(portB)));

        JsonObject viaB = client.callTool(TOOL_ECHO_PORT, projectArgs(PROJECT_B));
        assertFalse("echo_port for " + PROJECT_B + " must succeed: " + viaB, isToolError(viaB)); //$NON-NLS-1$ //$NON-NLS-2$
        String bodyB = viaB.toString();
        assertTrue("call for " + PROJECT_B + " must reach backend :" + portB + ": " + bodyB, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            bodyB.contains(String.valueOf(portB)));
        assertFalse("call for " + PROJECT_B + " must NOT reach backend :" + portA + ": " + bodyB, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            bodyB.contains(String.valueOf(portA)));
    }

    /**
     * A client sending {@code Accept: application/json} ONLY (no {@code text/event-stream})
     * must get back a PLAIN JSON response for a ROUTED {@code tools/call} - the backend must
     * be told the client's real {@code Accept} header instead of the proxy's own hardcoded
     * default, so the byte-for-byte relay produces the framing the client actually asked for
     * (the defect: the relay used to always ask the backend for SSE regardless of what the
     * client wanted, then relay that SSE body verbatim even to a strict-JSON client).
     */
    @Test
    public void testStrictJsonAcceptYieldsPlainJsonForARoutedToolCall() throws Exception
    {
        HttpResponse<String> response =
            client.callToolRaw(TOOL_ECHO_PORT, projectArgs(PROJECT_A), "application/json"); //$NON-NLS-1$

        assertEquals("routed tools/call must still succeed at the HTTP level", 200, response.statusCode()); //$NON-NLS-1$
        String contentType = response.headers().firstValue("Content-Type").orElse(""); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("Accept: application/json must NOT get an SSE response: " + contentType, //$NON-NLS-1$
            contentType.contains(McpWire.TEXT_EVENT_STREAM));
        assertTrue("expected a plain JSON content type: " + contentType, //$NON-NLS-1$
            contentType.contains("application/json")); //$NON-NLS-1$
        String body = response.body().trim();
        assertTrue("expected a bare JSON object body, not an SSE frame: " + body, body.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject parsed = JsonParser.parseString(body).getAsJsonObject();
        assertFalse("echo_port must succeed: " + parsed, isToolError(parsed)); //$NON-NLS-1$
        assertTrue("the call must still reach backend :" + portA + ": " + body, //$NON-NLS-1$ //$NON-NLS-2$
            body.contains(String.valueOf(portA)));
    }

    /**
     * {@code list_projects} is fanned out to every live backend and merged; the projects
     * arrive in ascending backend port order, so the expected merge is [A, B].
     */
    @Test
    public void testListProjectsMergesBothBackends() throws Exception
    {
        // format=json is the MACHINE contract: the merged machine payload carries every backend's
        // projects. (The default format=md returns the human table instead - asserted below.)
        JsonObject jsonArgs = new JsonObject();
        jsonArgs.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject response = client.callTool(TOOL_LIST_PROJECTS, jsonArgs);
        assertFalse("merged list_projects must succeed: " + response, isToolError(response)); //$NON-NLS-1$
        JsonObject structured = structuredContent(response);
        assertTrue("merged result must keep the projects array: " + structured, //$NON-NLS-1$
            structured.has("projects") && structured.get("projects").isJsonArray()); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> names = new ArrayList<>();
        for (JsonElement project : structured.getAsJsonArray("projects")) //$NON-NLS-1$
        {
            names.add(project.getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
        }
        assertEquals("projects must merge in ascending backend port order", //$NON-NLS-1$
            List.of(PROJECT_A, PROJECT_B), names);

        // The DEFAULT (format=md) shape mirrors a direct markdown call: the merged human table, and
        // no structuredContent - the proxy must not force the machine payload on a markdown caller.
        JsonObject mdResponse = client.callTool(TOOL_LIST_PROJECTS, new JsonObject());
        assertFalse("default list_projects must succeed: " + mdResponse, isToolError(mdResponse)); //$NON-NLS-1$
        assertFalse("the md default must not carry structuredContent: " + mdResponse, //$NON-NLS-1$
            mdResponse.getAsJsonObject("result").has("structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A client that declares it cannot accept {@code structuredContent} must not be sent one by the
     * fan-out either. The proxy answers {@code initialize} ITSELF, so the backends never see that
     * capability and cannot apply their own gate - the proxy has to remember it and mirror what a
     * DIRECT backend call would return to that client: the merged payload as text.
     */
    @Test
    public void testStructuredContentOptOutIsHonouredByTheFanOut() throws Exception
    {
        McpTestClient optedOut = new McpTestClient(proxy.port());
        optedOut.handshake(McpTestClient.structuredContentOptOut());

        JsonObject jsonArgs = new JsonObject();
        jsonArgs.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject response = optedOut.callTool(TOOL_LIST_PROJECTS, jsonArgs);

        assertFalse("the opted-out call must still succeed: " + response, isToolError(response)); //$NON-NLS-1$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        assertFalse("an opted-out client must not receive structuredContent: " + result, //$NON-NLS-1$
            result.has("structuredContent")); //$NON-NLS-1$
        // The data must survive the downgrade: both backends' projects, delivered as text.
        JsonObject payload = Json.parseObject(
            result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> names = new ArrayList<>();
        for (JsonElement project : payload.getAsJsonArray("projects")) //$NON-NLS-1$
        {
            names.add(project.getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$
        }
        assertEquals("the text payload must carry every backend's projects", //$NON-NLS-1$
            List.of(PROJECT_A, PROJECT_B), names);

        // No regression for everyone else: a client that did NOT opt out still gets the field.
        assertTrue("a default client must still receive structuredContent", //$NON-NLS-1$
            structuredContent(client.callTool(TOOL_LIST_PROJECTS, jsonArgs)).has("projects")); //$NON-NLS-1$
    }

    /**
     * A routed call to a BACKEND must honour the opt-out too. The backends share one handshake, made
     * by the proxy with its own capabilities, so a backend cannot know this client opted out - a
     * byte-for-byte relay would hand it the structuredContent it rejected.
     */
    @Test
    public void testStructuredContentOptOutAppliesToBackendRoutedCalls() throws Exception
    {
        McpTestClient optedOut = new McpTestClient(proxy.port());
        optedOut.handshake(McpTestClient.structuredContentOptOut());

        JsonObject args = projectArgs(PROJECT_A);
        JsonObject response = optedOut.callTool(TOOL_ECHO_PORT, args);

        assertFalse("the routed call must still succeed: " + response, isToolError(response)); //$NON-NLS-1$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        assertFalse("an opted-out client must not receive structuredContent: " + result, //$NON-NLS-1$
            result.has("structuredContent")); //$NON-NLS-1$
        // The DATA must survive: the backend's payload moves into the text channel.
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the payload must still name the serving backend: " + text, //$NON-NLS-1$
            text.contains(String.valueOf(portA)));

        // No regression for everyone else: a client that did not opt out still gets the field.
        assertTrue("a default client must still receive structuredContent", //$NON-NLS-1$
            client.callTool(TOOL_ECHO_PORT, args).getAsJsonObject("result").has("structuredContent")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The opt-out rewrite must preserve an SSE body with SEVERAL events: every event keeps its place
     * and its framing, and only the structured payloads inside them are moved into the text channel.
     */
    @Test
    public void testOptOutRewriteKeepsEveryEventOfAnSseBody() throws Exception
    {
        String body = "event: message\nid: 1\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"," //$NON-NLS-1$
            + "\"params\":{\"progress\":1}}\n\nevent: message\nid: 2\ndata: {\"jsonrpc\":\"2.0\",\"id\":7," //$NON-NLS-1$
            + "\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Done\"}],\"structuredContent\":" //$NON-NLS-1$
            + "{\"success\":true,\"port\":123}}}\n\n"; //$NON-NLS-1$

        String rewritten = McpProxyHandler.rewriteEnvelopesForTest(body);

        assertTrue("the progress notification must survive verbatim: " + rewritten, //$NON-NLS-1$
            rewritten.contains("notifications/progress")); //$NON-NLS-1$
        assertTrue("the framing must survive: " + rewritten, //$NON-NLS-1$
            rewritten.contains("event: message") && rewritten.contains("id: 1") //$NON-NLS-1$ //$NON-NLS-2$
                && rewritten.contains("id: 2")); //$NON-NLS-1$
        assertFalse("the structured field must be gone: " + rewritten, //$NON-NLS-1$
            rewritten.contains("\"structuredContent\"")); //$NON-NLS-1$
        assertTrue("the payload must survive in the text channel: " + rewritten, //$NON-NLS-1$
            rewritten.contains("\\\"port\\\":123")); //$NON-NLS-1$
    }

    /**
     * {@code tools/list} for a client that declined {@code structuredContent}: its tool results carry no structured
     * payload, so a descriptor that still declared an {@code outputSchema} would make a strict client reject them.
     * The proxy serves the list from one shared backend session, so it has to drop the schema itself - from a live
     * answer and from the cached one - while a default client keeps it.
     */
    @Test
    public void testStructuredContentOptOutDropsOutputSchemaFromToolsList() throws Exception
    {
        McpTestClient optedOut = new McpTestClient(proxy.port());
        optedOut.handshake(McpTestClient.structuredContentOptOut());

        assertEquals("a default client keeps the backend's outputSchema", ECHO_PORT_OUTPUT_SCHEMA, //$NON-NLS-1$
            echoPortDescriptor(client.listTools()).get("outputSchema")); //$NON-NLS-1$
        assertOutputSchemaDropped("live", optedOut.listTools()); //$NON-NLS-1$

        // The same from the cache: no backend left to ask.
        backendA.stop();
        backendB.stop();
        assertOutputSchemaDropped("cached", optedOut.listTools()); //$NON-NLS-1$
        assertEquals("the cached list keeps the schema for a default client", ECHO_PORT_OUTPUT_SCHEMA, //$NON-NLS-1$
            echoPortDescriptor(client.listTools()).get("outputSchema")); //$NON-NLS-1$
    }

    /**
     * {@code initialize} answers the client's protocol version only when the proxy supports it, as the plugin does; an
     * unknown one gets the proxy's latest instead of an echo of a protocol it does not speak.
     */
    @Test
    public void testInitializeNegotiatesTheProtocolVersion() throws Exception
    {
        assertEquals("an unknown version gets the latest", Backend.PROTOCOL_VERSION, //$NON-NLS-1$
            initializedVersion("2099-01-01")); //$NON-NLS-1$
        assertEquals("a supported older version is kept", "2025-06-18", initializedVersion("2025-06-18")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("no version gets the latest", Backend.PROTOCOL_VERSION, initializedVersion(null)); //$NON-NLS-1$
    }

    private String initializedVersion(String requested) throws Exception
    {
        JsonObject params = McpTestClient.initializeParams(new JsonObject());
        params.remove("protocolVersion"); //$NON-NLS-1$
        if (requested != null)
        {
            params.addProperty("protocolVersion", requested); //$NON-NLS-1$
        }
        JsonObject answer = new McpTestClient(proxy.port()).request("initialize", params); //$NON-NLS-1$
        return answer.getAsJsonObject("result").get("protocolVersion").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The {@code outputSchema} {@link FakeBackend} declares for {@code echo_port}. */
    private static final JsonElement ECHO_PORT_OUTPUT_SCHEMA = JsonParser.parseString("{\"type\":\"object\"}"); //$NON-NLS-1$

    private static void assertOutputSchemaDropped(String which, JsonObject toolsList)
    {
        assertTrue("the " + which + " list still names the tool: " + toolsList, //$NON-NLS-1$ //$NON-NLS-2$
            toolNames(toolsList).contains(TOOL_ECHO_PORT));
        for (JsonElement tool : toolsList.getAsJsonObject("result").getAsJsonArray("tools")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse("an opted-out client gets no outputSchema in the " + which + " list: " + tool, //$NON-NLS-1$ //$NON-NLS-2$
                tool.getAsJsonObject().has("outputSchema")); //$NON-NLS-1$
        }
    }

    private static JsonObject echoPortDescriptor(JsonObject toolsList)
    {
        for (JsonElement tool : toolsList.getAsJsonObject("result").getAsJsonArray("tools")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (TOOL_ECHO_PORT.equals(tool.getAsJsonObject().get("name").getAsString())) //$NON-NLS-1$
            {
                return tool.getAsJsonObject();
            }
        }
        throw new AssertionError("no " + TOOL_ECHO_PORT + " in " + toolsList); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * An event whose payload arrives as SEVERAL {@code data:} lines (the SSE spec allows it, the
     * client joins them with a newline) must be rewritten as ONE envelope - parsing the fragments
     * separately would parse nothing and the opted-out field would survive. CRLF bodies too.
     */
    @Test
    public void testOptOutRewriteHandlesMultiLineAndCrlfSseData() throws Exception
    {
        // The decoder's edge cases (SseFramingTest.SPLIT_EVENTS), each with an envelope split across its data lines.
        for (String[] framing : SseFramingTest.SPLIT_EVENTS)
        {
            String rewritten = McpProxyHandler.rewriteEnvelopesForTest(SseFramingTest.splitEvent(framing,
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":", //$NON-NLS-1$
                "{\"content\":[],\"structuredContent\":{\"success\":true,\"port\":123}}}")); //$NON-NLS-1$

            assertFalse(framing[0] + " - a split envelope must still lose the field: " + rewritten, //$NON-NLS-1$
                rewritten.contains("\"structuredContent\"")); //$NON-NLS-1$
            assertTrue(framing[0] + " - its payload must survive in the text channel: " + rewritten, //$NON-NLS-1$
                rewritten.contains("\\\"port\\\":123")); //$NON-NLS-1$
            assertFalse(framing[0] + " - no doubled carriage return: " + rewritten, rewritten.contains("\r\r")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(framing[0] + " - the line endings it came with: " + rewritten, //$NON-NLS-1$
                framing[1].contains("\r\n"), rewritten.contains("\r\n")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String interleaved = McpProxyHandler.rewriteEnvelopesForTest(
            SseFramingTest.splitEvent(SseFramingTest.SPLIT_EVENTS[1], "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":", //$NON-NLS-1$
                "{\"content\":[],\"structuredContent\":{}}}")); //$NON-NLS-1$
        assertTrue("the field between the data lines survives: " + interleaved, interleaved.contains("id: 9")); //$NON-NLS-1$ //$NON-NLS-2$

        // A body that ends exactly on a data line must not gain a trailing newline.
        String noTrailingNewline = "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[]}}"; //$NON-NLS-1$
        assertEquals("a body without a trailing newline must keep it that way", //$NON-NLS-1$
            noTrailingNewline, McpProxyHandler.rewriteEnvelopesForTest(noTrailingNewline));
    }

    /**
     * {@code tools/list} through the proxy = the first backend's tools (the fake serves two)
     * with the two {@code router_*} descriptors injected on top.
     */
    @Test
    public void testToolsListContainsFakeAndRouterTools() throws Exception
    {
        JsonObject response = client.listTools();
        Set<String> names = toolNames(response);
        assertTrue("tools/list must contain router_status: " + names, names.contains(TOOL_ROUTER_STATUS)); //$NON-NLS-1$
        assertTrue("tools/list must contain router_refresh: " + names, names.contains(TOOL_ROUTER_REFRESH)); //$NON-NLS-1$
        long fakeToolCount = names.stream().filter(name -> !name.startsWith("router_")).count(); //$NON-NLS-1$
        assertEquals("expected the FakeBackend's two tools besides the router ones: " + names, 2, fakeToolCount); //$NON-NLS-1$
        assertEquals("expected exactly 2 fake + 2 router tools: " + names, 4, names.size()); //$NON-NLS-1$
    }

    // ------------------------------------------------------------------------------------
    // Shared IT support (used by HotplugFailoverIT and ZeroBackendAndDupIT too)
    // ------------------------------------------------------------------------------------

    /**
     * Reserves consecutive ports for tests that need an empty scan range. Independent
     * ephemeral ports can be thousands of ports apart, and discovery probes every port
     * between the endpoints. Use {@link FakeBackend#startAdjacent} for live backends.
     */
    static int[] reserveFreePorts(int count) throws IOException
    {
        for (int attempt = 0; attempt < FakeBackend.ADJACENT_RUNS; attempt++)
        {
            ServerSocket[] sockets = new ServerSocket[count];
            int[] ports = new int[count];
            try
            {
                for (int i = 0; i < count; i++)
                {
                    int port = i == 0 ? 0 : ports[i - 1] + 1;
                    if (port > 65535)
                    {
                        throw new BindException("Port range exceeds 65535"); //$NON-NLS-1$
                    }
                    sockets[i] = new ServerSocket(port);
                    ports[i] = sockets[i].getLocalPort();
                }
                return ports;
            }
            catch (BindException taken)
            {
                // Retry from another ephemeral port once this partial range is released.
            }
            finally
            {
                for (ServerSocket socket : sockets)
                {
                    if (socket != null)
                    {
                        socket.close();
                    }
                }
            }
        }
        throw new IOException("Could not reserve " + count + " adjacent test ports"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static void assertPort(int expected, JsonObject response)
    {
        assertFalse(response.toString(), isToolError(response));
        assertEquals(expected, structuredContent(response).get("port").getAsInt());
    }

    /**
     * Polls {@code GET /health} on {@code port} until it stops answering (an {@link IOException}
     * on the connection attempt) or {@code timeoutMillis} elapses, whichever comes first. Used by
     * the {@code stop}/{@code POST /admin/shutdown} tests ({@code CliIT}, {@code AdminShutdownIT})
     * to observe the proxy actually stopping asynchronously (the response to the shutdown request
     * is sent before the server itself stops - see {@code ProxyServer#triggerShutdown}).
     *
     * @param port the port to poll
     * @param timeoutMillis how long to wait before giving up
     * @throws AssertionError when the port still answers after the timeout
     */
    static void awaitHealthUnreachable(int port, long timeoutMillis) throws InterruptedException
    {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI uri = URI.create("http://127.0.0.1:" + port + "/health"); //$NON-NLS-1$ //$NON-NLS-2$
        Poller.waitUntil("port :" + port + " stops answering /health", timeoutMillis, () -> { //$NON-NLS-1$ //$NON-NLS-2$
            try
            {
                client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(1)).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
                return false;
            }
            catch (IOException expected)
            {
                return true;
            }
            catch (InterruptedException e)
            {
                // Kept for Poller, whose next sleep throws it.
                Thread.currentThread().interrupt();
                return false;
            }
        });
    }

    /**
     * Stops a backend, tolerating {@code null} and an already-stopped server (a test may
     * stop a backend mid-scenario; teardown must still be safe).
     *
     * @param backend the backend to stop, may be {@code null}
     */
    static void stopQuietly(FakeBackend backend)
    {
        if (backend == null)
        {
            return;
        }
        try
        {
            backend.stop();
        }
        catch (RuntimeException e)
        {
            // already stopped - nothing to clean up
        }
    }

    /**
     * The fixture of the tests that follow a call from its client to its EDT and back: two EDTs that, like the plugin,
     * issue every client a session of its own - A on the lower port with {@link #PROJECT_A}, B with
     * {@link #PROJECT_B} - behind one proxy that scanned them once.
     */
    public abstract static class TwoEdts
    {
        @Rule
        public final Timeout globalTimeout = Timeout.seconds(60);

        FakeBackend backendA;
        FakeBackend backendB;
        ProxyFixture proxy;

        @Before
        public void startEdtsAndProxy() throws Exception
        {
            List<FakeBackend> started = FakeBackend.startAdjacent(port -> FakeBackend.withOwnSessions(port, PROJECT_A),
                port -> FakeBackend.withOwnSessions(port, PROJECT_B));
            backendA = started.get(0);
            backendB = started.get(1);
            proxy = new ProxyFixture(backendA.getPort(), backendB.getPort());
            proxy.start();
        }

        @After
        public void stopProxyAndEdts()
        {
            if (proxy != null)
            {
                proxy.stop();
            }
            stopQuietly(backendA);
            stopQuietly(backendB);
        }

        /** @return the proxy's handle of that fake EDT, from its live snapshot */
        Backend backendOf(FakeBackend edt)
        {
            return proxy.registry().live().stream().filter(backend -> backend.getPort() == edt.getPort()).findFirst()
                .orElseThrow();
        }
    }

    /**
     * The proxy under test, wired exactly like {@code Main} does it (config → registry →
     * handler → server) but WITHOUT the periodic refresh loop: the tests drive scans
     * explicitly ({@link #start()} performs one) or rely on the router's on-miss rescan,
     * which keeps every scenario deterministic.
     */
    static final class ProxyFixture
    {
        private final ProxyConfig config;
        private final BackendRegistry registry;
        private final McpProxyHandler handler;
        private final ProxyServer server;
        private final SessionManager sessions;
        /** How far the clock of the proxy's client sessions is moved ahead, in nanoseconds. */
        final java.util.concurrent.atomic.AtomicLong sessionClockAhead = new java.util.concurrent.atomic.AtomicLong();

        /**
         * Builds the proxy bound to an ephemeral port, scanning exactly the given range.
         * The refresh interval is set huge on purpose — nothing may refresh behind the
         * test's back.
         *
         * @param scanFrom first scanned backend port (inclusive)
         * @param scanTo last scanned backend port (inclusive)
         */
        ProxyFixture(int scanFrom, int scanTo)
        {
            this(scanFrom, scanTo, 3600);
        }

        ProxyFixture(int scanFrom, int scanTo, int refreshSeconds)
        {
            this(ProxyConfig.parse(new String[] {
                "--port", "0", //$NON-NLS-1$ //$NON-NLS-2$
                "--scan", scanFrom + "-" + scanTo, //$NON-NLS-1$ //$NON-NLS-2$
                "--refresh", Integer.toString(refreshSeconds), //$NON-NLS-1$
                "--timeout", "15" }, //$NON-NLS-1$ //$NON-NLS-2$
                Map.of()));
        }

        ProxyFixture(ProxyConfig config)
        {
            this.config = config;
            registry = new BackendRegistry(config);
            sessions = new SessionManager(() -> System.nanoTime() + sessionClockAhead.get());
            handler = new McpProxyHandler(config, registry, sessions);
            server = new ProxyServer(config, registry, handler);
        }

        int activeSessions()
        {
            return sessions.activeCount();
        }

        /** @return the proxy's own client sessions */
        SessionManager sessions()
        {
            return sessions;
        }

        void startPeriodicRefresh(java.util.concurrent.ScheduledExecutorService scheduler)
        {
            registry.startPeriodicRefresh(scheduler);
        }

        /** @return the configuration this fixture's proxy runs with */
        ProxyConfig config()
        {
            return config;
        }

        /**
         * The registry behind this fixture.
         *
         * @return the registry, so a test can replace its scan
         */
        BackendRegistry registry()
        {
            return registry;
        }

        /**
         * The {@code /mcp} handler this fixture serves with.
         *
         * @return the handler, so a test can reach a seam the wire does not expose (e.g. the
         *         worker pool its admission control reads)
         */
        McpProxyHandler handler()
        {
            return handler;
        }

        /** Starts the HTTP server and performs one synchronous backend scan. */
        void start()
        {
            start(() -> {});
        }

        /** Allows a fixture to release a reserved backend port after the proxy binds. */
        void start(Runnable beforeScan)
        {
            server.start();
            beforeScan.run();
            registry.refresh();
        }

        /** Stops the HTTP server. */
        void stop()
        {
            server.stop();
        }

        /**
         * Returns the actual bound proxy port.
         *
         * @return the port the proxy listens on
         */
        int port()
        {
            return server.getPort();
        }
    }
}
