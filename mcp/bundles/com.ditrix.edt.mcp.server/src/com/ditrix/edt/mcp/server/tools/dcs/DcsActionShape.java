/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_GET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_OPTIONS;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REMOVE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_BODY;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_EXPECTED_HASH;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_OFFSET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.KEY_TYPE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsXmlArguments.isJsonObject;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsXmlArguments.validateXmlBody;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsQueryEdits;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Checks the combinations of action, mutation body and expected hash. */
final class DcsActionShape
{
    private DcsActionShape() { }

    static String validateActionShape(Map<String, String> params, String action, String type, String body,
        String expectedHash, DcsAddress address)
    {
        boolean hasBody = params.containsKey(KEY_BODY);
        boolean hasHash = params.containsKey(KEY_EXPECTED_HASH);
        String bodyError = validateBody(action, type, body, address, hasBody);
        if (bodyError != null) return bodyError;
        if (hasHash && (expectedHash == null || !expectedHash.matches("[0-9a-f]{20}"))) //$NON-NLS-1$
        {
            return ToolResult.error("expectedHash '" + expectedHash //$NON-NLS-1$
                + "' is invalid. Re-run dcs action='get' and copy its 20-character lowercase hash.").toJson(); //$NON-NLS-1$
        }
        if (ACTION_GET.equals(action) || ACTION_OPTIONS.equals(action))
        {
            return validateReadShape(action, hasBody, hasHash);
        }
        return validateWriteShape(params, action, type, body, address);
    }

    private static String validateBody(String action, String type, String body, DcsAddress address,
        boolean hasBody)
    {
        if (hasBody && (body == null || !isJsonObject(body)))
        {
            return ToolResult.error("body '" + body //$NON-NLS-1$
                + "' is not a JSON object. Pass one object matching the selected type's guide shape.").toJson(); //$NON-NLS-1$
        }
        if (hasBody)
        {
            JsonObject object = JsonParser.parseString(body).getAsJsonObject();
            String refusal = DcsQueryEdits.shapeRefusal(action, type, address, object);
            if (refusal != null) return ToolResult.error(refusal).toJson();
            return validateXmlBody(action, type, address, object);
        }
        return null;
    }

    private static String validateReadShape(String action, boolean hasBody, boolean hasHash)
    {
        if (hasBody)
        {
            return ToolResult.error("body is not allowed for action='" + action //$NON-NLS-1$
                + "'. Omit body and use fqn/type to select the read target.").toJson(); //$NON-NLS-1$
        }
        if (hasHash)
        {
            return ToolResult.error("expectedHash is not accepted by action='" + action //$NON-NLS-1$
                + "'. Omit it; reads do not mutate the target.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private static String validateRemoval(String type, DcsAddress address, boolean hasBody)
    {
        if (hasBody)
        {
            return ToolResult.error("body is not allowed for action='remove'. Omit body and " //$NON-NLS-1$
                + "address exactly one node (a form's conditional-appearance holder is its " //$NON-NLS-1$
                + "bare form FQN).").toJson(); //$NON-NLS-1$
        }
        if (!address.hasPointer() && !"conditionalAppearance".equals(type)) //$NON-NLS-1$
        {
            return ToolResult.error("action='remove' refuses bare root '" + address //$NON-NLS-1$
                + "'. Append the exact '#/...' node pointer returned by get.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private static String validateHashRequirement(String action, String type, DcsAddress address,
        boolean hasBody, boolean hasHash, JsonObject bodyObject)
    {
        boolean positionalInsert = hasBody && bodyObject.has("insertPosition");
        boolean cellPatch = "schema".equals(type) && DcsTemplateWriter.requiresHash(address, bodyObject); //$NON-NLS-1$
        boolean hashRequired = ACTION_REPLACE.equals(action) || ACTION_REMOVE.equals(action)
            || address.isIndexAddressed() || positionalInsert || cellPatch;
        if (hashRequired && !hasHash)
        {
            return ToolResult.error("expectedHash is required for action='" + action //$NON-NLS-1$
                + "' at '" + address + "'. "
                + (positionalInsert ? "body.insertPosition depends on the observed collection order. " : "")
                + (cellPatch ? "body.cells addresses cells by their position in the observed template grid. " : "") //$NON-NLS-1$ //$NON-NLS-2$
                + "Re-run dcs action='get' and pass its current hash.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    private static String validateWriteShape(Map<String, String> params, String action, String type,
        String body, DcsAddress address)
    {
        boolean hasBody = params.containsKey(KEY_BODY);
        boolean hasHash = params.containsKey(KEY_EXPECTED_HASH);
        boolean hasLimit = params.containsKey(McpKeys.LIMIT);
        boolean hasOffset = params.containsKey(KEY_OFFSET);
        JsonObject bodyObject = hasBody ? JsonParser.parseString(body).getAsJsonObject() : null;
        String templateRefusal = DcsTemplateWriter.shapeRefusal(action, type, address, bodyObject);
        if (templateRefusal != null)
        {
            return ToolResult.error(templateRefusal).toJson();
        }
        if (hasLimit || hasOffset)
        {
            return ToolResult.error("limit/offset apply only to action='get' or action='options'. " //$NON-NLS-1$
                + "Omit them from action='" //$NON-NLS-1$
                + action + "'.").toJson(); //$NON-NLS-1$
        }
        if (ACTION_REMOVE.equals(action))
        {
            String removalError = validateRemoval(type, address, hasBody);
            if (removalError != null) return removalError;
        }
        else if (!hasBody)
        {
            return ToolResult.error("body is required for action='" + action //$NON-NLS-1$
                + "'. Pass one object matching type='" + JsonUtils.extractStringArgument(params, KEY_TYPE) //$NON-NLS-1$
                + "' from get_tool_guide('dcs').").toJson(); //$NON-NLS-1$
        }
        return validateHashRequirement(action, type, address, hasBody, hasHash, bodyObject);
    }
}
