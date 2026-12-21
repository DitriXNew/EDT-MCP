/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_COMPARISON_ID;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_DECISIONS;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.WRITE_ONLY_PARAMETERS;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/** Rejects malformed or conflicting read and write arguments. */
final class MergeRulesArguments
{
    private MergeRulesArguments()
    {
    }

    /**
     * Refuses a write-only parameter that was SENT but holds nothing.
     *
     * <h2>Why a blank is not an omission here</h2>
     * Both of these parameters mean something DIFFERENT when they are absent, and in both
     * directions the difference is the whole call. Omitting {@link MergeRulesTool#KEY_BASED_ON} means "author a
     * fresh file"; omitting {@link MergeRulesTool#KEY_COMPARISON_ID} means "validate against whichever
     * comparison is running, and if none is, write the file NOT VALIDATED". {@link #isSet} reads
     * {@code ""} as absent, so a caller whose variable resolved to nothing got the OTHER call
     * silently: a fresh document where they meant to carry decisions forward, or an unvalidated
     * file where they meant a checked one. Neither said anything about it.
     * <p>
     * Judged on the RAW argument map, in schema order, so the refusal names the first parameter
     * the caller would find in the schema rather than whichever check happened to run first.
     * <p>
     * <b>The one shape this cannot see</b>, and it is the transport's rule for every tool rather
     * than a boundary drawn here: {@code ToolInvocation.extractToolParams} drops every
     * argument whose JSON value is null while building the map, so {@code basedOn: null} on the
     * wire arrives as no key at all and IS read as an omission. That is the right reading of an
     * explicit null for an optional parameter, and telling it from a real omission would mean
     * changing how arguments reach every tool. The blank STRING is the case worth catching,
     * because it is the one a caller sends believing they sent a value.
     *
     * @param params the call arguments, may be {@code null}
     * @return the refusal, or {@code null} when neither parameter was sent blank
     */
    static String blankWriteParameterRefusal(Map<String, String> params)
    {
        if (params == null)
        {
            return null;
        }
        if (params.containsKey(KEY_BASED_ON) && !isSet(params.get(KEY_BASED_ON)))
        {
            return ToolResult.error("Nothing was written: '" + KEY_BASED_ON //$NON-NLS-1$
                + "' was sent blank, and a blank path names no file. Pass the '<root>/<path>' of " //$NON-NLS-1$
                + "the rules file whose decisions this write should start from, or omit the " //$NON-NLS-1$
                + "parameter entirely to author a fresh file.").toJson(); //$NON-NLS-1$
        }
        if (params.containsKey(KEY_COMPARISON_ID) && !isSet(params.get(KEY_COMPARISON_ID)))
        {
            return ToolResult.error("Nothing was written: '" + KEY_COMPARISON_ID //$NON-NLS-1$
                + "' was sent blank, and a blank id names no comparison. Pass the " //$NON-NLS-1$
                + KEY_COMPARISON_ID + " that compare_configurations returned to validate against " //$NON-NLS-1$
                + "that comparison, or omit the parameter entirely - with no id this tool " //$NON-NLS-1$
                + "validates against whichever comparison is RUNNING when its tree is finished, " //$NON-NLS-1$
                + "and otherwise writes the file and reports it NOT VALIDATED.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    // ==================== read ====================

    /**
     * Refuses a {@code decisions} array that carries an element which is not a JSON object.
     *
     * <h2>Write mode alone asks this, and that is the division of labour</h2>
     * This sentence names the offending ELEMENT, so it is a statement about content and belongs
     * where content is being recorded. Read mode does not ask it: there the only question is
     * whether the parameter was supplied at all, which {@link #suppliedWriteOnlyParameters}
     * answers for all three write-only parameters at once. Read mode did route through here once,
     * and the effect was to narrow its question back to "an array holding a non-object", which
     * read an empty array, an object and a scalar as an absent parameter.
     *
     * @param params the call arguments
     * @return the rendered refusal, or {@code null} when every element is an object (or the value is
     *         not a parsable array at all, which the existing checks already report)
     */
    static String nonObjectDecisionRefusal(Map<String, String> params)
    {
        String raw = params == null ? null : params.get(KEY_DECISIONS);
        if (raw == null || !raw.trim().startsWith("[")) //$NON-NLS-1$
        {
            return null;
        }
        JsonArray array;
        try
        {
            JsonElement element = JsonParser.parseString(raw.trim());
            if (!element.isJsonArray())
            {
                return null;
            }
            array = element.getAsJsonArray();
        }
        catch (RuntimeException e)
        {
            return null;
        }
        for (int i = 0; i < array.size(); i++)
        {
            if (array.get(i).isJsonObject())
            {
                continue;
            }
            return ToolResult.error("Nothing was written: decision #" + (i + 1) + " in '" //$NON-NLS-1$ //$NON-NLS-2$
                + KEY_DECISIONS + "' is not an object. Each element is {path, rule} - for example " //$NON-NLS-1$
                + "{\"path\": [\"commonModules\", \"Main:Main:Main\"], \"rule\": \"GetFromOther\"}.") //$NON-NLS-1$
                .toJson();
        }
        return null;
    }

    static boolean isSet(String value)
    {
        return value != null && !value.isBlank();
    }

    /**
     * Names the write-only parameters this call SUPPLIED, in schema order, whatever they hold.
     * <p>
     * <b>Presence, and nothing about content.</b> {@link MergeRulesTool#MODE_READ} promises that a write-only
     * parameter is refused rather than ignored, and that promise is about supply. Asking what a
     * value HOLDS answers a different and narrower question, and every narrower answer this branch
     * has carried let some payload through as "absent": the extracted decision list read
     * {@code "decisions":[null]} as absent, write mode's malformed-element rule read an empty
     * array, an object and a scalar as absent, and {@link #isSet} reads {@code ""} as absent. A
     * caller who meant to write and picked the wrong mode then got a report that looked like a
     * result.
     * <p>
     * <b>Write mode is deliberately not routed through this.</b> Write mode has to say WHICH
     * element is unusable, and {@link #nonObjectDecisionRefusal} still says it; one presence test
     * answering for both modes would replace that sentence with this one.
     * <p>
     * <b>The one shape this cannot see.</b> The protocol layer builds the argument map from the
     * request and skips a JSON {@code null} value outright, so {@code "decisions": null} on the
     * wire arrives here as no key at all and is read as absent. That is the transport's rule for
     * every tool, not a boundary this tool draws. A key that IS present while holding a
     * {@code null} value - which only a direct caller can construct - is supply, and is named.
     *
     * @param params the call arguments, may be {@code null}
     * @return the supplied names joined by {@code ", "}, or {@code null} when none was supplied
     */
    static String suppliedWriteOnlyParameters(Map<String, String> params)
    {
        if (params == null)
        {
            return null;
        }
        List<String> supplied = new ArrayList<>();
        for (String name : WRITE_ONLY_PARAMETERS)
        {
            if (params.containsKey(name))
            {
                supplied.add(name);
            }
        }
        return supplied.isEmpty() ? null : String.join(", ", supplied); //$NON-NLS-1$
    }
}
