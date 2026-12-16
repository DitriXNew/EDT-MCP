/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsDataSetParser.ERR_NEEDS_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.notAnObjectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.objectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSourcePlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.UseRestrictionPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.UseRestrictionResult;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.boolMember;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses JSON into a detached schema plan without touching the model. */
final class DcsSchemaParser
{
    private static final String FIELD_USE_RESTRICTION = "Field useRestriction ("; //$NON-NLS-1$

    private DcsSchemaParser() {}

    static ParseResult parseBody(JsonObject spec,
        DcsPresentationParser.LanguageContext languages, DataSetValidationContext dataSetValidation)
    {
        if (spec == null)
        {
            return ParseResult.failed("A 'dcs' payload is required, e.g. {dataSets:[{name:'DataSet1'," //$NON-NLS-1$
                + "type:'query',query:'SELECT ...'}]}."); //$NON-NLS-1$
        }
        String unknown = JsonUtils.unknownMemberError(spec, "body", KEY_DATA_SOURCES, KEY_DATA_SETS, //$NON-NLS-1$
            KEY_PARAMETERS, KEY_CALCULATED_FIELDS, KEY_TOTAL_FIELDS, KEY_DATA_SET_LINKS);
        if (unknown != null)
        {
            return ParseResult.failed(unknown);
        }
        DcsSchemaPlan plan = new DcsSchemaPlan();

        String error = parseMembers(spec, plan, languages, dataSetValidation);
        if (error != null)
        {
            return ParseResult.failed(error);
        }
        if (spec.entrySet().isEmpty())
        {
            return ParseResult.failed("The 'dcs' payload is empty: provide at least one of 'dataSets', " //$NON-NLS-1$
                + "'parameters', 'dataSources', 'dataSetLinks', 'calculatedFields' or 'totalFields', e.g. " //$NON-NLS-1$
                + "{dataSets:[{name:'DataSet1'," //$NON-NLS-1$
                + "type:'query',query:'SELECT ...'}]}."); //$NON-NLS-1$
        }
        // Locale validation runs LAST, after every member has been shape-checked. Reporting an
        // undeclared language inside a member the payload is not even allowed to carry would name the
        // wrong problem: the member itself is the error.
        String presentationError = DcsPresentationParser.validateRecursively(spec, languages);
        if (presentationError != null)
        {
            return ParseResult.failed(presentationError);
        }
        return ParseResult.ok(plan);
    }

    private static String parseMembers(JsonObject spec, DcsSchemaPlan plan, DcsPresentationParser.LanguageContext languages,
        DataSetValidationContext dataSetValidation)
    {
        String error = parseDataSources(spec, plan);
        if (error == null)
        {
            error = DcsDataSetParser.parseDataSets(spec, plan, languages, dataSetValidation);
        }
        if (error == null)
        {
            error = DcsDataSetLinkParser.parseDataSetLinks(spec, plan);
        }
        if (error == null)
        {
            error = DcsParameterParser.parseParameters(spec, plan, languages);
        }
        if (error == null)
        {
            error = DcsExpressionParser.parseCalculatedFields(spec, plan, languages, dataSetValidation);
        }
        return error == null ? DcsExpressionParser.parseTotalFields(spec, plan, dataSetValidation) : error;
    }

    private static String parseDataSources(JsonObject spec, DcsSchemaPlan plan)
    {
        List<JsonObject> entries = objectArray(spec, KEY_DATA_SOURCES);
        if (entries == null)
        {
            return notAnObjectArray(KEY_DATA_SOURCES);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = KEY_DATA_SOURCES + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String unknown = JsonUtils.unknownMemberError(entry, where, KEY_NAME, KEY_TYPE, KEY_CONNECTION_STRING);
            if (unknown != null)
            {
                return unknown;
            }
            String typeError = stringMembersError(entry, "A data source", where, //$NON-NLS-1$
                KEY_NAME, KEY_TYPE, KEY_CONNECTION_STRING);
            if (typeError != null) return typeError;
            String name = nonEmptyString(entry, KEY_NAME);
            if (name == null)
            {
                return "A data source (" + where + ERR_NEEDS_NAME; //$NON-NLS-1$
            }
            String type = nonEmptyString(entry, KEY_TYPE);
            String connectionString = stringMember(entry, KEY_CONNECTION_STRING);
            plan.dataSources.add(new DataSourcePlan(name, type != null ? type : LOCAL_SOURCE_TYPE,
                connectionString));
        }
        return null;
    }

    /** Parses a field's optional use-restriction flags. */
    static UseRestrictionResult parseUseRestriction(JsonObject entry, String where)
    {
        if (!entry.has(KEY_USE_RESTRICTION) || entry.get(KEY_USE_RESTRICTION).isJsonNull())
        {
            return UseRestrictionResult.ok(null);
        }
        JsonElement element = entry.get(KEY_USE_RESTRICTION);
        if (!element.isJsonObject())
        {
            return UseRestrictionResult.failed(FIELD_USE_RESTRICTION + where
                + ") must be an object with boolean field/condition/group/order members."); //$NON-NLS-1$
        }
        JsonObject object = element.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(object, where + "." + KEY_USE_RESTRICTION, //$NON-NLS-1$
            RESTRICTION_FIELD, RESTRICTION_CONDITION, RESTRICTION_GROUP, RESTRICTION_ORDER);
        if (unknown != null)
        {
            return UseRestrictionResult.failed(unknown);
        }
        UseRestrictionPlan plan = new UseRestrictionPlan();
        plan.field = boolMember(object, RESTRICTION_FIELD);
        plan.condition = boolMember(object, RESTRICTION_CONDITION);
        plan.group = boolMember(object, RESTRICTION_GROUP);
        plan.order = boolMember(object, RESTRICTION_ORDER);
        for (String key : object.keySet())
        {
            if (boolMember(object, key) == null)
            {
                return UseRestrictionResult.failed(FIELD_USE_RESTRICTION + where + ") member '" //$NON-NLS-1$
                    + key + "' must be true or false."); //$NON-NLS-1$
            }
        }
        if (plan.isEmpty())
        {
            return UseRestrictionResult.failed(FIELD_USE_RESTRICTION + where
                + ") needs at least one of: field, condition, group, order."); //$NON-NLS-1$
        }
        return UseRestrictionResult.ok(plan);
    }
}
