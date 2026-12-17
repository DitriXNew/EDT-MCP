/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Reads optional members and validates payload primitive types. */
final class DcsSchemaJson
{
    private DcsSchemaJson() {}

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

    static List<String> stringArray(JsonObject object, String key)
    {
        if (!object.has(key) || object.get(key).isJsonNull())
        {
            return null; // NOSONAR null = groups not given, distinct from an empty list
        }
        JsonElement element = object.get(key);
        if (!element.isJsonArray())
        {
            return null; // NOSONAR null = malformed (caller refuses), distinct from a valid empty list
        }
        List<String> result = new ArrayList<>();
        for (JsonElement item : element.getAsJsonArray())
        {
            if (item == null || !item.isJsonPrimitive()
                || !item.getAsJsonPrimitive().isString())
            {
                return null; // NOSONAR null = malformed (caller refuses), distinct from a valid empty list
            }
            result.add(item.getAsString());
        }
        return result;
    }

    static String notAnObjectArray(String key)
    {
        return "'" + key + "' must be an array of objects."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String stringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement element = obj.get(name);
        return element != null && element.isJsonPrimitive()
            && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    static String stringMembersError(JsonObject object, String subject, String where,
        String... members)
    {
        for (String member : members)
        {
            if (object.has(member) && !isStringMember(object, member))
            {
                return subject + " (" + where + ") member '" + member //$NON-NLS-1$ //$NON-NLS-2$
                    + "' must be a string."; //$NON-NLS-1$
            }
        }
        return null;
    }

    static boolean isStringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return false;
        }
        JsonElement element = obj.get(name);
        return element != null && element.isJsonPrimitive()
            && element.getAsJsonPrimitive().isString();
    }

    static String nonEmptyString(JsonObject obj, String name)
    {
        String value = stringMember(obj, name);
        return (value == null || value.isEmpty()) ? null : value;
    }
}
