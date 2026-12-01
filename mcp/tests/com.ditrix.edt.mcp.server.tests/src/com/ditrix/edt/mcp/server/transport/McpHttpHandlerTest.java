/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.ToolAnswers;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.transport.McpHttpHandler.Route;

/**
 * The transport's routing decision. {@code handleMcpRequest} needs a live exchange and the
 * server's executors, so the decision itself lives in {@link Route} and is exercised here on
 * bodies parsed by the same {@link McpProtocolHandler#parse} the handler uses.
 */
public class McpHttpHandlerTest
{
    @org.junit.Rule
    public final com.ditrix.edt.mcp.server.SavedToolsAndHistory savedToolsAndHistory =
        new com.ditrix.edt.mcp.server.SavedToolsAndHistory();

    private final McpProtocolHandler handler = new McpProtocolHandler();

    @Test
    public void concurrentRoutesDeliverTheSamePayloadWithoutSharingTheMode() throws Exception
    {
        var registry = com.ditrix.edt.mcp.server.tools.McpToolRegistry.getInstance();
        var preference = com.ditrix.edt.mcp.server.Activator.getDefault().getPreferenceStore();
        String key = com.ditrix.edt.mcp.server.preferences.PreferenceConstants.PREF_PLAIN_TEXT_MODE;
        boolean previous = preference.getBoolean(key);
        var bothExecuting = new java.util.concurrent.CountDownLatch(2);
        String payload = "{\"value\":\"" + "full result ".repeat(100) + "\"}";
        var tool = new com.ditrix.edt.mcp.server.tools.IMcpTool() {
            public String getName() { return "test_delivery"; }
            public String getDescription() { return "Test delivery"; }
            public String getInputSchema() { return StdioTestSupport.NO_PROPERTIES; }
            public ResponseType getResponseType() { return ResponseType.JSON; }
            public String execute(java.util.Map<String, String> params) {
                bothExecuting.countDown();
                try { assertTrue(bothExecuting.await(3, java.util.concurrent.TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return payload;
            }
        };
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try
        {
            preference.setValue(key, false);
            registry.replaceAll(java.util.List.of(tool));
            var server = new com.ditrix.edt.mcp.server.McpServer();
            var executor = new InterruptibleToolExecutor(server, handler);
            var defaultRoute = new McpHttpHandler(server, handler, executor, false);
            var textRoute = new McpHttpHandler(server, handler, executor, false, true);
            var structured = workers.submit(() -> callRoute(defaultRoute, "/mcp"));
            var plain = workers.submit(() -> callRoute(textRoute, "/mcp/plaintext"));
            var a = structured.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var b = plain.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var expected = com.google.gson.JsonParser.parseString(payload);
            assertEquals(expected, a.get("structuredContent"));
            assertEquals(expected, b.get("structuredContent"));
            String digest = ToolAnswers.textOf(a);
            String fullText = ToolAnswers.textOf(b);
            assertTrue(digest.length() <= 500);
            org.junit.Assert.assertNotEquals(payload, digest);
            assertEquals(expected, com.google.gson.JsonParser.parseString(fullText));
            org.junit.Assert.assertFalse(preference.getBoolean(key));
        }
        finally
        {
            workers.shutdownNow(); preference.setValue(key, previous);
        }
    }

    private static com.google.gson.JsonObject callRoute(McpHttpHandler route, String path) throws Exception
    {
        var post = MockedExchange.post(route, path, route.getSessions().create(
            com.ditrix.edt.mcp.server.protocol.ClientCapabilities.ABSENT), TestFrames.call("1", "test_delivery"));
        return post.answer().json().getAsJsonObject("result");
    }

    @Test
    public void testAToolCallCarryingTheQuotedWordInitializeStillRoutesAsAToolCall()
    {
        // Exactly the reachable case of #565: an argument whose VALUE is that word - searching
        // the configuration for `initialize`, or naming a method that - serializes as the very
        // token the old probe looked for, and such a call was then answered with a stray
        // Mcp-Session-Id header on both the JSON and the SSE path.
        String body = TestFrames.call("7", "search_in_code", "{\"query\":\"initialize\"}");

        assertTrue("the substring probe this replaced must really match this body, "
            + "or the test proves nothing",
            body.contains("\"" + McpConstants.METHOD_INITIALIZE + "\""));
        assertEquals(Route.TOOL_CALL, Route.of(handler.parse(body)));
    }

    @Test
    public void testTheRealInitializeStillRoutesAsInitialize()
    {
        String body = TestFrames.initialize("1");

        assertEquals(Route.INITIALIZE, Route.of(handler.parse(body)));
    }

    @Test
    public void testEveryOtherMethodTakesThePlainProtocolPath()
    {
        assertEquals(Route.OTHER,
            Route.of(handler.parse(TestFrames.toolsList("2"))));
        assertEquals(Route.OTHER,
            Route.of(handler.parse(TestFrames.ping("3"))));
    }

    @Test
    public void testAnUnparseableBodyTakesThePlainProtocolPath()
    {
        // parse() returns null on a syntax error; the protocol handler answers "invalid request"
        // for it, which is the OTHER path - never a session-issuing initialize.
        assertEquals(Route.OTHER, Route.of(handler.parse("{ not json")));
        assertEquals(Route.OTHER, Route.of(null));
    }

    @Test
    public void testAMethodlessBodyNamingInitializeElsewhereTakesThePlainPath()
    {
        // A notification or a malformed call whose params merely mention the word: no method,
        // so no special path. The substring probe called this one an initialize too.
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"text\":\"initialize\"}}";

        assertTrue(body.contains("\"" + McpConstants.METHOD_INITIALIZE + "\""));
        assertEquals(Route.OTHER, Route.of(handler.parse(body)));
    }
}
