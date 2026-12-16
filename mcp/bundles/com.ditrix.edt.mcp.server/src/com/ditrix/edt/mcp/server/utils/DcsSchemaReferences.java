/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.TYPE_DATA_SET;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.TYPE_DATA_SOURCE;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.TYPE_PARAMETER;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Checks links, sources and hierarchy references against the assembled schema. */
final class DcsSchemaReferences
{
    private DcsSchemaReferences() {}

    static String assembledReferenceError(DataCompositionSchema schema, String rootFqn)
    {
        Set<String> dataSetNames = new LinkedHashSet<>();
        List<DataSet> dataSets = new ArrayList<>();
        collectDataSets(schema.getDataSets(), dataSetNames, dataSets);
        Set<String> parameterNames = guardedNames(schema.getParameters(), DataCompositionSchemaParameter::getName);
        String error = linkReferenceError(schema, rootFqn, dataSetNames, parameterNames);
        if (error != null) return error;
        error = sourceReferenceError(schema, rootFqn, dataSets);
        if (error != null) return error;
        return fieldReferenceError(schema, rootFqn, dataSets, dataSetNames, parameterNames);
    }

    private static <T> Set<String> guardedNames(List<T> items, java.util.function.Function<T, String> nameOf)
    {
        Set<String> names = new LinkedHashSet<>();
        for (T item : items)
        {
            String name = nameOf.apply(item);
            if (name != null && !name.isEmpty()) names.add(guardIdentity(name));
        }
        return names;
    }

    private static String linkReferenceError(DataCompositionSchema schema, String rootFqn,
        Set<String> dataSetNames, Set<String> parameterNames)
    {
        for (int i = 0; i < schema.getDataSetLinks().size(); i++)
        {
            DataCompositionSchemaDataSetLink link = schema.getDataSetLinks().get(i);
            String address = DcsAddress.render(rootFqn,
                Arrays.asList("dataSetLinks", Integer.toString(i))); //$NON-NLS-1$
            String error = dataSetLinkReferenceError(link.getSourceDataSet(), "sourceDataSet", //$NON-NLS-1$
                address, dataSetNames);
            if (error != null) return error;
            error = dataSetLinkReferenceError(link.getDestinationDataSet(), "destinationDataSet", //$NON-NLS-1$
                address, dataSetNames);
            if (error != null) return error;
            error = dataSetLinkParameterReferenceError(link.getParameter(), address, parameterNames);
            if (error != null) return error;
        }
        return null;
    }

    private static String sourceReferenceError(DataCompositionSchema schema, String rootFqn, List<DataSet> dataSets)
    {
        Set<String> dataSourceNames = guardedNames(schema.getDataSources(), DataCompositionSchemaDataSource::getName);
        for (DataSet dataSet : dataSets)
        {
            String dataSource;
            if (dataSet instanceof DataCompositionSchemaDataSetQuery)
            {
                dataSource = ((DataCompositionSchemaDataSetQuery)dataSet).getDataSource();
            }
            else if (dataSet instanceof DataCompositionSchemaDataSetObject)
            {
                dataSource = ((DataCompositionSchemaDataSetObject)dataSet).getDataSource();
            }
            else
            {
                dataSource = null;
            }
            if (dataSource == null || dataSource.isEmpty()
                || dataSourceNames.contains(guardIdentity(dataSource)))
            {
                continue;
            }
            List<String> addresses = DcsReadProjection.referenceAddresses(schema, rootFqn,
                TYPE_DATA_SOURCE, dataSource);
            String address = addresses.isEmpty() ? rootFqn : String.join(", ", addresses); //$NON-NLS-1$
            return "Data set at '" + address //$NON-NLS-1$
                + "' has dangling dataSource '" + dataSource //$NON-NLS-1$
                + "' after assembling the schema. Add or keep a data source named '" + dataSource //$NON-NLS-1$
                + "' in the assembled schema (include it in the replacement body when replacing), " //$NON-NLS-1$
                + "or update/remove the referring nodes first and retry."; //$NON-NLS-1$
        }
        return null;
    }

