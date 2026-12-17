/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates spreadsheet entry arrays and reads their primitive members. */
final class SpreadsheetJson
{
    private SpreadsheetJson()
    {
    }

    /**
     * Reads a top-level key as an array of JSON objects: {@code null} when the key is present but is not
     * an array of objects (a shape error); an empty list when the key is absent.
     */
    static List<JsonObject> objectArray(JsonObject spec, String key)
    {
        if (!spec.has(key) || spec.get(key).isJsonNull())
        {
            return new ArrayList<>();
        }
        JsonElement element = spec.get(key);
        if (!element.isJsonArray())
        {
            return null; // NOSONAR null = not a JSON array of objects (caller refuses), absent = empty list
        }
        JsonArray array = element.getAsJsonArray();
        List<JsonObject> result = new ArrayList<>();
        for (JsonElement item : array)
        {
            if (item == null || !item.isJsonObject())
            {
                return null; // NOSONAR null = not a JSON array of objects (caller refuses), absent = empty list
            }
            result.add(item.getAsJsonObject());
        }
        return result;
    }

    static String notAnObjectArray(String key)
    {
        return "'" + key + "' must be an array of objects."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Whether a member is present with a non-null value (an explicit {@code null} counts as absent). */
    static boolean has(JsonObject obj, String key)
    {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull();
    }

    /** Refuses a key outside {@code accepted}; like {@link #has}, an explicit {@code null} counts as absent. */
    static String unknownKeyError(JsonObject entry, String where, String... accepted)
    {
        JsonObject present = new JsonObject();
        for (Map.Entry<String, JsonElement> member : entry.entrySet())
        {
            if (!member.getValue().isJsonNull())
            {
                present.add(member.getKey(), member.getValue());
            }
        }
        return JsonUtils.unknownMemberError(present, where, accepted);
    }

    static String indexError(String where, String field)
    {
        return "A '" + where + "' entry needs a non-negative integer '" + field + "'."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Reads a required non-negative integer, or {@code null} when absent / not a non-negative int (a
     * row / column index or a width / height are all non-negative integers). The caller builds the
     * actionable error from the entry's context.
     */
    static Integer nonNegative(JsonObject obj, String name)
    {
        Integer value = intMember(obj, name);
        if (value == null || value.intValue() < 0)
        {
            return null;
        }
        return value;
    }

    static Integer intMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement element = obj.get(name);
        if (element == null || !element.isJsonPrimitive())
        {
            return null;
        }
        try
        {
            double d = element.getAsDouble();
            if (d != Math.floor(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE)
            {
                return null;
            }
            return Integer.valueOf((int)d);
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    static String stringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement element = obj.get(name);
        return (element != null && element.isJsonPrimitive()) ? element.getAsString() : null;
    }

    static String nonEmptyString(JsonObject obj, String name)
    {
        String value = stringMember(obj, name);
        return (value == null || value.isEmpty()) ? null : value;
    }
}
