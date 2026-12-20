/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.RetiredPathArguments;
import com.ditrix.edt.mcp.server.utils.EditorNavigation;
import com.ditrix.edt.mcp.server.utils.EditorNavigation.Request;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;

/** Explicit, opt-in navigation in the existing EDT workbench. */
public class OpenEditorTool implements IMcpTool
{
    public static final String NAME = "open_editor";
    private static final String LINE = "line";
    private static final String METHOD_NAME = "methodName";
    private final BooleanSupplier enabled;
    private final Navigator navigator;

    @FunctionalInterface
    interface Navigator
    {
        EditorNavigation.Opened open(Request request) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    public OpenEditorTool()
    {
        this(EditorNavigation::isEnabled, EditorNavigation::open);
    }

    OpenEditorTool(BooleanSupplier enabled, Navigator navigator)
    {
        this.enabled = enabled;
        this.navigator = navigator;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Open an EDT editor for metadata, a managed form, or BSL source: the object's own editor by fqn, "
            + "or its BSL module when moduleType, line or methodName is given. Requires Allow UI navigation in MCP Server preferences (off by default). "
            + "Parameters and examples: get_tool_guide('open_editor').";
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name", true), true)
            .integerProperty(LINE, "1-based BSL line to open the module at; mutually exclusive with methodName.")
            .stringProperty(METHOD_NAME, "BSL procedure/function to open the module at; "
                + "mutually exclusive with line.")
            .build();
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        return new ToolAnnotations(null, true, false, true, false);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String retired = RetiredPathArguments.refusal(NAME, getInputSchema(), params);
        if (retired != null)
        {
            return ToolResult.error(retired).toJson();
        }
        String error = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME);
        if (error != null)
        {
            return error;
        }
        try
        {
            String project = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
            String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
            String moduleType = JsonUtils.extractStringArgument(params, McpKeys.MODULE_TYPE);
            String method = JsonUtils.extractStringArgument(params, METHOD_NAME);
            String lineValue = JsonUtils.extractStringArgument(params, LINE);
            Integer line = lineValue == null ? null : JsonUtils.extractIntArgument(params, LINE, 0);
            if (line != null && line < 1)
            {
                return ToolResult.error("Invalid line '" + lineValue
                    + "'. Pass a positive 1-based integer.").toJson();
            }
            Request request = new Request(project, fqn, moduleType, line, method);
            if (!enabled.getAsBoolean())
            {
                return ToolResult.error("UI navigation is disabled. Enable 'Allow UI navigation' "
                    + "in Window > Preferences > MCP Server > General to use open_editor.").toJson();
            }
            EditorNavigation.Opened opened = navigator.open(request);
            FrontMatter answer = FrontMatter.create().put("status", "opened").put(McpKeys.PROJECT_NAME, project)
                .put(McpKeys.FQN, opened.fqn());
            if (opened.moduleType() != null)
            {
                answer.put(McpKeys.MODULE_TYPE, opened.moduleType());
            }
            return answer.build() + "\nOpened the requested editor in EDT.\n";
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error("open_editor was interrupted. Check EDT before retrying.").toJson();
        }
        catch (Exception e)
        {
            return ToolResult.error("Could not open editor: " + e.getMessage()
                + " Use get_tool_guide('open_editor') to check the target and prerequisites.").toJson();
        }
    }
}
