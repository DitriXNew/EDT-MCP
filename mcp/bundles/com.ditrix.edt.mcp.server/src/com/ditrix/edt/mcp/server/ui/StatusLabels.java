/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.ui;

import org.eclipse.osgi.util.NLS;

import com.ditrix.edt.mcp.server.preferences.UpdateChecker;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.transport.TransportStatus;

/** Status text, counter and tooltip for the currently running tool and transports. */
final class StatusLabels
{
    /** Maximum length for tool name display before truncation */
    private static final int TOOL_NAME_MAX_LENGTH = 25;

    String statusText = "MCP"; //$NON-NLS-1$
    String counterText = "[0]"; //$NON-NLS-1$

    /**
     * Updates the status label: shows the (possibly truncated) tool name when
     * executing, otherwise "MCP" with an optional new-release hint.
     */
    void updateStatusLabel(boolean isExecuting, String currentTool)
    {
        if (isExecuting)
        {
            // Add MCP: prefix and truncate tool name if too long
            statusText = currentTool.length() > TOOL_NAME_MAX_LENGTH
                ? "MCP: " + currentTool.substring(0, TOOL_NAME_MAX_LENGTH - 3) + "..." //$NON-NLS-1$ //$NON-NLS-2$
                : "MCP: " + currentTool; //$NON-NLS-1$
        }
        else
        {
            boolean updateAvail = UpdateChecker.getInstance().isUpdateAvailable();
            statusText = updateAvail ? "MCP New release" : "MCP"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Updates the counter label: elapsed time during execution, otherwise the
     * request count in brackets.
     */
    void updateCounterLabel(boolean isExecuting, long executionSeconds, long requestCount)
    {
        if (isExecuting)
        {
            long minutes = executionSeconds / 60;
            long seconds = executionSeconds % 60;
            counterText = String.format("%02d:%02d", minutes, seconds); //$NON-NLS-1$
        }
        else
        {
            counterText = "[" + requestCount + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Builds the status tooltip text for the current server state, appending an
     * update notification when one is available. Pure: builds and returns text only.
     */
    String buildTooltip(boolean isExecuting, TransportStatus transports, String currentTool,
        int port, long requestCount)
    {
        String transportText = (transports.http()
            ? NLS.bind(Messages.McpStatus_HttpRunning, port) : Messages.McpStatus_HttpStopped)
            + "\n" + (transports.ipc() ? Messages.McpStatus_StdioReady : Messages.McpStatus_StdioUnavailable); //$NON-NLS-1$
        String title = isExecuting ? NLS.bind(Messages.McpStatus_Executing, currentTool) : Messages.McpStatus_Title;
        String tooltip = NLS.bind(Messages.McpStatus_Tooltip,
            new Object[] {title, transportText, requestCount, McpConstants.PLUGIN_VERSION, McpConstants.AUTHOR});

        // Append update notification to tooltip if available
        if (UpdateChecker.getInstance().isUpdateAvailable())
        {
            String latestVer = UpdateChecker.getInstance().getLatestVersion();
            tooltip += "\n\u26A0 New version available: " + latestVer //$NON-NLS-1$
                + "\nClick circle \u2192 download option"; //$NON-NLS-1$
        }
        return tooltip;
    }
}
