/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.keys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.missing;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Routes addressed mutations and prepares bulk schema payloads. */
final class DcsSchemaPayload
{
    private static final String DATA_SOURCES = "dataSources"; //$NON-NLS-1$
    private static final String DATA_SETS = "dataSets"; //$NON-NLS-1$

    private DcsSchemaPayload() {}

    static String requestStringMembersError(Request request)
    {
        return DcsSchemaStrings.validate(request);
    }

    static String applyFieldFolders(DataCompositionSchema schema, List<FolderSpec> folders)
    {
        return DcsFieldFolderWriter.apply(schema, folders);
    }

    static PayloadResult payload(DataCompositionSchema schema, Request request,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        switch (request.type)
        {
            case TYPE_SCHEMA:
                return normalizeSchemaBody(schema, request, dataSetValidation);
            case TYPE_DATA_SOURCE:
                return namedPayload(schema, request, DATA_SOURCES, KEY_NAME);
            case TYPE_DATA_SET:
                return DcsDataSetPayload.dataSetPayload(schema, request, dataSetValidation);
            case TYPE_FIELD:
                return DcsFieldPayload.fieldPayload(schema, request, dataSetValidation);
            case TYPE_FIELD_FOLDER:
                return DcsFieldPayload.fieldFolderPayload(schema, request, dataSetValidation);
            case TYPE_PARAMETER:
                return namedPayload(schema, request, "parameters", KEY_NAME); //$NON-NLS-1$
            case TYPE_CALCULATED_FIELD:
                return DcsExpressionPayload.expressionPayload(schema, request, "calculatedFields", dataSetValidation); //$NON-NLS-1$
            case TYPE_TOTAL_FIELD:
                return DcsExpressionPayload.expressionPayload(schema, request, "totalFields", dataSetValidation); //$NON-NLS-1$
            default:
                return PayloadResult.failure("Type '" + request.type + "' is not authorable here."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static PayloadResult normalizeSchemaBody(DataCompositionSchema schema, Request request,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        if (!request.address.segments().isEmpty())
        {
            return PayloadResult.failure("type='schema' targets the bare root, not '" //$NON-NLS-1$
                + request.address + "'. Remove the '#/...' fragment."); //$NON-NLS-1$
        }
        JsonObject body = request.body.deepCopy();
        mergeDataSourceDefaults(schema, body);
        if (body.has(DATA_SETS) && body.get(DATA_SETS).isJsonArray())
        {
            for (JsonObject entry : objects(body.getAsJsonArray(DATA_SETS)))
            {
                String name = DcsSchemaJson.stringMember(entry, KEY_NAME);
                DataSet existing = findDataSet(schema, name);
                String error = DcsDataSetDefaults.normalizeDataSet(entry, existing, name, dataSetValidation);
                if (error != null)
                {
                    return PayloadResult.failure(error);
                }
            }
        }
        PayloadResult calculated = DcsExpressionPayload.normalizeExpressions(schema, body, "calculatedFields", //$NON-NLS-1$
            dataSetValidation);
        if (calculated.error != null)
        {
            return calculated;
        }
        PayloadResult totals = DcsExpressionPayload.normalizeExpressions(schema, body, "totalFields", dataSetValidation); //$NON-NLS-1$
        return totals.error == null ? PayloadResult.success(body) : totals;
    }

    private static void mergeDataSourceDefaults(DataCompositionSchema schema, JsonObject body)
    {
        if (body.has(DATA_SOURCES) && body.get(DATA_SOURCES).isJsonArray())
        {
            for (JsonObject entry : objects(body.getAsJsonArray(DATA_SOURCES)))
            {
                mergeDataSourceType(schema, entry, DcsSchemaJson.stringMember(entry, KEY_NAME));
            }
        }
    }

    private static PayloadResult namedPayload(DataCompositionSchema schema, Request request,
        String collection, String keyMember)
    {
        KeyResult keyed = DcsSchemaKeys.naturalKey(request, collection, keyMember);
        if (keyed.error != null)
        {
            return PayloadResult.failure(keyed.error);
        }
        List<String> existing = keys(schema, collection, null);
        if (ACTION_UPDATE.equals(request.action) && !existing.contains(keyed.key))
        {
            return PayloadResult.failure(missing(request, keyed.key, existing));
        }
        JsonObject entry = request.body.deepCopy();
        entry.addProperty(keyMember, keyed.key);
        if (DATA_SOURCES.equals(collection))
        {
            mergeDataSourceType(schema, entry, keyed.key);
        }
        return PayloadResult.success(wrap(collection, entry));
    }

    static FolderPlanResult extractFieldFolders(DataCompositionSchema schema, JsonObject payload, Request request)
    {
        return DcsFieldFolderPlanner.plan(schema, payload, request);
    }

    static JsonObject wrap(String collection, JsonObject entry)
    {
        JsonArray array = new JsonArray();
        array.add(entry);
        JsonObject payload = new JsonObject();
        payload.add(collection, array);
        return payload;
    }

    static List<JsonObject> objects(JsonArray array)
    {
        if (array == null)
        {
            return Collections.emptyList();
        }
        List<JsonObject> result = new ArrayList<>();
        array.forEach(item -> {
            if (item != null && item.isJsonObject())
            {
                result.add(item.getAsJsonObject());
            }
        });
        return result;
    }

    private static void mergeDataSourceType(DataCompositionSchema schema, JsonObject entry, String name)
    {
        if (entry.has("type") || name == null) //$NON-NLS-1$
        {
            return;
        }
        for (DataCompositionSchemaDataSource source : schema.getDataSources())
        {
            if (name.equals(source.getName()) && source.getDataSourceType() != null)
            {
                entry.addProperty("type", source.getDataSourceType()); //$NON-NLS-1$
                return;
            }
        }
    }
}
