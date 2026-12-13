/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Builds YAXUnit parameter documents and test filters. */
final class YaxunitParameters
{
    private YaxunitParameters() { }

    /**
     * Builds the xUnitParams.json content.
     *
     * <p>Each filter family is written only when it is non-empty. That is not a micro-optimization:
     * YAXUnit decides whether a family filters at all by whether its list is filled
     * ({@code ЗначениеЗаполнено}), so an empty list and an absent key mean the same thing to the
     * framework — "do not filter on this" — and writing an empty array would be a promise the
     * framework does not keep.
     *
     * <p>"Non-empty" is decided on the raw comma-string, not on the parsed list, so one input
     * does still write {@code []}: a value made only of separators ({@code ","}). Left as is —
     * the file it produces is what {@link YaxunitRunKey#filterKeyPart} keys on, and the two must agree.
     *
     * <p>Package-private and static so the generated filter can be asserted directly; this is the
     * method both the RUN and the DEBUG path call, and it reads the filter families off the request
     * so neither path can pass a subset of them.
     *
     * @param reportPath absolute path of the JUnit XML the run must write
     * @param req the request carrying the filter families
     * @return the serialized parameters file content
     */
    static String buildParamsJson(String reportPath, RunRequest req)
    {
        String extensions = req.extensions;
        String modules = req.modules;
        String tests = req.tests;
        String tags = req.tags;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("reportPath", reportPath); //$NON-NLS-1$
        params.put("reportFormat", "jUnit"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("closeAfterTests", true); //$NON-NLS-1$

        Map<String, Object> filter = new LinkedHashMap<>();
        boolean hasFilter = false;

        if (extensions != null && !extensions.isEmpty())
        {
            filter.put(RunYaxunitTestsTool.KEY_EXTENSIONS, splitToList(extensions));
            hasFilter = true;
        }

        if (modules != null && !modules.isEmpty())
        {
            filter.put(RunYaxunitTestsTool.KEY_MODULES, splitToList(modules));
            hasFilter = true;
        }

        if (tests != null && !tests.isEmpty())
        {
            filter.put(RunYaxunitTestsTool.KEY_TESTS, splitToList(tests));
            hasFilter = true;
        }

        return appendFilterParameters(tags, params, filter, hasFilter);
    }

    private static String appendFilterParameters(String tags, Map<String, Object> params,
        Map<String, Object> filter, boolean hasFilter)
    {
        if (tags != null && !tags.isEmpty())
        {
            filter.put(RunYaxunitTestsTool.KEY_TAGS, splitToList(tags));
            hasFilter = true;
        }

        if (hasFilter)
        {
            params.put("filter", filter); //$NON-NLS-1$
        }

        // Keep the file readable when the engine assumes an ANSI code page, without adding a BOM.
        String json = GsonProvider.toJson(params);
        StringBuilder ascii = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++)
        {
            char ch = json.charAt(i);
            if (ch > 0x7F)
            {
                ascii.append(String.format("\\u%04x", (int) ch)); //$NON-NLS-1$
            }
            else
            {
                ascii.append(ch);
            }
        }
        return ascii.toString();
    }

    /**
     * Splits a comma-separated string into a list.
     */
    static List<String> splitToList(String value)
    {
        List<String> result = new ArrayList<>();
        for (String part : value.split(",")) //$NON-NLS-1$
        {
            String trimmed = part.trim();
            if (!trimmed.isEmpty())
            {
                result.add(trimmed);
            }
        }
        return result;
    }

    /**
     * Joins a list-valued argument back to the canonical comma-separated string used
     * internally (filter, run key, retry). Returns {@code null} when the list is
     * null/empty so the existing "no filter" branches keep working unchanged.
     */
    static String joinList(List<String> values)
    {
        return (values == null || values.isEmpty()) ? null : String.join(",", values); //$NON-NLS-1$
    }
}
