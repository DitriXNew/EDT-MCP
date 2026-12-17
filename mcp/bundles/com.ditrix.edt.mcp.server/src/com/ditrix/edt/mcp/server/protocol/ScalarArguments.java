/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Validates scalar arguments, including top-level text coercions and numeric bounds. */
final class ScalarArguments
{
    private static final String GOT = "; got "; //$NON-NLS-1$

    private ScalarArguments()
    {
    }

    private static Number topLevelNumber(JsonElement value, boolean integral)
    {
        if (!value.isJsonPrimitive() || value.getAsJsonPrimitive().isBoolean())
        {
            return null;
        }
        String text = value.getAsString().trim();
        if (integral)
        {
            Long exact = JsonNumbers.parseIntegralLong(text);
            return exact != null ? exact : JsonNumbers.parseExactDecimalLong(text);
        }
        try
        {
            double d = Double.parseDouble(text);
            return Double.isFinite(d) ? Double.valueOf(d) : null;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static boolean topLevelBoolean(JsonElement value)
    {
        if (!value.isJsonPrimitive())
        {
            return false;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean())
        {
            return true;
        }
        if (primitive.isNumber())
        {
            double d = primitive.getAsDouble();
            return d == 0 || d == 1;
        }
        return Set.of("true", "false", "1", "0", "yes", "no")
            .contains(primitive.getAsString().trim().toLowerCase(Locale.ROOT));
    }

    static String checkNull(String path, JsonElement value, boolean topLevel)
    {
        return topLevel || value.isJsonNull() ? null : ArgumentDiagnostics.expected(path, "null", value);
    }

    static String checkString(String path, JsonObject schema, JsonElement value, List<String> problems)
    {
        if (!value.isJsonPrimitive())
        {
            return ArgumentDiagnostics.expected(path, "a string", value);
        }
        checkEnum(path, schema, value, problems);
        checkStringBounds(path, schema, value.getAsString(), problems);
        return null;
    }

    static String checkNumber(String path, String type, JsonObject schema, JsonElement value,
        List<String> problems)
    {
        boolean integral = ArgumentSchema.INTEGER_TYPE.equals(type);
        Number number = topLevelNumber(value, integral);
        if (number == null)
        {
            return ArgumentDiagnostics.expected(path, integral ? "an integer" : "a number", value);
        }
        checkEnum(path, schema, value, problems);
        checkNumberBounds(path, schema, number.doubleValue(), problems);
        return null;
    }

    static void checkEnum(String path, JsonObject schema, JsonElement value, List<String> problems)
    {
        JsonElement allowed = schema.get("enum"); //$NON-NLS-1$
        if (allowed == null || !allowed.isJsonArray() || !value.isJsonPrimitive())
        {
            return;
        }
        String text = value.getAsString().trim();
        List<String> names = new ArrayList<>();
        for (JsonElement option : allowed.getAsJsonArray())
        {
            if (!option.isJsonPrimitive())
            {
                return;
            }
            String candidate = option.getAsString();
            if (candidate.equalsIgnoreCase(text) || sameNumber(candidate, text))
            {
                return;
            }
            names.add("'" + candidate + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        problems.add(path + " must be one of " + String.join(", ", names) + GOT + ArgumentDiagnostics.describe(value) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static boolean sameNumber(String a, String b)
    {
        Long left = JsonNumbers.parseIntegralLong(a);
        return left != null && left.equals(JsonNumbers.parseIntegralLong(b));
    }

    private static void checkNumberBounds(String path, JsonObject schema, double value, List<String> problems)
    {
        JsonElement min = schema.get("minimum"); //$NON-NLS-1$
        JsonElement max = schema.get("maximum"); //$NON-NLS-1$
        if (min != null && min.isJsonPrimitive() && value < min.getAsDouble())
        {
            problems.add(path + " must be at least " + min.getAsString() + GOT + ArgumentDiagnostics.format(value) + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (max != null && max.isJsonPrimitive() && value > max.getAsDouble())
        {
            problems.add(path + " must be at most " + max.getAsString() + GOT + ArgumentDiagnostics.format(value) + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static void checkStringBounds(String path, JsonObject schema, String value, List<String> problems)
    {
        Integer min = ArgumentSchema.integer(schema, "minLength"); //$NON-NLS-1$
        if (min != null && value.length() < min)
        {
            problems.add(path + " must have at least " + min + " character(s)."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    static String checkBoolean(String path, JsonElement value, boolean topLevel)
    {
        boolean accepted;
        if (topLevel)
        {
            accepted = topLevelBoolean(value);
        }
        else
        {
            accepted = value.isJsonPrimitive() && (value.getAsJsonPrimitive().isBoolean()
                || "true".equalsIgnoreCase(value.getAsString().trim())
                || "false".equalsIgnoreCase(value.getAsString().trim()));
        }
        return accepted ? null : ArgumentDiagnostics.expected(path, "true or false", value);
    }
}
