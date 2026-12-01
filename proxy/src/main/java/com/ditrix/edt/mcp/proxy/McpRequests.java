/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import com.google.gson.JsonObject;

/**
 * The messages the proxy sends as an MCP CLIENT, spelled once: {@link Backend} sends them to an EDT, and the
 * command line ({@link CliCommands}) to a running proxy. What each does with the answer stays with it.
 */
final class McpRequests
{
    private static final String METHOD_INITIALIZED = "notifications/initialized"; //$NON-NLS-1$
    private static final String KEY_CLIENT_INFO = "clientInfo"; //$NON-NLS-1$
    private static final String CLIENT_VERSION = "1"; //$NON-NLS-1$

    private McpRequests()
    {
        // Static builders only
    }

    /**
     * A JSON-RPC 2.0 request.
     *
     * @param id its id (String or Number)
     * @param method its method
     * @param params its params
     * @return the request
     */
    static JsonObject request(Object id, String method, JsonObject params)
    {
        JsonObject request = new JsonObject();
        request.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        FanOut.writeId(request, id);
        request.addProperty(McpWire.KEY_METHOD, method);
        request.add(McpWire.KEY_PARAMS, params);
        return request;
    }

    /**
     * The params of {@code initialize}: the protocol version the proxy speaks, no capabilities, and who asks.
     *
     * @param clientName the {@code clientInfo.name} to introduce the client by
     * @return the params
     */
    static JsonObject initializeParams(String clientName)
    {
        JsonObject clientInfo = new JsonObject();
        clientInfo.addProperty(McpWire.KEY_NAME, clientName);
        clientInfo.addProperty(McpWire.KEY_VERSION, CLIENT_VERSION);
        JsonObject params = new JsonObject();
        params.addProperty(McpWire.KEY_PROTOCOL_VERSION, Backend.PROTOCOL_VERSION);
        params.add(McpWire.KEY_CAPABILITIES, new JsonObject());
        params.add(KEY_CLIENT_INFO, clientInfo);
        return params;
    }

    /** @return the {@code notifications/initialized} notification that completes a handshake */
    static JsonObject initializedNotification()
    {
        JsonObject notification = new JsonObject();
        notification.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        notification.addProperty(McpWire.KEY_METHOD, METHOD_INITIALIZED);
        notification.add(McpWire.KEY_PARAMS, new JsonObject());
        return notification;
    }

    /**
     * The params of a {@code tools/call}.
     *
     * @param toolName the tool
     * @param arguments its arguments; {@code null} for none
     * @return the params
     */
    static JsonObject toolCallParams(String toolName, JsonObject arguments)
    {
        JsonObject params = new JsonObject();
        params.addProperty(McpWire.KEY_NAME, toolName);
        params.add(McpWire.KEY_ARGUMENTS, arguments == null ? new JsonObject() : arguments);
        return params;
    }
}
