/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.McpSession;

/** The {@link McpSession} of the client that the current thread serves. */
public final class CurrentSession
{
    private static final ThreadLocalScope.Slot<McpSession> CURRENT = new ThreadLocalScope.Slot<>();

    private CurrentSession()
    {
    }

    /** @return the bound session, {@link McpSession#SHARED} when no transport bound one */
    public static McpSession get()
    {
        McpSession bound = CURRENT.get();
        return bound != null ? bound : McpSession.SHARED;
    }

    /** @return closed on the same thread, puts back what was bound before */
    public static ThreadLocalScope<McpSession> bind(McpSession session)
    {
        return ThreadLocalScope.open(CURRENT, session);
    }
}
