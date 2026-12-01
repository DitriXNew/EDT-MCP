/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

/**
 * The names the MCP wire is made of - HTTP headers, methods, JSON-RPC members, the members of a tool result - for
 * every class of the proxy that reads or writes it, on either side. They mirror
 * {@code com.ditrix.edt.mcp.server.protocol.McpConstants} of the EDT plugin: the proxy does not compile against
 * the plugin, so the literal values are repeated in this module - here, once. A name only one class uses stays
 * with that class.
 */
final class McpWire
{
    static final String HTTP_METHOD_POST = "POST"; //$NON-NLS-1$
    static final String HEADER_SESSION_ID = "Mcp-Session-Id"; //$NON-NLS-1$
    static final String HEADER_ACCEPT = "Accept"; //$NON-NLS-1$
    static final String HEADER_CONTENT_TYPE = "Content-Type"; //$NON-NLS-1$
    static final String APPLICATION_JSON = "application/json"; //$NON-NLS-1$
    static final String APPLICATION_JSON_UTF8 = "application/json; charset=utf-8"; //$NON-NLS-1$

    static final String METHOD_INITIALIZE = "initialize"; //$NON-NLS-1$
    static final String METHOD_TOOLS_CALL = "tools/call"; //$NON-NLS-1$

    static final String KEY_JSONRPC = "jsonrpc"; //$NON-NLS-1$
    static final String JSONRPC_VERSION = "2.0"; //$NON-NLS-1$
    static final String KEY_ID = "id"; //$NON-NLS-1$
    static final String KEY_METHOD = "method"; //$NON-NLS-1$
    static final String KEY_PARAMS = "params"; //$NON-NLS-1$
    static final String KEY_RESULT = "result"; //$NON-NLS-1$
    static final String KEY_ERROR = "error"; //$NON-NLS-1$

    /** A JSON-RPC {@code error}: its code and its message. */
    static final String KEY_CODE = "code"; //$NON-NLS-1$
    static final String KEY_MESSAGE = "message"; //$NON-NLS-1$

    /** The JSON-RPC error codes the proxy answers with. */
    static final int ERROR_PARSE = -32700;
    static final int ERROR_INVALID_REQUEST = -32600;
    static final int ERROR_METHOD_NOT_FOUND = -32601;
    /** The message the plugin's dispatcher answers a method it does not have with. */
    static final String MESSAGE_METHOD_NOT_FOUND = "Method not found"; //$NON-NLS-1$
    /** The message the plugin answers text that is not JSON with ({@link #ERROR_PARSE}). */
    static final String MESSAGE_INVALID_JSON = "Invalid JSON"; //$NON-NLS-1$
    /** The message the plugin answers a message that is not a JSON-RPC 2.0 message naming a method with. */
    static final String MESSAGE_INVALID_REQUEST = "Invalid JSON-RPC request"; //$NON-NLS-1$
    static final int ERROR_INTERNAL = -32603;
    /** No backend could take the request (a server error in JSON-RPC's implementation-defined range). */
    static final int ERROR_BACKEND_UNREACHABLE = -32000;
    /** A backend refused the proxy's credentials. */
    static final int ERROR_AUTHENTICATION = -32002;

    static final String METHOD_PING = "ping"; //$NON-NLS-1$
    static final String METHOD_TOOLS_LIST = "tools/list"; //$NON-NLS-1$
    /** What every notification's method starts with. */
    static final String NOTIFICATION_PREFIX = "notifications/"; //$NON-NLS-1$
    static final String METHOD_INITIALIZED = "notifications/initialized"; //$NON-NLS-1$
    static final String METHOD_CANCELLED = "notifications/cancelled"; //$NON-NLS-1$

    /** {@code params.requestId} of a {@code notifications/cancelled}: the request it cancels. */
    static final String KEY_REQUEST_ID = "requestId"; //$NON-NLS-1$

    /** {@code initialize}: its params and its result. */
    static final String KEY_PROTOCOL_VERSION = "protocolVersion"; //$NON-NLS-1$
    static final String KEY_CAPABILITIES = "capabilities"; //$NON-NLS-1$
    static final String KEY_VERSION = "version"; //$NON-NLS-1$

    /** {@code tools/list}: the descriptors. */
    static final String KEY_TOOLS = "tools"; //$NON-NLS-1$

    /** {@code params.name} of a {@code tools/call}, and the name of whatever else has one. */
    static final String KEY_NAME = "name"; //$NON-NLS-1$

    /** {@code params.arguments} of a {@code tools/call}. */
    static final String KEY_ARGUMENTS = "arguments"; //$NON-NLS-1$

    /** A tool result: its content blocks, its structured payload, its error flag. */
    static final String KEY_CONTENT = "content"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_TEXT = "text"; //$NON-NLS-1$
    /** The {@code type} of a plain text content item. */
    static final String TYPE_TEXT = "text"; //$NON-NLS-1$
    static final String KEY_STRUCTURED_CONTENT = "structuredContent"; //$NON-NLS-1$
    static final String KEY_IS_ERROR = "isError"; //$NON-NLS-1$

    /** The plugin's JSON tool envelope: {@code {"success": ..., ...}}, and the project list it carries. */
    static final String KEY_SUCCESS = "success"; //$NON-NLS-1$
    static final String KEY_PROJECTS = "projects"; //$NON-NLS-1$

    private McpWire()
    {
        // Constants only
    }
}
