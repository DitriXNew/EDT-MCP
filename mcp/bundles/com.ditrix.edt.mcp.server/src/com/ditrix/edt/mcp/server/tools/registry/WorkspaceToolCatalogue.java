/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.BuildExternalObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.EnableToolsetTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToFileTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.GetConfigurationPropertiesTool;
import com.ditrix.edt.mcp.server.tools.impl.GetEdtVersionTool;
import com.ditrix.edt.mcp.server.tools.impl.GetBmActivityTool;
import com.ditrix.edt.mcp.server.tools.impl.GetServerStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.GetToolGuideTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportExistingProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportProjectFromFileTool;
import com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListToolsetsTool;
import com.ditrix.edt.mcp.server.tools.impl.ResyncToDiskTool;
import com.ditrix.edt.mcp.server.tools.impl.RevalidateObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool;

/** Workspace tools in their public listing order. */
final class WorkspaceToolCatalogue
{
    private WorkspaceToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        // Built-in tools
        catalogue.add(new GetEdtVersionTool());
        catalogue.add(new GetServerStatusTool());
        catalogue.add(new GetBmActivityTool());
        catalogue.add(new GetToolGuideTool());
        // Progressive tool disclosure meta-tools (core toolset)
        catalogue.add(new ListToolsetsTool());
        catalogue.add(new EnableToolsetTool());
        catalogue.add(new ListProjectsTool());
        catalogue.add(new GetConfigurationPropertiesTool());
        catalogue.add(new CleanProjectTool());
        catalogue.add(new RevalidateObjectsTool());
        catalogue.add(new ResyncToDiskTool());
        catalogue.add(new ExportConfigurationToXmlTool());
        catalogue.add(new ImportConfigurationFromXmlTool());
        catalogue.add(new ImportProjectFromFileTool());
        catalogue.add(new ImportExistingProjectTool());
        catalogue.add(new BuildExternalObjectsTool());
        catalogue.add(new ExportConfigurationToFileTool());
        catalogue.add(new DeleteProjectTool());
        catalogue.add(new CreateProjectTool());
        catalogue.add(new SetExtensionBaseProjectTool());
    }
}
