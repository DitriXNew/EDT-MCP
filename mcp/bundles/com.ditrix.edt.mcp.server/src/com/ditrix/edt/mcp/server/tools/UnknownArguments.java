/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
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
 * ({@link #refusal}); the message names the key, the closest declared parameter and every declared parameter.
 * So is any tool given a {@linkplain RetiredPathArguments retired path parameter}, and an {@link ActiveEditorFallback}
 * tool called without {@code fqn} ({@link #refuses}).</li>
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

    /**
     * {@code tool.parameter}s a tool reads only to refuse with its own advice, or that a setting withdraws from the
     * schema while the tool still answers them (#1430: the whole-module overwrite's guards); the parity test names
     * the same.
     */
    static final Set<String> RETIRED = Set.of("modify_metadata.template", //$NON-NLS-1$
        "write_module_source.overwrite", "write_module_source.expectedSource"); //$NON-NLS-1$ //$NON-NLS-2$

    /** JSON member of an answer that lists the ignored keys. */
    public static final String MEMBER = "ignoredArguments"; //$NON-NLS-1$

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
        Set<String> declared = ToolInputSchema.declared(inputSchema);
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
     * Whether a call with these unknown arguments is refused before the tool runs rather than run with them ignored.
     *
     * @param tool the tool
     * @param unknown the keys {@link #find} returned
     * @param arguments the raw tools/call arguments (may be {@code null})
     * @return {@code true} when the call must not run
     */
    public static boolean refuses(IMcpTool tool, List<String> unknown, Map<String, Object> arguments)
    {
        if (unknown.isEmpty())
        {
            return false;
        }
        if (!isReadOnly(tool) || RetiredPathArguments.anyIn(unknown))
        {
            return true;
        }
        // Without fqn the tool reads whatever editor is active, not the object the caller meant.
        Object fqn = arguments != null ? arguments.get(McpKeys.FQN) : null;
        return tool instanceof ActiveEditorFallback && !(fqn instanceof String text && !text.isEmpty());
    }

    /**
     * The refusal for a call {@link #refuses} stops; a retired path parameter adds the address advice.
     *
     * @param toolName the tool name
     * @param inputSchema the tool's input schema JSON
     * @param unknown the keys {@link #find} returned (not empty)
     * @return the refusal text
     */
    public static String refusal(String toolName, String inputSchema, List<String> unknown)
    {
        Set<String> declared = ToolInputSchema.declared(inputSchema);
        StringBuilder sb = new StringBuilder("Unknown argument"); //$NON-NLS-1$
        sb.append(unknown.size() > 1 ? "s " : " ").append(quoted(unknown)).append(" for '").append(toolName) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append("'. ").append(McpConstants.NOTHING_RAN); //$NON-NLS-1$
        for (Map.Entry<String, String> hint : ArgumentSuggestions.closest(unknown, declared).entrySet())
        {
            sb.append(" Did you mean '").append(hint.getValue()).append("' for '").append(hint.getKey()).append("'?"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        sb.append(" Accepted top-level parameters: ").append(declared.isEmpty() ? "(none)" : String.join(", ", declared)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(". Remove the unknown argument").append(unknown.size() > 1 ? "s" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(" or fix the name and call again."); //$NON-NLS-1$
        if (RetiredPathArguments.anyIn(unknown))
        {
            sb.append(RetiredPathArguments.ADVICE);
        }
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
        for (Map.Entry<String, String> hint : ArgumentSuggestions.closest(unknown, ToolInputSchema.declared(inputSchema)).entrySet())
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
}
