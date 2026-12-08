/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What a tools/call does with a top-level argument the tool's {@code inputSchema} does not declare (a typo such as
 * {@code ful} for {@code full}, {@code locaton} for {@code location}): the tool's reader would never see it, so the
 * call would run with a default in place of what the caller meant.
 *
 * <ul>
 * <li>A tool that is not read-only ({@link #isReadOnly}) is refused before anything runs
 * ({@link #refusal}); the message names the key, the closest declared parameter and every declared parameter.</li>
 * <li>A read-only tool runs, and its answer carries the keys it ignored: an {@code ignoredArguments} array in a
 * JSON answer (JSON output schemas declare no {@code additionalProperties: false}, as for {@code userSignal}), a
 * warning line at the start of a text, Markdown or YAML answer (an oversized answer is cut at its end, so the
 * warning must not sit there).</li>
 * </ul>
 *
 * <p>Not unknown: {@link #RESERVED} (MCP reserves {@code _meta}) and {@link #RETIRED}, a key a tool still reads only
 * to refuse it with its own migration advice.</p>
 */
public final class UnknownArguments
{
    /** Keys the protocol or a client may add to any call. */
    static final Set<String> RESERVED = Set.of("_meta"); //$NON-NLS-1$

    /** {@code tool.parameter}s a tool reads only to refuse with its own advice; the parity test names the same. */
    static final Set<String> RETIRED = Set.of("modify_metadata.template"); //$NON-NLS-1$

    /** JSON member of an answer that lists the ignored keys. */
    public static final String MEMBER = "ignoredArguments"; //$NON-NLS-1$

    /** A suggestion is offered when the key is this many edits (or fewer) from a declared parameter. */
    private static final int MAX_EDITS = 2;

    private UnknownArguments()
    {
    }

    /**
     * The top-level keys of {@code arguments} that {@code inputSchema} does not declare, in argument order.
     *
     * @param toolName the tool name
     * @param inputSchema the tool's input schema JSON; an unparseable or property-less schema declares nothing to
     *            check against, so nothing is unknown
     * @param arguments the raw tools/call arguments (may be {@code null})
     * @return the unknown keys, never {@code null}
     */
    public static List<String> find(String toolName, String inputSchema, Map<String, Object> arguments)
    {
        List<String> unknown = new ArrayList<>();
        Set<String> declared = declared(inputSchema);
        if (arguments == null || declared == null)
        {
            return unknown;
        }
        for (String key : arguments.keySet())
        {
            if (!declared.contains(key) && !RESERVED.contains(key) && !RETIRED.contains(toolName + "." + key)) //$NON-NLS-1$
            {
                unknown.add(key);
            }
        }
        return unknown;
    }

    /**
     * Whether the tool is published as read-only: its own annotations, else the central classifier's.
     *
     * @param tool the tool
     * @return {@code true} only for an explicit {@code readOnlyHint: true}
     */
    public static boolean isReadOnly(IMcpTool tool)
    {
        ToolAnnotations annotations = tool.getAnnotations() != null ? tool.getAnnotations()
            : ToolAnnotationClassifier.classify(tool.getName());
        return Boolean.TRUE.equals(annotations.getReadOnlyHint());
    }

    /**
     * The refusal for a call that is not read-only.
     *
     * @param toolName the tool name
     * @param inputSchema the tool's input schema JSON
     * @param unknown the keys {@link #find} returned (not empty)
     * @return the refusal text
     */
    public static String refusal(String toolName, String inputSchema, List<String> unknown)
    {
        Set<String> declared = declared(inputSchema);
        StringBuilder sb = new StringBuilder("Unknown argument"); //$NON-NLS-1$
        sb.append(unknown.size() > 1 ? "s " : " ").append(quoted(unknown)).append(" for '").append(toolName) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append("'. ").append(McpConstants.NOTHING_RAN); //$NON-NLS-1$
        for (Map.Entry<String, String> hint : suggestions(unknown, declared).entrySet())
        {
            sb.append(" Did you mean '").append(hint.getValue()).append("' for '").append(hint.getKey()).append("'?"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        sb.append(" Accepted top-level parameters: ").append(declared.isEmpty() ? "(none)" : String.join(", ", declared)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(". Remove the unknown argument").append(unknown.size() > 1 ? "s" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(" or fix the name and call again."); //$NON-NLS-1$
        return sb.toString();
    }

    /**
     * Adds the ignored keys to a read-only tool's answer.
     *
     * @param result the tool's answer
     * @param type how the answer is delivered
     * @param toolName the tool name
     * @param inputSchema the tool's input schema JSON
     * @param unknown the keys {@link #find} returned (not empty)
     * @return the answer with the keys named; unchanged for an image, which has nowhere to carry them
     */
    public static String annotate(String result, IMcpTool.ResponseType type, String toolName, String inputSchema,
        List<String> unknown)
    {
        if (result == null || type == IMcpTool.ResponseType.IMAGE)
        {
            return result;
        }
        if (type == IMcpTool.ResponseType.JSON || ToolResult.isErrorPayload(result) || isJsonObject(result))
        {
            return addMember(result, unknown);
        }
        // First, not last: the handler cuts an oversized answer at its end, and the warning must survive the cut.
        String warning = warning(toolName, inputSchema, unknown);
        return type == IMcpTool.ResponseType.YAML ? "# WARNING: " + warning + "\n" + result //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : "**Warning:** " + warning + "\n\n---\n\n" + result; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static String warning(String toolName, String inputSchema, List<String> unknown)
    {
        StringBuilder sb = new StringBuilder("Ignored argument").append(unknown.size() > 1 ? "s " : " ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(quoted(unknown)).append(": not a parameter of '").append(toolName).append("', so the result is "); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("computed without ").append(unknown.size() > 1 ? "them." : "it."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (Map.Entry<String, String> hint : suggestions(unknown, declared(inputSchema)).entrySet())
        {
            sb.append(" Did you mean '").append(hint.getValue()).append("' for '").append(hint.getKey()).append("'?"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return sb.toString();
    }

    /** A Markdown or text tool can still answer with a JSON object (a success payload); it carries the member. */
    private static boolean isJsonObject(String result)
    {
        if (!result.stripLeading().startsWith("{")) //$NON-NLS-1$
        {
            return false;
        }
        try
        {
            return JsonParser.parseString(result).isJsonObject();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    private static String addMember(String result, List<String> unknown)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(result);
            if (!parsed.isJsonObject())
            {
                return result;
            }
            JsonObject object = parsed.getAsJsonObject();
            JsonArray names = new JsonArray();
            unknown.forEach(names::add);
            object.add(MEMBER, names);
            return GsonProvider.toJson(object);
        }
        catch (RuntimeException e)
        {
            return result;
        }
    }

    private static String quoted(List<String> keys)
    {
        List<String> quoted = new ArrayList<>();
        for (String key : keys)
        {
            quoted.add("'" + key + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return String.join(", ", quoted); //$NON-NLS-1$
    }

    /** Unknown key to the closest declared parameter within {@link #MAX_EDITS}, case-insensitively. */
    private static Map<String, String> suggestions(List<String> unknown, Set<String> declared)
    {
        Map<String, String> hints = new LinkedHashMap<>();
        for (String key : unknown)
        {
            String best = null;
            int bestDistance = MAX_EDITS + 1;
            for (String candidate : declared)
            {
                int distance = distance(key.toLowerCase(Locale.ROOT), candidate.toLowerCase(Locale.ROOT));
                if (distance < bestDistance)
                {
                    best = candidate;
                    bestDistance = distance;
                }
            }
            if (best != null)
            {
                hints.put(key, best);
            }
        }
        return hints;
    }

    private static int distance(String a, String b)
    {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
        {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++)
            {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    /** The declared top-level parameter names in schema order, or {@code null} when the schema declares none to check. */
    private static Set<String> declared(String inputSchema)
    {
        try
        {
            JsonElement schema = inputSchema == null ? null : JsonParser.parseString(inputSchema);
            if (schema == null || !schema.isJsonObject() || !schema.getAsJsonObject().has("properties") //$NON-NLS-1$
                || !schema.getAsJsonObject().get("properties").isJsonObject()) //$NON-NLS-1$
            {
                return null;
            }
            JsonObject root = schema.getAsJsonObject();
            JsonElement open = root.get("additionalProperties"); //$NON-NLS-1$
            if (open != null && (open.isJsonObject() || open.isJsonPrimitive() && open.getAsBoolean()))
            {
                return null;
            }
            return new LinkedHashSet<>(root.getAsJsonObject("properties").keySet()); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
