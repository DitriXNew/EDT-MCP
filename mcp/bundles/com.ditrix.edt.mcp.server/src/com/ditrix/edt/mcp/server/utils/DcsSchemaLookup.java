/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.Request;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;

/** Looks up schema members by natural keys and formats missing-key diagnostics. */
final class DcsSchemaLookup
{
    private DcsSchemaLookup() {}

    static String dataSetKind(DataSet dataSet)
    {
        if (dataSet instanceof DataCompositionSchemaDataSetObject) return "object"; //$NON-NLS-1$
        if (dataSet instanceof DataCompositionSchemaDataSetUnion) return "union"; //$NON-NLS-1$
        return "query"; //$NON-NLS-1$
    }

    static DataSet findDataSet(DataCompositionSchema schema, String name)
    {
        return findDataSet(schema.getDataSets(), name);
    }

    static DataSet findDataSet(List<DataSet> dataSets, String name)
    {
        for (DataSet dataSet : dataSets)
        {
            if (name != null && name.equals(dataSet.getName()))
            {
                return dataSet;
            }
        }
        return null;
    }

    static List<String> dataSetKeys(List<DataSet> dataSets)
    {
        List<String> result = new ArrayList<>();
        for (DataSet dataSet : dataSets) result.add(dataSet.getName());
        return result;
    }

    static List<DataSet> matchingDataSets(List<DataSet> dataSets, String key)
    {
        List<DataSet> result = new ArrayList<>();
        for (DataSet dataSet : dataSets)
        {
            if (key.equals(dataSet.getName())) result.add(dataSet);
        }
        return result;
    }

    static List<String> keys(DataCompositionSchema schema, String collection, String parent)
    {
        List<String> result = new ArrayList<>();
        switch (collection)
        {
            case "dataSources" -> schema.getDataSources().forEach(item -> result.add(item.getName())); //$NON-NLS-1$
            case "dataSets" -> { return dataSetKeys(schema.getDataSets()); } //$NON-NLS-1$
            case "parameters" -> schema.getParameters().forEach(item -> result.add(item.getName())); //$NON-NLS-1$
            case "calculatedFields" -> schema.getCalculatedFields().forEach(item -> result.add(item.getDataPath())); //$NON-NLS-1$
            case "totalFields" -> schema.getTotalFields().forEach(item -> result.add(item.getDataPath())); //$NON-NLS-1$
            case "fields" -> { //$NON-NLS-1$
                DataSet dataSet = findDataSet(schema, parent);
                if (dataSet != null) return DcsSchemaFields.fieldKeys(dataSet);
            }
            default -> { /* any other collection has no keys */ }
        }
        return result;
    }

    static String missing(Request request, String key, List<String> existing)
    {
        return "action='update' could not find " + request.type + " '" + key + "' at '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + request.address + "'. Existing keys at that level: " + display(existing) //$NON-NLS-1$
            + ". Copy one of those addresses from dcs action='get', or use action='upsert' to create '" //$NON-NLS-1$
            + key + "'."; //$NON-NLS-1$
    }

    static String display(List<String> values)
    {
        return values.isEmpty() ? "(none)" : String.join(", ", values); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
