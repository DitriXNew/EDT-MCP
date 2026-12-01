/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Test;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.ipc.JsonFrames;
import com.ditrix.edt.mcp.server.ipc.StdioBootstrap;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The bytes of the JSON-RPC envelopes the plugin writes itself, on every transport: an unreadable request is
 * answered with an explicit {@code "id":null}, an id is echoed exactly as written, and a null inside a result
 * the bridge relays from its catalog stays a null. Whatever builds these envelopes must keep them.
 */
public class JsonRpcWireBytesTest extends StdioTestSupport
{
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
            bootstrap.accept("{");
            bootstrap.accept("[]");
            bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":9007199254740993,\"method\":\"ping\"}");
            bootstrap.accept("{\"jsonrpc\":\"1.0\",\"id\":\"a\\\"b\",\"method\":\"ping\"}");
            bootstrap.accept(init(1, false));
            bootstrap.accept(initialized());
            bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\"}");
            bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"no_such_tool\"}}");
            bootstrap.accept("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"resources/list\"}");
        }
        List<String> frames = frames(output);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Invalid JSON\"}}",
            frames.get(0));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"Expected a JSON-RPC object\"}}",
            frames.get(1));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":9007199254740993,\"result\":{}}", frames.get(2));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":\"a\\\"b\",\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}",
            frames.get(3));
        assertTrue("the initialize answer: " + frames.get(4), frames.get(4).startsWith("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{"));
        assertTrue("a null inside a relayed result stays a null: " + frames.get(5),
            frames.get(5).startsWith("{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{")
                && frames.get(5).contains("\"x\":{\"default\":null}"));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":5,\"error\":{\"code\":-32601,\"message\":\"Unknown tool; use tools/list\"}}",
            frames.get(6));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":6,\"error\":{\"code\":-32002,"
            + "\"message\":\"EDT is not attached. Call a tool to start or attach EDT.\"}}", frames.get(7));
        assertEquals(8, frames.size());
    }

    @Test
    public void theIpcConnectionWritesItsOwnAnswersByteForByte() throws Exception
    {
        List<String> frames = new CopyOnWriteArrayList<>();
        try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), frames::add))
        {
            connection.accept("{");
            connection.accept("{\"jsonrpc\":\"1.0\",\"id\":7,\"method\":\"ping\"}");
            connection.accept("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\"}");
            connection.accept("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"notifications/host_shutdown\"}");
        }
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Invalid JSON\"}}",
            frames.get(0));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}",
            frames.get(1));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32600,"
            + "\"message\":\"Initialize this MCP connection first\"}}", frames.get(2));
        assertEquals("an uninitialized connection answers the fourth frame the same way",
            "{\"jsonrpc\":\"2.0\",\"id\":8,\"error\":{\"code\":-32600,"
                + "\"message\":\"Initialize this MCP connection first\"}}", frames.get(3));
        assertEquals(4, frames.size());
    }

    @Test
    public void theIpcConnectionWritesItsNotificationsByteForByte() throws Exception
    {
        List<String> frames = new CopyOnWriteArrayList<>();
        try (var connection = new IpcConnection(new McpServer(), new McpProtocolHandler(), frames::add))
        {
            connection.accept(init(1, false));
            connection.accept(initialized());
            connection.toolsChanged();
            // No shutdown channel is armed on this server: the request is refused, and the receipt says so.
            connection.accept("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/host_shutdown\"}");
            com.ditrix.edt.mcp.server.Poller.sees(() -> frames.size() >= 3, 3000);
        }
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
        assertEquals("Unknown error", JsonParser.parseString(JsonUtils.buildJsonRpcError(-32603, null, "a"))
            .getAsJsonObject().getAsJsonObject("error").get("message").getAsString());
    }

    private static List<String> frames(ByteArrayOutputStream output) throws IOException
    {
        List<String> frames = new ArrayList<>();
        var input = new ByteArrayInputStream(output.toByteArray());
        for (String frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input))
        {
            frames.add(frame);
        }
        return frames;
    }
}
