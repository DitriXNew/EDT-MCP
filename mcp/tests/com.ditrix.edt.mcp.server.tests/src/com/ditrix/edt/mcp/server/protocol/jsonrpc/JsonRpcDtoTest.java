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

import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.WireIds;

/**
 * Tests for JSON-RPC DTOs: {@link JsonRpcRequest}, {@link JsonRpcResponse}.
 */
public class JsonRpcDtoTest
{
    // --- JsonRpcRequest ---

    @Test
    public void testRequestDeserialization()
    {
        String json = TestFrames.toolsList("42");
        JsonRpcRequest request = GsonProvider.fromJson(json, JsonRpcRequest.class);

        assertNotNull(request);
        assertEquals("2.0", request.getJsonrpc());
        assertEquals("tools/list", request.getMethod());
    }

    @Test
    public void testRequestWithParams()
    {
        String json = TestFrames.call("1", "get_edt_version", "{\"projectName\":\"TestProject\"}");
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
        String json = TestFrames.request("1", "initialize");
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
                JsonRpcRequest.fromJson(TestFrames.ping(literal));
            assertTrue(literal, request.getId() instanceof Number);
            assertEquals(literal, request.getId().toString());
            assertEquals("the id is echoed as written",
                TestFrames.result(literal, "\"ok\""),
                GsonProvider.toJson(JsonRpcResponse.success(request.getId(), "ok")));
        }
    }

    @Test
    public void theRequestIdOfACancellationKeepsItsLiteralAndNothingElseChanges()
    {
        JsonRpcRequest request = JsonRpcRequest.fromJson(TestFrames.notification(McpConstants.METHOD_CANCELLED,
            "{\"requestId\":9007199254740993,\"reason\":\"stop\",\"count\":2,\"nested\":{\"requestId\":3}}"));
        assertEquals("9007199254740993", request.getCancelledRequestId().toString());
        assertEquals("stop", request.getParams().get("reason"));
        assertEquals("any other number is read as before", Double.valueOf(2), request.getParams().get("count"));
        assertEquals("only the member of params itself names a request", Double.valueOf(3),
            ((Map<?, ?>)request.getParams().get("nested")).get("requestId"));

        JsonRpcRequest named = JsonRpcRequest.fromJson(TestFrames.cancellation(TestFrames.quoted("abc")));
        assertEquals("abc", named.getCancelledRequestId());
        assertNull(JsonRpcRequest.fromJson(TestFrames.notification(McpConstants.METHOD_CANCELLED)).getCancelledRequestId());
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
        for (String json : new String[] { "[]", "\"text\"", "{\"params\":[]}", "{\"params\":\"x\"}",
            "{\"params\":{\"a\":1,\"a\":2}}", "{\"params\":{\"a\":null,\"a\":1}}", "{\"id\":","{\"params\":{\"requestId\":}}" })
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
    public void oneViewOfAMessageSaysWhetherItIsValidANotificationAndWhatItsIdIs()
    {
        JsonRpcRequest call = JsonRpcRequest.fromJson(TestFrames.request("9007199254740993", "m"));
        assertTrue(call.isValid());
        assertFalse("it carries an id: a request", call.isNotification());
        assertTrue(call.hasIdMember());
        assertEquals("the id token exactly as written", "9007199254740993", call.idToken().toString());

        JsonRpcRequest notification = JsonRpcRequest.fromJson(TestFrames.notification("m"));
        assertTrue(notification.isNotification());
        assertFalse(notification.hasIdMember());
        assertTrue(notification.idToken().isJsonNull());

        JsonRpcRequest nullId = JsonRpcRequest.fromJson("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"m\"}");
        assertTrue("a null id counts as none", nullId.isNotification());
        assertTrue("but the member is there", nullId.hasIdMember());
        for (String method : new String[] { "notifications/initialized", "notifications/cancelled" })
        {
            JsonRpcRequest withNullId = JsonRpcRequest.fromJson("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"" + method + "\"}");
            assertTrue("a notifications/* method with a null id is still the notification: " + method,
                withNullId.isNotification());
            assertNull(method, withNullId.answerBeforeDispatch());

            JsonRpcRequest withId = JsonRpcRequest.fromJson(TestFrames.request("1", method));
            assertTrue("with an id it is a valid request: " + method, withId.isValid());
            assertFalse(method, withId.isNotification());
            assertEquals("for a method this server does not have", TestFrames.methodNotFound("1"),
                withId.answerBeforeDispatch());
        }
        assertNull("any other method with an id is the dispatcher's to answer",
            JsonRpcRequest.fromJson(TestFrames.ping("1")).answerBeforeDispatch());

        for (String invalid : new String[] { "{\"jsonrpc\":\"1.0\",\"method\":\"m\"}", "{\"jsonrpc\":2.0,\"method\":\"m\"}",
            "{\"method\":\"m\"}", "{\"jsonrpc\":\"2.0\"}", "{\"jsonrpc\":\"2.0\",\"method\":5}",
            "{\"jsonrpc\":\"2.0\",\"method\":{}}", "{\"jsonrpc\":\"2.0\",\"method\":\"m\",\"method\":null}",
            // An id names a request only as a string or a number.
            "{\"jsonrpc\":\"2.0\",\"id\":true,\"method\":\"m\"}", "{\"jsonrpc\":\"2.0\",\"id\":[1],\"method\":\"m\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"m\"}" })
        {
            JsonRpcRequest request = JsonRpcRequest.fromJson(invalid);
            assertFalse(invalid, request.isValid());
            assertFalse(invalid, request.isNotification());
        }
    }

    /** The longest numeric id Gson reads as a number; one character more and it is read as a string. */
    private static final int LONGEST = WireIds.LONGEST_READABLE_NUMBER;

    @Test
    public void aNumericIdTooLongForGsonToReadIsRefusedUnderANullId()
    {
        // Gson reads a number token inside its 1024-character buffer, and gives up on one whose integer digits wrap
        // a long around to 0 before the last of them (2^64 and one more digit); the lenient reader takes such a
        // literal for an unquoted string, which cannot be told from the quoted string of the same digits. Such an id
        // names no request: the message is refused under a null id, as one whose id cannot be determined, and so is
        // the quoted string of that form.
        String refusal = JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_INVALID_REQUEST,
            McpConstants.REFUSAL_INVALID_REQUEST);
        for (String id : new String[] { "1".repeat(LONGEST + 1), "-" + "1".repeat(LONGEST), "1." + "0".repeat(LONGEST - 1),
            "184467440737095516160", TestFrames.quoted("1".repeat(LONGEST + 1)), TestFrames.quoted("184467440737095516160") })
        {
            String message = TestFrames.ping(id);
            assertNull(id.length() + " characters", JsonRpcRequest.readValid(message));
            assertFalse(JsonRpcRequest.fromJson(message).isValid());
            assertEquals(id.length() + " characters", refusal, JsonRpcRequest.refusal(message));
        }
        // One character less, or 2^64 itself, is a number like any other: Gson read it, and the id is echoed exactly.
        for (String id : new String[] { "1".repeat(LONGEST), "-" + "1".repeat(LONGEST - 1), "1." + "0".repeat(LONGEST - 2),
            "18446744073709551616" })
        {
            JsonRpcRequest request = JsonRpcRequest.readValid(TestFrames.ping(id));
            assertNotNull(id.length() + " characters", request);
            assertTrue(request.idToken().getAsJsonPrimitive().isNumber());
            assertEquals(TestFrames.result(id, "{}"),
                JsonRpcResponse.resultEnvelope(request.idToken(), new com.google.gson.JsonObject()));
        }
    }

    /**
     * Differential, through the reader of every transport: a numeric id is refused exactly when that reader did not
     * read it as a number - the rule is checked against the parser, not against itself.
     */
    @Test
    public void aNumericIdIsRefusedExactlyWhenTheRequestReaderCouldNotReadIt()
    {
        int refused = 0;
        for (String id : new String[] { "1".repeat(LONGEST), "1".repeat(LONGEST + 1), "-" + "1".repeat(LONGEST - 1),
            "-" + "1".repeat(LONGEST), "1." + "0".repeat(LONGEST - 2), "1." + "0".repeat(LONGEST - 1), "1e" + "1".repeat(LONGEST - 2),
            "1E+" + "1".repeat(LONGEST - 2), "18446744073709551616", "184467440737095516160" })
        {
            JsonRpcRequest request = JsonRpcRequest.fromJson(TestFrames.ping(id));
            boolean readAsAString = request.idToken().getAsJsonPrimitive().isString();
            assertEquals(id.length() + " characters, read as a " + (readAsAString ? "string" : "number"),
                readAsAString, !request.isValid());
            refused += readAsAString ? 1 : 0;
        }
        assertEquals("the ids on both sides of each bound", 5, refused);
    }

    /**
     * A result is written two ways: the DTO the shared Gson serializes ({@link JsonRpcResponse#success}), and the
     * text {@link JsonRpcResponse#resultEnvelope} assembles. For every id a result can answer - the id of a request,
     * as the reader hands it over - both write the same bytes. They differ only without an id: the DTO leaves the
     * member out, the envelope writes it as null; no result answers a message without an id, which is refused
     * before it is dispatched.
     */
    @Test
    public void bothWritersOfAResultWriteTheIdOfARequestAlike()
    {
        ToolCallResult result = ToolCallResult.refusal("a'b<c>&d");
        String text = "{\"content\":[{\"type\":\"text\",\"text\":\"a'b<c>&d\"}],\"isError\":true}";
        for (String id : new String[] { "7", "9007199254740993", "1.250", "-0", "1e400", "\"abc\"",
            "\"a'b=c<d>&e\"", "\"\\u2028\"" })
        {
            Object requestId = JsonRpcRequest.fromJson(TestFrames.ping(id)).getId();
            String expected = TestFrames.result(id, text);
            assertEquals(id, expected, GsonProvider.toJson(JsonRpcResponse.success(requestId, result)));
            assertEquals(id, expected, JsonRpcResponse.resultEnvelope(requestId, GsonProvider.get().toJsonTree(result)));
        }
        assertEquals("without an id the DTO leaves the member out", "{\"jsonrpc\":\"2.0\",\"result\":" + text + "}",
            GsonProvider.toJson(JsonRpcResponse.success(null, result)));
        assertEquals("and the envelope writes it as null", TestFrames.result("null", text),
            JsonRpcResponse.resultEnvelope(null, GsonProvider.get().toJsonTree(result)));
    }

    @Test
    public void theRefusalReadsTheIdOfAMessageByTheSameRules()
    {
        assertEquals("the id exactly as written, whatever the parameters",
            TestFrames.error("9007199254740993", -32600, "Invalid JSON-RPC request"),
            JsonRpcRequest.refusal("{\"jsonrpc\":\"1.0\",\"id\":9007199254740993,\"method\":\"tools/call\",\"params\":[]}"));
    }

    @Test
    public void theReaderFillsEveryFieldARequestHas() throws Exception
    {
        // The reader names the members of a request itself; a field added to the class must be added there too.
        for (java.lang.reflect.Field field : JsonRpcRequest.class.getDeclaredFields())
        {
            // A transient field is derived by the reader, not a member of the message.
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.isSynthetic()
                || java.lang.reflect.Modifier.isTransient(field.getModifiers()))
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
    }

    @Test
    public void testErrorResponse()
    {
        com.google.gson.JsonObject response = com.google.gson.JsonParser.parseString(
            JsonRpcResponse.errorEnvelope(2, -32600, "Invalid request")).getAsJsonObject();
        assertEquals("2.0", response.get("jsonrpc").getAsString());
        assertEquals(2, response.get("id").getAsInt());
        assertFalse(response.has("result"));
        assertEquals(-32600, response.getAsJsonObject("error").get("code").getAsInt());
        assertEquals("Invalid request", response.getAsJsonObject("error").get("message").getAsString());
        assertEquals("the error carries its code and its message, nothing else", 2,
            response.getAsJsonObject("error").size());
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

}
