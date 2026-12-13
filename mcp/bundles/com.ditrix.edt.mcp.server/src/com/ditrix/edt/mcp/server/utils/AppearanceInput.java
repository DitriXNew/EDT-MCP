/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Reads single-member appearance objects and their string forms. */
final class AppearanceInput
{
    private AppearanceInput()
    {
    }

    static JsonElement unwrap(JsonElement raw, String member)
    {
        if (raw == null || !raw.isJsonObject())
        {
            return null;
        }
        JsonObject object = raw.getAsJsonObject();
        return object.size() == 1 && object.has(member) ? object.get(member) : null;
    }

    static String sourceOf(Map<String, String> sources, String prefix)
    {
        for (String source : sources.values())
        {
            if (source.equalsIgnoreCase(prefix))
            {
                return source;
            }
        }
        return null;
    }

    static boolean isString(JsonElement element)
    {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
    }

    static String describe(JsonElement element)
    {
        if (element == null || element.isJsonNull())
        {
            return "null"; //$NON-NLS-1$
        }
        return isString(element) ? "'" + element.getAsString() + "'" : element.toString(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
