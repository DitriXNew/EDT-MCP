/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * The JSON-RPC frames the tests send on every transport, and the answers they expect. An id is passed as it is
 * written on the wire: a number as its literal, a string with its quotes ({@link #quoted}). A frame that is
 * malformed on purpose is written out by its test, and so are golden bytes compared with what production writes.
 */
public final class TestFrames
{
    private TestFrames()
    {
        // Utility class
    }

    /**
     * @param id the text of a string id
     * @return the id as a JSON string literal
     */
    public static String quoted(String id)
    {
        return "\"" + id + "\""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A request without params.
     *
     * @param idLiteral the id as written on the wire
     * @param method the method
     * @return the frame
     */
    public static String request(String idLiteral, String method)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"method\":\"" + method + "\"}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * A request.
     *
     * @param idLiteral the id as written on the wire
     * @param method the method
     * @param params the {@code params} object as JSON
     * @return the frame
     */
    public static String request(String idLiteral, String method, String params)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"method\":\"" + method + "\",\"params\":" //$NON-NLS-1$ //$NON-NLS-2$
            + params + "}"; //$NON-NLS-1$
    }

    /**
     * A notification without params.
     *
     * @param method the method
     * @return the frame
     */
    public static String notification(String method)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\"}"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A notification.
     *
     * @param method the method
     * @param params the {@code params} object as JSON
     * @return the frame
     */
    public static String notification(String method, String params)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\",\"params\":" + params + "}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * An {@code initialize} request of a client that declares no capability, for the protocol version the server
     * speaks.
     *
     * @param idLiteral the id as written on the wire
     * @return the frame
     */
    public static String initialize(String idLiteral)
    {
        return initialize(idLiteral, "{}"); //$NON-NLS-1$
    }

    /**
     * An {@code initialize} request of a client that opts out of {@code structuredContent}.
     *
     * @param idLiteral the id as written on the wire
     * @return the frame
     */
    public static String initializeWithoutStructuredContent(String idLiteral)
    {
        return initialize(idLiteral, "{\"experimental\":{\"structuredContent\":false}}"); //$NON-NLS-1$
    }

    private static String initialize(String idLiteral, String capabilities)
    {
        return request(idLiteral, McpConstants.METHOD_INITIALIZE, "{\"protocolVersion\":\"" //$NON-NLS-1$
            + McpConstants.PROTOCOL_VERSION + "\",\"capabilities\":" + capabilities //$NON-NLS-1$
            + ",\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}"); //$NON-NLS-1$
    }

    /** @return the {@code notifications/initialized} notification */
    public static String initialized()
    {
        return notification(McpConstants.METHOD_INITIALIZED);
    }

    /**
     * @param idLiteral the id as written on the wire
     * @return a {@code ping} request
     */
    public static String ping(String idLiteral)
    {
        return request(idLiteral, McpConstants.METHOD_PING);
    }

    /**
     * @param idLiteral the id as written on the wire
     * @return a {@code tools/list} request
     */
    public static String toolsList(String idLiteral)
    {
        return request(idLiteral, McpConstants.METHOD_TOOLS_LIST);
    }

    /**
     * A {@code tools/call} request without arguments.
     *
     * @param idLiteral the id as written on the wire
     * @param tool the tool name
     * @return the frame
     */
    public static String call(String idLiteral, String tool)
    {
        return call(idLiteral, tool, "{}"); //$NON-NLS-1$
    }

    /**
     * A {@code tools/call} request.
     *
     * @param idLiteral the id as written on the wire
     * @param tool the tool name
     * @param arguments the {@code arguments} object as JSON
     * @return the frame
     */
    public static String call(String idLiteral, String tool, String arguments)
    {
        return request(idLiteral, McpConstants.METHOD_TOOLS_CALL, "{\"name\":\"" + tool + "\",\"arguments\":" //$NON-NLS-1$ //$NON-NLS-2$
            + arguments + "}"); //$NON-NLS-1$
    }

    /**
     * A {@code notifications/cancelled} notification.
     *
     * @param idLiteral the {@code requestId} as written on the wire
     * @return the frame
     */
    public static String cancellation(String idLiteral)
    {
        return notification(McpConstants.METHOD_CANCELLED, "{\"requestId\":" + idLiteral + "}"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code notifications/cancelled} notification that says why.
     *
     * @param idLiteral the {@code requestId} as written on the wire
     * @param reason the {@code reason}, a plain text without quotes
     * @return the frame
     */
    public static String cancellation(String idLiteral, String reason)
    {
        return notification(McpConstants.METHOD_CANCELLED, "{\"requestId\":" + idLiteral + ",\"reason\":\"" + reason //$NON-NLS-1$ //$NON-NLS-2$
            + "\"}"); //$NON-NLS-1$
    }

    /**
     * An error answer.
     *
     * @param idLiteral the id as written on the wire; {@code "null"} for none
     * @param code the error code
     * @param message the error message
     * @return the frame
     */
    public static String error(String idLiteral, int code, String message)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"error\":{\"code\":" + code //$NON-NLS-1$ //$NON-NLS-2$
            + ",\"message\":\"" + message + "\"}}"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The answer to a {@code notifications/*} method sent with an id: no such method.
     *
     * @param idLiteral the id as written on the wire
     * @return the frame
     */
    public static String methodNotFound(String idLiteral)
    {
        return error(idLiteral, McpConstants.ERROR_METHOD_NOT_FOUND, McpConstants.REFUSAL_METHOD_NOT_FOUND);
    }

    /**
     * A result answer.
     *
     * @param idLiteral the id as written on the wire
     * @param result the {@code result} as JSON
     * @return the frame
     */
    public static String result(String idLiteral, String result)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"result\":" + result + "}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
