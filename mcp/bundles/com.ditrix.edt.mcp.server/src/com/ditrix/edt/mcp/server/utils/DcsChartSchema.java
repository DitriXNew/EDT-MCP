/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsChartPaths.lower;

import java.util.LinkedHashMap;
import java.util.Map;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Schema fields, grouping restrictions and resources shared by the chart resolvers for all variants. */
final class DcsChartSchema
{
    final Map<String, FieldInfo> fields;
    final Map<String, String> resources;
    final boolean autoFill;

    DcsChartSchema(DataCompositionSchema schema)
    {
        fields = new LinkedHashMap<>();
        resources = new LinkedHashMap<>();
        boolean anyAutoFill = false;
        for (DataSet dataSet : schema.getDataSets())
        {
            anyAutoFill |= addDataSet(dataSet);
        }
        autoFill = anyAutoFill;
        for (DataCompositionSchemaCalculatedField field : schema.getCalculatedFields())
        {
            String dataPath = field.getDataPath();
            if (dataPath == null || dataPath.isEmpty()) continue;
            boolean groupable = !restrictsGroup(field.getUseRestriction());
            FieldInfo info = fields.computeIfAbsent(lower(dataPath), key -> new FieldInfo(dataPath));
            info.groupable |= groupable;
            info.childrenGroupable |= groupable;
        }
        for (DataCompositionSchemaTotalField total : schema.getTotalFields())
        {
            String dataPath = total.getDataPath();
            if (dataPath != null && !dataPath.isEmpty())
            {
                resources.putIfAbsent(lower(dataPath), dataPath);
            }
        }
    }

    /** Whether {@code path} names a schema field or resource literally. */
    boolean isSchemaPath(String path)
    {
        String key = lower(path);
        return fields.containsKey(key) || resources.containsKey(key);
    }

    /** Whether the data set is or holds an auto-fill query set; lists its fields either way. */
    private boolean addDataSet(DataSet dataSet)
    {
        boolean autoFillSet = dataSet instanceof DataCompositionSchemaDataSetQuery
            && ((DataCompositionSchemaDataSetQuery)dataSet).isAutoFillAvailableFields();
        for (DataSetField field : dataSet.getFields())
        {
            String dataPath = field instanceof DataCompositionSchemaDataSetField
                ? ((DataCompositionSchemaDataSetField)field).getDataPath() : null;
            if (dataPath == null || dataPath.isEmpty()) continue;
            DataCompositionSchemaDataSetField dataSetField = (DataCompositionSchemaDataSetField)field;
            boolean groupable = !restrictsGroup(dataSetField.getUseRestriction());
            FieldInfo info = fields.computeIfAbsent(lower(dataPath), key -> new FieldInfo(dataPath));
            info.groupable |= groupable;
            info.childrenGroupable |= groupable
                && !restrictsGroup(dataSetField.getAttributeUseRestriction());
        }
        if (dataSet instanceof DataCompositionSchemaDataSetUnion)
        {
            for (DataSet item : ((DataCompositionSchemaDataSetUnion)dataSet).getItems())
            {
                autoFillSet |= addDataSet(item);
            }
        }
        return autoFillSet;
    }

    private static boolean restrictsGroup(DataCompositionSchemaFieldUseRestriction restriction)
    {
        return restriction != null && restriction.isGroup();
    }

    String attributeGroupReason(String path)
    {
        for (int dot = path.lastIndexOf('.'); dot > 0; dot = path.lastIndexOf('.', dot - 1))
        {
            String head = path.substring(0, dot);
            if (resources.containsKey(lower(head)))
            {
                return "'" + resources.get(lower(head)) + "' is a resource, and a resource's " //$NON-NLS-1$ //$NON-NLS-2$
                    + "attributes cannot be grouped"; //$NON-NLS-1$
            }
            FieldInfo parent = fields.get(lower(head));
            if (parent != null)
            {
                return parent.childrenGroupable ? null
                    : "the attributes of '" + parent.dataPath + "' are not available for " //$NON-NLS-1$ //$NON-NLS-2$
                        + "grouping (its attribute use restriction forbids it)"; //$NON-NLS-1$
            }
        }
        return autoFill ? null
            : "no schema field, calculated field or user field has this data path"; //$NON-NLS-1$
    }

    /** A schema field that settings can group by. */
    static final class FieldInfo
    {
        final String dataPath;
        boolean groupable;
        boolean childrenGroupable;

        FieldInfo(String dataPath)
        {
            this.dataPath = dataPath;
        }
    }
}
