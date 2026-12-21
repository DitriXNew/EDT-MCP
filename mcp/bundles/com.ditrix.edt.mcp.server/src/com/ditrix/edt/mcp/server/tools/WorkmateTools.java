/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.List;
import java.util.Map;

/** One snapshot of the optional Workmate group. */
public record WorkmateTools(Map<String, IMcpTool> tools, String status)
{
    /** Workmate owns the schema, argument validation and response text for these tools. */
    public interface Forwarded extends IMcpTool {}

    public WorkmateTools
    {
        tools = Map.copyOf(tools);
    }

    public static WorkmateTools empty(String reason)
    {
        return new WorkmateTools(Map.of(), reason);
    }

    public List<String> names()
    {
        return tools.keySet().stream().sorted().toList();
    }
}
