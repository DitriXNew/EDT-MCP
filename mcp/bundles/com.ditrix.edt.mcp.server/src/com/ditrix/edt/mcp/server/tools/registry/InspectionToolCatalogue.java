/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateGitBranchTool;
import com.ditrix.edt.mcp.server.tools.dcs.DcsTool;
import com.ditrix.edt.mcp.server.tools.impl.BusinessProcessRouteMapTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportCommonPictureTool;
import com.ditrix.edt.mcp.server.tools.impl.FindReferencesTool;
import com.ditrix.edt.mcp.server.tools.impl.GetCheckDescriptionTool;
import com.ditrix.edt.mcp.server.tools.impl.GetContentAssistTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMetadataDetailsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMetadataObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetObjectsByTagsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetPlatformDocumentationTool;
import com.ditrix.edt.mcp.server.tools.impl.GetSubsystemContentTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTagsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListCommonPicturesTool;
import com.ditrix.edt.mcp.server.tools.impl.GitTool;
import com.ditrix.edt.mcp.server.tools.impl.ListGitBranchesTool;
import com.ditrix.edt.mcp.server.tools.impl.ListSubsystemsTool;
import com.ditrix.edt.mcp.server.tools.impl.ProjectChecksTool;
import com.ditrix.edt.mcp.server.tools.git.SetBranchInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.SwitchGitBranchTool;

/** Inspection tools in their public listing order. */
final class InspectionToolCatalogue
{
    private InspectionToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        catalogue.add(new ListGitBranchesTool());
        catalogue.add(new SwitchGitBranchTool());
        catalogue.add(new SetBranchInfobaseTool());
        catalogue.add(new CreateGitBranchTool());
        catalogue.add(new GitTool());
        catalogue.add(new GetCheckDescriptionTool());
        catalogue.add(new ProjectChecksTool());
        catalogue.add(new GetContentAssistTool());
        catalogue.add(new GetPlatformDocumentationTool());
        catalogue.add(new GetMetadataObjectsTool());
        catalogue.add(new GetMetadataDetailsTool());
        catalogue.add(new DcsTool());
        catalogue.add(new BusinessProcessRouteMapTool());
        catalogue.add(new ListCommonPicturesTool());
        catalogue.add(new ExportCommonPictureTool());
        catalogue.add(new ListSubsystemsTool());
        catalogue.add(new GetSubsystemContentTool());
        catalogue.add(new FindReferencesTool());

        // Tag tools
        catalogue.add(new GetTagsTool());
        catalogue.add(new GetObjectsByTagsTool());
    }
}
