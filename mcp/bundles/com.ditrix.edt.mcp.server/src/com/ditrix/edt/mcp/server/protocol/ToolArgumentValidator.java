/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Checks tools/call arguments against the tool's declared {@code inputSchema} before the tool runs.
 *
 * <p>Top-level arguments keep the leniency the tools' readers ({@link JsonUtils}) always had: a numeric
 * or boolean value may arrive as text, {@code "yes"}/{@code "no"}/{@code 1}/{@code 0} are booleans, an
 * {@code array<string>} may be comma-separated text, an array or object may arrive JSON-encoded, an empty
 * string (also for an enum), the text {@code "null"} for a non-string or JSON {@code null} means "omitted",
 * and missing top-level arguments are left to the tool. Unknown top-level arguments are not this class's
 * concern: {@code UnknownArguments} refuses them for a tool that is not read-only and names them in the answer
 * of a read-only one (#1137). A few parameters deliberately take more than their schema says; {@link #FREE_VALUE} and
 * {@link #EXTRA_ENUM_VALUES} name them. What is refused is a value a reader would
 * silently drop or replace: non-numeric text for an integer, an unrecognised boolean, a value outside an
 * enum, a scalar where an array or object is declared.</p>
 *
 * <p>Inside an array item or object member the JSON form is checked as declared: {@code required},
 * {@code additionalProperties: false}, nested types (numbers and {@code "true"/"false"} may still be
 * text), enums, bounds. Keywords it does not know are ignored, so an unknown construct never refuses.</p>
 */
public final class ToolArgumentValidator
{
    /** How many violations one refusal lists. */
    static final int MAX_REPORTED = 8;

    /** The head of a refusal: a format of the tool's name. The e2e reads it from here. */
    static final String INVALID_ARGUMENTS = "Invalid arguments for '%s'. " + McpConstants.NOTHING_RAN; //$NON-NLS-1$

    private static final int MAX_CACHED_SCHEMAS = 512;

    private static final Map<String, JsonObject> SCHEMAS = new ConcurrentHashMap<>();

    /**
     * {@code tool.parameter}s that are not checked: a documented fallback for any value, or a string
     * parameter that also parses a JSON number, array or object.
     */
    static final Set<String> FREE_VALUE = Set.of(
        "get_module_structure.responseFormat", //$NON-NLS-1$
        "get_platform_documentation.responseFormat", //$NON-NLS-1$
        "get_platform_documentation.language", //$NON-NLS-1$
        "get_project_errors.responseFormat", //$NON-NLS-1$
        "list_projects.format", //$NON-NLS-1$
        "rename_metadata_object.disableIndices", //$NON-NLS-1$
        "project_checks.changes", //$NON-NLS-1$
        // Checked by the tool itself with a more specific refusal than a type or enum message:
        // per-operation reason codes, "reported only" relation kinds, the port range.
        "delete_metadata.operations", //$NON-NLS-1$
        "clone_metadata_object.transfer", //$NON-NLS-1$
        "launch.automatedTestingPort", //$NON-NLS-1$
        "create_launch_config.automatedTestingPort", //$NON-NLS-1$
        "ask_workmate.workmateArgs"); //$NON-NLS-1$

    /**
     * Parameters whose declared bounds inform the client while the tool refuses an out-of-range value itself,
     * naming the default and how to return at once. Their type is still checked here.
     */
    static final Set<String> TOOL_CHECKED_BOUNDS = Set.of("waitSeconds"); //$NON-NLS-1$

    /** Aliases a tool accepts besides its declared enum, lower-cased, by {@code tool.parameter}. */
    static final Map<String, Set<String>> EXTRA_ENUM_VALUES = Map.of(
        "create_metadata.callType", Set.of("override"), //$NON-NLS-1$ //$NON-NLS-2$
        // The deprecated whole-module overwrite (#1430): off, it leaves the enum, and the tool answers it itself.
        "write_module_source.mode", Set.of("replace"), //$NON-NLS-1$ //$NON-NLS-2$
        "step.kind", Set.of("return"), //$NON-NLS-1$ //$NON-NLS-2$
        "list_configurations.type", Set.of("runtime", "runtimeclient")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private ToolArgumentValidator()
    {
    }

    /**
     * Validates {@code arguments} against {@code inputSchema}.
     *
     * @param toolName the tool name, for the message
     * @param inputSchema the tool's input schema JSON (may be {@code null} or unparseable: nothing is checked)
     * @param arguments the raw tools/call arguments (may be {@code null})
     * @return the refusal message, or {@code null} when the arguments are acceptable
     */
    public static String validate(String toolName, String inputSchema, Map<String, Object> arguments)
    {
        if (arguments == null || arguments.isEmpty())
        {
            return null;
        }
        JsonObject schema = parse(inputSchema);
        JsonObject properties = schema == null ? null : ArgumentSchema.object(schema, ArgumentSchema.PROPERTIES);
        if (properties == null)
        {
            return null;
        }
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Object> entry : arguments.entrySet())
        {
            String key = toolName + "." + entry.getKey(); //$NON-NLS-1$
            JsonObject declared = ArgumentSchema.object(properties, entry.getKey());
            if (declared == null || bypassValidation(key, entry.getValue()))
            {
                continue;
            }
            if (TOOL_CHECKED_BOUNDS.contains(entry.getKey()))
            {
                declared = withoutBounds(declared);
            }
            ArgumentChecks.checkTopLevel(entry.getKey(), declared, GsonProvider.get().toJsonTree(entry.getValue()), problems);
        }
        return problems.isEmpty() ? null : message(toolName, problems);
    }

    private static JsonObject withoutBounds(JsonObject declared)
    {
        if (!declared.has("minimum") && !declared.has("maximum")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return declared;
        }
        JsonObject copy = declared.deepCopy();
        copy.remove("minimum"); //$NON-NLS-1$
        copy.remove("maximum"); //$NON-NLS-1$
        return copy;
    }

    private static boolean bypassValidation(String key, Object value)
    {
        return value == null || FREE_VALUE.contains(key) || isAlias(key, value);
    }

    private static boolean isAlias(String key, Object value)
    {
        Set<String> aliases = EXTRA_ENUM_VALUES.get(key);
        return aliases != null && value instanceof String
            && aliases.contains(((String) value).trim().toLowerCase(Locale.ROOT));
    }

    private static String message(String toolName, List<String> problems)
    {
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, INVALID_ARGUMENTS, toolName));
        int shown = Math.min(problems.size(), MAX_REPORTED);
        for (int i = 0; i < shown; i++)
        {
            sb.append("\n- ").append(problems.get(i)); //$NON-NLS-1$
        }
        if (problems.size() > shown)
        {
            sb.append("\n- ... and ").append(problems.size() - shown).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append("\nFix the values to match the tool's inputSchema and call again.").toString(); //$NON-NLS-1$
    }

    private static JsonObject parse(String inputSchema)
    {
        if (inputSchema == null || inputSchema.isBlank())
        {
            return null;
        }
        JsonObject cached = SCHEMAS.get(inputSchema);
        if (cached != null)
        {
            return cached;
        }
        try
        {
            JsonElement element = JsonParser.parseString(inputSchema);
            if (!element.isJsonObject())
            {
                return null;
            }
            if (SCHEMAS.size() >= MAX_CACHED_SCHEMAS)
            {
                SCHEMAS.clear();
            }
            SCHEMAS.put(inputSchema, element.getAsJsonObject());
            return element.getAsJsonObject();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
