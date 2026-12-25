/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.impl.GetFormLayoutSnapshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GetFormScreenshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMethodCallHierarchyTool;
import com.ditrix.edt.mcp.server.tools.impl.GetModuleStructureTool;
import com.ditrix.edt.mcp.server.tools.impl.GetOutgoingStructuresTool;
import com.ditrix.edt.mcp.server.tools.impl.GetSymbolInfoTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTemplateScreenshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GoToDefinitionTool;
import com.ditrix.edt.mcp.server.tools.impl.ListModulesTool;
import com.ditrix.edt.mcp.server.tools.impl.ReadMethodSourceTool;
import com.ditrix.edt.mcp.server.tools.impl.ReadModuleSourceTool;
import com.ditrix.edt.mcp.server.tools.impl.OpenEditorTool;
import com.ditrix.edt.mcp.server.tools.impl.SearchInCodeTool;
import com.ditrix.edt.mcp.server.tools.impl.SemanticSearchTool;
import com.ditrix.edt.mcp.server.tools.impl.SemanticIndexTool;
import com.ditrix.edt.mcp.server.tools.impl.SearchInDcsTool;
import com.ditrix.edt.mcp.server.tools.impl.ValidateFormModelTool;
import com.ditrix.edt.mcp.server.tools.impl.ValidateQueryTool;
import com.ditrix.edt.mcp.server.tools.impl.MoveMethodsTool;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool;

/** Code tools in their public listing order. */
final class CodeToolCatalogue
{
    private CodeToolCatalogue() { }

    static void appendTo(List<IMcpTool> catalogue)
    {
        // BSL code analysis tools
        catalogue.add(new ReadModuleSourceTool());
        catalogue.add(new OpenEditorTool());
        catalogue.add(new WriteModuleSourceTool());
        catalogue.add(new MoveMethodsTool());
        catalogue.add(new GetModuleStructureTool());
        catalogue.add(new ListModulesTool());
        catalogue.add(new SearchInCodeTool());
        catalogue.add(new SemanticSearchTool());
        catalogue.add(new SemanticIndexTool());
        catalogue.add(new SearchInDcsTool());
        catalogue.add(new ReadMethodSourceTool());
        catalogue.add(new GetMethodCallHierarchyTool());
        catalogue.add(new GetOutgoingStructuresTool());
        catalogue.add(new GoToDefinitionTool());
        catalogue.add(new GetSymbolInfoTool());
        catalogue.add(new GetFormLayoutSnapshotTool());
        catalogue.add(new GetFormScreenshotTool());
        catalogue.add(new GetTemplateScreenshotTool());
        catalogue.add(new ValidateQueryTool());
        catalogue.add(new ValidateFormModelTool());
    }
}
