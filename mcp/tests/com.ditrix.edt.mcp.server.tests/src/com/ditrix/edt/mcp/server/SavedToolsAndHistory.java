/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.Collection;

import org.junit.rules.ExternalResource;

import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;

/**
 * The tool registry and the call history are shared by every test of the JVM: a test may replace the tools and
 * turn recording on, and this rule puts back the tools and the recording setting it found and clears the rows the
 * test left.
 */
public final class SavedToolsAndHistory extends ExternalResource
{
    private final McpToolRegistry tools = McpToolRegistry.getInstance();

    private final McpCallHistory history = McpCallHistory.getInstance();

    private Collection<IMcpTool> savedTools;

    private boolean savedRecording;

    @Override
    protected void before()
    {
        savedTools = tools.getAllTools();
        savedRecording = history.isRecordingEnabled();
    }

    @Override
    protected void after()
    {
        tools.replaceAll(savedTools);
        history.clear();
        history.setRecordingEnabled(savedRecording);
    }
}
