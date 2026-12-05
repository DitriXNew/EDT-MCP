/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;

/** Shared synchronous delete/rename wait budget, including their separate index preflight. */
public final class MetadataCascadeBudget
{
    /** Maximum preflight wait before the bounded cascade starts. */
    public static final long PREFLIGHT_TIMEOUT_MS = 60_000L;

    /** Leave the transport's queue/setup/response allowance outside both waits. */
    public static final int MAX_TIMEOUT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)(PREFLIGHT_TIMEOUT_MS / 1000L);

    /** Delete may drain its initial export and retry a stale headless registration once. */
    public static final long DELETE_EXPORT_TIMEOUT_MS = 2 * WriteExportBarrier.DEADLINE_MS;

    /** Keep both post-delete export waits inside the same response budget as preflight and cascade. */
    public static final int MAX_DELETE_TIMEOUT_SECONDS = MAX_TIMEOUT_SECONDS
        - (int)(DELETE_EXPORT_TIMEOUT_MS / 1000L);

    /** Preserve the old 420s default only when it fits the complete delete wait budget. */
    public static final int DEFAULT_DELETE_TIMEOUT_SECONDS = Math.min(420, MAX_DELETE_TIMEOUT_SECONDS);

    private MetadataCascadeBudget()
    {
    }
}
