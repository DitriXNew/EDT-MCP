/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * JSON-RPC 2.0 response object.
 */
public class JsonRpcResponse
{
    private final String jsonrpc = McpConstants.JSONRPC_VERSION; // NOSONAR must stay an instance field (Gson serializes it into the JSON-RPC envelope; static would drop it)
    private Object id;
    private Object result;

    private JsonRpcResponse()
    {
    }

    /**
     * Creates a success response with result.
     */
    public static JsonRpcResponse success(Object id, Object result)
    {
        JsonRpcResponse response = new JsonRpcResponse();
        response.id = id;
        response.result = result;
        return response;
    }

    /**
     * A response with a result, as the text that goes on the wire. Unlike the DTO form above, which the shared
     * Gson writes without its nulls, this keeps the message exactly: a null inside {@code result} stays a null,
     * and the id is the token that is passed in. The form for whoever relays or assembles JSON itself.
     *
     * @param id the request id: a {@link JsonElement}, a {@link String}, a {@link Number}, or {@code null}
     * @param result the result
     * @return the JSON-RPC message
     */
    public static String resultEnvelope(Object id, JsonElement result)
    {
        JsonObject envelope = envelope(id);
        envelope.add(McpKeys.RESULT, result);
        return envelope.toString();
    }

    /**
     * An error response, as the text that goes on the wire. A request whose id could not be determined - it
     * could not be read, or it is not a request - is answered with an explicit {@code "id":null}, as JSON-RPC
     * requires; pass {@code null} for it.
     *
     * @param id the request id: a {@link JsonElement}, a {@link String}, a {@link Number}, or {@code null}
     * @param code the JSON-RPC error code
     * @param message the error message; JSON-RPC requires one, so {@code null} is written as "Unknown error"
     * @return the JSON-RPC message
     */
    public static String errorEnvelope(Object id, int code, String message)
    {
        JsonObject failure = new JsonObject();
        failure.addProperty(McpKeys.CODE, code);
        failure.addProperty(McpKeys.MESSAGE, message != null ? message : "Unknown error"); //$NON-NLS-1$
        JsonObject envelope = envelope(id);
        envelope.add(McpKeys.ERROR, failure);
        return envelope.toString();
    }

    /**
     * The answer to a request for a method this server does not have, as the text that goes on the wire.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String methodNotFound(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_METHOD_NOT_FOUND, McpConstants.REFUSAL_METHOD_NOT_FOUND);
    }

    /**
     * A notification, as the text that goes on the wire.
     *
     * @param method the method
     * @param params its parameters, or {@code null} for none
     * @return the JSON-RPC message
     */
    public static String notification(String method, JsonElement params)
    {
        JsonObject message = new JsonObject();
        message.addProperty(McpKeys.JSONRPC, McpConstants.JSONRPC_VERSION);
        message.addProperty(McpKeys.METHOD, method);
        if (params != null)
        {
            message.add(McpKeys.PARAMS, params);
        }
        return message.toString();
    }

    /** The envelope's version and id; an id that is not a string or a number is never echoed: it is null. */
    private static JsonObject envelope(Object id)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpKeys.JSONRPC, McpConstants.JSONRPC_VERSION);
        JsonElement token;
        if (id instanceof JsonElement element)
        {
            token = element;
        }
        else if (id instanceof String text)
        {
            token = new JsonPrimitive(text);
        }
        else if (id instanceof Number number)
        {
            token = new JsonPrimitive(number);
        }
        else
        {
            token = JsonNull.INSTANCE;
        }
        envelope.add(McpKeys.ID, token);
        return envelope;
    }

    public String getJsonrpc()
    {
        return jsonrpc;
    }
    
    public Object getId()
    {
        return id;
    }
    
    public Object getResult()
    {
        return result;
    }
}
