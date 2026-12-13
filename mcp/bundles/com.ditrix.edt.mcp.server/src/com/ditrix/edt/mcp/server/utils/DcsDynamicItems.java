/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Applies dynamic list members to a detached schema and returns detached results. */
final class DcsDynamicItems
{
    private DcsDynamicItems() {}

    static DynamicItemsResult planDynamicListItems(List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields,
        List<DataCompositionSchemaParameter> parameters, String action, JsonObject body,
        TypeResolver typeResolver, DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        JsonObject normalized = body.deepCopy();
        String updateError = DcsDynamicItemKeys.dynamicUpdateKeysError(fields, calculatedFields, parameters, action,
            normalized);
        if (updateError != null)
        {
            return DynamicItemsResult.failure(ToolResult.error(updateError).toJson());
        }
        DcsDynamicItemDefaults.mergeDynamicItemDefaults(normalized, fields, calculatedFields);
        DataCompositionSchema scratch = dynamicSchema(fields, calculatedFields, parameters);
        JsonObject adapted = dynamicSchemaBody(normalized);
        Result applied = adapted.size() == 0 ? Result.ok(0, 0, 0, 0, 0, 0)
            : apply(scratch, adapted, typeResolver, languages, version, namedColors);
        if (applied.hasError())
        {
            return DynamicItemsResult.failure(applied.error);
        }
        DataCompositionSchemaDataSetQuery plannedSet = (DataCompositionSchemaDataSetQuery)
            scratch.getDataSets().get(0);
        List<DataSetField> plannedFields = new ArrayList<>();
        for (DataSetField field : plannedSet.getFields())
        {
            plannedFields.add(EcoreUtil.copy(field));
        }
        List<DataCompositionSchemaCalculatedField> plannedCalculated = new ArrayList<>();
        for (DataCompositionSchemaCalculatedField field : scratch.getCalculatedFields())
        {
            plannedCalculated.add(EcoreUtil.copy(field));
        }
        List<DataCompositionSchemaParameter> plannedParameters = new ArrayList<>();
        for (DataCompositionSchemaParameter parameter : scratch.getParameters())
        {
            plannedParameters.add(EcoreUtil.copy(parameter));
        }
        return DynamicItemsResult.success(plannedFields, plannedCalculated, plannedParameters,
            hasItems(body, KEY_FIELDS), hasItems(body, KEY_CALCULATED_FIELDS),
            hasItems(body, KEY_PARAMETERS), applied);
    }

    private static DataCompositionSchema dynamicSchema(List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields,
        List<DataCompositionSchemaParameter> parameters)
    {
        DataCompositionSchema scratch = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchema();
        DataCompositionSchemaDataSetQuery dataSet = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchemaDataSetQuery();
        dataSet.setName("__McpDynamicList"); //$NON-NLS-1$
        dataSet.setQuery("DYNAMIC LIST"); //$NON-NLS-1$
        if (fields != null)
        {
            for (DataSetField field : fields)
            {
                dataSet.getFields().add(EcoreUtil.copy(field));
            }
        }
        scratch.getDataSets().add(dataSet);
        if (calculatedFields != null)
        {
            for (DataCompositionSchemaCalculatedField field : calculatedFields)
            {
                scratch.getCalculatedFields().add(EcoreUtil.copy(field));
            }
        }
        if (parameters != null)
        {
            for (DataCompositionSchemaParameter parameter : parameters)
            {
                scratch.getParameters().add(EcoreUtil.copy(parameter));
            }
        }
        return scratch;
    }

    private static JsonObject dynamicSchemaBody(JsonObject normalized)
    {
        JsonObject adapted = new JsonObject();
        if (nonEmptyOrMalformed(normalized, KEY_FIELDS))
        {
            JsonObject set = new JsonObject();
            set.addProperty(KEY_NAME, "__McpDynamicList"); //$NON-NLS-1$
            set.addProperty(KEY_TYPE, TYPE_QUERY);
            set.addProperty(KEY_QUERY, "DYNAMIC LIST"); //$NON-NLS-1$
            set.addProperty(KEY_AUTO_FILL, false);
            set.add(KEY_FIELDS, normalized.get(KEY_FIELDS).deepCopy());
            JsonArray sets = new JsonArray();
            sets.add(set);
            adapted.add(KEY_DATA_SETS, sets);
        }
        if (nonEmptyOrMalformed(normalized, KEY_CALCULATED_FIELDS))
        {
            adapted.add(KEY_CALCULATED_FIELDS, normalized.get(KEY_CALCULATED_FIELDS).deepCopy());
        }
        if (nonEmptyOrMalformed(normalized, KEY_PARAMETERS))
        {
            adapted.add(KEY_PARAMETERS, normalized.get(KEY_PARAMETERS).deepCopy());
        }
        return adapted;
    }

    static boolean hasArray(JsonObject body, String member)
    {
        return body.has(member) && body.get(member).isJsonArray();
    }

    private static boolean hasItems(JsonObject body, String member)
    {
        return hasArray(body, member) && !body.getAsJsonArray(member).isEmpty();
    }

    private static boolean nonEmptyOrMalformed(JsonObject body, String member)
    {
        return body.has(member) && (!body.get(member).isJsonArray()
            || !body.getAsJsonArray(member).isEmpty());
    }
}
