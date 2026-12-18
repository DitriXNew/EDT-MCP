/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Reads typed settings members with errors scoped to the current parse. */
final class DcsSettingsMembers
{
    private static final String MEMBER = "Member '"; //$NON-NLS-1$

    private DcsSettingsMembers() {}

    static JsonObject object(JsonObject body, String member, String path)
    {
        JsonElement value = body.get(member);
        if (value == null || !value.isJsonObject())
        {
            parseScratch().objectError = MEMBER + path + "." + member + "' must be a JSON object."; //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
        parseScratch().objectError = null;
        return value.getAsJsonObject();
    }

    static JsonArray array(JsonObject body, String member, String path)
    {
        JsonElement value = body.get(member);
        if (value == null || !value.isJsonArray())
        {
            parseScratch().arrayError = MEMBER + path + "." + member + "' must be a JSON array."; //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
        parseScratch().arrayError = null;
        return value.getAsJsonArray();
    }

    static JsonObject arrayObject(JsonArray array, int index, String path)
    {
        JsonElement value = array.get(index);
        if (value == null || !value.isJsonObject())
        {
            parseScratch().arrayObjectError = "Entry '" + path + "[" + index + "]' must be a JSON object."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null;
        }
        parseScratch().arrayObjectError = null;
        return value.getAsJsonObject();
    }

    static String optionalString(JsonObject body, String member, String path)
    {
        if (!body.has(member) || body.get(member).isJsonNull())
        {
            parseScratch().stringError = null;
            return null;
        }
        JsonElement value = body.get(member);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
        {
            parseScratch().stringError = MEMBER + path + "." + member + "' must be a string."; //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
        parseScratch().stringError = null;
        return value.getAsString();
    }

    static String requiredString(JsonObject body, String member, String path)
    {
        String result = optionalString(body, member, path);
        if (parseScratch().stringError == null && (result == null || result.isEmpty()))
        {
            parseScratch().stringError = MEMBER + path + "." + member + "' must be a non-empty string."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result;
    }

    static String requiredPrimitiveString(JsonElement value, String path)
    {
        return primitiveString(value, path, false);
    }

    private static String primitiveString(JsonElement value, String path, boolean allowEmpty)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
            || !allowEmpty && value.getAsString().isEmpty())
        {
            parseScratch().primitiveStringError = "ValueSpec at '" + path //$NON-NLS-1$
                + (allowEmpty ? "' needs a string in 'value'." //$NON-NLS-1$
                    : "' needs a non-empty string in 'value'."); //$NON-NLS-1$
            return null;
        }
        parseScratch().primitiveStringError = null;
        return value.getAsString();
    }

    static Boolean bool(JsonObject body, String member, String path)
    {
        JsonElement value = body.get(member);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
        {
            parseScratch().booleanError = MEMBER + path + "." + member + "' must be true or false."; //$NON-NLS-1$ //$NON-NLS-2$
            return null; // NOSONAR null = invalid value, booleanError holds the message
        }
        parseScratch().booleanError = null;
        return Boolean.valueOf(value.getAsBoolean());
    }

    static int index(String raw, int size, String path)
    {
        if (!DcsAddress.isZeroBasedIndex(raw))
        {
            parseScratch().indexError = "Index '" + raw + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "' is invalid. Pass a zero-based integer copied from dcs action='get'."; //$NON-NLS-1$
            return -1;
        }
        int value = Integer.parseInt(raw);
        if (value >= size)
        {
            parseScratch().indexError = "Index '" + raw + "' at '" + path + "' is out of range; existing indices: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (size == 0 ? "(none)" : "0.." + (size - 1)) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Re-run dcs action='get' and copy the new address."; //$NON-NLS-1$
            return -1;
        }
        parseScratch().indexError = null;
        return value;
    }
}
