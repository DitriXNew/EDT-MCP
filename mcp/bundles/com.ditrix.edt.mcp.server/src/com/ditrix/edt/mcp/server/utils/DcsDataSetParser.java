/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsFieldParser.FieldParseResult;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.isStringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.notAnObjectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.objectArray;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.FieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.boolMember;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Parses data sets and their nested union members with a shared validation context. */
final class DcsDataSetParser
{
    private DcsDataSetParser() {}

    private static final String ERR_DATA_SET = "A data set ("; //$NON-NLS-1$
    static final String ERR_NEEDS_NAME = ") needs a non-empty 'name'."; //$NON-NLS-1$

    static String parseDataSets(JsonObject spec, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages, DataSetValidationContext dataSetValidation)
    {
        List<JsonObject> entries = objectArray(spec, KEY_DATA_SETS);
        if (entries == null)
        {
            return notAnObjectArray(KEY_DATA_SETS);
        }
        for (int i = 0; i < entries.size(); i++)
        {
            String error = parseDataSet(entries.get(i), i, plan, languages, dataSetValidation);
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    private static String parseDataSet(JsonObject entry, int index, DcsSchemaPlan plan,
        DcsPresentationParser.LanguageContext languages, DataSetValidationContext dataSetValidation)
    {
        String where = KEY_DATA_SETS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        DataSetParseResult result = new DataSetParser(languages, dataSetValidation)
            .parse(entry, where, Collections.<String>emptyList());
        if (result.error == null)
        {
            plan.dataSets.add(result.plan);
        }
        return result.error;
    }

    /** Recursive parsing shares the language and update context, while each union child gets its own path. */
    private record DataSetParser(DcsPresentationParser.LanguageContext languages,
        DataSetValidationContext dataSetValidation)
    {
        DataSetParseResult parse(JsonObject entry, String where, List<String> parentPath)
        {
            String error = memberError(entry, where);
            if (error != null) return DataSetParseResult.failed(error);
            String name = nonEmptyString(entry, KEY_NAME);
            if (name == null)
            {
                return DataSetParseResult.failed(ERR_DATA_SET + where + ERR_NEEDS_NAME);
            }
            List<String> dataSetPath = new ArrayList<>(parentPath);
            dataSetPath.add(name);
            String type = nonEmptyString(entry, KEY_TYPE);
            if (type == null)
            {
                type = TYPE_QUERY;
            }
            error = validateType(entry, where, name, type, dataSetPath);
            if (error != null) return DataSetParseResult.failed(error);
            String query = stringMember(entry, KEY_QUERY);
            String objectName = stringMember(entry, KEY_OBJECT_NAME);
            String dataSource = nonEmptyString(entry, KEY_DATA_SOURCE);
            Boolean autoFill = boolMember(entry, KEY_AUTO_FILL);
            if (entry.has(KEY_AUTO_FILL) && autoFill == null)
            {
                return DataSetParseResult.failed(ERR_DATA_SET + where + ") '" + KEY_AUTO_FILL //$NON-NLS-1$
                    + "' must be true or false."); //$NON-NLS-1$
            }

            List<FieldPlan> fields = new ArrayList<>();
            error = parseFields(entry, where, fields);
            if (error != null) return DataSetParseResult.failed(error);
            List<DataSetPlan> items = new ArrayList<>();
            error = parseItems(entry, where, name, type, dataSetPath, items);
            if (error != null) return DataSetParseResult.failed(error);
            return DataSetParseResult.ok(new DataSetPlan(name, type.toLowerCase(Locale.ROOT),
                new DataSetPlan.Source(query, dataSource, objectName), autoFill, fields, items));
        }

        private String memberError(JsonObject entry, String where)
        {
            String unknown = JsonUtils.unknownMemberError(entry, where, KEY_NAME, KEY_TYPE, KEY_QUERY,
                KEY_DATA_SOURCE, KEY_AUTO_FILL, KEY_FIELDS, KEY_OBJECT_NAME, KEY_ITEMS);
            if (unknown != null)
            {
                return unknown;
            }
            return stringMembersError(entry, "A data set", where, KEY_NAME, //$NON-NLS-1$
                KEY_TYPE, KEY_QUERY, KEY_DATA_SOURCE, KEY_OBJECT_NAME);
        }

        private String validateType(JsonObject entry, String where, String name, String type,
            List<String> dataSetPath)
        {
            if (TYPE_QUERY.equalsIgnoreCase(type)) return queryError(entry, where);
            if (TYPE_OBJECT.equalsIgnoreCase(type)) return objectError(entry, where, dataSetPath);
            if (!TYPE_UNION.equalsIgnoreCase(type))
            {
                return ERR_DATA_SET + where + ") has unsupported type '" //$NON-NLS-1$
                    + type + "'. Use query, object, or union."; //$NON-NLS-1$
            }
            if (entry.has(KEY_QUERY))
                return "Union data set '" + name + "' at " + where //$NON-NLS-1$ //$NON-NLS-2$
                    + " cannot declare 'query'. Remove 'query'; put each query in a nested data set " //$NON-NLS-1$
                    + "under 'items'."; //$NON-NLS-1$
            return null;
        }

        private String queryError(JsonObject entry, String where)
        {
            if (!entry.has(KEY_QUERY))
                return "A query data set (" + where //$NON-NLS-1$
                    + ") needs a 'query' member. Pass an empty string only when intentionally resetting it."; //$NON-NLS-1$
            if (!isStringMember(entry, KEY_QUERY))
                return "A query data set (" + where //$NON-NLS-1$
                    + ") member 'query' must be a string. Pass an empty string only when intentionally " //$NON-NLS-1$
                    + "resetting it."; //$NON-NLS-1$
            return null;
        }

        private String objectError(JsonObject entry, String where, List<String> dataSetPath)
        {
            if (!entry.has(KEY_OBJECT_NAME)
                && (dataSetValidation == null
                    || !dataSetValidation.allowsMissingObjectName(dataSetPath)))
                return "An object data set (" + where //$NON-NLS-1$
                    + ") needs an 'objectName' member. Pass an empty string only when intentionally resetting it."; //$NON-NLS-1$
            if (entry.has(KEY_OBJECT_NAME)
                && !isStringMember(entry, KEY_OBJECT_NAME))
                return "An object data set (" + where //$NON-NLS-1$
                    + ") member 'objectName' must be a string. Pass an empty string only when intentionally " //$NON-NLS-1$
                    + "resetting it."; //$NON-NLS-1$
            return null;
        }

        private String parseFields(JsonObject entry, String where, List<FieldPlan> fields)
        {
            List<JsonObject> fieldEntries = objectArray(entry, KEY_FIELDS);
            if (fieldEntries == null)
            {
                return ERR_DATA_SET + where + ") '" + KEY_FIELDS //$NON-NLS-1$
                    + "' must be an array of objects."; //$NON-NLS-1$
            }
            for (int i = 0; i < fieldEntries.size(); i++)
            {
                FieldParseResult field = DcsFieldParser.parseField(fieldEntries.get(i),
                    where + "." + KEY_FIELDS + "[" + i + "]", languages); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                if (field.error != null)
                {
                    return field.error;
                }
                fields.add(field.plan);
            }
            return null;
        }

        private String parseItems(JsonObject entry, String where, String name, String type, List<String> dataSetPath,
            List<DataSetPlan> items)
        {
            List<JsonObject> itemEntries = objectArray(entry, KEY_ITEMS);
            if (itemEntries == null)
            {
                return ERR_DATA_SET + where + ") 'items' must be an array of objects."; //$NON-NLS-1$
            }
            if (!TYPE_UNION.equalsIgnoreCase(type) && !itemEntries.isEmpty())
            {
                return "Data set '" + name + "' at " + where //$NON-NLS-1$ //$NON-NLS-2$
                    + " can use 'items' only with type='union'. Remove items or change its type."; //$NON-NLS-1$
            }
            for (int i = 0; i < itemEntries.size(); i++)
            {
                DataSetParseResult child = parse(itemEntries.get(i),
                    where + ".items[" + i + "]", dataSetPath); //$NON-NLS-1$ //$NON-NLS-2$
                if (child.error != null) return child.error;
                items.add(child.plan);
            }
            return null;
        }
    }

    private static final class DataSetParseResult
    {
        final DataSetPlan plan; final String error;
        private DataSetParseResult(DataSetPlan plan, String error)
        { this.plan = plan; this.error = error; }
        static DataSetParseResult ok(DataSetPlan plan) { return new DataSetParseResult(plan, null); }
        static DataSetParseResult failed(String error) { return new DataSetParseResult(null, error); }
    }
}
