/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils.routemap;

import com._1c.g5.v8.dt.common.StringUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Checks JSON members and scalar types before constructing point and connection plans. */
final class RouteMapValues
{
    private static final String INVALID = "Invalid '";

    private RouteMapValues() { }

    static boolean present(JsonObject point, String key)
    {
        return point.has(key) && !point.get(key).isJsonNull();
    }

    static JsonArray array(String raw, String key)
    {
        if (raw != null)
        {
            try
            {
                JsonElement value = JsonParser.parseString(raw);
                if (value.isJsonArray())
                {
                    return value.getAsJsonArray();
                }
            }
            catch (RuntimeException e)
            {
                IllegalArgumentException refusal = Refusals.argument(INVALID + key
                    + "'. Pass a JSON array of objects.");
                refusal.initCause(e);
                throw refusal;
            }
        }
        throw Refusals.argument("Missing or invalid '" + key + "'. Pass a JSON array, even when empty.");
    }

    static JsonObject object(JsonElement value, String label)
    {
        if (!value.isJsonObject())
        {
            throw Refusals.argument("Invalid " + label + ". Pass a JSON object.");
        }
        return value.getAsJsonObject();
    }

    static String text(JsonObject value, String key, boolean required)
    {
        JsonElement field = value.get(key);
        if (field == null || field.isJsonNull()) return absentText(key, required);
        if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()
            || (required && field.getAsString().isBlank()))
        {
            throw Refusals.argument(INVALID + key + "': " + field + ". Pass a non-empty string.");
        }
        return field.getAsString();
    }

    private static String absentText(String key, boolean required)
    {
        if (required)
        {
            throw Refusals.argument("Missing '" + key + "'. Pass a non-empty string.");
        }
        return null;
    }

    static String identifier(JsonObject value, String key, String subject)
    {
        String name = text(value, key, true);
        if (!StringUtils.isValidName(name))
        {
            throw Refusals.argument("Invalid " + subject + " name '" + name
                + "'. Use a platform identifier starting with a letter or underscore.");
        }
        return name;
    }

    static Integer positive(JsonObject value, String key)
    {
        JsonElement field = value.get(key);
        if (field == null || field.isJsonNull())
        {
            return null;
        }
        try
        {
            if (field.isJsonPrimitive() && field.getAsJsonPrimitive().isNumber())
            {
                int number = field.getAsBigDecimal().intValueExact();
                if (number > 0)
                {
                    return number;
                }
            }
        }
        catch (ArithmeticException e)
        {
            // Fall through to the same value-naming refusal.
        }
        throw Refusals.argument(INVALID + key + "': " + field + ". Pass a positive integer.");
    }

    static int port(JsonObject value, String key, int fallback)
    {
        Integer number = positive(value, key);
        if (number != null && number > 4)
        {
            throw Refusals.argument(INVALID + key + "': " + number + ". Use an anchor from 1 to 4.");
        }
        return number == null ? fallback : number;
    }

    static boolean bool(JsonObject value, String key)
    {
        JsonElement field = value.get(key);
        if (field == null || field.isJsonNull())
        {
            return false;
        }
        if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isBoolean())
        {
            throw Refusals.argument(INVALID + key + "': " + field + ". Pass a boolean.");
        }
        return field.getAsBoolean();
    }
}
