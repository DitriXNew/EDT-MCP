/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

final class XdtoValues
{
    private XdtoValues() { }

    static Set<String> setOf(String... values)
    {
        return new LinkedHashSet<>(List.of(values));
    }

    /**
     * The outcome of {@link #toMap}: exactly one of {@link #values} / {@link #error} is non-null.
     */
    static final class MapResult
    {
        final Map<String, JsonElement> values;
        final String error;

        private MapResult(Map<String, JsonElement> values, String error)
        {
            this.values = values;
            this.error = error;
        }

        static MapResult of(Map<String, JsonElement> values)
        {
            return new MapResult(values, null);
        }

        static MapResult failed(String error)
        {
            return new MapResult(null, error);
        }
    }

    /**
     * Flattens the raw {@code [{name, value, language?}]} property entries into a {@code name -> value}
     * map (last entry wins on a repeated name). An entry missing a non-empty {@code name} is skipped (it
     * addresses nothing actionable). An entry that HAS a non-empty {@code name} but NO {@code value} at
     * all is a HARD ERROR (issue #183 P2), not a silent drop: {@code toMap} used to skip it the same way
     * as an unnamed entry, so a caller that mistyped {@code {name:'open'}} (forgetting {@code value})
     * saw the tool report SUCCESS with that property silently missing from {@code applied} - actionable
     * only if the caller happened to notice the shorter list.
     */
    static MapResult toMap(List<JsonObject> properties)
    {
        Map<String, JsonElement> map = new LinkedHashMap<>();
        if (properties == null)
        {
            return MapResult.of(map);
        }
        for (JsonObject entry : properties)
        {
            String name = stringMember(entry, "name"); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                // A named-value list entry without a (string) name is malformed input, not something
                // to skip: silently dropping it would report success while the flag never applied.
                return MapResult.failed(ToolResult.error(
                    "Each property entry must carry a non-empty string 'name'.").toJson()); //$NON-NLS-1$
            }
            if (!entry.has("value")) //$NON-NLS-1$
            {
                return MapResult.failed(ToolResult.error("Property '" + name + "' has no 'value'.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            map.put(name, entry.get("value")); //$NON-NLS-1$
        }
        return MapResult.of(map);
    }

    /** The first key in {@code keys} that is NOT in {@code allowed}, or {@code null} when all are known. */
    static String firstUnknownKey(Set<String> keys, Set<String> allowed)
    {
        for (String key : keys)
        {
            if (!allowed.contains(key))
            {
                return key;
            }
        }
        return null;
    }

    /** A ready {@link ToolResult#error} JSON (issue #183 codex review #9: never a bare string). */
    static String unassignableError(String name, String targetDescription, Set<String> allowed)
    {
        return ToolResult.error("Property '" + name + "' is not assignable on " + targetDescription //$NON-NLS-1$ //$NON-NLS-2$
            + ". Assignable: " + String.join(", ", allowed) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static String stringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement element = obj.get(name);
        // Strict STRING primitive (see stringProp): {name: 123} must be rejected, not coerced to "123".
        return (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString())
            ? element.getAsString() : null;
    }

    static Boolean boolProp(Map<String, JsonElement> values, String key)
    {
        JsonElement element = values.get(key);
        if (element == null || !element.isJsonPrimitive())
        {
            return null; // NOSONAR tri-state: null = absent or not a boolean, callers reject/skip it
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        return primitive.isBoolean() ? Boolean.valueOf(primitive.getAsBoolean()) : null;
    }

    static Integer intProp(Map<String, JsonElement> values, String key)
    {
        JsonElement element = values.get(key);
        // Strict NUMERIC primitive: a stringified bound ("2") is malformed input, not something to
        // coerce - the contract documents these as integers (mirrors the strict string fields).
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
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

    static String stringProp(Map<String, JsonElement> values, String key)
    {
        JsonElement element = values.get(key);
        if (element == null || element.isJsonNull())
        {
            return null;
        }
        // Strict STRING primitive: a number/boolean (default: 42) must not silently coerce to "42" -
        // the contract documents these fields as strings and the sibling props reject wrong JSON types.
        return element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
            ? element.getAsString() : null;
    }
}
