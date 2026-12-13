/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_CHART;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_CONDITIONAL_APPEARANCE;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_DATA_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_FILTER;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_GROUPING;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_ORDER;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_OUTPUT_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_SELECTION;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_TABLE;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_USER_FIELD;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_USER_SETTINGS;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.TYPE_VARIANT;

import com.google.gson.JsonObject;

/** Selects the typed settings branches of a schema or dynamic-list write. */
public final class DcsSettingsInput
{
    private DcsSettingsInput()
    {
        // Utility class
    }

    /** Whether {@code type} is one of the supported settings types. */
    public static boolean supports(String type)
    {
        return TYPE_VARIANT.equals(type) || TYPE_GROUPING.equals(type) || TYPE_SELECTION.equals(type)
            || TYPE_FILTER.equals(type) || TYPE_DATA_PARAMETER.equals(type) || TYPE_ORDER.equals(type)
            || TYPE_CONDITIONAL_APPEARANCE.equals(type) || TYPE_TABLE.equals(type)
            || TYPE_CHART.equals(type) || TYPE_USER_FIELD.equals(type) || TYPE_OUTPUT_PARAMETER.equals(type)
            || TYPE_USER_SETTINGS.equals(type);
    }

    /** Extracts the settings members accepted in a root {@code type=schema} body. */
    public static JsonObject schemaMembers(JsonObject body)
    {
        JsonObject result = new JsonObject();
        copyMember(body, result, "defaultSettings"); //$NON-NLS-1$
        copyMember(body, result, "variants"); //$NON-NLS-1$
        return result;
    }

    /** Extracts the shared settings member accepted in a root {@code type=dynamicList} body. */
    public static JsonObject dynamicListMembers(JsonObject body)
    {
        JsonObject result = new JsonObject();
        copyMember(body, result, "listSettings"); //$NON-NLS-1$
        return result;
    }

    private static void copyMember(JsonObject source, JsonObject target, String member)
    {
        if (source != null && source.has(member))
        {
            target.add(member, source.get(member).deepCopy());
        }
    }
}
