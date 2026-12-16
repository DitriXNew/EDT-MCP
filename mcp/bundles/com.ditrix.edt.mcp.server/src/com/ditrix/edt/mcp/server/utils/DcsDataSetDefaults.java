/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com.google.gson.JsonObject;

/** Restores omitted data set properties for partial updates. */
final class DcsDataSetDefaults
{
    private static final String OBJECT = "object"; //$NON-NLS-1$

    private DcsDataSetDefaults() {}

    static String normalizeDataSet(JsonObject entry, DataSet existing, String name,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        return normalizeDataSet(entry, existing, name, dataSetValidation,
            Collections.<String>emptyList());
    }

    static String normalizeDataSet(JsonObject entry, DataSet existing, String name,
        DcsWriter.DataSetValidationContext dataSetValidation, List<String> parentPath)
    {
        if (name == null)
        {
            return null; // DcsWriter reports the malformed natural key with its exact body location.
        }
        List<String> dataSetPath = new ArrayList<>(parentPath);
        dataSetPath.add(name);
        if (existing instanceof DataCompositionSchemaDataSetObject)
        {
            return normalizeObject(entry, (DataCompositionSchemaDataSetObject)existing, dataSetPath,
                dataSetValidation);
        }
        if (existing instanceof DataCompositionSchemaDataSetUnion)
        {
            return normalizeUnionDataSet(entry, (DataCompositionSchemaDataSetUnion)existing, name,
                dataSetValidation, dataSetPath);
        }
        if (existing != null)
        {
            return existing instanceof DataCompositionSchemaDataSetQuery query
                ? normalizeQuery(entry, query, name) : null;
        }
        String declaredType = DcsSchemaJson.stringMember(entry, KEY_TYPE);
        if (OBJECT.equalsIgnoreCase(declaredType))
        {
            entry.addProperty(KEY_TYPE, OBJECT);
            return null;
        }
        if ("union".equalsIgnoreCase(declaredType)) //$NON-NLS-1$
        {
            return normalizeUnionDataSet(entry, null, name, dataSetValidation, dataSetPath);
        }
        return normalizeQuery(entry, null, name);
    }

    private static String normalizeObject(JsonObject entry, DataCompositionSchemaDataSetObject object,
        List<String> dataSetPath, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        entry.addProperty(KEY_TYPE, OBJECT);
        if (!entry.has(KEY_OBJECT_NAME))
        {
            if (object.getObjectName() != null)
            {
                entry.addProperty(KEY_OBJECT_NAME, object.getObjectName());
            }
            else if (dataSetValidation != null)
            {
                dataSetValidation.allowMissingObjectName(dataSetPath);
            }
        }
        if (!entry.has(KEY_DATA_SOURCE) && object.getDataSource() != null)
            entry.addProperty(KEY_DATA_SOURCE, object.getDataSource());
        DcsFieldDefaults.mergeDataSetFields(entry, object);
        return null;
    }

    private static String normalizeQuery(JsonObject entry, DataCompositionSchemaDataSetQuery query, String name)
    {
        entry.addProperty(KEY_TYPE, "query"); //$NON-NLS-1$
        if (!entry.has(KEY_QUERY))
        {
            if (query == null || query.getQuery() == null || query.getQuery().isEmpty())
            {
                return "Creating query data set '" + name + "' requires a non-empty 'query'. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Pass the exact 1C query text; existing data sets may omit it on partial update."; //$NON-NLS-1$
            }
            entry.addProperty(KEY_QUERY, query.getQuery());
        }
        if (query != null)
        {
            if (!entry.has(KEY_DATA_SOURCE) && query.getDataSource() != null)
            {
                entry.addProperty(KEY_DATA_SOURCE, query.getDataSource());
            }
            if (!entry.has(KEY_AUTO_FILL))
            {
                entry.addProperty(KEY_AUTO_FILL, query.isAutoFillAvailableFields());
            }
            DcsFieldDefaults.mergeDataSetFields(entry, query);
        }
        return null;
    }

    private static String normalizeUnionDataSet(JsonObject entry,
        DataCompositionSchemaDataSetUnion existing, String name,
        DcsWriter.DataSetValidationContext dataSetValidation, List<String> dataSetPath)
    {
        if (entry.has(KEY_QUERY))
        {
            return "Union data set '" + name + "' cannot declare 'query'. Remove 'query'; " //$NON-NLS-1$ //$NON-NLS-2$
                + "put each query in a nested data set under 'items'."; //$NON-NLS-1$
        }
        entry.addProperty(KEY_TYPE, "union"); //$NON-NLS-1$
        if (existing != null)
        {
            DcsFieldDefaults.mergeDataSetFields(entry, existing);
        }
        if (!entry.has(KEY_ITEMS) || !entry.get(KEY_ITEMS).isJsonArray())
        {
            return null;
        }
        for (JsonObject child : DcsSchemaPayload.objects(entry.getAsJsonArray(KEY_ITEMS)))
        {
            String childName = DcsSchemaJson.stringMember(child, KEY_NAME);
            DataSet current = existing == null ? null : findDataSet(existing.getItems(), childName);
            String error = normalizeDataSet(child, current, childName, dataSetValidation, dataSetPath);
            if (error != null) return error;
        }
        return null;
    }
}
