/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.*;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
import com.google.gson.JsonParser;

/**
 * Tests for {@link GsonProvider}.
 */
public class GsonProviderTest
{
    @Test
    public void guidedWorkflowCapabilitiesFollowTheNegotiatedRevision()
    {
        for (String version : java.util.List.of("2024-11-05", "2025-06-18"))
        {
            var caps = new InitializeResult(version, "server", "1", "author").getCapabilities();
            assertNull(caps.getPrompts());
            assertNull(caps.getCompletions());
            caps.enableGuidedWorkflows(version);
            var wire = JsonParser.parseString(GsonProvider.toJson(caps)).getAsJsonObject();
            assertEquals(java.util.Map.of("listChanged", false), caps.getPrompts());
            assertFalse(wire.getAsJsonObject("prompts").get("listChanged").getAsBoolean());
            if ("2024-11-05".equals(version))
            {
                assertNull(caps.getCompletions());
                assertFalse(wire.has("completions"));
            }
            else
            {
                assertTrue(caps.getCompletions().isEmpty());
                assertEquals(0, wire.getAsJsonObject("completions").size());
            }
        }
    }

    @Test
    public void testToJsonPrimitive()
    {
        assertEquals("\"hello\"", GsonProvider.toJson("hello"));
    }

    @Test
    public void testToJsonObject()
    {
        var map = new java.util.HashMap<String, Object>();
        map.put("key", "value");
        String json = GsonProvider.toJson(map);
        assertTrue(json.contains("\"key\":\"value\""));
    }

    @Test
    public void testFromJsonObject()
    {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}";
        var request = GsonProvider.fromJson(json,
            com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest.class);
        assertNotNull(request);
        assertEquals("2.0", request.getJsonrpc());
        assertEquals("initialize", request.getMethod());
    }

    @Test
    public void testGetReturnsSameInstance()
    {
        assertSame(GsonProvider.get(), GsonProvider.get());
    }

    /**
     * MCP output is JSON over MCP, not HTML, so Gson HTML escaping must be disabled:
     * apostrophes (1C messages like {@code Field 'X' not found}) and the operators
     * {@code >=}, {@code &}, {@code <} must appear raw, never as {@code \\uXXXX}.
     */
    @Test
    public void testToJsonDoesNotHtmlEscape()
    {
        var map = new java.util.LinkedHashMap<String, Object>();
        map.put("message", "Field 'X' not found, count >= 5 & more <tag>");
        String json = GsonProvider.toJson(map);

        // Raw characters survive serialization.
        assertTrue(json.contains("'"));
        assertTrue(json.contains(">="));
        assertTrue(json.contains("&"));
        assertTrue(json.contains("<"));

        // None of them are HTML-escaped into \\uXXXX form.
        assertFalse(json.contains("\\u0027")); // apostrophe
        assertFalse(json.contains("\\u003e")); // >
        assertFalse(json.contains("\\u003c")); // <
        assertFalse(json.contains("\\u0026")); // &
    }

    /**
     * The serialize-nulls variant shares the same no-HTML-escaping contract.
     */
    @Test
    public void testToJsonSerializeNullsDoesNotHtmlEscape()
    {
        var map = new java.util.LinkedHashMap<String, Object>();
        map.put("message", "Field 'X' not found, count >= 5 & more <tag>");
        String json = GsonProvider.toJsonSerializeNulls(map);

        assertTrue(json.contains("'"));
        assertTrue(json.contains(">="));
        assertTrue(json.contains("&"));
        assertTrue(json.contains("<"));

        assertFalse(json.contains("\\u0027"));
        assertFalse(json.contains("\\u003e"));
        assertFalse(json.contains("\\u003c"));
        assertFalse(json.contains("\\u0026"));
    }
}
