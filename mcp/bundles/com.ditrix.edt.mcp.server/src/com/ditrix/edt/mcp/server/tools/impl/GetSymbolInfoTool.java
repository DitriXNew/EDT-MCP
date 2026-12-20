/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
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
import com.ditrix.edt.mcp.server.tools.RetiredPathArguments;
import com.ditrix.edt.mcp.server.tools.symbol.SymbolInfoService;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Tool to get type/hover information about a symbol at a specific position in a BSL file.
 * Returns the same information that EDT shows on mouse hover, including inferred types.
 * Falls back to structural EObject analysis if hover is not available.
 * <p>
 * This class is a thin adapter over the IMcpTool contract: it owns the schema,
 * reads/validates the parameters and then delegates the domain logic (editor/hover
 * resolution and the EMF fallback) to {@link SymbolInfoService}.
 */
public class GetSymbolInfoTool implements IMcpTool
{
    public static final String NAME = "get_symbol_info"; //$NON-NLS-1$

    /** Input param: 1-based column number of the symbol position. */
    private static final String KEY_COLUMN = "column"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect the type and documentation of a BSL symbol at its source location. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('get_symbol_info')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name", true), true) //$NON-NLS-1$
            .integerProperty("line", "Line number (1-based)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_COLUMN, "Column number (1-based)", true) //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String lineStr = JsonUtils.extractStringArgument(params, "line"); //$NON-NLS-1$
        String columnStr = JsonUtils.extractStringArgument(params, KEY_COLUMN);
        return "symbol-info-" + (lineStr != null ? lineStr : "0") + //$NON-NLS-1$ //$NON-NLS-2$
               "-" + (columnStr != null ? columnStr : "0") + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String retired = RetiredPathArguments.refusal(NAME, getInputSchema(), params);
        if (retired != null)
        {
            return ToolResult.error(retired).toJson();
        }
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        return resolveLine(params, projectName);
    }

    private String resolveLine(Map<String, String> params, String projectName)
    {
        String lineStr = JsonUtils.extractStringArgument(params, "line"); //$NON-NLS-1$
        String columnStr = JsonUtils.extractStringArgument(params, KEY_COLUMN);

        int line;
        int column;
        try
        {
            // Preserve the below-one error without truncating fractional coordinates.
            double rawLine = Double.parseDouble(lineStr);
            double rawColumn = Double.parseDouble(columnStr);
            if (rawLine < 1 || rawColumn < 1)
            {
                return ToolResult.error("Line and column must be >= 1").toJson(); //$NON-NLS-1$
            }
            line = JsonNumbers.extractStrictInt(params, "line", 0, 1, Integer.MAX_VALUE); //$NON-NLS-1$
            column = JsonNumbers.extractStrictInt(params, KEY_COLUMN, 0, 1, Integer.MAX_VALUE);
        }
        catch (IllegalArgumentException | NullPointerException e)
        {
            return ToolResult.error("Invalid line or column number").toJson(); //$NON-NLS-1$
        }

        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        SymbolInfoService.Outcome result =
            new SymbolInfoService().getSymbolInfo(projectName, target.module().file(), line, column);
        return result.error() == null ? result.text() : ToolResult.error(result.error()).toJson();
    }
}
