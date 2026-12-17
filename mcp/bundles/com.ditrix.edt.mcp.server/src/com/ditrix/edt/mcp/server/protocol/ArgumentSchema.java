/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/** Reads declared types, bounds and object shapes without changing the input schema. */
final class ArgumentSchema
{
    private ArgumentSchema()
    {
    }

    static final String TYPE = "type"; //$NON-NLS-1$
    static final String STRING = "string"; //$NON-NLS-1$
    static final String INTEGER_TYPE = "integer"; //$NON-NLS-1$
    static final String NUMBER = "number"; //$NON-NLS-1$
    static final String BOOLEAN = "boolean"; //$NON-NLS-1$
    static final String ARRAY = "array"; //$NON-NLS-1$
    static final String OBJECT_TYPE = "object"; //$NON-NLS-1$
    static final String PROPERTIES = "properties"; //$NON-NLS-1$
    static final String ITEMS = "items"; //$NON-NLS-1$

    static boolean declares(JsonObject schema, String type)
    {
        return types(schema).contains(type);
    }

    /** Tries the declared type that matches the value's own JSON kind first, so {@code true} is a boolean. */
    static List<String> nativeFirst(List<String> types, JsonElement value)
    {
        if (types.size() < 2 || !value.isJsonPrimitive())
        {
            return types;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        String own;
        if (primitive.isBoolean())
        {
            own = BOOLEAN;
        }
        else if (primitive.isNumber())
        {
            own = NUMBER;
        }
        else
        {
            own = STRING;
        }
        List<String> ordered = new ArrayList<>(types);
        String match = NUMBER.equals(own) && !types.contains(NUMBER) ? INTEGER_TYPE : own;
        if (ordered.remove(match))
        {
            ordered.add(0, match);
        }
        return ordered;
    }

    static List<String> types(JsonObject schema)
    {
        List<String> result = new ArrayList<>();
        JsonElement type = schema.get(TYPE);
        if (type == null)
        {
            return result;
        }
        if (type.isJsonArray())
        {
            for (JsonElement t : type.getAsJsonArray())
            {
                result.add(t.getAsString());
            }
        }
        else if (type.isJsonPrimitive())
        {
            result.add(type.getAsString());
        }
        return result;
    }

    static JsonObject object(JsonObject parent, String key)
    {
        JsonElement element = parent.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    static Integer integer(JsonObject schema, String key)
    {
        JsonElement element = schema.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
            ? Integer.valueOf(element.getAsInt()) : null;
    }

    /** The declared members as {@code "{a, b?} "} (optional ones marked), or {@code ""} when none are declared. */
    static String shape(JsonObject schema)
    {
        JsonObject properties = schema == null ? null : object(schema, PROPERTIES);
        if (properties == null || properties.size() == 0)
        {
            return ""; //$NON-NLS-1$
        }
        List<String> required = new ArrayList<>();
        JsonElement names = schema.get("required"); //$NON-NLS-1$
        if (names != null && names.isJsonArray())
        {
            names.getAsJsonArray().forEach(n -> required.add(n.getAsString()));
        }
        List<String> members = new ArrayList<>();
        for (String name : properties.keySet())
        {
            members.add(required.contains(name) ? name : name + "?"); //$NON-NLS-1$
        }
        return "{" + String.join(", ", members) + "} "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** An array or object may arrive as its JSON text; returns the decoded value, or the value itself. */
    static JsonElement decodeJsonText(JsonElement value)
    {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
        {
            return value;
        }
        String text = value.getAsString().trim();
        if (!text.startsWith("[") && !text.startsWith("{")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return value;
        }
        try
        {
            return JsonParser.parseString(text);
        }
        catch (RuntimeException e)
        {
            return value;
        }
    }

    static boolean isEmptyText(JsonElement value)
    {
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && value.getAsString().trim().isEmpty();
    }
}
