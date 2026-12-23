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

    private static JsonObject error(MockedExchange post, int status, int code) throws Exception
    {
        post.answer();
        assertEquals(post.body(), status, post.status());
        var error = post.json().getAsJsonObject("error");
        assertEquals(post.body(), code, error.get("code").getAsInt());
        return error;
    }

    @Test
    public void modernInitializeCannotMintASession() throws Exception
    {
        var mismatch = post("initialize", "{}");
        mismatch.exchange.getRequestHeaders().set("Mcp-Method", "tools/list");
        error(mismatch, 400, -32020);
        assertNull(mismatch.exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID));
        var missing = post("initialize", "{}");
        missing.exchange.getRequestHeaders().remove("Mcp-Method");
        error(missing, 400, -32020);
        var duplicate = post("initialize", "{}");
        duplicate.exchange.getRequestHeaders().add("MCP-Protocol-Version", VERSION);
        error(duplicate, 400, -32020);
        var matched = post("initialize", "{}");
        error(matched, 404, -32601);
        assertNull(matched.exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID));
        assertEquals(0, route.getSessions().activeCount());
    }

    @Test
    public void preflightAllowsOnlyTheProtocolHeadersForLoopback() throws Exception
    {
        for (String origin : new String[] {"http://localhost:3000", "https://example.invalid"})
        {
            var preflight = MockedExchange.get(route, "unused");
            org.mockito.Mockito.when(preflight.exchange.getRequestMethod()).thenReturn("OPTIONS");
            var headers = preflight.exchange.getRequestHeaders();
            headers.remove(McpConstants.HEADER_SESSION_ID);
            headers.set("Origin", origin);
            headers.set("Access-Control-Request-Method", "POST");
            headers.set("Access-Control-Request-Headers", "MCP-Protocol-Version, Mcp-Method, Mcp-Name");
            preflight.answer();
            var response = preflight.exchange.getResponseHeaders();
            if (origin.equals("http://localhost:3000"))
            {
                assertEquals(204, preflight.status());
                assertEquals(origin, response.getFirst("Access-Control-Allow-Origin"));
                assertEquals("Content-Type, Accept, Authorization, Mcp-Session-Id, Last-Event-ID, MCP-Protocol-Version, Mcp-Method, Mcp-Name",
                    response.getFirst("Access-Control-Allow-Headers"));
            }
            else
            {
                assertEquals(403, preflight.status());
                assertNull(response.getFirst("Access-Control-Allow-Origin"));
                assertNull(response.getFirst("Access-Control-Allow-Headers"));
            }
        }
        assertEquals(0, route.getSessions().activeCount());
    }

    @Test
    public void earlierRevisionRefusesAVersionHeaderItNeverSpeaks() throws Exception
    {
        // initialize negotiates the version in its body, so its header is not checked.
        String init = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-11-25\"}}";
        var handshake = MockedExchange.post(route, "/mcp", "unused", init);
        handshake.exchange.getRequestHeaders().set("MCP-Protocol-Version", "2099-01-01");
        assertEquals(handshake.body(), 200, handshake.answer().status());
        String session = handshake.exchange.getResponseHeaders().getFirst(McpConstants.HEADER_SESSION_ID);

        // After it, a version this server never speaks used to be served as the negotiated one.
        String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\",\"params\":{}}";
        var unknown = MockedExchange.post(route, "/mcp", session, body);
        unknown.exchange.getRequestHeaders().set("MCP-Protocol-Version", "2099-01-01");
        var data = error(unknown, 400, McpConstants.ERROR_INVALID_REQUEST).getAsJsonObject("data");
        assertEquals("2099-01-01", data.get("requested").getAsString());

        var negotiated = MockedExchange.post(route, "/mcp", session, body);
        negotiated.exchange.getRequestHeaders().set("MCP-Protocol-Version", "2025-11-25");
        assertEquals(200, negotiated.answer().status());
    }

    @Test
    public void earlierRevisionIgnoresNamespacedMetadata() throws Exception
    {
        String session = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        for (String version : McpConstants.SUPPORTED_VERSIONS)
        {
            var mirrored = request("tools/list", "{}", version, "{}");
            mirrored.exchange.getRequestHeaders().set(McpConstants.HEADER_SESSION_ID, session);
            assertEquals(200, mirrored.answer().status());
            assertEquals(McpConstants.REFUSAL_MISSING_SESSION,
                error(request("tools/list", "{}", version, "{}"), 400, -32600).get("message").getAsString());
            for (String method : new String[] {"tools/list", "skills/list"})
            {
                var old = request(method, "{}", version, "{}");
                var headers = old.exchange.getRequestHeaders();
                headers.set(McpConstants.HEADER_SESSION_ID, session);
                headers.remove("Mcp-Method");
                headers.set("Accept", "application/json");
                old.answer();
                assertEquals(old.body(), 200, old.status());
                String body = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":{}}";
                assertEquals(new McpProtocolHandler().processRequest(body), old.body());
            }
        }
    }

    @Test
    public void validationPrecedesExecution() throws Exception
    {
        var wrong = post("tools/call", "{\"name\":\"wrong\"}");
        wrong.exchange.getRequestHeaders().set("Mcp-Name", "other");
        error(wrong, 400, -32020);
        for (String header : new String[] {"Mcp-Method", "MCP-Protocol-Version", "Mcp-Name"})
        {
            var missing = post("resources/read", "{\"uri\":\"skill://x\"}");
            var headers = missing.exchange.getRequestHeaders();
            headers.set("Mcp-Name", "skill://x");
            headers.remove(header);
            error(missing, 400, -32020);
            missing = post("resources/read", "{\"uri\":\"skill://x\"}");
            headers = missing.exchange.getRequestHeaders();
            headers.set("Mcp-Name", "skill://x");
            headers.add(header, "another");
            error(missing, 400, -32020);
        }
        var encoded = post("resources/read", "{\"uri\":\"\u00e9\"}");
        encoded.exchange.getRequestHeaders().set("Mcp-Name", "=?base64?w6k=?=");
        assertEquals("\u00e9", error(encoded, 200, -32602).getAsJsonObject("data").get("uri").getAsString());
        var invalid = post("resources/read", "{\"uri\":\"\u00e9\"}");
        invalid.exchange.getRequestHeaders().set("Mcp-Name", "=?base64?!!!?=");
        error(invalid, 400, -32020);
        error(request("tools/list", "{}", VERSION, "false"), 400, -32602);
    }

    @Test
    public void versionErrorsAndRemovedMethods() throws Exception
    {
        var unknown = post("tools/call", "{\"name\":\"unknown_test_tool\"}");
        unknown.exchange.getRequestHeaders().set("Mcp-Name", "unknown_test_tool");
        assertEquals("Unknown tool. Select a name from tools/list.", error(unknown, 200, -32602)
            .get("message").getAsString());
        var data = error(request("server/discover", "{}", "2099-01-01", "{}"), 400, -32022)
            .getAsJsonObject("data");
        assertEquals("2099-01-01", data.get("requested").getAsString());
        assertEquals(VERSION, data.getAsJsonArray("supported").get(0).getAsString());
        for (String method : new String[] {"ping", "logging/setLevel", "unknown", "resources/subscribe"})
        {
            error(post(method, "{}"), 404, -32601);
        }
        assertEquals(0, result(post("resources/templates/list", "{}")).getAsJsonArray("resourceTemplates").size());
    }

    @Test
    public void toolsUseOnlyThisRequestsCapabilities() throws Exception
    {
        var registry = com.ditrix.edt.mcp.server.tools.McpToolRegistry.getInstance();
        var tool = new com.ditrix.edt.mcp.server.tools.IMcpTool() {
            public String getName() { return "test_modern"; }
            public String getDescription() { return "Return a value"; }
            public String getInputSchema() { return StdioTestSupport.NO_PROPERTIES; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(java.util.Map<String, String> params) { return "{\"answer\":42}"; }
        };
        registry.replaceAll(java.util.List.of(tool));
        for (boolean enabled : new boolean[] {false, true})
        {
            String caps = enabled ? "{}" : "{\"experimental\":{\"structuredContent\":false}}";
            assertEquals("test_modern", result(request("tools/list", "{}", VERSION, caps))
                .getAsJsonArray("tools").get(0).getAsJsonObject().get("name").getAsString());
            var call = request("tools/call", "{\"name\":\"test_modern\"}", VERSION, caps);
            call.exchange.getRequestHeaders().set("Mcp-Name", "test_modern");
            call.exchange.getRequestHeaders().set("Mcp-Session-Id", "unrelated");
            call.answer();
            assertEquals(200, call.status());
            String body = call.body();
            if (body.contains("data: "))
            {
                assertFalse(body.contains("\nid: "));
                body = body.substring(body.indexOf("data: ") + 6).strip();
            }
            var value = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("result");
            assertEquals("complete", value.get("resultType").getAsString());
            assertEquals(enabled, value.has("structuredContent"));
            if (enabled)
            {
                assertEquals(42, value.getAsJsonObject("structuredContent").get("answer").getAsInt());
            }
        }
    }

    @org.junit.Rule
    public final com.ditrix.edt.mcp.server.SavedToolsAndHistory savedToolsAndHistory =
        new com.ditrix.edt.mcp.server.SavedToolsAndHistory();

    @Test
    public void modernRequestsCannotBorrowASessionOrSkipOriginValidation() throws Exception
    {
        String session = route.getSessions().create(com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT);
        var mismatch = post("tools/list", "{}");
        mismatch.exchange.getRequestHeaders().set("Mcp-Session-Id", session);
        mismatch.exchange.getRequestHeaders().set("Mcp-Method", "tools/call");
        error(mismatch, 400, -32020);
        var version = post("tools/list", "{}");
        version.exchange.getRequestHeaders().set("MCP-Protocol-Version", "2025-11-25");
        error(version, 400, -32020);
        var noMeta = MockedExchange.post(route, "/mcp", session,
            "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\",\"params\":{}}");
        noMeta.exchange.getRequestHeaders().set("Mcp-Method", "tools/list");
        noMeta.exchange.getRequestHeaders().set("MCP-Protocol-Version", VERSION);
        error(noMeta, 400, -32602);
        var delete = MockedExchange.delete(route, session);
        delete.exchange.getRequestHeaders().set("MCP-Protocol-Version", VERSION);
        assertEquals(405, delete.answer().status());
        var invalidOrigin = post("server/discover", "{}");
        invalidOrigin.exchange.getRequestHeaders().set("Origin", "https://example.invalid");
        assertEquals(403, invalidOrigin.answer().status());
        var get = MockedExchange.get(route, session);
        get.exchange.getRequestHeaders().set("MCP-Protocol-Version", VERSION);
        assertEquals(405, get.answer().status());
        assertTrue(route.getSessions().isValid(session));
    }

    @Test
    public void disconnectCancelsOnlyThePublishedCall() throws Exception
    {
        var running = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var disconnected = new java.util.concurrent.atomic.AtomicBoolean();
        var tool = new com.ditrix.edt.mcp.server.tools.IMcpTool() {
            public String getName() { return "test_close"; }
            public String getDescription() { return "Wait for release"; }
            public String getInputSchema() { return StdioTestSupport.NO_PROPERTIES; }
            public String execute(java.util.Map<String, String> params) {
                running.countDown();
                try { release.await(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return "finished";
            }
        };
        com.ditrix.edt.mcp.server.tools.McpToolRegistry.getInstance().replaceAll(java.util.List.of(tool));
        var request = post("tools/call", "{\"name\":\"test_close\"}");
        request.exchange.getRequestHeaders().set("Mcp-Name", "test_close");
        org.mockito.Mockito.when(request.exchange.getResponseBody()).thenReturn(new java.io.OutputStream() {
            @Override public void write(int b) throws java.io.IOException {
                if (disconnected.get()) { throw new java.io.IOException(); }
                request.output.write(b);
            }
        });
        try
        {
            request.start();
            assertTrue(running.await(MockedExchange.WAIT_S, java.util.concurrent.TimeUnit.SECONDS));
            var active = server.getActiveToolCall();
            assertNotNull(active);
            disconnected.set(true);
            request.awaitAnswer();
            assertEquals(com.ditrix.edt.mcp.server.execution.ActiveToolCall.Outcome.CANCELLED, active.getOutcome());
            assertFalse(request.body().contains("data:"));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void listenAcknowledgesOnlyToolsAndTagsChanges() throws Exception
    {
        error(post("subscriptions/listen", "{\"notifications\":{\"toolsListChanged\":1}}"), 400, -32602);
        checkSubscription(true);
        checkSubscription(false);
    }

    private static void checkSubscription(boolean tools) throws Exception
    {
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        var registry = com.ditrix.edt.mcp.server.execution.SseStreamRegistry.getInstance();
        var listener = MockedExchange.route(new McpServer() {
            @Override public java.util.concurrent.ExecutorService getSseExecutor() { return pool; }
        }, new McpProtocolHandler());
        var request = request(listener, "subscriptions/listen",
            "{\"notifications\":{\"toolsListChanged\":" + tools + ",\"promptsListChanged\":true}}", VERSION, "{}");
        var ready = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.when(request.exchange.getResponseBody()).thenReturn(new java.io.OutputStream() {
            @Override public void write(int b) { request.output.write(b); }
            @Override public void flush() {
                if (request.body().contains(": keep-alive")) { ready.countDown(); }
            }
        });
        try
        {
            request.start();
            assertTrue(ready.await(MockedExchange.WAIT_S, java.util.concurrent.TimeUnit.SECONDS));
            // A new subscription is told of an earlier change, here one of the tests before this one.
            registry.notifyToolsListChanged(null);
            long earlier = request.body().lines().filter(line -> line.contains("list_changed")).count();
            assertEquals(0, registry.broadcast("{\"method\":\"notifications/message\"}"));
            assertEquals(tools ? 1 : 0, registry.notifyToolsListChanged(null));
            var frames = request.body().lines().filter(line -> line.startsWith("data: "))
                .map(line -> JsonParser.parseString(line.substring(6)).getAsJsonObject()).toList();
            assertEquals(tools ? earlier + 2 : 1, frames.size());
            assertEquals("notifications/subscriptions/acknowledged", frames.get(0).get("method").getAsString());
            assertEquals(tools ? "{\"toolsListChanged\":true}" : "{}",
                frames.get(0).getAsJsonObject("params").get("notifications").toString());
            if (tools)
            {
                assertEquals("notifications/tools/list_changed", frames.get(1).get("method").getAsString());
            }
            for (var frame : frames)
            {
                assertEquals("7", frame.getAsJsonObject("params").getAsJsonObject("_meta")
                    .get(NS + "subscriptionId").toString());
            }
            assertFalse(request.body().contains("\nid: "));
        }
        finally
        {
            pool.shutdownNow();
            request.awaitAnswer();
        }
        assertEquals(0, registry.activeStreamCount());
    }

    @Test
    public void skillsWithoutExtensionOptIn() throws Exception
    {
        var skills = result(post("skills/list", "{}")).getAsJsonArray("skills");
        assertEquals(6, skills.size());
        var resources = result(post("resources/list", "{}")).getAsJsonArray("resources");
        for (var entry : skills)
        {
            String uri = entry.getAsJsonObject().get("uri").getAsString();
            String params = "{\"uri\":\"" + uri + "\"}";
            assertTrue(resources.toString().contains(uri));
            assertEquals(entry, result(post("skills/get", params)).get("skill"));
            var read = post("resources/read", params);
            read.exchange.getRequestHeaders().set("Mcp-Name", uri);
            var file = result(read).getAsJsonArray("contents").get(0).getAsJsonObject();
            assertEquals(uri, file.get("uri").getAsString());
            assertTrue(file.get("text").getAsString().startsWith("---\nname: "));
        }
        var error = error(post("skills/get", "{\"uri\":\"file:///secret\"}"), 200, -32602);
        assertFalse(error.toString().contains("secret"));
    }
}
