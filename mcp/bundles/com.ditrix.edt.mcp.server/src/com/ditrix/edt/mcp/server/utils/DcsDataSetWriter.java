/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSourcePlan;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;

/** Creates data sets and data sources, including nested union members. */
final class DcsDataSetWriter
{
    private DcsDataSetWriter() {}

    /**
     * Ensures every declared data source exists, then find-or-creates each query data set and wires its
     * query text / data source / auto-fill flag. Returns the number of data sources present after ensuring
     * (declared + any auto-created default).
     */
    static int applyDataSets(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        applySources(schema, plan);
        String defaultSourceName = plan.dataSources.isEmpty() ? null : plan.dataSources.get(0).name;

        for (DataSetPlan setPlan : plan.dataSets)
        {
            DataSet dataSet = getOrCreateDataSet(schema.getDataSets(), setPlan);
            defaultSourceName = applyDataSet(schema, setPlan, dataSet, defaultSourceName);
        }
        return schema.getDataSources().size();
    }

    private static void applySources(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (DataSourcePlan source : plan.dataSources)
        {
            DataCompositionSchemaDataSource applied = ensureDataSource(schema, source.name, source.type);
            applied.setDataSourceType(source.type);
            if (source.connectionString != null)
            {
                applied.setConnectionString(source.connectionString);
            }
        }
    }

    private static String applyDataSet(DataCompositionSchema schema, DataSetPlan setPlan, DataSet dataSet,
        String defaultSourceName)
    {
        if (dataSet instanceof DataCompositionSchemaDataSetQuery)
        {
            DataCompositionSchemaDataSetQuery query = (DataCompositionSchemaDataSetQuery)dataSet;
            if (setPlan.query != null) query.setQuery(setPlan.query);
            String sourceName = ensureSourceName(schema, setPlan.dataSource, defaultSourceName);
            if (defaultSourceName == null) defaultSourceName = sourceName;
            query.setDataSource(sourceName);
            query.setAutoFillAvailableFields(setPlan.autoFill != null
                ? setPlan.autoFill.booleanValue() : setPlan.fields.isEmpty());
        }
        else if (dataSet instanceof DataCompositionSchemaDataSetObject)
        {
            DataCompositionSchemaDataSetObject object = (DataCompositionSchemaDataSetObject)dataSet;
            String sourceName = ensureSourceName(schema, setPlan.dataSource, defaultSourceName);
            if (defaultSourceName == null) defaultSourceName = sourceName;
            object.setDataSource(sourceName);
            object.setObjectName(setPlan.objectName);
        }
        if (dataSet instanceof DataCompositionSchemaDataSetUnion)
        {
            defaultSourceName = applyNestedDataSets(schema,
                ((DataCompositionSchemaDataSetUnion)dataSet).getItems(), setPlan.items,
                defaultSourceName);
        }
        return defaultSourceName;
    }

    /** Find-or-creates a data source by name, setting its type on create. */
    private static DataCompositionSchemaDataSource ensureDataSource(DataCompositionSchema schema, String name,
        String type)
    {
        for (DataCompositionSchemaDataSource existing : schema.getDataSources())
        {
            if (name.equals(existing.getName()))
            {
                return existing;
            }
        }
        DataCompositionSchemaDataSource source =
            com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE.createDataCompositionSchemaDataSource();
        source.setName(name);
        source.setDataSourceType(type != null ? type : LOCAL_SOURCE_TYPE);
        schema.getDataSources().add(source);
        return source;
    }

    /**
     * Find-or-creates a QUERY data set by name. A pre-existing query data set with the same name is
     * reused; a fresh one is appended otherwise. Model validation rejects a same-named object/union
     * data set before this method is called, because appending a second subtype under the same natural
     * key would produce a schema the 1C serializer refuses.
     */
    static DataSet getOrCreateDataSet(List<DataSet> dataSets, DataSetPlan plan)
    {
        for (DataSet existing : dataSets)
        {
            if (plan.name.equals(existing.getName()))
            {
                return existing;
            }
        }
        DataSet dataSet;
        if (TYPE_OBJECT.equals(plan.type))
            dataSet = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
                .createDataCompositionSchemaDataSetObject();
        else if (TYPE_UNION.equals(plan.type))
            dataSet = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
                .createDataCompositionSchemaDataSetUnion();
        else
            dataSet = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
                .createDataCompositionSchemaDataSetQuery();
        dataSet.setName(plan.name);
        dataSets.add(dataSet);
        return dataSet;
    }

    private static String ensureSourceName(DataCompositionSchema schema, String requested,
        String defaultSourceName)
    {
        String result;
        if (requested != null)
        {
            result = requested;
        }
        else if (defaultSourceName != null)
        {
            result = defaultSourceName;
        }
        else
        {
            result = DEFAULT_DATA_SOURCE_NAME;
        }
        ensureDataSource(schema, result, LOCAL_SOURCE_TYPE);
        return result;
    }

    private static String applyNestedDataSets(DataCompositionSchema schema, List<DataSet> target,
        List<DataSetPlan> plans, String defaultSourceName)
    {
        for (DataSetPlan plan : plans)
        {
            DataSet dataSet = getOrCreateDataSet(target, plan);
            if (dataSet instanceof DataCompositionSchemaDataSetQuery)
            {
                DataCompositionSchemaDataSetQuery query = (DataCompositionSchemaDataSetQuery)dataSet;
                query.setQuery(plan.query);
                String sourceName = ensureSourceName(schema, plan.dataSource, defaultSourceName);
                if (defaultSourceName == null) defaultSourceName = sourceName;
                query.setDataSource(sourceName);
                query.setAutoFillAvailableFields(autoFillFields(plan));
            }
            else if (dataSet instanceof DataCompositionSchemaDataSetObject)
            {
                DataCompositionSchemaDataSetObject object = (DataCompositionSchemaDataSetObject)dataSet;
                object.setObjectName(plan.objectName);
                String sourceName = ensureSourceName(schema, plan.dataSource, defaultSourceName);
                if (defaultSourceName == null) defaultSourceName = sourceName;
                object.setDataSource(sourceName);
            }
            else
            {
                defaultSourceName = applyNestedDataSets(schema,
                    ((DataCompositionSchemaDataSetUnion)dataSet).getItems(), plan.items,
                    defaultSourceName);
            }
        }
        return defaultSourceName;
    }

    private static boolean autoFillFields(DataSetPlan plan)
    {
        return plan.autoFill != null ? plan.autoFill.booleanValue() : plan.fields.isEmpty();
    }
}
