/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;

/**
 * Tests for JSON-RPC DTOs: {@link JsonRpcRequest}, {@link JsonRpcResponse}, {@link JsonRpcError}.
 */
public class JsonRpcDtoTest
{
    // --- JsonRpcRequest ---

    @Test
    public void testRequestDeserialization()
    {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":42,\"method\":\"tools/list\"}";
        JsonRpcRequest request = GsonProvider.fromJson(json, JsonRpcRequest.class);

        assertNotNull(request);
        assertEquals("2.0", request.getJsonrpc());
        assertEquals("tools/list", request.getMethod());
    }

    @Test
    public void testRequestWithParams()
    {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"get_edt_version\",\"arguments\":{\"projectName\":\"TestProject\"}}}";
        JsonRpcRequest request = GsonProvider.fromJson(json, JsonRpcRequest.class);

        assertEquals("tools/call", request.getMethod());
        assertEquals("get_edt_version", request.getToolName());

        Map<String, Object> args = request.getArguments();
        assertNotNull(args);
        assertEquals("TestProject", args.get("projectName"));
    }

    @Test
    public void testRequestNoParams()
    {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}";
        JsonRpcRequest request = GsonProvider.fromJson(json, JsonRpcRequest.class);

        assertNull(request.getParams());
        assertNull(request.getToolName());
        assertNull(request.getArguments());
    }

    @Test
    public void aNumericIdKeepsTheLiteralItsClientWrote()
    {
        // 2^53 + 1 is not a double; neither is the spelling of 1.0 or 1e2.
        for (String literal : new String[] { "9007199254740993", "0", "1.0", "1e2", "-7", "1.250" })
        {
            JsonRpcRequest request =
                JsonRpcRequest.fromJson("{\"jsonrpc\":\"2.0\",\"id\":" + literal + ",\"method\":\"ping\"}");
            assertTrue(literal, request.getId() instanceof Number);
            assertEquals(literal, request.getId().toString());
            assertEquals("the id is echoed as written",
                "{\"jsonrpc\":\"2.0\",\"id\":" + literal + ",\"result\":\"ok\"}",
                GsonProvider.toJson(JsonRpcResponse.success(request.getId(), "ok")));
        }
    }

    @Test
    public void theRequestIdOfACancellationKeepsItsLiteralAndNothingElseChanges()
    {
        String cancelled = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\"";
        JsonRpcRequest request = JsonRpcRequest.fromJson(cancelled
            + ",\"params\":{\"requestId\":9007199254740993,\"reason\":\"stop\",\"count\":2,"
            + "\"nested\":{\"requestId\":3}}}");
        assertEquals("9007199254740993", request.getCancelledRequestId().toString());
        assertEquals("stop", request.getParams().get("reason"));
        assertEquals("any other number is read as before", Double.valueOf(2), request.getParams().get("count"));
        assertEquals("only the member of params itself names a request", Double.valueOf(3),
            ((Map<?, ?>)request.getParams().get("nested")).get("requestId"));

        JsonRpcRequest named = JsonRpcRequest.fromJson(cancelled + ",\"params\":{\"requestId\":\"abc\"}}");
        assertEquals("abc", named.getCancelledRequestId());
        assertNull(JsonRpcRequest.fromJson(cancelled + "}").getCancelledRequestId());
    }

    @Test
    public void anIdThatIsNotAStringOrANumberIsReadAsBefore()
    {
        assertNull(JsonRpcRequest.fromJson("{\"id\":null,\"method\":\"m\"}").getId());
        assertEquals(Boolean.TRUE, JsonRpcRequest.fromJson("{\"id\":true,\"method\":\"m\"}").getId());
        assertTrue(JsonRpcRequest.fromJson("{\"id\":[1],\"method\":\"m\"}").getId()
            instanceof java.util.List);
        assertTrue(JsonRpcRequest.fromJson("{\"id\":{\"a\":1},\"method\":\"m\"}").getId()
            instanceof Map);
        assertEquals("abc", JsonRpcRequest.fromJson("{\"id\":\"abc\",\"method\":\"m\"}").getId());
    }

    @Test
    public void aMalformedRequestIsStillASyntaxError()
    {
        for (String json : new String[] { "[]", "\"text\"", "{\"params\":[]}", "{\"params\":\"x\"}", "{\"method\":{}}",
            "{\"params\":{\"a\":1,\"a\":2}}", "{\"id\":", "{\"params\":{\"requestId\":}}" })
        {
            try
            {
                JsonRpcRequest.fromJson(json);
                fail("expected a syntax error for " + json);
            }
            catch (com.google.gson.JsonSyntaxException expected)
            {
                // the transports answer this as an invalid request
            }
        }
        assertNull(JsonRpcRequest.fromJson("null"));
        assertNull(JsonRpcRequest.fromJson(""));
        JsonRpcRequest sparse = JsonRpcRequest.fromJson("{\"jsonrpc\":2.0,\"unknown\":{\"x\":[1]},\"params\":null}");
        assertNull("the version is the string \"2.0\": a number that prints the same is not it", sparse.getJsonrpc());
        assertNull("the last member decides, as in any JSON object: a later one that is not a string unsets it",
            JsonRpcRequest.fromJson("{\"jsonrpc\":\"2.0\",\"jsonrpc\":2,\"method\":\"m\"}").getJsonrpc());
        assertNull(sparse.getParams());
    }

    @Test
    public void theReaderFillsEveryFieldARequestHas() throws Exception
    {
        // The reader names the members of a request itself; a field added to the class must be added there too.
        for (java.lang.reflect.Field field : JsonRpcRequest.class.getDeclaredFields())
        {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.isSynthetic())
            {
                continue;
            }
            String value;
            if (field.getType() == String.class)
            {
                value = "\"text\"";
            }
            else if (field.getType() == Object.class)
            {
                value = "7";
            }
            else if (Map.class.isAssignableFrom(field.getType()))
            {
                value = "{\"k\":1}";
            }
            else
            {
                fail("give this test a sample value for the new field " + field.getName() + " of type "
                    + field.getType().getName());
                return;
            }
            JsonRpcRequest request = JsonRpcRequest.fromJson("{\"" + field.getName() + "\":" + value + "}");
            field.setAccessible(true);
            assertNotNull("JsonRpcRequestAdapter does not read the member '" + field.getName() + "'", field.get(request));
        }
    }

    @Test
    public void testGetStringParam()
    {
        JsonRpcRequest request = new JsonRpcRequest();
        assertNull(request.getStringParam("foo"));

        Map<String, Object> params = new HashMap<>();
        params.put("name", "test_tool");
        request.setParams(params);
        assertEquals("test_tool", request.getStringParam("name"));
        assertNull(request.getStringParam("missing"));
    }

    // --- JsonRpcResponse ---

    @Test
    public void testSuccessResponse()
    {
        JsonRpcResponse response = JsonRpcResponse.success(1, "ok");
        assertEquals("2.0", response.getJsonrpc());
        assertEquals(1, response.getId());
        assertEquals("ok", response.getResult());
        assertNull(response.getError());
    }

    @Test
    public void testErrorResponse()
    {
        JsonRpcResponse response = JsonRpcResponse.error(2, -32600, "Invalid request");
        assertEquals("2.0", response.getJsonrpc());
        assertEquals(2, response.getId());
        assertNull(response.getResult());
        assertNotNull(response.getError());
        assertEquals(-32600, response.getError().getCode());
        assertEquals("Invalid request", response.getError().getMessage());
    }

    @Test
    public void testSuccessResponseSerialization()
    {
        JsonRpcResponse response = JsonRpcResponse.success(1, "result_data");
        String json = GsonProvider.toJson(response);

        assertTrue(json.contains("\"jsonrpc\":\"2.0\""));
        assertTrue(json.contains("\"result\":\"result_data\""));
        assertFalse(json.contains("\"error\""));
    }

    @Test
    public void testErrorResponseSerialization()
    {
        JsonRpcResponse response = JsonRpcResponse.error(1, -32601, "Method not found");
        String json = GsonProvider.toJson(response);

        assertTrue(json.contains("\"jsonrpc\":\"2.0\""));
        assertTrue(json.contains("\"code\":-32601"));
        assertTrue(json.contains("\"message\":\"Method not found\""));
    }
}
