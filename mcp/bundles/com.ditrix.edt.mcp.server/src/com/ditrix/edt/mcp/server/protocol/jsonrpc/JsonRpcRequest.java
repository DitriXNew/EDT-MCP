/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.Map;

/**
 * JSON-RPC 2.0 request object.
 *
 * <p>A message is read with {@link #fromJson}: a numeric {@link #getId() id}, and the
 * {@link #getCancelledRequestId() request id} a cancellation names, are then a {@link Number} that prints
 * the literal the client wrote. A plain Gson would hand both over as a {@code Double}, which has already
 * lost that literal.
 */
public class JsonRpcRequest
{
    /** The {@code params} member of {@code notifications/cancelled} that names the request to cancel. */
    static final String PARAM_REQUEST_ID = "requestId"; //$NON-NLS-1$

    private String jsonrpc;
    private Object id;
    private String method;
    private Map<String, Object> params;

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
