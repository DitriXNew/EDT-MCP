/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.ApplyQuickFixTool;
import com.ditrix.edt.mcp.server.tools.impl.GetEventLogTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTechLogTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageTechLogTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMarkersTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProjectErrorsTool;

/** Diagnostics tools in their public listing order. */
final class DiagnosticsToolCatalogue
{
    private DiagnosticsToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        catalogue.add(new GetProblemSummaryTool());
        catalogue.add(new ApplyQuickFixTool());
        catalogue.add(new GetProjectErrorsTool());
        catalogue.add(new GetMarkersTool());
        catalogue.add(new GetEventLogTool());
        catalogue.add(new GetTechLogTool());
        catalogue.add(new ManageTechLogTool());
        catalogue.add(new GetMcpHistoryTool());
    }
}
