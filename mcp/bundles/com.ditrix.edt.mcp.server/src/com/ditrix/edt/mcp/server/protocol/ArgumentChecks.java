/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Traverses typed input values, preserving the distinction between top-level and nested inputs. */
final class ArgumentChecks
{
    private ArgumentChecks()
    {
    }

    static void checkTopLevel(String path, JsonObject schema, JsonElement value, List<String> problems)
    {
        boolean notText = !ArgumentSchema.declares(schema, ArgumentSchema.STRING);
        if (value.isJsonNull() || ArgumentSchema.isEmptyText(value) && (notText || schema.has("enum")) //$NON-NLS-1$
            || notText && value.isJsonPrimitive() && "null".equals(value.getAsString().trim())) //$NON-NLS-1$
        {
            return;
        }
        check(path, schema, value, problems, true);
    }

    private static void checkNested(String path, JsonObject schema, JsonElement value, List<String> problems)
    {
        if (ArgumentSchema.isEmptyText(value) && schema.has("enum")) //$NON-NLS-1$
        {
            return;
        }
        check(path, schema, value, problems, false);
    }

    private static void check(String path, JsonObject schema, JsonElement value, List<String> problems,
        boolean topLevel)
    {
        List<String> types = ArgumentSchema.nativeFirst(ArgumentSchema.types(schema), value);
        if (types.isEmpty())
        {
            ScalarArguments.checkEnum(path, schema, value, problems);
            return;
        }
        String first = null;
        for (String type : types)
        {
            String problem = checkType(path, type, schema, value, problems, topLevel);
            if (problem == null)
            {
                return;
            }
            if (first == null)
            {
                first = problem;
            }
        }
        problems.add(first);
    }

    private static String checkType(String path, String type, JsonObject schema, JsonElement value,
        List<String> problems, boolean topLevel)
    {
        return switch (type)
        {
            case "null" -> ScalarArguments.checkNull(path, value, topLevel);
            case ArgumentSchema.STRING -> ScalarArguments.checkString(path, schema, value, problems);
            case ArgumentSchema.INTEGER_TYPE, ArgumentSchema.NUMBER ->
                ScalarArguments.checkNumber(path, type, schema, value, problems);
            case ArgumentSchema.BOOLEAN -> ScalarArguments.checkBoolean(path, value, topLevel);
            case ArgumentSchema.ARRAY -> arrayProblem(path, schema, value, problems, topLevel);
            case ArgumentSchema.OBJECT_TYPE -> objectProblem(path, schema, value, problems, topLevel);
            default -> null;
        };
    }

    private static String objectProblem(String path, JsonObject schema, JsonElement raw, List<String> problems,
        boolean topLevel)
    {
        JsonElement value = topLevel ? ArgumentSchema.decodeJsonText(raw) : raw;
        if (value == null || !value.isJsonObject())
        {
            return ArgumentDiagnostics.expected(path, ("an object " + ArgumentSchema.shape(schema)).trim(), value);
        }
        ArgumentContainers.checkObject(path, schema, value.getAsJsonObject(), problems, ArgumentChecks::checkNested);
        return null;
    }

    private static String arrayProblem(String path, JsonObject schema, JsonElement value, List<String> problems,
        boolean topLevel)
    {
        JsonElement decoded = topLevel ? ArgumentSchema.decodeJsonText(value) : value;
        if (decoded != null && decoded.isJsonArray())
        {
            ArgumentContainers.checkArray(path, schema, decoded.getAsJsonArray(), problems, ArgumentChecks::checkNested);
            return null;
        }
        if (!topLevel)
        {
            return ArgumentDiagnostics.expected(path, "an array", value);
        }
        JsonObject items = ArgumentSchema.object(schema, ArgumentSchema.ITEMS);
        List<String> types = items == null ? List.of() : ArgumentSchema.types(items);
        boolean scalarItems = !types.contains(ArgumentSchema.OBJECT_TYPE) && !types.contains(ArgumentSchema.ARRAY);
        if (value.isJsonPrimitive() && scalarItems)
        {
            return null;
        }
        return ArgumentDiagnostics.expected(path, scalarItems ? "an array" : "an array of " + ArgumentSchema.shape(items) + "objects", value); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
