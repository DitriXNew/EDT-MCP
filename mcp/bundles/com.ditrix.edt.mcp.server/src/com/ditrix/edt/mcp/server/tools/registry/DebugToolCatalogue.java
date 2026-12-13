/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugPauseTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.EvaluateExpressionTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProfilingResultsTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageProfilingResultsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetVariablesTool;
import com.ditrix.edt.mcp.server.tools.impl.ListBreakpointsTool;
import com.ditrix.edt.mcp.server.tools.impl.RemoveBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.ResumeTool;
import com.ditrix.edt.mcp.server.tools.impl.SetBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.SetErrorBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.SetVariableTool;
import com.ditrix.edt.mcp.server.tools.impl.StartProfilingTool;
import com.ditrix.edt.mcp.server.tools.impl.StepTool;
import com.ditrix.edt.mcp.server.tools.impl.StopProfilingTool;
import com.ditrix.edt.mcp.server.tools.impl.WaitForBreakTool;

/** Debug tools in their public listing order. */
final class DebugToolCatalogue
{
    private DebugToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        // Debug inspection tools (breakpoints + suspended state)
        catalogue.add(new SetBreakpointTool());
        catalogue.add(new SetErrorBreakpointTool());
        catalogue.add(new RemoveBreakpointTool());
        catalogue.add(new ListBreakpointsTool());
        catalogue.add(new WaitForBreakTool());
        catalogue.add(new GetVariablesTool());
        catalogue.add(new SetVariableTool());
        catalogue.add(new StepTool());
        catalogue.add(new ResumeTool());
        catalogue.add(new DebugPauseTool());
        catalogue.add(new EvaluateExpressionTool());
        catalogue.add(new DebugStatusTool());
        catalogue.add(new StartProfilingTool());
        catalogue.add(new StopProfilingTool());
        catalogue.add(new GetProfilingResultsTool());
        catalogue.add(new ManageProfilingResultsTool());
    }
}
