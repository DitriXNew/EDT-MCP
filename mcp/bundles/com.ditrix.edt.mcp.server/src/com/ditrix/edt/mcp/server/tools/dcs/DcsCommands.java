/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.monotonicMs;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_SET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_MD;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_SET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_XML;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_ACTION;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_BODY;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_EXPECTED_HASH;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_FORMAT;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_FQN;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_LANGUAGE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_OFFSET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_TYPE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.TYPE_SET;

import java.util.Map;

import com.ditrix.edt.mcp.server.tools.dcs.DcsDispatch.Call;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;

/** Validates DCS arguments and dispatches reads, staged uploads and mutations. */
final class DcsCommands
{
    private DcsCommands() { }

    static String executeCall(DcsTool tool, Map<String, String> params)
    {
        long startedAtMs = monotonicMs();
        // Keep all ten reads explicit: SchemaExecuteParamParityTest checks both directions.
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String rawFqn = JsonUtils.extractStringArgument(params, KEY_FQN);
        String action = JsonUtils.extractStringArgument(params, KEY_ACTION);
        String type = JsonUtils.extractStringArgument(params, KEY_TYPE);
        String body = JsonUtils.extractStringArgument(params, KEY_BODY);
        String expectedHash = JsonUtils.extractStringArgument(params, KEY_EXPECTED_HASH);
        String language = JsonUtils.extractStringArgument(params, KEY_LANGUAGE);
        String rawFormat = JsonUtils.extractStringArgument(params, KEY_FORMAT);
        String format = rawFormat == null ? FORMAT_MD : rawFormat;
        boolean hasLimit = params.containsKey(McpKeys.LIMIT);
        int defaultLimit = FORMAT_XML.equals(format) ? DcsXmlCodec.DEFAULT_CHUNK_CHARS : 0;

        String commandError = validateCommand(params, action, type, format);
        if (commandError != null) return commandError;
        int rawLimit;
        int offset;
        try
        {
            rawLimit = JsonNumbers.extractStrictInt(params, McpKeys.LIMIT, defaultLimit,
                Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        catch (IllegalArgumentException e)
        {
            return invalidInteger(McpKeys.LIMIT, JsonUtils.extractStringArgument(params, McpKeys.LIMIT));
        }
        try
        {
            offset = JsonNumbers.extractStrictInt(params, KEY_OFFSET, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        catch (IllegalArgumentException e)
        {
            return invalidInteger(KEY_OFFSET, JsonUtils.extractStringArgument(params, KEY_OFFSET));
        }
        String pageError = validatePageAndLanguage(offset, language);
        if (pageError != null) return pageError;

        return new Call(projectName, rawFqn, action, type, body, expectedHash, language, format)
            .executeAddressedCall(tool, params, hasLimit, rawLimit, offset, startedAtMs);
    }

    private static String validateCommand(Map<String, String> params, String action, String type,
        String format)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, KEY_FQN,
            KEY_ACTION, KEY_TYPE);
        if (required != null)
        {
            return required;
        }
        if (!ACTION_SET.contains(action))
        {
            return ToolResult.error("Unknown action '" + action + "'. Use one of: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", ACTION_SET) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!TYPE_SET.contains(type))
        {
            return ToolResult.error("Unknown type '" + type + "'. Use one of: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", TYPE_SET) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!FORMAT_SET.contains(format))
        {
            return ToolResult.error("Unknown format '" + format + "'. Use 'md' (default) or 'xml'.") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        return null;
    }

    private static String validatePageAndLanguage(int offset, String language)
    {
        if (offset < 0)
        {
            return ToolResult.error("offset '" + offset //$NON-NLS-1$
                + "' is negative. Pass offset=0 or a later zero-based collection offset.").toJson(); //$NON-NLS-1$
        }
        if (language != null && !language.equals(language.trim()))
        {
            return ToolResult.error("language '" + language //$NON-NLS-1$
                + "' contains leading or trailing whitespace. Pass the exact declared language code.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private static String invalidInteger(String name, String raw)
    {
        return ToolResult.error(name + " '" + raw + "' is not an integer. " //$NON-NLS-1$ //$NON-NLS-2$
            + (McpKeys.LIMIT.equals(name)
                ? "Pass a whole number; Markdown collection reads clamp it " //$NON-NLS-1$
                    + "to 1..1000 items, while exact-value and XML reads bound it by their " //$NON-NLS-1$
                    + "serialized-character output envelope." //$NON-NLS-1$
                : "Pass a zero-based whole-number offset.")).toJson(); //$NON-NLS-1$
    }
}
