/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.math.BigDecimal;
import java.util.Set;

import com.google.gson.JsonElement;

/** Reads type members without coercion and validates spreadsheet-specific restrictions. */
final class MetadataTypeJson
{
    private MetadataTypeJson()
    {
    }

    static Integer strictInt(JsonElement value)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
        {
            return null;
        }
        try
        {
            return Integer.valueOf(new BigDecimal(value.getAsString()).intValueExact());
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            return null;
        }
    }

    static boolean isBoolean(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
    }

    static String jsonString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }

    static String validateCellKeys(JsonElement spec)
    {
        for (String key : spec.getAsJsonObject().keySet())
        {
            if (!"types".equals(key)) //$NON-NLS-1$
                return "Unknown valueType member '" + key + "'; use {types:[{kind:'Number'}]}."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    static String validateCellKind(String kind, int i, Set<String> cellPrimitives)
    {
        String primitive = MetadataTypeAliases.normalizePrimitive(kind);
        if (primitive == null)
            return "Cell valueType kind '" + kind //$NON-NLS-1$
                + "' is unsupported; use String, Number, Date or Boolean (English or Russian)."; //$NON-NLS-1$
        // TypeDescription has one qualifier object per primitive, shared by all its aliases.
        // Keep this cell policy local; metadata/form type-set semantics are unchanged.
        if (!cellPrimitives.add(primitive))
            return "Duplicate cell valueType kind '" + kind + "' in type.types[" + i //$NON-NLS-1$ //$NON-NLS-2$
                + "] resolves to " + primitive + "; use each primitive kind only once " //$NON-NLS-1$ //$NON-NLS-2$
                + "(English/Russian aliases count as the same kind)."; //$NON-NLS-1$
        return null;
    }
}
