/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.KEY_DATA_PATH;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Finds fields and folders by data path at a single level of the dataset tree. */
final class DcsSchemaFields
{
    private DcsSchemaFields() {}

    static List<String> fieldKeys(DataSet dataSet)
    {
        return fieldKeys(dataSet.getFields());
    }

    static List<String> fieldKeys(List<? extends DataSetField> fields)
    {
        List<String> result = new ArrayList<>();
        for (DataSetField field : fields)
        {
            String value = fieldKey(field);
            if (value != null)
            {
                result.add(value);
            }
        }
        return result;
    }

    static List<DataSetField> dataSetFields(DataSet dataSet, String path)
    {
        return dataSetFields(dataSet.getFields(), path);
    }

    static List<DataSetField> dataSetFields(List<? extends DataSetField> fields,
        String path)
    {
        List<DataSetField> result = new ArrayList<>();
        for (DataSetField field : fields)
        {
            if (path.equals(fieldKey(field)))
            {
                result.add(field);
            }
        }
        return result;
    }

    static String fieldKey(DataSetField field)
    {
        org.eclipse.emf.ecore.EStructuralFeature feature =
            field.eClass().getEStructuralFeature(KEY_DATA_PATH);
        Object value = feature == null ? null : field.eGet(feature);
        return value instanceof String ? (String)value : null;
    }
}
