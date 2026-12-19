package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.*;

import org.junit.Test;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ModernHttpTest
{
    private static final String VERSION = "2026-07-28";
    private static final String NS = "io.modelcontextprotocol/";
    private final McpServer server = new McpServer();
    private final McpHttpHandler route = MockedExchange.route(server, new McpProtocolHandler());

    private MockedExchange post(String method, String params)
    {
        return request(method, params, VERSION, "{}");
    }

    private MockedExchange request(String method, String params, String version, String capabilities)
    {
        return request(route, method, params, version, capabilities);
    }

    private static MockedExchange request(McpHttpHandler route, String method, String params, String version,
        String capabilities)
    {
        var message = JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":7}").getAsJsonObject();
        message.addProperty("method", method);
        var arguments = JsonParser.parseString(params).getAsJsonObject();
        var meta = new JsonObject();
        meta.addProperty(NS + "protocolVersion", version);
        meta.add(NS + "clientCapabilities", JsonParser.parseString(capabilities));
        arguments.add("_meta", meta);
        message.add("params", arguments);
        var post = MockedExchange.post(route, "/mcp", "unused", message.toString());
        var headers = post.exchange.getRequestHeaders();
        headers.remove(McpConstants.HEADER_SESSION_ID);
        headers.set("MCP-Protocol-Version", version);
        headers.set("Mcp-Method", method);
        headers.set("Accept", "application/json, text/event-stream");
        return post;
    }

    private static JsonObject result(MockedExchange post) throws Exception
    {
        post.answer();
        assertEquals(post.body(), 200, post.status());
        assertNull(post.exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID));
        var result = post.json().getAsJsonObject("result");
        assertEquals("complete", result.get("resultType").getAsString());
        assertEquals("private", result.get("cacheScope").getAsString());
        assertEquals("0", result.get("ttlMs").toString());
        assertEquals(McpConstants.SERVER_NAME, result.getAsJsonObject("_meta")
            .getAsJsonObject(NS + "serverInfo").get("name").getAsString());
        return result;
    }

    @Test
    public void discoveryDoesNotChangeHandshakeOrSession() throws Exception
    {
        var discovery = result(post("server/discover", "{}"));
        assertEquals(VERSION, discovery.getAsJsonArray("supportedVersions").get(0).getAsString());
        assertEquals(McpConstants.SERVER_INSTRUCTIONS, discovery.get("instructions").getAsString());
        var caps = discovery.getAsJsonObject("capabilities");
        assertEquals(new JsonObject(), caps.getAsJsonObject("extensions").get(NS + "skills"));
        for (String version : McpConstants.SUPPORTED_VERSIONS)
        {
            String init = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"initialize\","
                + "\"params\":{\"protocolVersion\":\"" + version + "\"}}";
            var handshake = MockedExchange.post(route, "/mcp", "unused", init).answer();
            String session = handshake.exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID);
            assertNotNull(session);
            assertEquals(new McpProtocolHandler().processRequest(init), handshake.body());
            assertEquals(version, handshake.json().getAsJsonObject("result").get("protocolVersion").getAsString());
            for (String method : new String[] {"ping", "server/discover", "tools/list", "skills/list",
                "resources/list", "resources/templates/list", "resources/read", "prompts/list",
                "prompts/get", "completion/complete", "subscriptions/listen"})
            {
                String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":{}}";
                var old = MockedExchange.post(route, "/mcp", session, body).answer();
                assertEquals(200, old.status());
                assertEquals(new McpProtocolHandler().processRequest(body), old.body());
                assertFalse(old.body().contains("\"resultType\":"));
            }
        }
    }
}
