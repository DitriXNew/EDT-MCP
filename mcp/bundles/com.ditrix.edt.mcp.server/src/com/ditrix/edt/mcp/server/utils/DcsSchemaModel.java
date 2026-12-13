/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetLinkPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.UseRestrictionPlan;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Looks up schema members and applies data set links. */
final class DcsSchemaModel
{
    private DcsSchemaModel() {}

    static DataSet findDataSet(List<DataSet> dataSets, String name)
    {
        for (DataSet item : dataSets) if (name.equals(item.getName())) return item;
        return null;
    }

    static DataCompositionSchemaDataSetField findField(DataSet dataSet, String dataPath)
    {
        for (DataSetField item : dataSet.getFields())
            if (item instanceof DataCompositionSchemaDataSetField
                && dataPath.equals(((DataCompositionSchemaDataSetField)item).getDataPath()))
                return (DataCompositionSchemaDataSetField)item;
        return null;
    }

    static DataCompositionSchemaCalculatedField findCalculatedField(
        DataCompositionSchema schema, String dataPath)
    {
        for (DataCompositionSchemaCalculatedField item : schema.getCalculatedFields())
            if (dataPath.equals(item.getDataPath())) return item;
        return null;
    }

    static DataCompositionSchemaParameter findParameter(DataCompositionSchema schema,
        String name)
    {
        for (DataCompositionSchemaParameter item : schema.getParameters())
            if (name.equals(item.getName())) return item;
        return null;
    }

    static void applyDataSetLinks(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (DataSetLinkPlan linkPlan : plan.dataSetLinks)
        {
            DataCompositionSchemaDataSetLink link =
                com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
                    .createDataCompositionSchemaDataSetLink();
            link.setSourceDataSet(linkPlan.sourceDataSet);
            link.setDestinationDataSet(linkPlan.destinationDataSet);
            link.setSourceExpression(linkPlan.sourceExpression);
            link.setDestinationExpression(linkPlan.destinationExpression);
            if (linkPlan.parameter != null) link.setParameter(linkPlan.parameter);
            if (linkPlan.parameterListAllowed != null)
                link.setParameterListAllowed(linkPlan.parameterListAllowed.booleanValue());
            if (linkPlan.linkCondition != null) link.setLinkConditionExpression(linkPlan.linkCondition);
            if (linkPlan.startExpression != null) link.setStartExpression(linkPlan.startExpression);
            if (linkPlan.required != null) link.setRequired(linkPlan.required.booleanValue());
            schema.getDataSetLinks().add(link);
        }
    }

    static <T> void replace(List<T> target, List<T> values)
    {
        target.clear();
        if (values != null) target.addAll(values);
    }

    /** Builds one field-use restriction after its complete shape has been validated. */
    static DataCompositionSchemaFieldUseRestriction buildUseRestriction(UseRestrictionPlan plan)
    {
        DataCompositionSchemaFieldUseRestriction restriction =
            com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
                .createDataCompositionSchemaFieldUseRestriction();
        if (plan.field != null)
        {
            restriction.setField(plan.field.booleanValue());
        }
        if (plan.condition != null)
        {
            restriction.setCondition(plan.condition.booleanValue());
        }
        if (plan.group != null)
        {
            restriction.setGroup(plan.group.booleanValue());
        }
        if (plan.order != null)
        {
            restriction.setOrder(plan.order.booleanValue());
        }
        return restriction;
    }
}
