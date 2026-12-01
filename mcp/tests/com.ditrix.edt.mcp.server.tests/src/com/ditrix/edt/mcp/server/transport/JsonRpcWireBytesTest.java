/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Test;

import com.ditrix.edt.mcp.server.Hooked;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.ipc.StdioBootstrap;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The bytes of the JSON-RPC envelopes the plugin writes itself, on every transport: an unreadable request is
 * answered with an explicit {@code "id":null}, an id is echoed exactly as written, and a null inside a result
 * the bridge relays from its catalog stays a null. Whatever builds these envelopes must keep them.
 */
public class JsonRpcWireBytesTest extends StdioTestSupport
{
    private static final String INVALID = "Invalid JSON-RPC request";

    /** A tool call without an id, a row of the table and the input of the test that nothing starts for it. */
    private static final String CALL_WITHOUT_ID = "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}";

    /** The same with an explicit null id. */
    private static final String CALL_WITH_A_NULL_ID =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/call\",\"params\":{\"name\":\"read\"}}";

    /** Each message, and the one answer every transport gives it, in every state; {@code null} for none. */
    private static final String[][] REFUSALS = {
        // Only text that is not JSON is a parse error; an empty or blank message has no JSON in it either.
        { "{", TestFrames.error("null", -32700, "Invalid JSON") },
        { "", TestFrames.error("null", -32700, "Invalid JSON") },
        { " ", TestFrames.error("null", -32700, "Invalid JSON") },
        // JSON that is not an object is an invalid request.
        { "[]", TestFrames.error("null", -32600, INVALID) },
        { "[1]", TestFrames.error("null", -32600, INVALID) },
        { "123", TestFrames.error("null", -32600, INVALID) },
        { "\"x\"", TestFrames.error("null", -32600, INVALID) },
        { "true", TestFrames.error("null", -32600, INVALID) },
        { "null", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"1.0\",\"id\":7,\"method\":\"ping\"}", TestFrames.error("7", -32600, INVALID) },
        { "{\"jsonrpc\":\"1.0\",\"id\":\"a\\\"b\",\"method\":\"ping\"}", TestFrames.error("\"a\\\"b\"", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":7}", TestFrames.error("7", -32600, INVALID) },
        // An id that is not a string or a number is never echoed: an answer cannot carry it.
        { "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"ping\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":[1],\"method\":\"ping\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"ping\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":[]}", TestFrames.error("7", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":1,\"a\":2}}", TestFrames.error("7", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"a\":null,\"a\":1}}", TestFrames.error("7", -32600, INVALID) },
        // The version is the JSON string "2.0": a number that prints the same is not it.
        { "{\"jsonrpc\":2.0,\"id\":7,\"method\":\"ping\"}", TestFrames.error("7", -32600, INVALID) },
        // A message that cannot be dispatched is always answered, also one shaped as a notification.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":[]}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/x\",\"params\":{\"a\":1,\"a\":2}}",
            TestFrames.error("null", -32600, INVALID) },
        // A notifications/* method that carries an id is a request for a method this server does not have.
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":5}}",
            TestFrames.error("9", -32601, "Method not found") },
        { "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"notifications/initialized\"}", TestFrames.error("9", -32601, "Method not found") },
        { "{\"jsonrpc\":\"2.0\",\"id\":\"n\",\"method\":\"notifications/x\"}", TestFrames.error("\"n\"", -32601, "Method not found") },
        // An explicit null id is no id: the message is the notification.
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"notifications/initialized\"}", null },
        // Any other method without an id is refused for that alone, known or not: nothing runs, nothing initializes.
        { "{\"jsonrpc\":\"2.0\",\"method\":\"ping\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"method\":\"foo\"}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"foo\"}", TestFrames.error("null", -32600, INVALID) },
        { CALL_WITHOUT_ID, TestFrames.error("null", -32600, INVALID) },
        { CALL_WITH_A_NULL_ID, TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"params\":{}}", TestFrames.error("null", -32600, INVALID) },
        { "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"initialize\",\"params\":{}}", TestFrames.error("null", -32600, INVALID) },
        // Not JSON, but the lenient reader every transport shares takes a bare word for a JSON string: so it is JSON
        // that is not an object, an invalid request rather than a parse error - the same answer everywhere.
        { "hello", TestFrames.error("null", -32600, INVALID) },
    };

