/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.registry;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.preferences.ToolSettingsService;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.host.Log;

/**
 * Registers all built-in MCP tools into an {@link McpToolRegistry}.
 * <p>
 * The catalogue can also be populated without starting the HTTP listener,
 * for example when using the in-process bridge or building the stdio bootstrap.
 */
public final class BuiltInToolRegistrar
{
    private BuiltInToolRegistrar()
    {
        // Utility class
    }

    /**
     * Publishes every built-in tool as the registry's catalogue.
     * <p>
     * The catalogue is built first and handed over in ONE step. This runs on every server
     * start, including a restart while clients - and the in-process bridge - are already
     * calling tools: filling the live registry one tool at a time would let them see a
     * half-populated catalogue and be told that a tool which exists is unknown.
     *
     * @param registry the registry to publish into (its previous contents are replaced)
     */
    public static void registerAll(McpToolRegistry registry)
    {
        List<IMcpTool> catalogue = new ArrayList<>();

        WorkspaceToolCatalogue.appendTo(catalogue);
        DiagnosticsToolCatalogue.appendTo(catalogue);
        InspectionToolCatalogue.appendTo(catalogue);
        ApplicationToolCatalogue.appendTo(catalogue);
        DebugToolCatalogue.appendTo(catalogue);
        CodeToolCatalogue.appendTo(catalogue);
        MetadataToolCatalogue.appendTo(catalogue);

        registry.setPolicy(ToolSettingsService.getInstance());
        registry.replaceAll(catalogue, WorkmateToolCatalogue.live());
        Log.info("Registered " + catalogue.size() + " built-in MCP tools"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
