/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Checks natural key uniqueness across planned and existing schema members. */
final class DcsSchemaDuplicates
{
    private DcsSchemaDuplicates() {}

    /** Validates every natural key and subtype collision before the first schema mutation. */
    static String validateNaturalKeys(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        String duplicate = duplicatePlanKey(plan.dataSources, source -> source.name, "data source"); //$NON-NLS-1$
        if (duplicate == null)
        {
            duplicate = duplicatePlanKey(plan.dataSets, dataSet -> dataSet.name, "data set"); //$NON-NLS-1$
        }
        if (duplicate == null)
        {
            duplicate = duplicatePlanKey(plan.parameters, parameter -> parameter.name, "parameter"); //$NON-NLS-1$
        }
        if (duplicate == null)
        {
            duplicate = duplicatePlanKey(plan.calculatedFields, field -> field.dataPath,
                "calculated field"); //$NON-NLS-1$
        }
        if (duplicate == null)
        {
            duplicate = duplicatePlanKey(plan.totalFields, field -> field.dataPath, "total field"); //$NON-NLS-1$
        }
        if (duplicate != null)
        {
            return duplicate;
        }

        String dataSetError = DcsDataSetIdentity.validateDataSetNaturalKeys(schema.getDataSets(), plan.dataSets, false,
            "data set"); //$NON-NLS-1$
        if (dataSetError != null)
        {
            return dataSetError;
        }
        return existingDuplicateKeys(schema);
    }

    private static String existingDuplicateKeys(DataCompositionSchema schema)
    {
        String error = duplicateExisting(schema.getDataSources(), source -> source.getName(),
            "data source"); //$NON-NLS-1$
        if (error == null)
        {
            error = duplicateExisting(schema.getParameters(), parameter -> parameter.getName(),
                "parameter"); //$NON-NLS-1$
        }
        if (error == null)
        {
            error = duplicateExisting(schema.getCalculatedFields(), field -> field.getDataPath(),
                "calculated field"); //$NON-NLS-1$
        }
        if (error == null)
        {
            error = duplicateExisting(schema.getTotalFields(), field -> field.getDataPath(),
                "total field"); //$NON-NLS-1$
        }
        return error;
    }

    static <T> String duplicatePlanKey(List<T> values,
        java.util.function.Function<T, String> keyFunction, String kind)
    {
        Set<String> seen = new HashSet<>();
        for (T value : values)
        {
            String key = keyFunction.apply(value);
            if (!seen.add(key))
            {
                return "The body names " + kind + " natural key '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "' more than once. Keep exactly one entry for that key."; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static <T> String duplicateExisting(List<T> values,
        java.util.function.Function<T, String> keyFunction, String kind)
    {
        Set<String> seen = new HashSet<>();
        for (T value : values)
        {
            String key = keyFunction.apply(value);
            if (key != null && !seen.add(key))
            {
                return "Existing " + kind + " natural key '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "' occurs more than once. Rename the duplicate in the DCS designer before " //$NON-NLS-1$
                    + "authoring it."; //$NON-NLS-1$
            }
        }
        return null;
    }

    static String dataPath(DataSetField field)
    {
        org.eclipse.emf.ecore.EStructuralFeature feature =
            field.eClass().getEStructuralFeature(KEY_DATA_PATH);
        Object value = feature == null ? null : field.eGet(feature);
        return value instanceof String ? (String)value : null;
    }
}
