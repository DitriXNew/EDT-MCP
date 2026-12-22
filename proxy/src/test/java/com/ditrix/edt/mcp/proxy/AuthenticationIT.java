/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.proxy.McpTestClient.errorText;
import static com.ditrix.edt.mcp.proxy.McpTestClient.isToolError;
import static com.ditrix.edt.mcp.proxy.McpTestClient.projectArgs;
import static com.ditrix.edt.mcp.proxy.McpTestClient.structuredContent;
import static com.ditrix.edt.mcp.proxy.ProxyRoutingIT.*;
import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;

import com.ditrix.edt.mcp.proxy.ProxyRoutingIT.ProxyFixture;
import com.google.gson.JsonObject;

/** Real HTTP tests with two independently authenticated EDT backends and a protected loopback listener. */
public class AuthenticationIT
{
    /** Longer than any answer these tests wait for. */
    private static final int SEND_TIMEOUT_S = 30;

    private static final String CLIENT_TOKEN = "test-proxy-client-key";
    private static final String FIRST_TOKEN = "test-first-edt-key";
    private static final String SECOND_TOKEN = "test-second-edt-key";
    private static final String INITIALIZE = McpTestClient.initializeRequest(new JsonObject());
    private static final String PING = McpTestClient.requestMessage("2", McpWire.METHOD_PING, null);

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();
    @Rule
    public final Timeout timeout = Timeout.seconds(30);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private FakeBackend first;
    private FakeBackend second;
    private Properties properties;
    private ProxyFixture proxy;
    private McpTestClient client;

    @Before
    public void setUp() throws Exception
    {
        java.util.List<FakeBackend> started = FakeBackend.startAdjacent(
            port -> backend(port, "Alpha", FIRST_TOKEN, "/work/first"), //$NON-NLS-1$ //$NON-NLS-2$
            port -> backend(port, "Beta", SECOND_TOKEN, "/work/second")); //$NON-NLS-1$ //$NON-NLS-2$
        first = started.get(0);
        second = started.get(1);
        int[] ports = { first.getPort(), second.getPort() };
        properties = ProxyCredentialsTest.properties("port", "0", "scan", ports[0] + "-" + ports[1],
            "refresh", "3600", "timeout", "3", "bind", "127.0.0.1", "authToken", CLIENT_TOKEN,
            "backend." + ports[0] + ".token", FIRST_TOKEN, "backend." + ports[1] + ".token", SECOND_TOKEN);
    }

    @Test
    public void unverifiedResponderReceivesNeitherTokenNorCatalogRequest() throws Exception
    {
        first.setProofToken(null);
        connect();
        assertNotNull(client.listTools().getAsJsonObject("result"));
        assertEquals(1, second.toolsListCount());
        assertEquals(0, first.toolsListCount());
        assertEquals(0, first.getInitializeCount());
        assertNull(first.lastAuthorization());
        assertTrue(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString()
            .contains("failed endpoint proof"));
    }

