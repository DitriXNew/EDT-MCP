/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.Enumerator;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Shared JSON scalar and enum decoding for template authorship. */
final class DcsTemplateJson
{
    private DcsTemplateJson() { }

    static <T extends Enumerator> T literal(String raw, List<T> values)
    {
        if (raw == null) return null;
        for (T value : values)
        {
            if (value.getLiteral().equalsIgnoreCase(raw) || value.getName().equalsIgnoreCase(raw)) return value;
        }
        return null;
    }

    static String literals(List<? extends Enumerator> values)
    {
        List<String> result = new ArrayList<>();
        for (Enumerator value : values) result.add(value.getLiteral());
        return String.join(", ", result); //$NON-NLS-1$
    }

    static String string(JsonObject object, String member)
    {
        JsonElement value = object.get(member);
        return isString(value) ? value.getAsString() : null;
    }

    static boolean isString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    static JsonArray array(JsonObject object, String member)
    {
        JsonElement value = object.get(member);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : null;
    }

    static boolean isBoolean(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
    }

    static Integer index(JsonObject object, String member)
    {
        JsonElement value = object.get(member);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        try
        {
            java.math.BigDecimal number = primitive.getAsBigDecimal();
            if (number.signum() < 0 || number.stripTrailingZeros().scale() > 0
                || number.compareTo(java.math.BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) return null;
            return Integer.valueOf(number.intValueExact());
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            return null;
        }
    }
}
