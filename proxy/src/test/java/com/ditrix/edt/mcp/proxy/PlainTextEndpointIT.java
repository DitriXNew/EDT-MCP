/**
 * MCP Server for EDT - Proxy Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The proxy's {@code /mcp/plaintext} endpoint, as the plugin serves it: a session opened there gets its backend
 * sessions opened on each EDT's {@code /mcp/plaintext}, the answers the proxy builds itself take the plain-text
 * shape, and the two endpoints keep their sessions apart.
 */
public class PlainTextEndpointIT extends ProxyRoutingIT.TwoEdts
{
    private static final String PLAIN = DeliveryMode.PLAIN_TEXT.path();
    private static final String STRUCTURED = DeliveryMode.STRUCTURED.path();

    @Test
    public void aPlainTextSessionIsServedByTheEdtsPlainTextEndpoint() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        JsonObject answer = plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));

        JsonObject payload = Json.parseObject(text(answer));
        assertNotNull("the whole payload is the text: " + answer, payload);
        assertEquals(backendA.getPort(), payload.get("port").getAsInt()); //$NON-NLS-1$
        assertEquals(List.of(PLAIN), endpoints(backendA, FakeBackend.TOOL_ECHO_PORT));
        assertTrue("the backend session was opened there: " + backendA.initializeEndpoints(),
            backendA.initializeEndpoints().contains(PLAIN));
    }

    @Test
    public void aStructuredSessionKeepsTheDefaultEndpoint() throws Exception
    {
        McpTestClient structured = connect(STRUCTURED);
        JsonObject answer = structured.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));

        assertEquals("port " + backendA.getPort(), text(answer)); //$NON-NLS-1$
        assertEquals(List.of(STRUCTURED), endpoints(backendA, FakeBackend.TOOL_ECHO_PORT));
        assertFalse(backendA.initializeEndpoints().contains(PLAIN));
    }

    @Test
    public void theTwoEndpointsKeepTheirSessionsAndBackendSessionsApart() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        McpTestClient structured = connect(STRUCTURED);
        plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));
        structured.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));

        List<FakeBackend.ToolCall> calls = backendA.toolCalls(FakeBackend.TOOL_ECHO_PORT);
        assertEquals(PLAIN, calls.get(0).endpoint());
        assertEquals(STRUCTURED, calls.get(1).endpoint());
        assertNotEquals("one backend session per endpoint", calls.get(0).session(), calls.get(1).session());

        // A session is unknown on the other endpoint, as on the plugin.
        McpTestClient crossed = new McpTestClient(proxy.port(), null, STRUCTURED);
        crossed.useSession(plain.sessionId());
        assertEquals(404, crossed.send(McpTestClient.toolCallRequest(9, FakeBackend.TOOL_ECHO_PORT, ProxyRoutingIT.PROJECT_A))
            .statusCode());
        McpTestClient crossedBack = new McpTestClient(proxy.port(), null, PLAIN);
        crossedBack.useSession(structured.sessionId());
        assertEquals(404, crossedBack.send(McpTestClient.toolCallRequest(9, FakeBackend.TOOL_ECHO_PORT, ProxyRoutingIT.PROJECT_A))
            .statusCode());
        assertEquals("nothing reached an EDT", 2, backendA.toolCalls(FakeBackend.TOOL_ECHO_PORT).size());
    }

    @Test
    public void aDeleteClosesOnlyASessionOfItsOwnEndpoint() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));

        McpTestClient crossed = new McpTestClient(proxy.port(), null, STRUCTURED);
        crossed.useSession(plain.sessionId());
        assertEquals(200, crossed.delete().statusCode());
        assertTrue("no EDT session was closed: " + backendA.deleteEndpoints(), backendA.deleteEndpoints().isEmpty());
        assertFalse(isError(plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A))));

        assertEquals(200, plain.delete().statusCode());
        Poller.waitUntil("the EDT session is deleted", () -> !backendA.deletedSessions().isEmpty());
        assertEquals("deleted on the endpoint that issued it", List.of(PLAIN), backendA.deleteEndpoints());
    }

    @Test
    public void aDeleteOfAnIdOpenNowhereClosesItsBackendSessionsOnEitherEndpoint() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));
        // As an idle reclamation at the session cap leaves it: the proxy session is gone, its EDT session is not.
        assertEquals(SessionManager.Closure.CLOSED, proxy.sessions().close(plain.sessionId(), DeliveryMode.PLAIN_TEXT));
        assertTrue(backendA.deleteEndpoints().isEmpty());

        McpTestClient crossed = new McpTestClient(proxy.port(), null, STRUCTURED);
        crossed.useSession(plain.sessionId());
        assertEquals(200, crossed.delete().statusCode());
        Poller.waitUntil("the EDT session is deleted", () -> !backendA.deletedSessions().isEmpty());
        assertEquals(List.of(PLAIN), backendA.deleteEndpoints());
    }

    @Test
    public void aCancellationFollowsThePlainTextSession() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        CompletableFuture<HttpResponse<String>> call =
            plain.sendAsync(McpTestClient.toolCallRequest(7, FakeBackend.TOOL_WAIT_FOR_CANCEL, ProxyRoutingIT.PROJECT_B));
        Poller.waitUntil("backend B runs the call", () -> backendB.waitingCalls() == 1);

        assertEquals(202, plain.send(McpTestClient.cancellationRequest(7)).statusCode());

        assertEquals(202, call.get(10, TimeUnit.SECONDS).statusCode());
        assertEquals(List.of("7"), backendB.cancelledCallIds()); //$NON-NLS-1$
    }

    @Test
    public void aWorkspaceCheckedCallGoesOutOnThePlainTextEndpoint() throws Exception
    {
        backendA.setWorkspacePath("/work/a"); //$NON-NLS-1$
        McpTestClient plain = connect(PLAIN);
        plain.callTool(ProjectRouter.TOOL_ROUTER_REFRESH, null);
        JsonObject args = McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A);
        args.addProperty(WorkspaceRouting.WORKSPACE_PATH, "/work/a"); //$NON-NLS-1$

        JsonObject answer = plain.callTool(FakeBackend.TOOL_ECHO_PORT, args);

        assertFalse(answer.toString(), isError(answer));
        assertEquals(backendA.getPort(), Json.parseObject(text(answer)).get("port").getAsInt()); //$NON-NLS-1$
        List<FakeBackend.ToolCall> checks = backendA.toolCalls(ProjectRouter.TOOL_LIST_PROJECTS);
        assertEquals("the check went out under the call's session, on its endpoint", PLAIN,
            checks.get(checks.size() - 1).endpoint());
    }

    @Test
    public void routerStatusOnThePlainTextEndpointCarriesItsPayloadAsText() throws Exception
    {
        JsonObject plain = connect(PLAIN).callTool(ProjectRouter.TOOL_ROUTER_STATUS, null);
        JsonObject payload = Json.parseObject(text(plain));
        assertNotNull("the payload is the text: " + plain, payload);
        assertEquals(payload, McpTestClient.structuredContent(plain));

        JsonObject structured = connect(STRUCTURED).callTool(ProjectRouter.TOOL_ROUTER_STATUS, null);
        assertTrue(text(structured), text(structured).startsWith("OK - backends: ")); //$NON-NLS-1$
    }

    @Test
    public void listProjectsOnThePlainTextEndpointIsText() throws Exception
    {
        McpTestClient plain = connect(PLAIN);
        JsonObject table = plain.callTool(ProjectRouter.TOOL_LIST_PROJECTS, null);
        JsonObject item = table.getAsJsonObject(McpWire.KEY_RESULT).getAsJsonArray(McpWire.KEY_CONTENT).get(0)
            .getAsJsonObject();
        assertEquals("a text block, not a resource: " + table, McpWire.TYPE_TEXT, item.get(McpWire.KEY_TYPE).getAsString());
        assertTrue(item.get(McpWire.KEY_TEXT).getAsString().contains(ProxyRoutingIT.PROJECT_B));

        JsonObject format = new JsonObject();
        format.addProperty("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject machine = plain.callTool(ProjectRouter.TOOL_LIST_PROJECTS, format);
        JsonObject payload = Json.parseObject(text(machine));
        assertNotNull("the payload is the text: " + machine, payload);
        JsonArray projects = payload.getAsJsonArray(McpWire.KEY_PROJECTS);
        assertEquals(2, projects.size());
        assertEquals(payload, McpTestClient.structuredContent(machine));

        JsonObject structuredTable = connect(STRUCTURED).callTool(ProjectRouter.TOOL_LIST_PROJECTS, null);
        assertEquals("resource", structuredTable.getAsJsonObject(McpWire.KEY_RESULT) //$NON-NLS-1$
            .getAsJsonArray(McpWire.KEY_CONTENT).get(0).getAsJsonObject().get(McpWire.KEY_TYPE).getAsString());
    }

    @Test
    public void aPlainTextClientThatOptedOutGetsNoStructuredContent() throws Exception
    {
        McpTestClient plain = new McpTestClient(proxy.port(), null, PLAIN);
        plain.handshake(McpTestClient.structuredContentOptOut());

        JsonObject status = plain.callTool(ProjectRouter.TOOL_ROUTER_STATUS, null);
        assertNull(status.getAsJsonObject(McpWire.KEY_RESULT).get(McpWire.KEY_STRUCTURED_CONTENT));
        assertNotNull(Json.parseObject(text(status)));

        JsonObject echoed = plain.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));
        assertNull(echoed.getAsJsonObject(McpWire.KEY_RESULT).get(McpWire.KEY_STRUCTURED_CONTENT));
        assertEquals(backendA.getPort(), Json.parseObject(text(echoed)).get("port").getAsInt()); //$NON-NLS-1$
    }

    @Test
    public void anUnknownSubPathIsServedAsTheDefaultEndpointLikeThePlugin() throws Exception
    {
        McpTestClient other = connect("/mcp/other"); //$NON-NLS-1$
        JsonObject answer = other.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A));

        assertEquals("port " + backendA.getPort(), text(answer)); //$NON-NLS-1$
        assertEquals(List.of(STRUCTURED), endpoints(backendA, FakeBackend.TOOL_ECHO_PORT));
        McpTestClient onDefault = new McpTestClient(proxy.port(), null, STRUCTURED);
        onDefault.useSession(other.sessionId());
        assertFalse(isError(onDefault.callTool(FakeBackend.TOOL_ECHO_PORT, McpTestClient.projectArgs(ProxyRoutingIT.PROJECT_A))));
    }

    private McpTestClient connect(String path) throws Exception
    {
        McpTestClient client = new McpTestClient(proxy.port(), null, path);
        client.handshake();
        return client;
    }

    private static List<String> endpoints(FakeBackend backend, String tool)
    {
        return backend.toolCalls(tool).stream().map(FakeBackend.ToolCall::endpoint).toList();
    }

    private static String text(JsonObject response)
    {
        return response.getAsJsonObject(McpWire.KEY_RESULT).getAsJsonArray(McpWire.KEY_CONTENT).get(0)
            .getAsJsonObject().get(McpWire.KEY_TEXT).getAsString();
    }

    private static boolean isError(JsonObject response)
    {
        return McpTestClient.isToolError(response);
    }
}
