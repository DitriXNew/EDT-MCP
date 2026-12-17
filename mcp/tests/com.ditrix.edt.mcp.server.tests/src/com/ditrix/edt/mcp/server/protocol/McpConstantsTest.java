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
        assertEquals(-32002, McpConstants.ERROR_NOT_ATTACHED);
        assertEquals(-32000, McpConstants.ERROR_TOO_MANY_REQUESTS);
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

    /**
     * The refusals in the words a client reads: every transport writes these constants and the proxy mirrors them
     * (its MirroredSourcesTest), and the tests read them through the constants, so only these literals pin the words.
     */
    @Test
    public void theRefusalsAreTheseWords()
    {
        assertEquals("Invalid JSON", McpConstants.REFUSAL_INVALID_JSON);
        assertEquals("Invalid JSON-RPC request", McpConstants.REFUSAL_INVALID_REQUEST);
        assertEquals("Method not found", McpConstants.REFUSAL_METHOD_NOT_FOUND);
        assertEquals("Already initialized", McpConstants.REFUSAL_ALREADY_INITIALIZED);
        assertEquals("Initialize this MCP connection first", McpConstants.REFUSAL_NOT_INITIALIZED);
        assertEquals("Session limit reached (%d); close idle sessions with DELETE /mcp and retry.",
            McpConstants.REFUSAL_SESSION_LIMIT);
        assertEquals("Invalid params.name: provide a non-blank tool name from tools/list.", McpConstants.REFUSAL_NO_TOOL_NAME);
        assertEquals("Tool not found: %s", McpConstants.REFUSAL_TOOL_NOT_FOUND);
        assertEquals("Duplicate outstanding request id", McpConstants.REFUSAL_DUPLICATE_ID);
        assertEquals("Too many outstanding EDT requests.", McpConstants.REFUSAL_TOO_MANY_OUTSTANDING);
        assertEquals("EDT is not attached. Call a tool to start or attach EDT.", McpConstants.REFUSAL_NOT_ATTACHED);
    }

    /**
     * The cores of what a call is told about its operation and when to repeat it. The variants are built from them,
     * and the tests read them through the constants: only these literals pin what the agent reads.
     */
    @Test
    public void theCoresOfWhatACallIsToldAreTheseWords()
    {
        assertEquals("Nothing ran.", McpConstants.NOTHING_RAN);
        assertEquals("Nothing ran. Retrying is safe, even for a tool that writes.", McpConstants.NOTHING_RAN_RETRY_IS_SAFE);
        assertEquals("Nothing was written. Retrying is safe, even for a tool that writes.",
            McpConstants.NOTHING_WRITTEN_RETRY_IS_SAFE);
        assertEquals("the retry clause has one wording",
            McpConstants.NOTHING_RAN_RETRY_IS_SAFE.substring(McpConstants.NOTHING_RAN.length()),
            McpConstants.NOTHING_WRITTEN_RETRY_IS_SAFE.substring(McpConstants.NOTHING_WRITTEN.length()));
        assertEquals("Its outcome is unknown.", McpConstants.OUTCOME_UNKNOWN_NO_TOOL);
        assertEquals("Its outcome is unknown: it may still be running, may have finished or may have failed, and a write "
            + "may already have committed. Before repeating a tool that writes, verify the state of the project it works on.",
            McpConstants.OUTCOME_UNKNOWN);
        assertEquals("get_mcp_history shows this call and how it ended if history recorded it.", McpConstants.SEE_HISTORY);
        assertEquals("Retry the same call", McpConstants.RETRY_SAME_CALL);
        assertEquals("Retry the same call in about %d seconds.", McpConstants.RETRY_SAME_CALL_IN);
        assertEquals("Retry the same call in a little while.", McpConstants.RETRY_SAME_CALL_LATER);
        assertEquals("Ask the user to %s. Retry the same call once that is done.", McpConstants.ASK_USER_THEN_RETRY);
        assertEquals("EDT is connecting.", McpConstants.EDT_CONNECTING);
        assertEquals("Headless EDT is shutting down.", McpConstants.HOST_SHUTTING_DOWN);
        assertEquals("EDT's MCP server is stopping.", McpConstants.SERVER_STOPPING);
        assertEquals("EDT's MCP server stopped", McpConstants.SERVER_STOPPED);
        assertEquals(", so this response ends the wait.", McpConstants.ENDS_THE_WAIT);
        assertEquals("EDT's MCP server stopped while the EDT operation '%s' was running, so this response ends the wait.",
            McpConstants.SERVER_STOPPED_WHILE_RUNNING);
        assertEquals("EDT tool execution failed. " + McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY, McpConstants.EXECUTION_FAILED);
        assertEquals("EDT did not start %s: %s.", McpConstants.EDT_DID_NOT_START);
        assertEquals("The EDT operation '%s' did not finish within %d s", McpConstants.OPERATION_DID_NOT_FINISH);
        assertEquals("EDT disconnected", McpConstants.EDT_DISCONNECTED);
        assertEquals("EDT disconnected. Retry the same call to reconnect. Nothing ran. Retrying is safe, even for a tool "
            + "that writes.",
            McpConstants.DISCONNECTED);
        assertEquals("EDT disconnected during the request, and the bridge has not replayed it.",
            McpConstants.DISCONNECTED_NOT_REPLAYED);
        assertEquals("Method not allowed", McpConstants.REFUSAL_METHOD_NOT_ALLOWED);
    }

    /**
     * A request that was sent and got no answer is told its outcome by the kind of request it is: a tool call what its
     * tool may have done and where to look, a request of another method - which runs no tool - only that it is unknown.
     */
    @Test
    public void theOutcomeOfARequestThatWasSentIsWordedByItsKind()
    {
        assertEquals(McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY, AgentTexts.outcomeUnknown(true));
        assertEquals(McpConstants.OUTCOME_UNKNOWN_NO_TOOL, AgentTexts.outcomeUnknown(false));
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
        assertEquals("name", McpKeys.NAME);
        assertEquals("arguments", McpKeys.ARGUMENTS);
        assertEquals("protocolVersion", McpKeys.PROTOCOL_VERSION);
        assertEquals("capabilities", McpKeys.CAPABILITIES);
        assertEquals("tools", McpKeys.TOOLS);
    }

    @Test
    public void testHeaders()
    {
        assertEquals("MCP-Protocol-Version", McpConstants.HEADER_PROTOCOL_VERSION);
        assertEquals("MCP-Session-Id", McpConstants.HEADER_SESSION_ID);
    }
}
