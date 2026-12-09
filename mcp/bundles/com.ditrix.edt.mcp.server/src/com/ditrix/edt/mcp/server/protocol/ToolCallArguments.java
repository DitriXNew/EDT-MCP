// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.protocol;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The one conversion of tools/call arguments into the string parameter map a tool's {@code execute} reads. The
 * protocol handler uses it for a real call, and {@code apply_metadata_changes} for every step it delegates, so a step
 * reaches its tool exactly as a direct call would.
 */
public final class ToolCallArguments
{
    private ToolCallArguments()
    {
    }

    /**
     * The tool parameters of raw arguments: a null value is dropped, a list or map is serialised back to JSON, any
     * other value is its string form.
     *
     * @param arguments the raw arguments, may be {@code null}
     * @return a new, mutable map
     */
    public static Map<String, String> toParams(Map<String, Object> arguments)
    {
        Map<String, String> params = new HashMap<>();
        if (arguments == null)
        {
            return params;
        }
        for (Map.Entry<String, Object> entry : arguments.entrySet())
        {
            Object value = entry.getValue();
            if (value != null)
            {
                if (value instanceof List || value instanceof Map)
                {
                    params.put(entry.getKey(), GsonProvider.toJson(value));
                }
                else
                {
                    params.put(entry.getKey(), value.toString());
                }
            }
        }
        return params;
    }

    /**
     * The raw argument map of a JSON object, as the protocol parser produces it (numbers are doubles), for the
     * schema validators that read raw arguments.
     *
     * @param arguments a JSON object
     * @return a new ordered map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toArgumentMap(JsonObject arguments)
    {
        Map<String, Object> map = GsonProvider.get().fromJson(arguments, LinkedHashMap.class);
        return map == null ? new LinkedHashMap<>() : map;
    }

    /**
     * The tool parameters of a JSON object, exactly as {@link #toParams(Map)} but keeping a number's own text
     * ({@code 10}, not {@code 10.0}).
     *
     * @param arguments a JSON object
     * @return a new, ordered map
     */
    public static Map<String, String> toParams(JsonObject arguments)
    {
        Map<String, String> params = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : arguments.entrySet())
        {
            JsonElement value = entry.getValue();
            if (value == null || value.isJsonNull())
            {
                continue;
            }
            params.put(entry.getKey(), value.isJsonPrimitive() ? value.getAsString() : value.toString());
        }
        return params;
    }
}
