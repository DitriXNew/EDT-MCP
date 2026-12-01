/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

/**
 * The JSON-RPC frames the tests send on every transport. An id is passed as it is written on the wire: a number
 * as its literal, a string with its quotes ({@link #quoted}).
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
        return "{\"jsonrpc\":\"2.0\",\"id\":" + idLiteral + ",\"method\":\"tools/call\",\"params\":{\"name\":\"" //$NON-NLS-1$
            + tool + "\",\"arguments\":" + arguments + "}}"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code notifications/cancelled} notification.
     *
     * @param idLiteral the {@code requestId} as written on the wire
     * @return the frame
     */
    public static String cancellation(String idLiteral)
    {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":" + idLiteral //$NON-NLS-1$
            + "}}"; //$NON-NLS-1$
    }
}
