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
import com.ditrix.edt.mcp.server.tools.symbol.SymbolInfoService;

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
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name", true) //$NON-NLS-1$
            .stringProperty("modulePath", //$NON-NLS-1$
                "BSL module path from src/, e.g. 'CommonModules/MyModule/Module.bsl' (canonical; alias: filePath)") //$NON-NLS-1$
            .stringProperty("filePath", //$NON-NLS-1$
                "Deprecated alias for modulePath") //$NON-NLS-1$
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
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        // Canonical modulePath; accept the deprecated filePath alias for back-compat.
        String filePath = JsonUtils.extractStringArgument(params, "modulePath"); //$NON-NLS-1$
        if (filePath == null || filePath.isEmpty())
        {
            filePath = JsonUtils.extractStringArgument(params, "filePath"); //$NON-NLS-1$
        }
        if (filePath == null || filePath.isEmpty())
        {
            return ToolResult.error("modulePath is required (or the deprecated alias filePath)").toJson(); //$NON-NLS-1$
        }
        return resolveLine(params, projectName, filePath);
    }

    private String resolveLine(Map<String, String> params, String projectName, String filePath)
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

        SymbolInfoService.Outcome result = new SymbolInfoService().getSymbolInfo(projectName, filePath, line, column);
        return result.error() == null ? result.text() : ToolResult.error(result.error()).toJson();
    }
}