    @Test
    public void everyTransportGivesAnUnreadableOrInvalidMessageTheSameAnswer() throws Exception
    {
        var output = new ByteArrayOutputStream();
        List<String> ipcFrames = new CopyOnWriteArrayList<>();
        var server = new McpServer();
        var handler = new McpProtocolHandler();
        var http = MockedExchange.route(server, handler);
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
                output, catalog());
             var ipc = new IpcConnection(server, handler, ipcFrames::add))
        {
            for (String state : new String[] { "before the handshake", "after the handshake" })
            {
                if (state.startsWith("after"))
                {
                    for (String step : new String[] { TestFrames.initialize("1"), TestFrames.initialized() })
                    {
                        bootstrap.accept(step);
                        ipc.accept(step);
                    }
                }
                for (String[] row : REFUSALS)
                {
                    List<String> expected = row[1] == null ? List.of() : List.of(row[1]);
                    int stdioBefore = frames(output).size(), ipcBefore = ipcFrames.size();
                    bootstrap.accept(row[0]);
                    ipc.accept(row[0]);
                    List<String> stdio = frames(output);
                    assertEquals("stdio, " + state + ", " + row[0], expected, stdio.subList(stdioBefore, stdio.size()));
                    assertEquals("IPC, " + state + ", " + row[0], expected,
                        List.copyOf(ipcFrames.subList(ipcBefore, ipcFrames.size())));
                    MockedExchange answer = MockedExchange.post(http, row[0]).answer();
                    assertEquals("HTTP, " + row[0], expected, answer.body().isEmpty() ? List.of() : List.of(answer.body()));
                    assertEquals("HTTP status, " + row[0], row[1] == null ? 202 : 200, answer.status());
                }
            }
        }
    }

    @Test
    public void aToolCallWithoutAnIdStartsNothingOnAnyTransport() throws Exception
    {
        // A call that is started is registered first, on the thread that reads its message.
        List<Object> started = new CopyOnWriteArrayList<>();
        var server = new Hooked();
        server.beforeRegistration = call -> started.add(String.valueOf(call.getRequestId()));
        String[] withoutId = { CALL_WITHOUT_ID, CALL_WITH_A_NULL_ID };
        String refused = TestFrames.error("null", -32600, INVALID);
        var registry = registry();
        var output = new ByteArrayOutputStream();
        List<String> ipcFrames = new CopyOnWriteArrayList<>();
        tools.replaceAll(List.of(tool("read", "{\"type\":\"object\"}", IMcpTool.ResponseType.JSON,
            arguments -> "{\"text\":\"read-done\"}")));
        var handler = new McpProtocolHandler();
        var http = MockedExchange.route(server, handler);
        try (var ipc = new IpcConnection(server, handler, ipcFrames::add);
             var listener = new IpcListener(registry, "test", null, server);
             var bootstrap = new StdioBootstrap(registry, () -> { fail("A warm host must not start EDT"); return null; },
                 output, catalog()))
        {
            for (String step : new String[] { TestFrames.initialize("1"), TestFrames.initialized() })
            {
                ipc.accept(step);
                bootstrap.accept(step);
            }
            for (String message : withoutId)
            {
                assertEquals("HTTP: " + message, refused, MockedExchange.post(http, message).answer().body());
                ipc.accept(message);
                // A bridge that has no EDT attached yet.
                bootstrap.accept(message);
            }
            bootstrap.accept(TestFrames.call("2", "read"));
            awaitOutput(output, "\"id\":2,");
            for (String message : withoutId)
            {
                // The bridge attached now.
                bootstrap.accept(message);
            }
            // EDT reads the frames of a connection in order: once call 3 is answered, those before it were read.
            bootstrap.accept(TestFrames.call("3", "read"));
            awaitOutput(output, "\"id\":3,");
            assertEquals("IPC", List.of(refused, refused), List.copyOf(ipcFrames.subList(1, ipcFrames.size())));
            assertEquals("stdio", List.of(refused, refused, refused, refused),
                frames(output).stream().filter(frame -> frame.contains("\"id\":null")).toList());
            assertEquals("only the two calls with an id were started, both through the bridge: " + started, 2,
                started.size());
            assertFalse(started.toString(), started.contains("null"));
        }
    }

    @Test
    public void anInitializedThatCarriesAnIdCompletesNoHandshake() throws Exception
    {
        String unknown = TestFrames.request("9", McpConstants.METHOD_INITIALIZED);
        String notYet = TestFrames.error("3", -32600, "Initialize this MCP connection first");
        var output = new ByteArrayOutputStream();
        List<String> ipcFrames = new CopyOnWriteArrayList<>();
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
                output, catalog());
             var ipc = new IpcConnection(new McpServer(), new McpProtocolHandler(), ipcFrames::add))
        {
            for (String step : new String[] { TestFrames.initialize("1"), unknown, TestFrames.toolsList("3") })
            {
                bootstrap.accept(step);
                ipc.accept(step);
            }
            List<String> stdio = frames(output);
            assertEquals("stdio", List.of(TestFrames.error("9", -32601, "Method not found"), notYet), stdio.subList(1, stdio.size()));
            assertEquals("IPC", List.of(TestFrames.error("9", -32601, "Method not found"), notYet),
                List.copyOf(ipcFrames.subList(1, ipcFrames.size())));
        }
    }

    @Test
    public void theBridgeWritesItsOwnAnswersByteForByte() throws Exception
    {
        var output = new ByteArrayOutputStream();
        JsonObject catalog = catalog();
        catalog.getAsJsonObject("tools").getAsJsonArray("tools").get(0).getAsJsonObject().add("inputSchema",
            JsonParser.parseString("{\"type\":\"object\",\"properties\":{\"x\":{\"default\":null}}}"));
        try (var bootstrap = new StdioBootstrap(registry(), () -> { fail("No EDT is started in this test"); return null; },
            output, catalog))
        {
            bootstrap.accept(TestFrames.ping("9007199254740993"));
            bootstrap.accept(TestFrames.initialize("1"));
            bootstrap.accept(TestFrames.initialized());
            bootstrap.accept(TestFrames.toolsList("4"));
            bootstrap.accept(TestFrames.request("5", McpConstants.METHOD_TOOLS_CALL, "{\"name\":\"no_such_tool\"}"));
            bootstrap.accept(TestFrames.request("6", McpConstants.METHOD_RESOURCES_LIST));
        }
        List<String> frames = frames(output);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":9007199254740993,\"result\":{}}", frames.get(0));
        assertTrue("the initialize answer: " + frames.get(1), frames.get(1).startsWith("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{"));
        assertTrue("a null inside a relayed result stays a null: " + frames.get(2),
            frames.get(2).startsWith("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{")
                && frames.get(2).contains("\"x\":{\"default\":null}"));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":5,\"error\":{\"code\":-32601,\"message\":\"Unknown tool; use tools/list\"}}",
            frames.get(3));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":6,\"error\":{\"code\":-32002,"
            + "\"message\":\"EDT is not attached. Call a tool to start or attach EDT.\"}}", frames.get(4));
        assertEquals(5, frames.size());
    }

    @Test
    public void theIpcConnectionWritesItsOwnAnswersByteForByte() throws Exception
    {
        List<String> frames = new CopyOnWriteArrayList<>();
        try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), frames::add))
        {
            connection.accept(TestFrames.toolsList("7"));
            connection.accept(TestFrames.request("8", McpConstants.METHOD_HOST_SHUTDOWN));
        }
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32600,"
            + "\"message\":\"Initialize this MCP connection first\"}}", frames.get(0));
        assertEquals("an uninitialized connection answers a host shutdown with an id the same way",
            TestFrames.error("8", -32600, "Initialize this MCP connection first"), frames.get(1));
        assertEquals(2, frames.size());
    }

    @Test
    public void theIpcConnectionWritesItsNotificationsByteForByte() throws Exception
    {
        List<String> frames = new CopyOnWriteArrayList<>();
        try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), frames::add))
        {
            // An initialize whose params name nothing - no version, no capabilities - still completes the handshake.
            connection.accept(TestFrames.request("1", McpConstants.METHOD_INITIALIZE, "{}"));
            connection.accept(TestFrames.initialized());
            connection.toolsChanged();
            // No shutdown channel is armed on this server: the request is refused, and the receipt says so.
            connection.accept(TestFrames.notification(McpConstants.METHOD_HOST_SHUTDOWN));
            com.ditrix.edt.mcp.server.Poller.waitUntil("the receipt written", () -> frames.size() >= 3);
        }
        assertTrue("the handshake was answered: " + frames.get(0), frames.get(0).startsWith("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{"));
        assertEquals("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}", frames.get(1));
        assertEquals("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/host_shutdown_refused\"}", frames.get(2));
    }

    @Test
    public void anErrorEnvelopeOfTheHttpTransportCarriesItsIdAndItsError()
    {
        for (Object id : new Object[] { "a", 7L })
        {
            JsonObject envelope = JsonParser.parseString(JsonUtils.buildJsonRpcError(-32603, "m", id)).getAsJsonObject();
            assertEquals("2.0", envelope.get("jsonrpc").getAsString());
            assertEquals(String.valueOf(id), envelope.get("id").getAsString());
            assertEquals(-32603, envelope.getAsJsonObject("error").get("code").getAsInt());
            assertEquals("m", envelope.getAsJsonObject("error").get("message").getAsString());
            assertEquals(3, envelope.size());
        }
        assertEquals("an error always has a message, whichever entry builds it",
            "{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"error\":{\"code\":-32603,\"message\":\"Unknown error\"}}",
            com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse.errorEnvelope("a", -32603, null));
        assertEquals("Unknown error", JsonParser.parseString(JsonUtils.buildJsonRpcError(-32603, null, "a"))
            .getAsJsonObject().getAsJsonObject("error").get("message").getAsString());
    }
}
