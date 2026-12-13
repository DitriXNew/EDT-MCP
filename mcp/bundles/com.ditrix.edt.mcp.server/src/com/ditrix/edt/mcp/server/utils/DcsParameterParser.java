/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsDataSetParser.ERR_NEEDS_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsFieldParser.TitleResult;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.notAnObjectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.objectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ParameterPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.enumTokens;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.resolveEnum;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterUse;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses parameter names, type declarations and presentation into detached plans. */
final class DcsParameterParser
{
    private DcsParameterParser() {}

    private static final String ERR_PARAMETER = "A parameter ("; //$NON-NLS-1$
    static String parseParameters(JsonObject spec, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages)
    {
        List<JsonObject> entries = objectArray(spec, KEY_PARAMETERS);
        if (entries == null)
        {
            return notAnObjectArray(KEY_PARAMETERS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseParameter(entries.get(i), i, plan, languages);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    /**
     * Parses + validates one {@code parameters[index]} entry (name, optional {@code valueType} object,
     * optional title, optional {@code use} enum) into a {@link ParameterPlan}, or a ready error.
     */
    private static String parseParameter(JsonObject entry, int index, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages)
    {
        String where = KEY_PARAMETERS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String unknown = JsonUtils.unknownMemberError(entry, where, KEY_NAME, KEY_VALUE_TYPE, KEY_TITLE, KEY_USE,
            KEY_VALUES, KEY_AVAILABLE_VALUES, KEY_EXPRESSION, KEY_USE_RESTRICTION_FLAG,
            KEY_VALUE_LIST_ALLOWED, KEY_AVAILABLE_AS_FIELD, KEY_DENY_INCOMPLETE_VALUES,
            KEY_FUNCTIONAL_OPTIONS_PARAMETER, KEY_INPUT_PARAMETERS);
        if (unknown != null)
        {
            return unknown;
        }
        String stringError = stringMembersError(entry, "A parameter", where, KEY_NAME, KEY_USE); //$NON-NLS-1$
        if (stringError != null) return stringError;
        String name = nonEmptyString(entry, KEY_NAME);
        if (name == null)
        {
            return ERR_PARAMETER + where + ERR_NEEDS_NAME;
        }
        return appendParameter(entry, where, plan, name, languages);
    }

    private static String appendParameter(JsonObject entry, String where, DcsSchemaPlan plan, String name,
        DcsPresentationParser.LanguageContext languages)
    {
        JsonElement valueTypeSpec = null;
        if (entry.has(KEY_VALUE_TYPE) && !entry.get(KEY_VALUE_TYPE).isJsonNull())
        {
            valueTypeSpec = entry.get(KEY_VALUE_TYPE);
            if (!valueTypeSpec.isJsonObject())
            {
                return ERR_PARAMETER + where + ") 'valueType' must be an object like " //$NON-NLS-1$
                    + "{types:[{kind:'String'}]}."; //$NON-NLS-1$
            }
        }
        TitleResult title = DcsFieldParser.parseTitle(entry, where, languages);
        if (title.error != null)
        {
            return title.error;
        }
        DataCompositionParameterUse use = null;
        if (entry.has(KEY_USE) && !entry.get(KEY_USE).isJsonNull())
        {
            use = resolveEnum(DataCompositionParameterUse.values(), stringMember(entry, KEY_USE));
            if (use == null)
            {
                return ERR_PARAMETER + where + ") 'use' must be one of " //$NON-NLS-1$
                    + enumTokens(DataCompositionParameterUse.values()) + "; got '" //$NON-NLS-1$
                    + stringMember(entry, KEY_USE) + "'."; //$NON-NLS-1$
            }
        }
        plan.parameters.add(new ParameterPlan(name, valueTypeSpec, title.plan, use, entry.deepCopy()));
        return null;
    }
}
