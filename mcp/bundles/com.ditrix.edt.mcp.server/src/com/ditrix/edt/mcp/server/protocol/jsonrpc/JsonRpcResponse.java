/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * JSON-RPC 2.0 response object.
 */
public class JsonRpcResponse
{
    private final String jsonrpc = McpConstants.JSONRPC_VERSION; // NOSONAR must stay an instance field (Gson serializes it into the JSON-RPC envelope; static would drop it)
    private Object id;
    private Object result;
    private JsonRpcError error;
    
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
     * Creates an error response.
     * <p>
     * This DTO is serialized by the null-omitting shared Gson, so a null {@code id}
     * is omitted here. The wire path for an undeterminable id (parse / invalid
     * request) does NOT use this factory:
     * {@code McpProtocolHandler.buildErrorResponse} builds that envelope explicitly
     * and writes {@code "id":null} per JSON-RPC 2.0.
     */
    public static JsonRpcResponse error(Object id, int code, String message)
    {
        JsonRpcResponse response = new JsonRpcResponse();
        response.id = id;
        response.error = new JsonRpcError(code, message);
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
        envelope.add("result", result); //$NON-NLS-1$
        return envelope.toString();
    }

    /**
     * An error response, as the text that goes on the wire. A request whose id could not be determined - it
     * could not be read, or it is not a request - is answered with an explicit {@code "id":null}, as JSON-RPC
     * requires; pass {@code null} for it.
     *
     * @param id the request id: a {@link JsonElement}, a {@link String}, a {@link Number}, or {@code null}
     * @param code the JSON-RPC error code
     * @param message the error message, or {@code null} for none
     * @return the JSON-RPC message
     */
    public static String errorEnvelope(Object id, int code, String message)
    {
        JsonObject failure = new JsonObject();
        failure.addProperty("code", code); //$NON-NLS-1$
        if (message != null)
        {
            failure.addProperty(McpKeys.MESSAGE, message);
        }
        JsonObject envelope = envelope(id);
        envelope.add(McpKeys.ERROR, failure);
        return envelope.toString();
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
        message.addProperty("jsonrpc", McpConstants.JSONRPC_VERSION); //$NON-NLS-1$
        message.addProperty("method", method); //$NON-NLS-1$
        if (params != null)
        {
            message.add("params", params); //$NON-NLS-1$
        }
        return message.toString();
    }

    private static JsonObject envelope(Object id)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("jsonrpc", McpConstants.JSONRPC_VERSION); //$NON-NLS-1$
        JsonElement token;
        if (id == null)
        {
            token = JsonNull.INSTANCE;
        }
        else if (id instanceof JsonElement element)
        {
            token = element;
        }
        else if (id instanceof String text)
        {
            token = new com.google.gson.JsonPrimitive(text);
        }
        else if (id instanceof Number number)
        {
            token = new com.google.gson.JsonPrimitive(number);
        }
        else
        {
            // Not a valid id, but whatever the client sent is what it gets back. Gson's defaults, not
            // GsonProvider.get(): that one drops a null member too, so it would echo this id no closer.
            token = new Gson().toJsonTree(id);
        }
        envelope.add("id", token); //$NON-NLS-1$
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
    
    public JsonRpcError getError()
    {
        return error;
    }
}
