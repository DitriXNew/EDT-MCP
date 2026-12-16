/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.dataSetKeys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.keys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.missing;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPaths.isDataSetPath;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.DataSetTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.resolveDataSetTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds top-level and nested data set mutations from addressed requests. */
final class DcsDataSetPayload
{
    private static final String DATA_SETS = "dataSets"; //$NON-NLS-1$

    private DcsDataSetPayload() {}

    static PayloadResult dataSetPayload(DataCompositionSchema schema, Request request,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        List<String> path = request.address.segments();
        if (isDataSetPath(path))
        {
            return addressedDataSet(schema, request, path, dataSetValidation);
        }
        KeyResult keyed = DcsSchemaKeys.naturalKey(request, DATA_SETS, KEY_NAME);
        if (keyed.error != null)
        {
            return PayloadResult.failure(keyed.error);
        }
        DataSet existing = findDataSet(schema, keyed.key);
        if (ACTION_UPDATE.equals(request.action) && existing == null)
        {
            return PayloadResult.failure(missing(request, keyed.key, keys(schema, DATA_SETS, null)));
        }
        if (ACTION_UPDATE.equals(request.action))
        {
            String nested = DcsDataSetUpdates.nestedDataSetUpdateError(request, existing, request.body,
                request.address.toString());
            if (nested != null) return PayloadResult.failure(nested);
        }
        JsonObject entry = request.body.deepCopy();
        entry.addProperty(KEY_NAME, keyed.key);
        String error = DcsDataSetDefaults.normalizeDataSet(entry, existing, keyed.key, dataSetValidation);
        return error == null ? PayloadResult.success(DcsSchemaPayload.wrap(DATA_SETS, entry))
            : PayloadResult.failure(error);
    }

    private static PayloadResult addressedDataSet(DataCompositionSchema schema, Request request,
        List<String> path, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        List<String> effectivePath = new ArrayList<>(path);
        if (request.renamedTo != null)
        {
            effectivePath.set(effectivePath.size() - 1, request.renamedTo);
        }
        DataSetTarget target = resolveDataSetTarget(schema, effectivePath,
            ACTION_UPSERT.equals(request.action) || ACTION_UPDATE.equals(request.action));
        if (target.error != null) return PayloadResult.failure(target.error);
        String pointerKey = path.get(path.size() - 1);
        KeyResult keyed = DcsSchemaKeys.key(request, KEY_NAME, pointerKey);
        if (keyed.error != null) return PayloadResult.failure(keyed.error);
        DataSet existing = target.dataSet;
        if (ACTION_UPDATE.equals(request.action) && existing == null)
        {
            return PayloadResult.failure(missing(request, keyed.key,
                dataSetKeys(target.owner)));
        }
        if (ACTION_UPDATE.equals(request.action))
        {
            String error = DcsDataSetUpdates.nestedDataSetUpdateError(request, existing, request.body,
                request.address.toString());
            if (error != null) return PayloadResult.failure(error);
        }
        return nestedPayload(request, target, keyed, dataSetValidation);
    }

    private static PayloadResult nestedPayload(Request request, DataSetTarget target, KeyResult keyed,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        DataSet existing = target.dataSet;
        JsonObject entry = request.body.deepCopy();
        entry.addProperty(KEY_NAME, keyed.key);
        List<DataSet> parents = existing == null ? target.dataSets
            : target.dataSets.subList(0, target.dataSets.size() - 1);
        String error = DcsDataSetDefaults.normalizeDataSet(entry, existing, keyed.key,
            parents.isEmpty() ? dataSetValidation : null);
        if (error != null) return PayloadResult.failure(error);
        JsonObject dataSet = nestedDataSetPayload(parents, entry);
        if (!parents.isEmpty())
        {
            DataSet root = parents.get(0);
            error = DcsDataSetDefaults.normalizeDataSet(dataSet, root, root.getName(), dataSetValidation);
            if (error != null) return PayloadResult.failure(error);
        }
        return PayloadResult.success(DcsSchemaPayload.wrap(DATA_SETS, dataSet));
    }

    static JsonObject nestedDataSetPayload(List<DataSet> parents, JsonObject leaf)
    {
        JsonObject root = leaf;
        for (int i = parents.size() - 1; i >= 0; i--)
        {
            JsonObject parent = new JsonObject();
            parent.addProperty(KEY_NAME, parents.get(i).getName());
            JsonArray items = new JsonArray();
            items.add(root);
            parent.add(KEY_ITEMS, items);
            root = parent;
        }
        return root;
    }
}
