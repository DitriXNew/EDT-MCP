/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.isStringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.objectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetLinkPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.boolMember;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Validates link conditions and appends the link plans in request order. */
final class DcsDataSetLinkParser
{
    private static final String DATA_SET_LINK = "Data-set link '"; //$NON-NLS-1$
    private static final String MEMBER = "' member '"; //$NON-NLS-1$

    private DcsDataSetLinkParser() {}

    static String parseDataSetLinks(JsonObject spec, DcsSchemaPlan plan)
    {
        List<JsonObject> entries = objectArray(spec, KEY_DATA_SET_LINKS);
        if (entries == null) return "'dataSetLinks' must be an array of objects."; //$NON-NLS-1$
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = KEY_DATA_SET_LINKS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String linkError = parseDataSetLink(plan, entry, where);
            if (linkError != null) return linkError;
        }
        return null;
    }

    private static String validateLinkCondition(JsonObject entry, String where)
    {
        for (String member : new String[] {KEY_PARAMETER, KEY_LINK_CONDITION_EXPRESSION,
            KEY_LINK_CONDITION, KEY_START_EXPRESSION})
        {
            if (entry.has(member) && !entry.get(member).isJsonNull()
                && !isStringMember(entry, member))
            {
                return DATA_SET_LINK + where + MEMBER + member
                    + "' must be a string or null."; //$NON-NLS-1$
            }
        }
        if (entry.has(KEY_LINK_CONDITION_EXPRESSION) && entry.has(KEY_LINK_CONDITION)
            && !java.util.Objects.equals(stringMember(entry, KEY_LINK_CONDITION_EXPRESSION),
                stringMember(entry, KEY_LINK_CONDITION)))
        {
            return DATA_SET_LINK + where + "' supplies both canonical '" //$NON-NLS-1$
                + KEY_LINK_CONDITION_EXPRESSION + "' and legacy '" + KEY_LINK_CONDITION //$NON-NLS-1$
                + "' with different values. Keep only the canonical member."; //$NON-NLS-1$
        }
        return null;
    }

    private static String appendDataSetLink(DcsSchemaPlan plan, JsonObject entry, String where, String source,
        String destination, String sourceExpression, String destinationExpression)
    {
        Boolean parameterListAllowed = boolMember(entry, KEY_PARAMETER_LIST_ALLOWED);
        if (entry.has(KEY_PARAMETER_LIST_ALLOWED) && parameterListAllowed == null)
        {
            return DATA_SET_LINK + where + MEMBER + KEY_PARAMETER_LIST_ALLOWED
                + "' must be true or false."; //$NON-NLS-1$
        }
        Boolean required = boolMember(entry, KEY_REQUIRED);
        if (entry.has(KEY_REQUIRED) && required == null)
        {
            return DATA_SET_LINK + where + MEMBER + KEY_REQUIRED
                + "' must be true or false."; //$NON-NLS-1$
        }
        String conditionError = validateLinkCondition(entry, where);
        if (conditionError != null) return conditionError;
        String linkCondition = stringMember(entry, KEY_LINK_CONDITION_EXPRESSION);
        if (linkCondition == null) linkCondition = stringMember(entry, KEY_LINK_CONDITION);
        plan.dataSetLinks.add(new DataSetLinkPlan(source, destination, sourceExpression,
            destinationExpression, stringMember(entry, KEY_PARAMETER),
            parameterListAllowed, linkCondition,
            stringMember(entry, KEY_START_EXPRESSION), required));
        return null;
    }

    private static String parseDataSetLink(DcsSchemaPlan plan, JsonObject entry, String where)
    {
        String unknown = JsonUtils.unknownMemberError(entry, where, KEY_SOURCE_DATA_SET,
            KEY_DESTINATION_DATA_SET, KEY_SOURCE_EXPRESSION, KEY_DESTINATION_EXPRESSION, KEY_PARAMETER,
            KEY_PARAMETER_LIST_ALLOWED, KEY_LINK_CONDITION_EXPRESSION, KEY_LINK_CONDITION,
            KEY_START_EXPRESSION, KEY_REQUIRED);
        if (unknown != null) return unknown;
        String stringError = stringMembersError(entry, "A data-set link", where, //$NON-NLS-1$
            KEY_SOURCE_DATA_SET, KEY_DESTINATION_DATA_SET, KEY_SOURCE_EXPRESSION,
            KEY_DESTINATION_EXPRESSION);
        if (stringError != null) return stringError;
        String source = nonEmptyString(entry, KEY_SOURCE_DATA_SET);
        String destination = nonEmptyString(entry, KEY_DESTINATION_DATA_SET);
        String sourceExpression = nonEmptyString(entry, KEY_SOURCE_EXPRESSION);
        String destinationExpression = nonEmptyString(entry, KEY_DESTINATION_EXPRESSION);
        if (source == null || destination == null || sourceExpression == null
            || destinationExpression == null)
        {
            return DATA_SET_LINK + where + "' needs non-empty sourceDataSet, " //$NON-NLS-1$
                + "destinationDataSet, sourceExpression, and destinationExpression. Add the " //$NON-NLS-1$
                + "missing member and retry."; //$NON-NLS-1$
        }
        String linkError = appendDataSetLink(plan, entry, where, source, destination, sourceExpression, destinationExpression);
        if (linkError != null) return linkError;
        return null;
    }
}
