/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import com.google.gson.JsonObject;

/**
 * The MCP messages the proxy sends as an MCP CLIENT, spelled once - their JSON-RPC envelopes are {@link JsonRpc}'s:
 * {@link Backend} sends them to an EDT, and the command line ({@link CliCommands}) to a running proxy. What each
 * does with the answer stays with it.
 */
final class McpRequests
{
    private static final String KEY_CLIENT_INFO = "clientInfo"; //$NON-NLS-1$
    private static final String CLIENT_VERSION = "1"; //$NON-NLS-1$
    private static final String KEY_REASON = "reason"; //$NON-NLS-1$

    private McpRequests()
    {
        // Static builders only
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
        return JsonRpc.notification(McpWire.METHOD_INITIALIZED, new JsonObject());
    }

    /** The longest {@code reason} of a client's cancellation that is passed on to the backend. */
    static final int MAX_RELAYED_REASON_CHARS = 1024;

    /**
     * The {@code notifications/cancelled} the proxy passes on for a client's: the request it names, and its reason
     * when that is a short string - nothing else of the client's message, which may be large.
     *
     * @param clientParams the {@code params} of the client's cancellation, which names a request
     * @return the notification, its {@code requestId} exactly as the client wrote it
     */
    static JsonObject cancellation(JsonObject clientParams)
    {
        JsonObject params = new JsonObject();
        params.add(McpWire.KEY_REQUEST_ID, clientParams.get(McpWire.KEY_REQUEST_ID));
        String reason = Json.string(clientParams.get(KEY_REASON));
        if (reason != null && reason.length() <= MAX_RELAYED_REASON_CHARS)
        {
            params.addProperty(KEY_REASON, reason);
        }
        return JsonRpc.notification(McpWire.METHOD_CANCELLED, params);
    }

    /**
     * The {@code notifications/cancelled} the proxy sends for a request of its own that it no longer waits for.
     *
     * @param requestId the id the proxy gave that request
     * @return the notification
     */
    static JsonObject cancellation(String requestId)
    {
        JsonObject params = new JsonObject();
        params.addProperty(McpWire.KEY_REQUEST_ID, requestId);
        return JsonRpc.notification(McpWire.METHOD_CANCELLED, params);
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
