/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.LinkedHashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Top-level parameters shared by guide rendering and unknown-argument checks. */
record ToolInputSchema(JsonObject properties, JsonArray required, boolean open)
{
    private static final ToolInputSchema MISSING = new ToolInputSchema(null, null, true);

    static ToolInputSchema parse(String input)
    {
        if (input == null || input.isEmpty())
        {
            return MISSING;
        }
        try
        {
            JsonElement schema = JsonParser.parseString(input);
            return schema.isJsonObject() ? from(schema.getAsJsonObject()) : MISSING;
        }
        catch (RuntimeException malformed)
        {
            // An unreadable schema can neither supply a guide table nor justify refusing a call.
            return MISSING;
        }
    }

    private static ToolInputSchema from(JsonObject root)
    {
        JsonElement properties = root.get("properties"); //$NON-NLS-1$
        JsonElement required = root.get("required"); //$NON-NLS-1$
        return new ToolInputSchema(
            properties != null && properties.isJsonObject() ? properties.getAsJsonObject() : null,
            required != null && required.isJsonArray() ? required.getAsJsonArray() : null,
            allowsAdditional(root.get("additionalProperties"))); //$NON-NLS-1$
    }

    private static boolean allowsAdditional(JsonElement value)
    {
        return value != null && (value.isJsonObject() || value.isJsonPrimitive() && value.getAsBoolean());
    }

    /** Schema order is the tie breaker for suggestions. A missing or open schema imposes no check. */
    static Set<String> declared(String input)
    {
        ToolInputSchema schema = parse(input);
        return schema.open || schema.properties == null ? null : new LinkedHashSet<>(schema.properties.keySet());
    }
}
