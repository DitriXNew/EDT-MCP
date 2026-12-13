/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

/** Descriptions used by type, bounds and enumeration diagnostics. */
final class ArgumentDiagnostics
{
    private ArgumentDiagnostics()
    {
    }

    static String expected(String path, String what, JsonElement value)
    {
        return path + " must be " + what + "; got " + describe(value) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static String describe(JsonElement value)
    {
        if (value.isJsonArray())
        {
            return "an array"; //$NON-NLS-1$
        }
        if (value.isJsonObject())
        {
            return "an object"; //$NON-NLS-1$
        }
        if (value.isJsonNull())
        {
            return "null"; //$NON-NLS-1$
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isString())
        {
            String text = primitive.getAsString();
            return "the string '" + (text.length() > 60 ? text.substring(0, 60) + "..." : text) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return primitive.isNumber() ? format(primitive.getAsDouble()) : primitive.getAsString();
    }

    static String format(double value)
    {
        return value == Math.rint(value) && Math.abs(value) < 1e15 ? Long.toString((long) value) : Double.toString(value);
    }
}
