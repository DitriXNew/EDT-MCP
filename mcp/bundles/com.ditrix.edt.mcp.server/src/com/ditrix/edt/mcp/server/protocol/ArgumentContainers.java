/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates collection bounds, required members and nested properties in input order. */
final class ArgumentContainers
{
    private ArgumentContainers()
    {
    }

    @FunctionalInterface
    interface MemberCheck
    {
        void check(String path, JsonObject schema, JsonElement value, List<String> problems);
    }

    static void checkArray(String path, JsonObject schema, JsonArray array, List<String> problems,
        MemberCheck checkNested)
    {
        Integer min = ArgumentSchema.integer(schema, "minItems"); //$NON-NLS-1$
        Integer max = ArgumentSchema.integer(schema, "maxItems"); //$NON-NLS-1$
        if (min != null && array.size() < min)
        {
            problems.add(path + " needs at least " + min + " item(s); got " + array.size() + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (max != null && array.size() > max)
        {
            problems.add(path + " takes at most " + max + " item(s); got " + array.size() + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        JsonObject items = ArgumentSchema.object(schema, ArgumentSchema.ITEMS);
        if (items == null)
        {
            return;
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonElement item = array.get(i);
            String itemPath = path + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            if (item.isJsonNull())
            {
                problems.add(itemPath + " is null; remove it or give a value."); //$NON-NLS-1$
                continue;
            }
            checkNested.check(itemPath, items, item, problems);
        }
    }

    static void checkObject(String path, JsonObject schema, JsonObject value, List<String> problems,
        MemberCheck checkNested)
    {
        JsonObject properties = ArgumentSchema.object(schema, ArgumentSchema.PROPERTIES);
        checkRequired(path, schema, value, properties, problems);
        JsonElement additional = schema.get("additionalProperties"); //$NON-NLS-1$
        for (Map.Entry<String, JsonElement> member : value.entrySet())
        {
            String memberPath = path + "." + member.getKey(); //$NON-NLS-1$
            JsonObject declared = properties == null ? null : ArgumentSchema.object(properties, member.getKey());
            checkMember(memberPath, member.getValue(), declared, properties, additional, problems, checkNested);
        }
    }

    private static void checkRequired(String path, JsonObject schema, JsonObject value,
        JsonObject properties, List<String> problems)
    {
        JsonElement required = schema.get("required"); //$NON-NLS-1$
        if (required != null && required.isJsonArray())
        {
            for (JsonElement name : required.getAsJsonArray())
            {
                // JSON null fills a required member only where the member declares a null type.
                JsonElement member = value.get(name.getAsString());
                JsonObject declared = properties == null ? null : ArgumentSchema.object(properties, name.getAsString());
                boolean nullable = declared != null && ArgumentSchema.types(declared).contains("null"); //$NON-NLS-1$
                if (member == null || member.isJsonNull() && !nullable)
                {
                    problems.add(path + "." + name.getAsString() + " is required."); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
    }

    private static void checkMember(String memberPath, JsonElement value, JsonObject declared,
        JsonObject properties, JsonElement additional, List<String> problems, MemberCheck checkNested)
    {
        if (declared != null)
        {
            if (!value.isJsonNull())
            {
                checkNested.check(memberPath, declared, value, problems);
            }
        }
        else if (additional == null)
        {
            return;
        }
        else if (additional.isJsonPrimitive() && !additional.getAsBoolean())
        {
            problems.add(memberPath + " is not a known key; accepted: " //$NON-NLS-1$
                + acceptedKeys(properties) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        else if (additional.isJsonObject() && !value.isJsonNull())
        {
            checkNested.check(memberPath, additional.getAsJsonObject(), value, problems);
        }
    }

    private static String acceptedKeys(JsonObject properties)
    {
        return properties == null ? "none" : String.join(", ", properties.keySet());
    }
}
