/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import org.eclipse.core.resources.IFile;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BreakpointUtils;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Removes a previously set line breakpoint, either by its marker id or by
 * (project + module + line) coordinates.
 */
public class RemoveBreakpointTool implements IMcpTool
{
    public static final String NAME = "remove_breakpoint"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Stop pausing execution at a BSL source breakpoint. Address it EITHER by breakpointId OR " //$NON-NLS-1$
            + "by modulePath together with lineNumber - every field is optional on its own, and a call " //$NON-NLS-1$
            + "carrying neither pair is rejected. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('remove_breakpoint')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .integerProperty("breakpointId", "Marker id returned by set_breakpoint") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("projectName", "EDT project name (when looking up by coordinates)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MODULE_PATH, "Module path from src/ (when looking up by coordinates)") //$NON-NLS-1$
            .stringProperty("module", "Deprecated alias of modulePath; pass modulePath instead") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("lineNumber", "1-based line number (when looking up by coordinates)") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("removed", "True if a matching breakpoint was found and removed") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        long breakpointId = JsonNumbers.extractLongArgument(params, "breakpointId", -1L); //$NON-NLS-1$
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        // modulePath is the canonical parameter; "module" is a legacy alias.
        String modulePath = JsonUtils.extractStringArgument(params, McpKeys.MODULE_PATH);
        String module = (modulePath != null && !modulePath.isEmpty())
            ? modulePath
            : JsonUtils.extractStringArgument(params, "module"); //$NON-NLS-1$
        int lineNumber = JsonUtils.extractIntArgument(params, "lineNumber", -1); //$NON-NLS-1$

        try
        {
            boolean removed;
            if (breakpointId > 0)
            {
                removed = BreakpointUtils.removeBreakpointById(breakpointId);
            }
            else
            {
                if (module == null || module.isEmpty() || lineNumber < 1)
                {
                    return ToolResult.error("Provide either breakpointId or modulePath+lineNumber").toJson(); //$NON-NLS-1$
                }
                String problem = BslModuleFiles.modulePathProblem(module, McpKeys.MODULE_PATH);
                if (problem != null)
                {
                    return ToolResult.error(problem).toJson();
                }
                if (projectName == null || projectName.isEmpty())
                {
                    return ToolResult.error("projectName is required with modulePath+lineNumber: " //$NON-NLS-1$
                        + "modulePath is relative to the project's src folder").toJson(); //$NON-NLS-1$
                }
                IFile file = BreakpointUtils.resolveModuleFile(projectName, module);
                if (file == null || !file.exists())
                {
                    return ToolResult.error("Module file not found: " + module + " in project " + projectName //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Use list_modules to select a module.").toJson(); //$NON-NLS-1$
                }
                removed = BreakpointUtils.removeBreakpointAt(file, lineNumber);
            }
            return ToolResult.success().put("removed", removed).toJson(); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Refusals.log("Failed to remove breakpoint", e); //$NON-NLS-1$
            return ToolResult.error("Failed to remove breakpoint: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }
}
