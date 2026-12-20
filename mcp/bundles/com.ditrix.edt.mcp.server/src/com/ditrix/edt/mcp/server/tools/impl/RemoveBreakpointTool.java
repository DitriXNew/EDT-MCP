/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BreakpointUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Removes a previously set line breakpoint, either by its marker id or by its coordinates: the project, the
 * module ({@code fqn} + {@code moduleType}) and the line.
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
            + "by fqn (with moduleType) together with lineNumber - every field is optional on its own, and a call " //$NON-NLS-1$
            + "carrying neither pair is rejected. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('remove_breakpoint')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .integerProperty("breakpointId", "Marker id returned by set_breakpoint") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name (when looking up by coordinates)"), false) //$NON-NLS-1$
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
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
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
                if (fqn == null || fqn.isBlank() || lineNumber < 1)
                {
                    return ToolResult.error("Provide either breakpointId or fqn (with moduleType) and lineNumber. " //$NON-NLS-1$
                        + "list_breakpoints lists the breakpoints with both.").toJson(); //$NON-NLS-1$
                }
                if (projectName == null || projectName.isEmpty())
                {
                    return ToolResult.error("projectName is required with fqn and lineNumber: the module is " //$NON-NLS-1$
                        + "resolved in that project.").toJson(); //$NON-NLS-1$
                }
                // A module never written holds no breakpoint, so it answers removed=false, not an error.
                ModuleAddressArguments.Outcome outcome = ModuleAddressArguments.read(params,
                    ProjectContext.of(projectName), ModuleAddressArguments.Need.FILE_MAY_BE_MISSING);
                if (!outcome.ok())
                {
                    return outcome.errorJson();
                }
                ModuleAddressArguments.Module module = outcome.module();
                removed = module.fileExists() && BreakpointUtils.removeBreakpointAt(module.file(), lineNumber);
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
