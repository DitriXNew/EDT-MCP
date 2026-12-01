/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * JSON-RPC 2.0 request object.
 *
 * <p>A message is read with {@link #fromJson}, once, and what the transports need to know about it is asked
 * here: {@link #isValid()}, {@link #isNotification()}, {@link #idToken()}. A numeric {@link #getId() id}, and the
 * {@link #getCancelledRequestId() request id} a cancellation names, are then a {@link Number} that prints
 * the literal the client wrote. A plain Gson would hand both over as a {@code Double}, which has already
 * lost that literal.
 */
public class JsonRpcRequest
{
    /** The {@code params} member of {@code notifications/cancelled} that names the request to cancel. */
    public static final String PARAM_REQUEST_ID = "requestId"; //$NON-NLS-1$

    private String jsonrpc;
    private Object id;
    private String method;
    private Map<String, Object> params;

    /** The id member as the message carries it; not a member of the message itself. */
    private transient JsonElement idToken = JsonNull.INSTANCE;

    private transient boolean idMember;

    /**
     * Reads what decides how a message is treated - its version, its method, its id - from a message that is
     * already parsed, by the same rules as {@link #fromJson}; the parameters are left out. For a transport
     * that keeps the parsed message to pass it on as it is.
     *
     * @param message the parsed message
     * @return its header
     */
    public static JsonRpcRequest headerOf(JsonObject message)
    {
        return JsonRpcRequestAdapter.header(message);
    }

    /**
     * Whether this is a JSON-RPC 2.0 message that names a method: the version is the JSON string
     * {@code "2.0"} and the method is a JSON string. The one test of it for every transport.
     *
     * @return true for a message that can be dispatched
     */
    public boolean isValid()
    {
        return McpConstants.JSONRPC_VERSION.equals(jsonrpc) && method != null;
    }

    /**
     * Whether this is a notification: a valid message without an id. An id that is {@code null} counts as none,
     * as MCP forbids a null request id.
     *
     * @return true for a notification
     */
    public boolean isNotification()
    {
        return isValid() && id == null;
    }

    /** @return the id as the message carries it - the exact token - or JSON null when it has none */
    public JsonElement idToken()
    {
        return idToken;
    }

    /** @return whether the message has an {@code id} member at all, also one that is null */
    public boolean hasIdMember()
    {
        return idMember;
    }

    void setIdToken(JsonElement token)
    {
        this.idToken = token;
        this.idMember = true;
    }

    /**
     * Reads a request from a JSON-RPC message.
     *
     * @param json the message
     * @return the request, or {@code null} for an empty message or the literal {@code null}
     * @throws com.google.gson.JsonSyntaxException when the message is not a JSON-RPC request object
     */
    public static JsonRpcRequest fromJson(String json)
    {
        return JsonRpcRequestAdapter.read(json);
    }

    public String getJsonrpc()
    {
        return jsonrpc;
    }
    
    public void setJsonrpc(String jsonrpc)
    {
        this.jsonrpc = jsonrpc;
    }
    
    public Object getId()
    {
        return id;
    }
    
    public void setId(Object id)
    {
        this.id = id;
    }
    
    public String getMethod()
    {
        return method;
    }
    
    public void setMethod(String method)
    {
        this.method = method;
    }
    
    public Map<String, Object> getParams()
    {
        return params;
    }
    
    public void setParams(Map<String, Object> params)
    {
        this.params = params;
    }
    
    /**
     * Gets the id of the request a {@code notifications/cancelled} names.
     *
     * @return {@code params.requestId} as the client wrote it, or {@code null} when the member is absent
     */
    public Object getCancelledRequestId()
    {
        return params != null ? params.get(PARAM_REQUEST_ID) : null;
    }

    /**
     * Gets a string parameter value.
     */
    public String getStringParam(String name)
    {
        if (params == null)
        {
            return null;
        }
        Object value = params.get(name);
        return value != null ? value.toString() : null;
    }
    
    /**
     * Gets the nested "arguments" map from params (for tools/call).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getArguments()
    {
        if (params == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        Object args = params.get("arguments"); //$NON-NLS-1$
        if (args instanceof Map)
        {
            return (Map<String, Object>) args;
        }
        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }
    
    /**
     * Gets the tool name from params.name (for tools/call).
     */
    public String getToolName()
    {
        return getStringParam("name"); //$NON-NLS-1$
    }
}
