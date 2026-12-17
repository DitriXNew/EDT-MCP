/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.Locale;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;

/**
 * JSON utility methods for parameter extraction and JSON building.
 * Uses shared Gson instance from {@link GsonProvider}.
 */
public final class JsonUtils
{
    private JsonUtils()
    {
        // Utility class
    }

    /** Returns the first unknown member, preserving input and accepted-member order in the error. */
    public static String unknownMemberError(JsonObject object, String where, String... accepted)
    {
        Set<String> allowed = new LinkedHashSet<>(Arrays.asList(accepted));
        for (String key : object.keySet())
        {
            if (!allowed.contains(key))
            {
                return "Unknown member '" + key + "' in " + where + ". Accepted members: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + String.join(", ", allowed) + ". Remove '" + key + "' or use one of them."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return null;
    }

    /**
     * Extracts a string argument from params map.
     * 
     * @param params the params map
     * @param argumentName the argument name to extract
     * @return value or null if not found
     */
    public static String extractStringArgument(Map<String, String> params, String argumentName)
    {
        if (params == null || argumentName == null)
        {
            return null;
        }
        return params.get(argumentName);
    }
    
    /**
     * Extracts a boolean argument from params map.
     *
     * @param params the params map
     * @param argumentName the argument name to extract
     * @param defaultValue the default value if not found or invalid
     * @return boolean value or default
     */
    public static boolean extractBooleanArgument(Map<String, String> params, String argumentName, boolean defaultValue)
    {
        Boolean value = parseBoolean(params == null || argumentName == null ? null : params.get(argumentName));
        return value == null ? defaultValue : value;
    }

    /** Accept the same boolean tokens, but reject a supplied invalid value. */
    public static boolean extractBooleanArgument(Map<String, String> params, String argumentName, boolean defaultValue, boolean strict)
    {
        if (!strict) { return extractBooleanArgument(params, argumentName, defaultValue); }
        if (params == null || !params.containsKey(argumentName)) { return defaultValue; }
        String raw = params.get(argumentName);
        Boolean value = parseBoolean(raw);
        if (value == null) {
            throw new IllegalArgumentException(argumentName + "='" + raw + "' is invalid; use true or false (1/0, yes/no).");
        }
        return value;
    }

    private static Boolean parseBoolean(String value)
    {
        if (value == null) { return null; } // NOSONAR null = absent or unrecognised token; callers apply the default or reject it
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> Boolean.TRUE;
            case "false", "0", "no" -> Boolean.FALSE;
            default -> null;
        };
    }
    /**
     * Extracts an integer argument from params map.
     * 
     * @param params the params map
     * @param argumentName the argument name to extract
     * @param defaultValue the default value if not found or invalid
     * @return integer value or default
     */
    public static int extractIntArgument(Map<String, String> params, String argumentName, int defaultValue)
    {
        if (params == null || argumentName == null)
        {
            return defaultValue;
        }
        
        String value = params.get(argumentName);
        if (value == null || value.isEmpty())
        {
            return defaultValue;
        }
        
        try
        {
            // Handle both "1" and "1.0" (Gson converts JSON numbers to Double.toString())
            // "1" and "1.0" → 1
            // "1.1" → defaultValue
            // "abc" → defaultValue
            double d = Double.parseDouble(value.trim());
            if (d != Math.floor(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE)
            {
                return defaultValue;
            }
            return (int) d;
        }
        catch (NumberFormatException e)
        {
            return defaultValue;
        }
    }

    /**
     * Shared required-argument guard. Returns a structured error payload
     * ({@code {"success":false,"error":"<name> is required"}}) when the named
     * argument is missing or blank, or {@code null} when it is present. Usage:
     * <pre>
     * String err = JsonUtils.requireArgument(params, "projectName");
     * if (err != null) return err;
     * </pre>
     * The error is recognised by the protocol's {@code isJsonErrorPayload}
     * diversion and delivered as a structured {@code isError} regardless of the
     * tool's normal response type, so this works for MARKDOWN/TEXT/JSON tools alike.
     *
     * @param params the params map
     * @param argumentName the required argument name
     * @return the error JSON to return, or {@code null} when the argument is present
     */
    public static String requireArgument(Map<String, String> params, String argumentName)
    {
        String value = extractStringArgument(params, argumentName);
        if (value == null || value.isEmpty())
        {
            return ToolResult.error(argumentName + " is required" + discoveryHint(argumentName)).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Returns an actionable {@code ". Use <tool> to ..."} discovery suffix for a small set of
     * canonical, ENUMERABLE parameter names, so a bare {@code "<name> is required"} error points the
     * caller at the tool that lists valid values; returns an empty string for any other name. Only
     * parameters whose valid values are discoverable via one specific tool are mapped - free-form
     * values (a query, an expression, a path) get no hint, since a wrong hint is worse than none.
     * The variadic {@link #requireArguments} inherits this automatically (it delegates here), and the
     * two-arg {@link #requireArgument(Map, String, String)} keeps its caller-supplied detail instead.
     *
     * @param argumentName the required-argument name (may be {@code null})
     * @return the discovery suffix (with a leading {@code ". "}) or {@code ""} when there is no
     *     unambiguous discovery source
     */
    private static String discoveryHint(String argumentName)
    {
        if (argumentName == null)
        {
            return ""; //$NON-NLS-1$
        }
        switch (argumentName)
        {
            case "projectName": //$NON-NLS-1$
                return ". Use list_projects to see available project names."; //$NON-NLS-1$
            case "modulePath": //$NON-NLS-1$
                return ". Use list_modules to find a module path in the project."; //$NON-NLS-1$
            case "methodName": //$NON-NLS-1$
                return ". Use get_module_structure to list the module's procedures and functions."; //$NON-NLS-1$
            case "objectFqn": //$NON-NLS-1$
                return ". Use get_metadata_objects to find an object's FQN."; //$NON-NLS-1$
            case "fqn": //$NON-NLS-1$
                return ". Use get_metadata_objects to find an object's FQN (e.g. Catalog.Products); for a" //$NON-NLS-1$
                    + " nested member append the member path (e.g. Catalog.Products.Attribute.Price)," //$NON-NLS-1$
                    + " whose names are listed by get_metadata_details."; //$NON-NLS-1$
            case "applicationId": //$NON-NLS-1$
                return ". Use get_applications to list available application IDs."; //$NON-NLS-1$
            case "launchConfigurationName": //$NON-NLS-1$
                return ". Use list_configurations to find available configuration names."; //$NON-NLS-1$
            default:
                return ""; //$NON-NLS-1$
        }
    }

    /**
     * Variant of {@link #requireArgument(Map, String)} for tools that append a
     * usage hint after the canonical "<name> is required" text. The {@code detail}
     * is concatenated VERBATIM (it must include its own leading separator, e.g.
     * ". Example: ..." or " (e.g. ...)"), so the produced message is identical to
     * the previous inline guard.
     *
     * @param params the params map
     * @param argumentName the required argument name
     * @param detail the exact suffix to append after "<name> is required" (may be empty)
     * @return the error JSON to return, or {@code null} when the argument is present
     */
    public static String requireArgument(Map<String, String> params, String argumentName, String detail)
    {
        String value = extractStringArgument(params, argumentName);
        if (value == null || value.isEmpty())
        {
            return ToolResult.error(argumentName + " is required" + (detail == null ? "" : detail)).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * Variadic form of {@link #requireArgument(Map, String)} for tools with
     * several required arguments. Checks the names in order and returns the
     * error for the FIRST missing/blank one (matching the behaviour of
     * sequential {@code requireArgument} guards), or {@code null} when all are
     * present. Usage:
     * <pre>
     * String err = JsonUtils.requireArguments(params, "projectName", "modulePath", "methodName");
     * if (err != null) return err;
     * </pre>
     *
     * @param params the params map
     * @param argumentNames the required argument names, in check order
     * @return the error JSON for the first missing argument, or {@code null} when all are present
     */
    public static String requireArguments(Map<String, String> params, String... argumentNames)
    {
        if (argumentNames == null)
        {
            return null;
        }
        for (String argumentName : argumentNames)
        {
            String err = requireArgument(params, argumentName);
            if (err != null)
            {
                return err;
            }
        }
        return null;
    }
}
