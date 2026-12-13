/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.replace;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.CalculatedFieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.TotalFieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com.google.gson.JsonObject;

/** Applies declared calculated and total fields and their expressions. */
final class DcsSchemaExpressions
{
    private DcsSchemaExpressions() {}

    /**
     * Find-or-updates each planned calculated field by {@code dataPath}, writing its {@code expression}
     * and optional {@code title}. Returns the number of calculated fields applied (created or updated).
     */
    static int applyCalculatedFields(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (CalculatedFieldPlan calcPlan : plan.calculatedFields)
        {
            applyCalculatedField(schema, calcPlan);
        }
        return plan.calculatedFields.size();
    }

    /** Find-or-updates every total field by its {@code dataPath}. */
    static int applyTotalFields(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (TotalFieldPlan totalPlan : plan.totalFields)
        {
            DataCompositionSchemaTotalField field = getOrCreateTotalField(schema, totalPlan.dataPath);
            field.setDataPath(totalPlan.dataPath);
            if (totalPlan.members.has(KEY_EXPRESSION))
            {
                field.setExpression(totalPlan.expression);
            }
            if (totalPlan.groups != null)
            {
                field.getGroups().clear();
                field.getGroups().addAll(totalPlan.groups);
            }
        }
        return plan.totalFields.size();
    }

    /**
     * Writes one calculated field: find-or-creates the {@link DataCompositionSchemaCalculatedField} by
     * data path (an existing one with the same {@code dataPath} is UPDATED in place, never duplicated -
     * the same find-or-update discipline as a query data set / a data set field), then sets its
     * {@code expression} and an optional {@code title} {@link Presentation}.
     */
    private static void applyCalculatedField(DataCompositionSchema schema, CalculatedFieldPlan plan)
    {
        DataCompositionSchemaCalculatedField field = getOrCreateCalculatedField(schema, plan.dataPath);
        field.setDataPath(plan.dataPath);
        if (plan.members.has(KEY_EXPRESSION))
        {
            field.setExpression(plan.expression);
        }
        if (plan.title != null)
        {
            field.setTitle(DcsPresentationParser.build(plan.title));
        }
        applyResolvedCalculatedMembers(field, plan.resolved, plan.members);
    }

    private static void applyResolvedCalculatedMembers(DataCompositionSchemaCalculatedField field,
        ResolvedMembers resolved, JsonObject members)
    {
        if (resolved == null) return;
        if (members.has(KEY_VALUE_TYPE))
            field.setValueType(resolved.valueType);
        if (members.has(KEY_APPEARANCE)) field.setAppearance(resolved.appearance);
        if (members.has(KEY_USE_RESTRICTION))
            field.setUseRestriction(resolved.attributeUseRestriction);
        if (members.has(KEY_PRESENTATION_EXPRESSION))
            field.setPresentationExpression(resolved.presentationExpression);
        if (members.has(KEY_ORDER_EXPRESSION))
            replace(field.getOrderExpression(), resolved.orderExpressions);
        if (members.has(KEY_AVAILABLE_VALUES))
            replace(field.getAvailableValues(), resolved.availableValues);
        if (members.has(KEY_INPUT_PARAMETERS)) field.setInputParameters(resolved.inputParameters);
    }

    /** Find-or-creates a total field by data path. */
    private static DataCompositionSchemaTotalField getOrCreateTotalField(DataCompositionSchema schema,
        String dataPath)
    {
        for (DataCompositionSchemaTotalField existing : schema.getTotalFields())
        {
            if (dataPath.equals(existing.getDataPath()))
            {
                return existing;
            }
        }
        DataCompositionSchemaTotalField field = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchemaTotalField();
        schema.getTotalFields().add(field);
        return field;
    }

    /** Find-or-creates a calculated field by data path (mirrors {@link DcsDataSetFields#getOrCreateField}). */
    private static DataCompositionSchemaCalculatedField getOrCreateCalculatedField(DataCompositionSchema schema,
        String dataPath)
    {
        for (DataCompositionSchemaCalculatedField existing : schema.getCalculatedFields())
        {
            if (dataPath.equals(existing.getDataPath()))
            {
                return existing;
            }
        }
        DataCompositionSchemaCalculatedField field = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchemaCalculatedField();
        schema.getCalculatedFields().add(field);
        return field;
    }
}
