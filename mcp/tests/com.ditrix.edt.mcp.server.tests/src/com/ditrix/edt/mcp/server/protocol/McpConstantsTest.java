/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.*;

import org.junit.Test;

/**
 * Tests for {@link McpConstants}.
 */
public class McpConstantsTest
{
    @Test
    public void testProtocolVersion()
    {
        assertNotNull(McpConstants.PROTOCOL_VERSION);
        // Must match MCP spec date format YYYY-MM-DD
        assertTrue(McpConstants.PROTOCOL_VERSION.matches("\\d{4}-\\d{2}-\\d{2}"));
    }

    @Test
    public void testJsonRpcVersion()
    {
        assertEquals("2.0", McpConstants.JSONRPC_VERSION);
    }

    @Test
    public void testServerName()
    {
        assertEquals("edt-mcp-server", McpConstants.SERVER_NAME);
    }

    @Test
    public void testErrorCodes()
    {
        assertEquals(-32700, McpConstants.ERROR_PARSE);
        assertEquals(-32600, McpConstants.ERROR_INVALID_REQUEST);
        assertEquals(-32601, McpConstants.ERROR_METHOD_NOT_FOUND);
        assertEquals(-32602, McpConstants.ERROR_INVALID_PARAMS);
        assertEquals(-32603, McpConstants.ERROR_INTERNAL);
        assertEquals(-32000, McpConstants.ERROR_TOO_MANY_REQUESTS);
        assertEquals(-32002, McpConstants.ERROR_NOT_ATTACHED);
    }

    @Test
    public void testMcpMethods()
    {
        assertEquals("initialize", McpConstants.METHOD_INITIALIZE);
        assertEquals("notifications/initialized", McpConstants.METHOD_INITIALIZED);
        assertEquals("tools/list", McpConstants.METHOD_TOOLS_LIST);
        assertEquals("tools/call", McpConstants.METHOD_TOOLS_CALL);
        // The tests build their frames from these constants: only a literal here catches a misspelt one, which every
        // client would then stop reaching.
        assertEquals("notifications/cancelled", McpConstants.METHOD_CANCELLED);
        assertEquals("notifications/tools/list_changed", McpConstants.METHOD_TOOLS_LIST_CHANGED);
        assertEquals("notifications/", McpConstants.NOTIFICATION_PREFIX);
    }

    @Test
    public void theRefusalsAreTheTextsEveryTransportAndTheProxyWrite()
    {
        assertEquals("Invalid JSON", McpConstants.REFUSAL_INVALID_JSON);
        assertEquals("Invalid JSON-RPC request", McpConstants.REFUSAL_INVALID_REQUEST);
        assertEquals("Method not found", McpConstants.REFUSAL_METHOD_NOT_FOUND);
        assertEquals("Already initialized", McpConstants.REFUSAL_ALREADY_INITIALIZED);
        assertEquals("Initialize this MCP connection first", McpConstants.REFUSAL_NOT_INITIALIZED);
    }

    @Test
    public void theMemberNamesAreThoseOfJsonRpc()
    {
        assertEquals("jsonrpc", McpKeys.JSONRPC);
        assertEquals("id", McpKeys.ID);
        assertEquals("method", McpKeys.METHOD);
        assertEquals("params", McpKeys.PARAMS);
        assertEquals("result", McpKeys.RESULT);
        assertEquals("code", McpKeys.CODE);
    }

    @Test
    public void testHeaders()
    {
        assertEquals("MCP-Protocol-Version", McpConstants.HEADER_PROTOCOL_VERSION);
        assertEquals("MCP-Session-Id", McpConstants.HEADER_SESSION_ID);
    }
}