    @Test
    public void endpointVerificationDoesNotConsumeTheOperationBodyBudget() throws Exception
    {
        Backend backend = new Backend(first.getPort(), http, 1, FIRST_TOKEN, new BackendRegistry.StopMark());
        backend.listProjects(-1, null);
        var worker = Executors.newSingleThreadExecutor();
        try (var gate = first.holdHealth())
        {
            var call = worker.submit(() -> backend.send(McpTestClient.toolCallRequest("1",
                FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, 1));
            assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
            // Delay only the proof, after it has started. The actual operation replies immediately.
            java.util.concurrent.CompletableFuture.delayedExecutor(1150, TimeUnit.MILLISECONDS).execute(gate::close);
            assertPort(first.getPort(), Json.parseObject(call.get(5, TimeUnit.SECONDS)));
        }
        finally
        {
            worker.shutdownNow();
        }
    }

    @Test
    public void proofTimeoutOnAnEstablishedSessionIsNotASentOperation() throws Exception
    {
        connect();
        String tool = FakeBackend.TOOL_ECHO_PORT;
        assertPort(first.getPort(), client.callTool(tool, projectArgs("Alpha")));
        assertEquals(1, first.toolCalls(tool).size());
        try (var gate = first.holdHealth())
        {
            String error = errorText(client.callTool(tool, projectArgs("Alpha")));
            assertTrue(gate.held() > 0);
            assertEquals(1, first.toolCalls(tool).size());
            assertTrue(error, error.contains(McpWire.NOTHING_RAN_RETRY_IS_SAFE));
        }
    }

    @After
    public void tearDown()
    {
        if (proxy != null)
        {
            proxy.stop();
        }
        stopQuietly(first);
        stopQuietly(second);
    }

    @Test
    public void discoversAndRoutesTwoEdtsWithoutForwardingTheClientToken() throws Exception
    {
        connect();
        assertPort(first.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")));
        assertPort(second.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Beta")));
        JsonObject args = new JsonObject();
        args.addProperty("format", "json");
        assertEquals(4, structuredContent(client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, args)).getAsJsonArray("projects").size());
        assertNotNull(client.listTools().getAsJsonObject("result"));
        assertEquals("Bearer " + FIRST_TOKEN, first.lastAuthorization());
        assertEquals("Bearer " + SECOND_TOKEN, second.lastAuthorization());
        assertEquals(0, first.rejectedAuthCount());
        assertEquals(0, second.rejectedAuthCount());
        assertNoSecrets(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString());
    }

    @Test
    public void edtTokensWithPunctuationAndSpacesSurviveTheHttpRoundTrip() throws Exception
    {
        String firstToken = "p@ss!word with  spaces";
        StringBuilder printableAscii = new StringBuilder("all-ascii:");
        for (char c = 0x20; c <= 0x7E; c++)
        {
            printableAscii.append(c);
        }
        String secondToken = printableAscii.toString();
        first.setAuthToken(firstToken);
        second.setAuthToken(secondToken);
        properties.setProperty("backend." + first.getPort() + ".token", " \t" + firstToken + "\t ");
        properties.setProperty("backend." + second.getPort() + ".token", secondToken);
        connect();
        assertEquals("Bearer " + firstToken, first.lastAuthorization());
        assertEquals("Bearer " + secondToken, second.lastAuthorization());
        assertPort(first.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")));
        assertPort(second.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Beta")));
        assertEquals(0, first.rejectedAuthCount());
        assertEquals(0, second.rejectedAuthCount());
        String status = client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString();
        assertFalse(status.contains(firstToken));
        assertFalse(status.contains(secondToken));
        assertNoSecrets(status);
    }

    @Test
    public void workspaceSelectionAndReconnectPreserveTheCorrectEdtCredential() throws Exception
    {
        connect();
        JsonObject args = projectArgs("Shared");
        args.addProperty(WorkspaceRouting.WORKSPACE, "/work/second");
        assertPort(second.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, args));
        int initializations = second.getInitializeCount();
        second.stop();
        second.invalidateSessions();
        second.start();
        assertPort(second.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, args));
        assertTrue(second.getInitializeCount() > initializations);
        assertEquals("Bearer " + SECOND_TOKEN, second.lastAuthorization());
        assertEquals(0, second.rejectedAuthCount());
    }

    private HttpRequest.Builder post(String method, String version, String fields)
    {
        String body = """
            {"jsonrpc":"2.0","id":7,"method":"%s","params":{%s"_meta":{
            "io.modelcontextprotocol/protocolVersion":"%s","io.modelcontextprotocol/clientCapabilities":{}}}}
            """.formatted(method, fields, version);
        return HttpRequest.newBuilder(uri("/mcp")).timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/json").header("MCP-Protocol-Version", version)
            .header("Mcp-Method", method).header("Authorization", "Bearer " + CLIENT_TOKEN)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception
    {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test public void eachLegacyHandshakeKeepsItsOwnSessionAfterModernDiscovery() throws Exception
    {
        start();
        assertEquals(200, send(post("server/discover", "2026-07-28", "")
            .header("Edt-Workspace", "/work/second")).statusCode());
        for (String legacy : com.ditrix.edt.mcp.server.protocol.McpVersions.LEGACY)
        {
            var init = send(post("initialize", legacy, "\"protocolVersion\":\"" + legacy + "\","));
            String session = init.headers().firstValue(McpWire.HEADER_SESSION_ID).orElseThrow();
            var result = Json.parseObject(init.body()).getAsJsonObject("result");
            assertEquals(legacy, result.get("protocolVersion").getAsString());
            assertFalse(result.getAsJsonObject("capabilities").has("extensions"));
            var ping = send(post("ping", legacy, "").header(McpWire.HEADER_SESSION_ID, session));
            assertEquals(JsonRpc.result(new JsonObject(), 7), ping.body());
        }
        assertEquals(1, second.stateless.get());
        assertEquals(0, first.stateless.get());
    }

    @Test public void statelessSelectionAndIsolation() throws Exception
    {
        start();
        for (String legacy : com.ditrix.edt.mcp.server.protocol.McpVersions.LEGACY)
        {
            var refusal = send(post("skills/list", legacy, ""));
            assertEquals(400, refusal.statusCode());
            assertTrue(refusal.body(), refusal.body().contains(McpWire.REFUSAL_MISSING_SESSION));
        }
        String modern = "2026-07-28";
        var probe = post("server/discover", modern, "");
        assertEquals(401, send(probe.copy().setHeader("Authorization", "wrong")).statusCode());
        assertEquals(403, send(probe.copy().header("Origin", "https://evil.invalid")).statusCode());
        var ambiguous = send(probe);
        assertEquals(400, ambiguous.statusCode());
        assertTrue(ambiguous.body(), ambiguous.body().contains("Alpha") && ambiguous.body().contains("Beta"));
        assertEquals(0, first.stateless.get() + second.stateless.get());
        for (String method : java.util.List.of("server/discover", "skills/list", "skills/get", "resources/read"))
        {
            boolean read = method.equals("resources/read");
            String uri = "skill://x/SKILL.md";
            var request = post(method, modern, read || method.equals("skills/get") ? "\"uri\":\"" + uri + "\"," : "")
                .header("Edt-Workspace", "/work/second").header("Mcp-Session-Id", "ignore")
                .header("Mcp-Param-Unrecognized", "pass-through");
            if (read) { request.header("Mcp-Name", uri); }
            var result = send(request);
            assertEquals(result.body(), 200, result.statusCode());
            assertEquals(second.modernBody, result.body());
            assertEquals(method, second.mirrored.getFirst("Mcp-Method"));
            assertNull(second.mirrored.getFirst("Mcp-Session-Id"));
            assertEquals("pass-through", second.mirrored.getFirst("Mcp-Param-Unrecognized"));
            assertEquals(read ? uri : null, second.mirrored.getFirst("Mcp-Name"));
            assertEquals("Bearer " + SECOND_TOKEN, second.lastAuthorization());
        }
        var invalid = send(probe.header("Edt-Workspace", "/work/second").setHeader("Mcp-Method", "wrong"));
        assertEquals(400, invalid.statusCode());
        assertTrue(invalid.body().contains("-32020"));
        assertEquals(5, second.stateless.get());
        assertEquals(0, first.stateless.get());
        assertEquals(0, proxy.activeSessions());
    }

    @Test public void statelessCallsRequireUniqueOwnershipAndFreshProof() throws Exception
    {
        start();
        var call = post("tools/call", "2026-07-28",
            "\"name\":\"echo_port\",\"arguments\":{\"projectName\":\"Alpha\"},").header("Mcp-Name", "echo_port");
        assertEquals(200, send(call).statusCode());
        assertEquals(1, first.stateless.get());
        var duplicate = send(post("tools/call", "2026-07-28",
            "\"name\":\"echo_port\",\"arguments\":{\"projectName\":\"Shared\"},").header("Mcp-Name", "echo_port"));
        assertEquals(400, duplicate.statusCode());
        assertTrue(duplicate.body().contains("Shared"));
        first.setWorkspace("/work/replaced");
        assertEquals(502, send(call).statusCode());
        assertEquals(1, first.stateless.get());
        first.setWorkspace("/work/first");
        first.setProofToken(null);
        assertEquals(502, send(call).statusCode());
        assertEquals(1, first.stateless.get());
        assertEquals(0, second.stateless.get());
    }

    @Test
    public void refusesUnauthenticatedRequestsBeforeParsingOrAllocatingSessions() throws Exception
    {
        start();
        for (String token : new String[] { null, "wrong-key", FIRST_TOKEN, SECOND_TOKEN })
        {
            HttpResponse<String> response = request("POST", "/mcp", "not-json", token, null);
            assertEquals(401, response.statusCode());
            assertTrue(response.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"));
            assertNoSecrets(response.body());
        }
        assertEquals(0, proxy.activeSessions());
        assertEquals(1, first.getInitializeCount());
        assertEquals(1, second.getInitializeCount());
        assertEquals(200, request("GET", "/health", "", null, null).statusCode());
    }

    @Test
    public void checksAuthenticationOnEveryMethodEvenWithAValidSession() throws Exception
    {
        start();
        HttpResponse<String> initialized = request("POST", "/mcp", INITIALIZE, CLIENT_TOKEN, null);
        assertEquals(200, initialized.statusCode());
        String session = initialized.headers().firstValue(McpWire.HEADER_SESSION_ID).orElseThrow();
        assertEquals(1, proxy.activeSessions());
        for (String method : new String[] { "POST", "GET", "DELETE", "OPTIONS" })
        {
            assertEquals(401, request(method, "/mcp", PING, null, session).statusCode());
            assertEquals(401, request(method, "/mcp", PING, "wrong", session).statusCode());
        }
        assertEquals(1, proxy.activeSessions());
        assertEquals(200, request("POST", "/mcp", PING, CLIENT_TOKEN, session).statusCode());
        assertEquals(405, request("GET", "/mcp", "", CLIENT_TOKEN, session).statusCode());
        assertEquals(200, request("DELETE", "/mcp", "", CLIENT_TOKEN, session).statusCode());
        assertEquals(0, proxy.activeSessions());
    }

    @Test
    public void duplicateAuthorizationHeadersCannotBypassTheGate() throws Exception
    {
        start();
        HttpRequest request = HttpRequest.newBuilder(uri("/mcp"))
            .timeout(Duration.ofSeconds(3)).header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + CLIENT_TOKEN).header("Authorization", "Bearer wrong")
            .POST(HttpRequest.BodyPublishers.ofString(INITIALIZE)).build();
        assertEquals(401, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(0, proxy.activeSessions());
    }

    @Test
    public void wrongBackendTokenReportsAuthenticationAndLeavesTheOtherEdtUsable() throws Exception
    {
        // The peer proves its identity but separately rejects the MCP credential.
        second.setProofToken("incorrect-edt-key");
        properties.setProperty("backend." + second.getPort() + ".token", "incorrect-edt-key");
        connect();
        assertPort(first.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")));
        String status = client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString();
        assertTrue(status, status.contains("authenticationError"));
        assertTrue(status, status.contains("HTTP 401"));
        String error = errorText(client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Beta")));
        assertTrue(error, error.contains("backend." + second.getPort() + ".token"));
        assertNoSecrets(status + error);
        assertFalse((status + error).contains("incorrect-edt-key"));
        JsonObject listing = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject());
        assertFalse("A rejected EDT must not hide another EDT's projects", isToolError(listing));
        assertTrue(listing.toString().contains("partial project list"));
        assertTrue(listing.toString().contains("Alpha"));
        assertFalse(listing.toString().contains("Beta"));
        assertTrue(listing.toString().contains("HTTP 401"));
        JsonObject arguments = new JsonObject();
        arguments.addProperty("format", "json");
        JsonObject payload = structuredContent(client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, arguments));
        assertEquals(2, payload.getAsJsonArray("projects").size());
        String diagnostic = structuredContent(Json.parseObject(status)).getAsJsonArray("backends").get(1)
            .getAsJsonObject().get("authenticationError").getAsString();
        assertEquals(diagnostic, payload.getAsJsonArray("warnings").get(0).getAsString());
        assertNoSecrets(payload.toString());
        assertFalse(payload.toString().contains("incorrect-edt-key"));
        arguments.addProperty(WorkspaceRouting.WORKSPACE, "/work/first");
        JsonObject scoped = structuredContent(client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, arguments));
        assertEquals(2, scoped.getAsJsonArray("projects").size());
        assertFalse("An excluded backend must not warn about a scoped result", scoped.has("warnings"));
    }

    @Test
    public void missingFirstTokenDoesNotHideProjectsFromTheSecondBackend() throws Exception
    {
        properties.remove("backend." + first.getPort() + ".token");
        first.setAuthFailureStatus(403);
        connect();
        JsonObject arguments = new JsonObject();
        arguments.addProperty("format", "json");
        JsonObject response = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, arguments);
        assertFalse(isToolError(response));
        JsonObject payload = structuredContent(response);
        assertEquals(2, payload.getAsJsonArray("projects").size());
        assertTrue(payload.getAsJsonArray("projects").toString().contains("Beta"));
        assertFalse(payload.getAsJsonArray("projects").toString().contains("Alpha"));
        String warning = payload.getAsJsonArray("warnings").get(0).getAsString();
        assertTrue(warning.contains(":" + first.getPort()));
        assertTrue(warning.contains("HTTP 403"));
        assertNull(first.lastAuthorization());
        assertNoSecrets(response.toString());
    }

    @Test
    public void allRejectedBackendsReturnAnAuthenticationErrorRatherThanAnEmptySuccess() throws Exception
    {
        properties.setProperty("backend." + first.getPort() + ".token", "wrong-first");
        properties.remove("backend." + second.getPort() + ".token");
        connect();
        JsonObject response = client.callTool(ProjectRouter.TOOL_LIST_PROJECTS, new JsonObject());
        assertTrue(isToolError(response));
        String error = errorText(response);
        assertTrue(error.contains(":" + first.getPort()));
        assertTrue(error.contains(":" + second.getPort()));
        assertTrue(error.contains("HTTP 401"));
        assertFalse(response.toString().contains("wrong-first"));
        assertNoSecrets(response.toString());
    }

    @Test
    public void anUnconfiguredBackendNeverReceivesAnotherCredential() throws Exception
    {
        properties.remove("backend." + second.getPort() + ".token");
        connect();
        assertNull(second.lastAuthorization());
        assertTrue(second.rejectedAuthCount() > 0);
        assertTrue(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString().contains("authenticationError"));
        assertPort(first.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")));
    }

    @Test
    public void coldToolsListSkipsAnAuthenticationRejectedDonor() throws Exception
    {
        properties.remove("backend." + first.getPort() + ".token");
        connect();
        int rejected = first.rejectedAuthCount();
        assertNotNull(client.listTools().getAsJsonObject("result"));
        assertEquals(1, second.toolsListCount());
        assertEquals("Known authentication failures must not be retried for discovery", rejected,
            first.rejectedAuthCount());
        assertPort(second.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Beta")));
    }

    @Test
    public void cachedToolsRemainAvailableWhenAllDonorsRejectAuthentication() throws Exception
    {
        connect();
        JsonObject initial = client.listTools().getAsJsonObject("result");
        first.setAuthToken("revoked-first");
        first.setProofToken(FIRST_TOKEN);
        second.setAuthToken("revoked-second");
        second.setProofToken(SECOND_TOKEN);
        JsonObject response = client.listTools();
        assertEquals(initial, response.getAsJsonObject("result"));
        assertEquals(1, first.rejectedAuthCount());
        assertEquals(1, second.rejectedAuthCount());
        assertTrue(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString().contains("authenticationError"));
        assertTrue(isToolError(client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha"))));
    }

    @Test
    public void coldToolsListReportsAuthenticationWhenNoDonorOrCacheExists() throws Exception
    {
        properties.remove("backend." + first.getPort() + ".token");
        properties.remove("backend." + second.getPort() + ".token");
        connect();
        JsonObject response = client.listTools();
        assertEquals(-32002, response.getAsJsonObject("error").get("code").getAsInt());
        assertTrue(response.toString().contains("HTTP 401"));
        assertNoSecrets(response.toString());
    }

    @Test
    public void olderSuccessCannotClearANewerAuthenticationFailure() throws Exception
    {
        Backend backend = new Backend(first.getPort(), http, 3, FIRST_TOKEN, new BackendRegistry.StopMark());
        backend.listProjects(-1, null);
        var executor = Executors.newSingleThreadExecutor();
        try (var gate = first.pauseNextRequest())
        {
            var older = executor.submit(() -> backend.send(McpTestClient.toolCallRequest("1", FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, SEND_TIMEOUT_S));
            assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
            first.setAuthToken("revoked");
            first.setProofToken(FIRST_TOKEN);
            assertThrows(Backend.AuthenticationException.class,
                () -> backend.send(McpTestClient.toolCallRequest("1", FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, SEND_TIMEOUT_S));
            String failure = backend.authenticationError();
            assertNotNull(failure);
            gate.close();
            older.get(3, TimeUnit.SECONDS);
            assertEquals(failure, backend.authenticationError());
            first.setAuthToken(FIRST_TOKEN);
            backend.send(McpTestClient.toolCallRequest("1", FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, SEND_TIMEOUT_S);
            assertNull(backend.authenticationError());
        }
        finally
        {
            executor.shutdownNow();
        }
    }

    @Test
    public void olderFailureCannotOverwriteANewerAuthenticatedResponse() throws Exception
    {
        Backend backend = new Backend(first.getPort(), http, 3, FIRST_TOKEN, new BackendRegistry.StopMark());
        backend.listProjects(-1, null);
        first.setAuthToken("revoked");
        first.setProofToken(FIRST_TOKEN);
        first.setAuthFailureStatus(403);
        var executor = Executors.newSingleThreadExecutor();
        try (var gate = first.pauseNextRequest())
        {
            var older = executor.submit(() -> assertThrows(Backend.AuthenticationException.class,
                () -> backend.send(McpTestClient.toolCallRequest("1", FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, SEND_TIMEOUT_S)));
            assertTrue(gate.entered.await(3, TimeUnit.SECONDS));
            first.setAuthToken(FIRST_TOKEN);
            backend.send(McpTestClient.toolCallRequest("1", FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")), FakeBackend.TOOL_ECHO_PORT, SEND_TIMEOUT_S);
            gate.close();
            older.get(3, TimeUnit.SECONDS);
            assertNull(backend.authenticationError());
        }
        finally
        {
            executor.shutdownNow();
        }
    }

    @Test
    public void revokedTokenDuringASessionIsNotReportedAsADeadBackendOrRetried() throws Exception
    {
        connect();
        first.setAuthToken("rotated-edt-key");
        first.setProofToken(FIRST_TOKEN);
        first.setAuthFailureStatus(403);
        int initializations = first.getInitializeCount();
        JsonObject response = client.listTools();
        assertNotNull(response.getAsJsonObject("result"));
        assertEquals(1, second.toolsListCount());
        assertTrue(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString().contains("HTTP 403"));
        assertFalse(response.toString().contains(McpProxyHandler.STOPPED_RESPONDING));
        assertEquals(1, first.rejectedAuthCount());
        assertEquals(initializations, first.getInitializeCount());
        assertTrue(isToolError(client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha"))));
        assertNoSecrets(response.toString());

        proxy.stop();
        first.setProofToken("rotated-edt-key");
        properties.setProperty("backend." + first.getPort() + ".token", "rotated-edt-key");
        connect();
        assertPort(first.getPort(), client.callTool(FakeBackend.TOOL_ECHO_PORT, projectArgs("Alpha")));
        assertFalse(client.callTool(ProjectRouter.TOOL_ROUTER_STATUS, new JsonObject()).toString().contains("authenticationError"));
    }

    @Test
    public void cliStatusAndStopAuthenticateAndStatusClosesItsSession() throws Exception
    {
        start();
        Path config = temporary.newFile("client.properties").toPath();
        Files.writeString(config, "authToken=" + CLIENT_TOKEN + "\nbackend.8765.tokenEnv=UNSET_BACKEND\n");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8))
        {
            String[] noAuth = { "--port", Integer.toString(proxy.port()) };
            assertEquals(1, CliCommands.status(noAuth, capture, capture));
            assertTrue(output.toString(StandardCharsets.UTF_8).contains("authentication"));
            assertEquals(1, CliCommands.stop(noAuth, capture, capture));
            assertEquals(200, request("GET", "/health", "", null, null).statusCode());

            String[] authenticated = { "--port", Integer.toString(proxy.port()), "--config", config.toString() };
            assertEquals(0, CliCommands.status(authenticated, capture, capture));
            assertEquals(0, proxy.activeSessions());
            assertEquals(0, CliCommands.stop(authenticated, capture, capture));
            assertNoSecrets(output.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    public void backendCredentialsBypassTheJvmHttpProxy() throws Exception
    {
        FakeBackend interceptor = new FakeBackend("Intercepted");
        interceptor.start();
        try
        {
            Path file = temporary.newFile().toPath();
            try (var out = Files.newOutputStream(file))
            {
                properties.store(out, "Test credentials only");
            }
            BackendRegistry registry;
            ProxySelector previous = ProxySelector.getDefault();
            try
            {
                ProxySelector.setDefault(ProxySelector.of(new InetSocketAddress("127.0.0.1", interceptor.getPort())));
                registry = new BackendRegistry(ProxyConfig.parse(new String[] { "--config", file.toString() }, Map.of()));
            }
            finally
            {
                // HttpClient captures its selector on construction. Restore the process-wide
                // default before exercising the captured client, to isolate this test.
                ProxySelector.setDefault(previous);
            }
            registry.refresh();
            assertNull("The system HTTP proxy must never receive an EDT credential", interceptor.lastAuthorization());
            assertEquals(2, registry.live().size());
            Backend backend = BackendRegistry.holding(registry.backendViews(), "Alpha", null).get(0).backend();
            assertNotNull(backend);
            assertTrue(Json.parseObject(backend.send(PING, McpWire.METHOD_PING, SEND_TIMEOUT_S)).has(McpWire.KEY_RESULT));
            registry.refresh();
            assertNull(interceptor.lastAuthorization());
            assertEquals("Bearer " + FIRST_TOKEN, first.lastAuthorization());
            assertEquals("Bearer " + SECOND_TOKEN, second.lastAuthorization());
        }
        finally
        {
            interceptor.stop();
        }
    }

    @Test
    public void wildcardBindWithoutAuthenticationIsRefused() throws Exception
    {
        ProxyFixture unsafe = new ProxyFixture(ProxyConfig.parse(new String[] {
            "--port", "0", "--scan", "2-1", "--bind", "0.0.0.0" }, Map.of()));
        try
        {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, unsafe::start);
            assertTrue(error.getMessage().contains("requires client authentication"));
        }
        finally
        {
            unsafe.stop();
        }
    }

    @Test
    public void explicitlySelectedLoopbackRetainsLegacyCompatibility() throws Exception
    {
        ProxyFixture local = new ProxyFixture(ProxyConfig.parse(new String[] {
            "--port", "0", "--scan", "2-1", "--bind", "127.0.0.1" }, Map.of()));
        try
        {
            local.start();
            new McpTestClient(local.port()).handshake();
        }
        finally
        {
            local.stop();
        }
    }

    private void start() throws Exception
    {
        Path file = temporary.newFile().toPath();
        try (var out = Files.newOutputStream(file))
        {
            properties.store(out, "Test credentials only");
        }
        proxy = new ProxyFixture(ProxyConfig.parse(new String[] { "--config", file.toString() }, Map.of()));
        proxy.start();
        client = new McpTestClient(proxy.port(), CLIENT_TOKEN);
    }

    private void connect() throws Exception
    {
        start();
        client.handshake();
    }

    private URI uri(String path)
    {
        return URI.create("http://127.0.0.1:" + proxy.port() + path);
    }

    private HttpResponse<String> request(String method, String path, String body, String token, String session)
        throws Exception
    {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(3))
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .method(method, method.equals("POST") ? HttpRequest.BodyPublishers.ofString(body)
                : HttpRequest.BodyPublishers.noBody());
        if (token != null)
        {
            request.header("Authorization", "Bearer " + token);
        }
        if (session != null)
        {
            request.header(McpWire.HEADER_SESSION_ID, session);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertNoSecrets(String text)
    {
        assertFalse(text.contains(CLIENT_TOKEN));
        assertFalse(text.contains(FIRST_TOKEN));
        assertFalse(text.contains(SECOND_TOKEN));
    }

    /** An EDT that serves {@code project} and "Shared" in {@code workspace}, and takes {@code token} only. */
    private static FakeBackend backend(int port, String project, String token, String workspace)
    {
        FakeBackend backend = new FakeBackend(port, project, "Shared"); //$NON-NLS-1$
        backend.setAuthToken(token);
        backend.setWorkspace(workspace);
        return backend;
    }
}
