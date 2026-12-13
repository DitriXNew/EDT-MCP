/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.FieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Checks data set and field subtypes before the first mutation. */
final class DcsDataSetIdentity
{
    private DcsDataSetIdentity() {}

    static String validateDataSetNaturalKeys(List<DataSet> existingDataSets,
        List<DataSetPlan> plans, boolean checkPlanDuplicates, String kind)
    {
        if (checkPlanDuplicates)
        {
            String duplicate = DcsSchemaDuplicates.duplicatePlanKey(plans, dataSet -> dataSet.name, kind);
            if (duplicate != null) return duplicate;
        }
        for (DataSetPlan dataSet : plans)
        {
            String keyError = validateDataSetKey(existingDataSets, dataSet);
            if (keyError != null) return keyError;
        }
        return null;
    }

    private static String validateMatchingDataSet(DataSet matching, DataSetPlan dataSet)
    {
        if (matching != null && !dataSetMatches(matching, dataSet.type))
        {
            return "Data set '" + dataSet.name + "' already exists as kind '" //$NON-NLS-1$ //$NON-NLS-2$
                + dataSetKind(matching) + "', so it cannot also be authored as kind '" //$NON-NLS-1$
                + dataSet.type + "'. Rename the clashing data set or replace its exact node."; //$NON-NLS-1$
        }
        if (matching != null)
        {
            String fieldError = validateFieldSubtypes(matching, dataSet);
            if (fieldError != null)
            {
                return fieldError;
            }
        }
        List<DataSet> existingItems = matching instanceof DataCompositionSchemaDataSetUnion
            ? ((DataCompositionSchemaDataSetUnion)matching).getItems()
            : Collections.emptyList();
        String nestedError = validateDataSetNaturalKeys(existingItems, dataSet.items, true,
            "data set in union '" + dataSet.name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        if (nestedError != null) return nestedError;
        return null;
    }

    private static String validateDataSetKey(List<DataSet> existingDataSets, DataSetPlan dataSet)
    {
        String fieldDuplicate = DcsSchemaDuplicates.duplicatePlanKey(dataSet.fields, field -> field.dataPath,
            "field in data set '" + dataSet.name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        if (fieldDuplicate != null) return fieldDuplicate;
        DataSet matching = null;
        for (DataSet existing : existingDataSets)
        {
            if (!dataSet.name.equals(existing.getName()))
            {
                continue;
            }
            if (matching != null)
            {
                return "Data set natural key '" + dataSet.name //$NON-NLS-1$
                    + "' already occurs more than once. Rename the duplicate in the DCS designer " //$NON-NLS-1$
                    + "before authoring it."; //$NON-NLS-1$
            }
            matching = existing;
        }
        String matchError = validateMatchingDataSet(matching, dataSet);
        if (matchError != null) return matchError;
        return null;
    }

    private static String validateFieldSubtypes(DataSet existing,
        DataSetPlan plan)
    {
        for (FieldPlan field : plan.fields)
        {
            DataSetField matching = null;
            for (DataSetField candidate : existing.getFields())
            {
                String candidatePath = DcsSchemaDuplicates.dataPath(candidate);
                if (!field.dataPath.equals(candidatePath))
                {
                    continue;
                }
                if (matching != null)
                {
                    return "Field natural key '" + field.dataPath + "' in data set '" + plan.name //$NON-NLS-1$ //$NON-NLS-2$
                        + "' already occurs more than once. Rename the duplicate in the DCS designer."; //$NON-NLS-1$
                }
                matching = candidate;
            }
            if (matching != null && !(matching instanceof DataCompositionSchemaDataSetField))
            {
                return "Field '" + field.dataPath + "' in data set '" + plan.name //$NON-NLS-1$ //$NON-NLS-2$
                    + "' already exists as subtype '" + matching.eClass().getName() //$NON-NLS-1$
                    + "', so it cannot also be authored as a regular field. Rename the clashing " //$NON-NLS-1$
                    + "field, or use action='replace' when subtype replacement is available."; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String dataSetKind(DataSet dataSet)
    {
        if (dataSet instanceof DataCompositionSchemaDataSetQuery) return TYPE_QUERY;
        if (dataSet instanceof DataCompositionSchemaDataSetObject) return TYPE_OBJECT;
        if (dataSet instanceof DataCompositionSchemaDataSetUnion) return TYPE_UNION;
        String className = dataSet.eClass().getName();
        if (className.endsWith("DataSetObject")) //$NON-NLS-1$
        {
            return "object"; //$NON-NLS-1$
        }
        if (className.endsWith("DataSetUnion")) //$NON-NLS-1$
        {
            return "union"; //$NON-NLS-1$
        }
        return className;
    }

    private static boolean dataSetMatches(DataSet dataSet, String type)
    {
        return TYPE_QUERY.equals(type) && dataSet instanceof DataCompositionSchemaDataSetQuery
            || TYPE_OBJECT.equals(type) && dataSet instanceof DataCompositionSchemaDataSetObject
            || TYPE_UNION.equals(type) && dataSet instanceof DataCompositionSchemaDataSetUnion;
    }
}