    private static String fieldReferenceError(DataCompositionSchema schema, String rootFqn,
        List<DataSet> dataSets, Set<String> dataSetNames, Set<String> parameterNames)
    {
        for (DataSet dataSet : dataSets)
        {
            for (DataSetField raw : dataSet.getFields())
            {
                if (!(raw instanceof DataCompositionSchemaDataSetField)) continue;
                DataCompositionSchemaDataSetField field =
                    (DataCompositionSchemaDataSetField)raw;
                String error = hierarchyReferenceError(schema, rootFqn,
                    field.getInHierarchyDataSet(), "inHierarchyDataSet", TYPE_DATA_SET, //$NON-NLS-1$
                    "data set", dataSetNames); //$NON-NLS-1$
                if (error != null) return error;
                error = hierarchyReferenceError(schema, rootFqn,
                    field.getInHierarchyDataSetParameter(), "inHierarchyDataSetParameter", //$NON-NLS-1$
                    TYPE_PARAMETER, "parameter", parameterNames); //$NON-NLS-1$
                if (error != null) return error;
            }
        }
        return null;
    }

    private static String hierarchyReferenceError(DataCompositionSchema schema, String rootFqn,
        String identity, String member, String targetKind, String targetLabel,
        Set<String> targets)
    {
        if (identity == null || identity.isEmpty()
            || targets.contains(guardIdentity(identity)))
        {
            return null;
        }
        List<String> addresses = DcsReadProjection.referenceAddresses(schema, rootFqn,
            targetKind, identity);
        String address = addresses.isEmpty() ? rootFqn : String.join(", ", addresses); //$NON-NLS-1$
        return "Field at '" + address + "' has dangling " + member + " '" + identity //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' after assembling the schema. Add or keep a " + targetLabel + " named '" //$NON-NLS-1$ //$NON-NLS-2$
            + identity + "' in the assembled schema (include it in the replacement body when " //$NON-NLS-1$
            + "replacing), or update/remove the referring field first and retry."; //$NON-NLS-1$
    }

    private static void collectDataSets(List<DataSet> candidates, Set<String> names,
        List<DataSet> dataSets)
    {
        for (DataSet dataSet : candidates)
        {
            dataSets.add(dataSet);
            if (dataSet.getName() != null && !dataSet.getName().isEmpty())
            {
                names.add(guardIdentity(dataSet.getName()));
            }
            if (dataSet instanceof DataCompositionSchemaDataSetUnion)
            {
                collectDataSets(((DataCompositionSchemaDataSetUnion)dataSet).getItems(), names,
                    dataSets);
            }
        }
    }

    private static String dataSetLinkReferenceError(String identity, String member, String address,
        Set<String> dataSetNames)
    {
        if (identity == null || identity.isEmpty()
            || dataSetNames.contains(guardIdentity(identity)))
        {
            return null;
        }
        return "Data-set link at '" + address + "' has dangling " + member + " '" //$NON-NLS-1$ //$NON-NLS-2$
            + identity
            + "' after assembling the schema. Add or keep a data set named '" + identity //$NON-NLS-1$
            + "' in the assembled schema (include it in the replacement body when replacing), " //$NON-NLS-1$
            + "or update/remove the referring nodes first and retry."; //$NON-NLS-1$
    }

    private static String dataSetLinkParameterReferenceError(String identity, String address,
        Set<String> parameterNames)
    {
        if (identity == null || identity.isEmpty()
            || parameterNames.contains(guardIdentity(identity)))
        {
            return null;
        }
        return "Data-set link at '" + address + "' has dangling parameter '" + identity //$NON-NLS-1$ //$NON-NLS-2$
            + "' after assembling the schema. Add or keep a parameter named '" + identity //$NON-NLS-1$
            + "' in the assembled schema (include it in the replacement body when replacing), " //$NON-NLS-1$
            + "or update/remove the referring nodes first and retry."; //$NON-NLS-1$
    }

    /**
     * Normalizes identities only for conservative reference guards. Natural-key lookup, pointer
     * resolution, duplicate detection and collision checks deliberately remain exact; changing
     * those would alter which node an address selects rather than merely refusing a risky write.
     */
    private static String guardIdentity(String identity)
    {
        return identity.toLowerCase(Locale.ROOT);
    }
}
