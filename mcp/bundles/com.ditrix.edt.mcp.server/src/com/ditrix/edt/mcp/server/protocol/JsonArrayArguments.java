/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Array argument readers for JSON values and comma-separated MCP parameters. */
public final class JsonArrayArguments
{
    private JsonArrayArguments()
    {
    }

    /**
     * Extracts an array argument from params map.
     * The value can be a JSON array string like ["a", "b"] or a comma-separated string.
     *
     * @param params the params map
     * @param argumentName the argument name to extract
     * @return list of strings or null if not found
     */
    public static List<String> extractArrayArgument(Map<String, String> params, String argumentName)
    {
        if (params == null || argumentName == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        String value = params.get(argumentName);
        if (value == null || value.isEmpty())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        value = value.trim();

        // Check if it's a JSON array
        if (value.startsWith("[")) //$NON-NLS-1$
        {
            List<String> jsonResult = parseJsonStringArray(value);
            if (jsonResult != null)
            {
                return jsonResult;
            }
        }

        return commaSeparated(value);
    }

    /** A mutation must never silently drop a null or non-string array entry. */
    public static List<String> requireStringArray(Map<String, String> params, String name)
    {
        String error = name + " must be a JSON array of strings. Pass each name as a separate string.";
        JsonElement element;
        try
        {
            element = JsonParser.parseString(JsonUtils.extractStringArgument(params, name));
        }
        catch (RuntimeException e)
        {
            throw new IllegalArgumentException(error);
        }
        if (!element.isJsonArray())
        {
            throw new IllegalArgumentException(error);
        }
        List<String> names = new ArrayList<>();
        for (JsonElement entry : element.getAsJsonArray())
        {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
            {
                throw new IllegalArgumentException(error);
            }
            names.add(entry.getAsString());
        }
        return List.copyOf(names);
    }

    private static List<String> commaSeparated(String value)
    {
        // Parse as comma-separated
        List<String> result = new ArrayList<>();
        for (String part : value.split(",")) //$NON-NLS-1$
        {
            String trimmed = part.trim();
            if (!trimmed.isEmpty())
            {
                result.add(trimmed);
            }
        }

        return result.isEmpty() ? null : result;
    }

    /**
     * Parses {@code value} (already known to start with {@code [}) as a JSON array of strings, keeping
     * only primitive elements. Returns the resulting list (possibly empty) when {@code value} is a valid
     * JSON array, or {@code null} when it is not an array or cannot be parsed — the {@code null} signals
     * {@link #extractArrayArgument} to fall through to comma-separated parsing.
     */
    private static List<String> parseJsonStringArray(String value)
    {
        try
        {
            JsonElement element = JsonParser.parseString(value);
            if (element.isJsonArray())
            {
                JsonArray array = element.getAsJsonArray();
                List<String> result = new ArrayList<>(array.size());
                for (JsonElement el : array)
                {
                    if (el.isJsonPrimitive())
                    {
                        result.add(el.getAsString());
                    }
                }
                return result;
            }
        }
        catch (Exception e)
        {
            // Fall through to comma-separated parsing
        }
        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }

    /**
     * The refusal of an array-of-{name, value}-objects argument that is PRESENT but has another shape -
     * a JSON object, a single value, text that is not JSON, or an array with an item that is not an
     * object - or {@code null} when the argument is absent, blank, JSON {@code null} or well-formed.
     *
     * <p>{@link #extractObjectArray} reads every other shape as "no items" and skips a non-object item,
     * which is right for a reader that must not throw, but a tool that writes what the list asks for
     * would then report success without having applied it (issue #930). A writing tool asks this first
     * and refuses the call instead. The message has no final verdict: the tool appends what it did not
     * do.</p>
     *
     * @param params the params map (may be {@code null})
     * @param argumentName the argument name (may be {@code null})
     * @return the refusal sentence, or {@code null} when there is nothing to refuse
     */
    public static String objectArrayShapeError(Map<String, String> params, String argumentName)
    {
        if (params == null || argumentName == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        String value = params.get(argumentName);
        String trimmed = value == null ? "" : value.trim(); //$NON-NLS-1$
        if (trimmed.isEmpty() || "null".equals(trimmed)) //$NON-NLS-1$
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        String got;
        try
        {
            got = shapeOf(JsonParser.parseString(trimmed));
        }
        catch (RuntimeException e)
        {
            got = "text that is not JSON"; //$NON-NLS-1$
        }
        if (got == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        return "'" + argumentName + "' must be an array of {name, value} objects, e.g. [{name: " //$NON-NLS-1$ //$NON-NLS-2$
            + "'comment', value: 'Goods'}]; it was " + got + ", so none of it can be applied."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What an array-of-objects argument is instead, or {@code null} when it is one (or JSON null). */
    private static String shapeOf(JsonElement element)
    {
        if (element == null || element.isJsonNull())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        if (element.isJsonObject())
        {
            return "a JSON object - wrap each property as one {name, value} item of an array"; //$NON-NLS-1$
        }
        if (!element.isJsonArray())
        {
            return "a single value"; //$NON-NLS-1$
        }
        JsonArray array = element.getAsJsonArray();
        for (int i = 0; i < array.size(); i++)
        {
            if (!array.get(i).isJsonObject())
            {
                return "an array whose item " + (i + 1) + " is not an object"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }

    /**
     * Extracts an array-of-objects argument from the params map. A complex argument arrives here as
     * its JSON text (the protocol layer re-serializes nested JSON values into the string map), so a
     * {@code properties} array like {@code [{"name":"synonym","value":"X","language":"ru"}]} is
     * returned as a list of {@link JsonObject}. Non-object array elements are skipped.
     *
     * @param params the params map
     * @param argumentName the argument name to extract
     * @return the list of objects (never null; empty when the argument is absent, blank, not a JSON
     *     array, or unparseable)
     */
    public static List<JsonObject> extractObjectArray(Map<String, String> params, String argumentName)
    {
        List<JsonObject> result = new ArrayList<>();
        if (params == null || argumentName == null)
        {
            return result;
        }
        String value = params.get(argumentName);
        if (value == null)
        {
            return result;
        }
        value = value.trim();
        if (!value.startsWith("[")) //$NON-NLS-1$
        {
            return result;
        }
        try
        {
            JsonElement element = JsonParser.parseString(value);
            if (element.isJsonArray())
            {
                for (JsonElement item : element.getAsJsonArray())
                {
                    if (item.isJsonObject())
                    {
                        result.add(item.getAsJsonObject());
                    }
                }
            }
        }
        catch (Exception e)
        {
            // Malformed JSON: return what was collected (typically empty); the caller validates.
        }
        return result;
    }
}
