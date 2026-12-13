/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.AskWorkmateTool;
import com.ditrix.edt.mcp.server.tools.impl.CancelJobTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.SetInfobaseCredentialsTool;
import com.ditrix.edt.mcp.server.tools.launch.CreateLaunchConfigTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteLaunchConfigTool;
import com.ditrix.edt.mcp.server.tools.impl.GetApplicationsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetJobStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.InfobaseSessionsTool;
import com.ditrix.edt.mcp.server.tools.impl.InfobaseExtensionsTool;
import com.ditrix.edt.mcp.server.tools.impl.StandaloneServerTool;
import com.ditrix.edt.mcp.server.tools.launch.LaunchTool;
import com.ditrix.edt.mcp.server.tools.impl.EdtDialogTool;
import com.ditrix.edt.mcp.server.tools.impl.ListConfigurationsTool;
import com.ditrix.edt.mcp.server.tools.launch.RunYaxunitTestsTool;
import com.ditrix.edt.mcp.server.tools.impl.TerminateLaunchTool;
import com.ditrix.edt.mcp.server.tools.launch.UpdateDatabaseTool;

/** Application tools in their public listing order. */
final class ApplicationToolCatalogue
{
    private ApplicationToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        // Application tools
        catalogue.add(new GetApplicationsTool());
        catalogue.add(new CreateInfobaseTool());
        catalogue.add(new SetInfobaseCredentialsTool());
        catalogue.add(new DeleteInfobaseTool());
        catalogue.add(new InfobaseSessionsTool());
        catalogue.add(new InfobaseExtensionsTool());
        catalogue.add(new StandaloneServerTool());
        catalogue.add(new UpdateDatabaseTool());
        catalogue.add(new LaunchTool());
        catalogue.add(new EdtDialogTool());
        catalogue.add(new ListConfigurationsTool());
        catalogue.add(new CreateLaunchConfigTool());
        catalogue.add(new DeleteLaunchConfigTool());
        catalogue.add(new RunYaxunitTestsTool());
        catalogue.add(new AskWorkmateTool());
        catalogue.add(new GetJobStatusTool());
        catalogue.add(new CancelJobTool());
        catalogue.add(new TerminateLaunchTool());
    }
}
