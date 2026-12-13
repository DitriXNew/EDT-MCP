/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.buildUseRestriction;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.replace;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.FieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.RolePlan;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionDataSetFieldRole;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonObject;

/** Applies data set fields and their role and hierarchy properties. */
final class DcsDataSetFields
{
    private DcsDataSetFields() {}

    /** Applies each data set's explicit fields, returning the total number of fields authored. */
    static int applyFields(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        int count = 0;
        for (DataSetPlan setPlan : plan.dataSets)
        {
            DataSet dataSet = DcsDataSetWriter.getOrCreateDataSet(schema.getDataSets(), setPlan);
            for (FieldPlan fieldPlan : setPlan.fields)
            {
                applyField(dataSet, fieldPlan);
                count++;
            }
            count += applyNestedFields(schema, setPlan, dataSet);
        }
        return count;
    }

    /**
     * Writes one data set field: find-or-creates the {@link DataCompositionSchemaDataSetField} by data
     * path, sets its {@code dataPath} / {@code field} (the source query column, defaulted to the data
     * path), an optional {@code title} {@link Presentation}, and an optional structured role.
     */
    private static void applyField(DataSet dataSet, FieldPlan plan)
    {
        DataCompositionSchemaDataSetField field = getOrCreateField(dataSet, plan.dataPath);
        field.setDataPath(plan.dataPath);
        field.setField(plan.field != null ? plan.field : plan.dataPath);
        if (plan.title != null)
        {
            field.setTitle(DcsPresentationParser.build(plan.title));
        }
        if (plan.role != null)
        {
            field.setRole(buildRole(plan.role));
        }
        if (plan.useRestriction != null)
        {
            field.setUseRestriction(buildUseRestriction(plan.useRestriction));
        }
        applyResolvedFieldMembers(field, plan.resolved, plan.members);
    }

    private static void applyResolvedFieldMembers(DataCompositionSchemaDataSetField field,
        ResolvedMembers resolved, JsonObject members)
    {
        if (resolved == null) return;
        if (members.has(KEY_VALUE_TYPE))
            field.setValueType(resolved.valueType);
        if (members.has(KEY_APPEARANCE)) field.setAppearance(resolved.appearance);
        if (members.has(KEY_ATTRIBUTE_USE_RESTRICTION))
            field.setAttributeUseRestriction(resolved.attributeUseRestriction);
        if (members.has(KEY_PRESENTATION_EXPRESSION))
            field.setPresentationExpression(resolved.presentationExpression);
        if (members.has(KEY_ORDER_EXPRESSIONS))
            replace(field.getOrderExpressions(), resolved.orderExpressions);
        applyHierarchy(field, resolved, members);
        if (members.has(KEY_AVAILABLE_VALUES))
            replace(field.getAvailableValues(), resolved.availableValues);
        if (members.has(KEY_INPUT_PARAMETERS)) field.setInputParameters(resolved.inputParameters);
    }

    private static void applyHierarchy(DataCompositionSchemaDataSetField field,
        ResolvedMembers resolved, JsonObject members)
    {
        if (members.has(KEY_IN_HIERARCHY_DATA_SET))
            field.setInHierarchyDataSet(resolved.inHierarchyDataSet);
        if (members.has(KEY_IN_HIERARCHY_DATA_SET_PARAMETER))
            field.setInHierarchyDataSetParameter(resolved.inHierarchyDataSetParameter);
    }

    /** Builds a {@link DataCompositionDataSetFieldRole} from a validated role plan (only set flags). */
    private static DataCompositionDataSetFieldRole buildRole(RolePlan plan)
    {
        DataCompositionDataSetFieldRole role =
            com._1c.g5.v8.dt.dcs.model.common.DcsFactory.eINSTANCE.createDataCompositionDataSetFieldRole();
        if (plan.dimension != null)
        {
            role.setDimension(plan.dimension.booleanValue());
        }
        if (plan.main != null)
        {
            role.setMain(plan.main.booleanValue());
        }
        if (plan.required != null)
        {
            role.setRequired(plan.required.booleanValue());
        }
        if (plan.ignoreNullValues != null)
        {
            role.setIgnoreNullValues(plan.ignoreNullValues.booleanValue());
        }
        if (plan.dimensionAttribute != null)
        {
            role.setDimensionAttribute(plan.dimensionAttribute.booleanValue());
        }
        if (plan.account != null)
        {
            role.setAccount(plan.account.booleanValue());
        }
        if (plan.balance != null)
        {
            role.setBalance(plan.balance.booleanValue());
        }
        applyPeriodRole(role, plan);
        return role;
    }

    private static void applyPeriodRole(DataCompositionDataSetFieldRole role, RolePlan plan)
    {
        if (plan.periodType != null)
        {
            role.setPeriodType(plan.periodType);
        }
        if (plan.periodNumber != null)
        {
            role.setPeriodNumber(plan.periodNumber.intValue());
        }
    }

    /** Find-or-creates a data set field by data path. */
    private static DataCompositionSchemaDataSetField getOrCreateField(DataSet dataSet,
        String dataPath)
    {
        for (DataSetField existing : dataSet.getFields())
        {
            if (existing instanceof DataCompositionSchemaDataSetField
                && dataPath.equals(((DataCompositionSchemaDataSetField)existing).getDataPath()))
            {
                return (DataCompositionSchemaDataSetField)existing;
            }
        }
        DataCompositionSchemaDataSetField field = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchemaDataSetField();
        dataSet.getFields().add(field);
        return field;
    }

    private static int applyNestedFields(DataCompositionSchema schema, DataSetPlan plan, DataSet dataSet)
    {
        if (!(dataSet instanceof DataCompositionSchemaDataSetUnion)) return 0;
        int count = 0;
        List<DataSet> targets = ((DataCompositionSchemaDataSetUnion)dataSet).getItems();
        for (DataSetPlan child : plan.items)
        {
            DataSet target = DcsDataSetWriter.getOrCreateDataSet(targets, child);
            for (FieldPlan field : child.fields)
            {
                applyField(target, field);
                count++;
            }
            count += applyNestedFields(schema, child, target);
        }
        return count;
    }
}
