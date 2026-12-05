/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Guards explicit waits against the transport deadline, including a full admission wait. */
public class ToolWaitBudgetTest
{
    @Test
    public void maximumWaitFitsAfterQueueingWithThirtySecondsToFinish()
    {
        assertTrue(McpServer.MAX_TOOL_WAIT_SECONDS > 0);
        long queuedWaitMs = McpServer.TOOL_QUEUE_WAIT_MS + McpServer.MAX_TOOL_WAIT_SECONDS * 1000L;
        assertTrue(queuedWaitMs + 30_000L <= McpServer.DEFERRED_RESPONSE_DEADLINE_MS);
    }
}
