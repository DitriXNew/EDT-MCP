/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_GET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.FORMAT_XML;

import java.util.LinkedHashSet;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Validates the XML transfer format, page limits and complete XML bodies. */
final class DcsXmlArguments
{
    private DcsXmlArguments() { }

    static Integer requestedLimit(String format, boolean supplied, int rawLimit)
    {
        if (FORMAT_XML.equals(format))
        {
            return Integer.valueOf(Math.max(1, rawLimit));
        }
        return supplied ? Integer.valueOf(rawLimit) : null;
    }

    static String validateFormat(String format, String action, String type, DcsAddress address)
    {
        if (!FORMAT_XML.equals(format))
        {
            return null;
        }
        if (ACTION_GET.equals(action) && "schema".equals(type) && !address.hasPointer()) //$NON-NLS-1$
        {
            return null;
        }
        return ToolResult.error("format='xml' is not allowed with action='" + action + "', type='" //$NON-NLS-1$ //$NON-NLS-2$
            + type + "', fqn='" + address + "'. Use format='xml' only with action='get', " //$NON-NLS-1$ //$NON-NLS-2$
            + "type='schema', and a bare root FQN without a '#/...' fragment.").toJson(); //$NON-NLS-1$
    }

    static String validateXmlBody(String action, String type, DcsAddress address, JsonObject body)
    {
        if (!body.has(FORMAT_XML))
        {
            return null;
        }
        if (body.size() != 1)
        {
            Set<String> otherMembers = new LinkedHashSet<>(body.keySet());
            otherMembers.remove(FORMAT_XML);
            return ToolResult.error("body.xml is mutually exclusive with every other schema body member, " //$NON-NLS-1$
                + "but the body also contains: " + String.join(", ", otherMembers) //$NON-NLS-1$
                + ". Pass either body={\"xml\":\"...\"} or the structured schema members, not both.").toJson(); //$NON-NLS-1$
        }
        if (!ACTION_REPLACE.equals(action) || !"schema".equals(type) || address.hasPointer()) //$NON-NLS-1$
        {
            return ToolResult.error("body.xml is not allowed with action='" + action + "', type='" //$NON-NLS-1$ //$NON-NLS-2$
                + type + "', fqn='" + address + "'. Use body.xml only with action='replace', " //$NON-NLS-1$ //$NON-NLS-2$
                + "type='schema', and a bare root FQN without a '#/...' fragment.").toJson(); //$NON-NLS-1$
        }
        JsonElement xml = body.get(FORMAT_XML);
        if (!xml.isJsonPrimitive() || !xml.getAsJsonPrimitive().isString()
            || xml.getAsString().trim().isEmpty())
        {
            return ToolResult.error(DcsXmlCodec.invalidXmlError(
                "body.xml must be a non-empty string containing the complete DataCompositionSchema XML")).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    static boolean isJsonObject(String body)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }
}
