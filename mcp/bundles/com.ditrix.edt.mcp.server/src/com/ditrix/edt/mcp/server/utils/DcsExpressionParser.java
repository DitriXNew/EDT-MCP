/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsFieldParser.TitleResult;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.isStringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.notAnObjectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.objectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.CalculatedFieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.TotalFieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Validates expressions for calculated and total fields, including updates that omit them. */
final class DcsExpressionParser
{
    private static final String NEEDS_A_NON_EMPTY = ") needs a non-empty '"; //$NON-NLS-1$

    private DcsExpressionParser() {}

    private static final String ERR_CALCULATED_FIELD = "A calculated field ("; //$NON-NLS-1$
    private static final String ERR_TOTAL_FIELD = "A total field ("; //$NON-NLS-1$
    static String parseCalculatedFields(JsonObject spec, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages, DataSetValidationContext dataSetValidation)
    {
        List<JsonObject> entries = objectArray(spec, KEY_CALCULATED_FIELDS);
        if (entries == null)
        {
            return notAnObjectArray(KEY_CALCULATED_FIELDS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseCalculatedField(entries.get(i), i, plan, languages,
                dataSetValidation);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    /**
     * Parses + validates one {@code calculatedFields[index]} entry (a non-empty {@code dataPath}, an
     * explicitly supplied string {@code expression}, and an optional {@code title}) into a
     * {@link CalculatedFieldPlan}, or a ready error naming the exact offending entry. An empty
     * expression is meaningful for a run-time-filled calculated field and must be preserved.
     */
    private static String parseCalculatedField(JsonObject entry, int index, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages, DataSetValidationContext dataSetValidation)
    {
        String where = KEY_CALCULATED_FIELDS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String unknown = JsonUtils.unknownMemberError(entry, where, KEY_DATA_PATH, KEY_EXPRESSION, KEY_TITLE,
            KEY_VALUE_TYPE, KEY_APPEARANCE, KEY_USE_RESTRICTION,
            KEY_PRESENTATION_EXPRESSION, KEY_ORDER_EXPRESSION, KEY_AVAILABLE_VALUES,
            KEY_INPUT_PARAMETERS);
        if (unknown != null)
        {
            return unknown;
        }
        String stringError = stringMembersError(entry, "A calculated field", where, //$NON-NLS-1$
            KEY_DATA_PATH, KEY_EXPRESSION);
        if (stringError != null) return stringError;
        String dataPath = nonEmptyString(entry, KEY_DATA_PATH);
        if (dataPath == null)
        {
            return ERR_CALCULATED_FIELD + where + NEEDS_A_NON_EMPTY + KEY_DATA_PATH + "'."; //$NON-NLS-1$
        }
        String error = calculatedExpressionError(entry, where, dataPath, dataSetValidation);
        if (error != null) return error;
        String expression = stringMember(entry, KEY_EXPRESSION);
        TitleResult title = DcsFieldParser.parseTitle(entry, where, languages);
        if (title.error != null)
        {
            return title.error;
        }
        plan.calculatedFields.add(new CalculatedFieldPlan(dataPath, expression, title.plan,
            entry.deepCopy()));
        return null;
    }

    private static boolean canOmitExpression(DataSetValidationContext validation, String collection, String dataPath)
    {
        return validation != null && validation.allowsMissingExpression(collection, dataPath);
    }

    private static String calculatedExpressionError(JsonObject entry, String where, String dataPath,
        DataSetValidationContext dataSetValidation)
    {
        if (!entry.has(KEY_EXPRESSION) && !canOmitExpression(dataSetValidation, KEY_CALCULATED_FIELDS, dataPath))
        {
            return ERR_CALCULATED_FIELD + where + ") needs an '" + KEY_EXPRESSION //$NON-NLS-1$
                + "' member. Pass an empty string only when intentionally resetting it."; //$NON-NLS-1$
        }
        if (entry.has(KEY_EXPRESSION) && !isStringMember(entry, KEY_EXPRESSION))
        {
            return ERR_CALCULATED_FIELD + where + ") member '" + KEY_EXPRESSION //$NON-NLS-1$
                + "' must be a string. Pass an empty string only when intentionally resetting it."; //$NON-NLS-1$
        }
        return null;
    }

    static String parseTotalFields(JsonObject spec, DcsSchemaPlan plan,
        DataSetValidationContext dataSetValidation)
    {
        List<JsonObject> entries = objectArray(spec, KEY_TOTAL_FIELDS);
        if (entries == null)
        {
            return notAnObjectArray(KEY_TOTAL_FIELDS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            JsonObject entry = entries.get(i);
            String where = KEY_TOTAL_FIELDS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = parseTotalField(entry, where, plan, dataSetValidation);
            if (error != null) return error;
        }
        return null;
    }

    private static String parseTotalField(JsonObject entry, String where, DcsSchemaPlan plan,
        DataSetValidationContext dataSetValidation)
    {
        String unknown = JsonUtils.unknownMemberError(entry, where, KEY_DATA_PATH, KEY_EXPRESSION, KEY_GROUPS);
        if (unknown != null)
        {
            return unknown;
        }
        String stringError = stringMembersError(entry, "A total field", where, //$NON-NLS-1$
            KEY_DATA_PATH, KEY_EXPRESSION);
        if (stringError != null) return stringError;
        String dataPath = nonEmptyString(entry, KEY_DATA_PATH);
        if (dataPath == null)
        {
            return ERR_TOTAL_FIELD + where + NEEDS_A_NON_EMPTY + KEY_DATA_PATH + "'."; //$NON-NLS-1$
        }
        String expression = nonEmptyString(entry, KEY_EXPRESSION);
        if (expression == null && (entry.has(KEY_EXPRESSION)
            || !canOmitExpression(dataSetValidation, KEY_TOTAL_FIELDS, dataPath)))
        {
            return ERR_TOTAL_FIELD + where + NEEDS_A_NON_EMPTY + KEY_EXPRESSION + "'."; //$NON-NLS-1$
        }
        List<String> groups = stringArray(entry, KEY_GROUPS);
        if (entry.has(KEY_GROUPS) && groups == null)
        {
            return ERR_TOTAL_FIELD + where + ") 'groups' must be an array of strings."; //$NON-NLS-1$
        }
        plan.totalFields.add(new TotalFieldPlan(dataPath, expression, groups, entry.deepCopy()));
        return null;
    }
}
