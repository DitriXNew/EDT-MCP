/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.resolveOrderExpressions;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.buildUseRestriction;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.findCalculatedField;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaModel.findField;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.CalculatedFieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.DataSetPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.FieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.ResolvedMembers;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.UseRestrictionResult;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves calculated fields and the nested dataset hierarchy in schema order. */
final class DcsFieldMembers
{
    private final DcsMemberResolver resolver;

    DcsFieldMembers(DcsMemberResolver resolver)
    {
        this.resolver = resolver;
    }

    String resolveCalculatedMembers(DataCompositionSchema schema, DcsSchemaPlan plan)
    {
        for (int i = 0; i < plan.calculatedFields.size(); i++)
        {
            CalculatedFieldPlan item = plan.calculatedFields.get(i);
            DataCompositionSchemaCalculatedField current = findCalculatedField(schema, item.dataPath);
            String error = resolveCalculated(item, current, KEY_CALCULATED_FIELDS + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private String resolveCalculated(CalculatedFieldPlan item, DataCompositionSchemaCalculatedField current, String path)
    {
        item.resolved = new ResolvedMembers();
        String error = resolver.resolveCommonMembers(item.members, item.resolved,
            current == null ? null : current.getValueType(), current == null ? null : current.getAppearance(), path);
        if (error != null) return error;
        UseRestrictionResult restriction = parseUseRestrictionMember(item.members, KEY_USE_RESTRICTION, path,
            current == null ? null : current.getUseRestriction());
        if (restriction.error != null) return restriction.error;
        item.resolved.attributeUseRestriction = restriction.plan == null ? null : buildUseRestriction(restriction.plan);
        return resolveOrderExpressions(item.members, KEY_ORDER_EXPRESSION, item.resolved, path);
    }

    String resolveDataSetMembers(List<DataSet> existing, List<DataSetPlan> plans, String path)
    {
        for (int i = 0; i < plans.size(); i++)
        {
            DataSetPlan setPlan = plans.get(i);
            DataSet currentSet = findDataSet(existing, setPlan.name);
            String setPath = path + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = resolveFields(currentSet, setPlan, setPath);
            if (error != null) return error;
            if (currentSet instanceof DataCompositionSchemaDataSetUnion union)
            {
                error = resolveDataSetMembers(union.getItems(), setPlan.items, setPath + "." + KEY_ITEMS); //$NON-NLS-1$
            }
            else if (!setPlan.items.isEmpty())
            {
                error = resolveDataSetMembers(Collections.emptyList(), setPlan.items, setPath + "." + KEY_ITEMS); //$NON-NLS-1$
            }
            if (error != null) return error;
        }
        return null;
    }

    private String resolveFields(DataSet currentSet, DataSetPlan setPlan, String path)
    {
        for (int j = 0; j < setPlan.fields.size(); j++)
        {
            FieldPlan item = setPlan.fields.get(j);
            DataCompositionSchemaDataSetField current = currentSet == null ? null
                : findField(currentSet, item.dataPath);
            item.resolved = new ResolvedMembers();
            String itemPath = path + "." + KEY_FIELDS + "[" + j + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String fieldError = resolveFieldMembers(item, current, itemPath);
            if (fieldError != null) return fieldError;
        }
        return null;
    }

    private static String resolveHierarchy(FieldPlan item, String itemPath)
    {
        var hierarchy = optionalString(item.members, KEY_IN_HIERARCHY_DATA_SET,
            itemPath);
        if (hierarchy.error != null) return hierarchy.error;
        item.resolved.inHierarchyDataSet = hierarchy.value;
        hierarchy = optionalString(item.members, KEY_IN_HIERARCHY_DATA_SET_PARAMETER,
            itemPath);
        if (hierarchy.error != null) return hierarchy.error;
        item.resolved.inHierarchyDataSetParameter = hierarchy.value;
        return null;
    }

    private String resolveFieldMembers(FieldPlan item, DataCompositionSchemaDataSetField current, String itemPath)
    {
        String error = resolver.resolveCommonMembers(item.members, item.resolved,
            current == null ? null : current.getValueType(), current == null ? null : current.getAppearance(), itemPath);
        if (error != null) return error;
        UseRestrictionResult restriction = parseUseRestrictionMember(item.members,
            KEY_ATTRIBUTE_USE_RESTRICTION, itemPath,
            current == null ? null : current.getAttributeUseRestriction());
        if (restriction.error != null) return restriction.error;
        item.resolved.attributeUseRestriction = restriction.plan == null
            ? null : buildUseRestriction(restriction.plan);
        error = resolveOrderExpressions(item.members, KEY_ORDER_EXPRESSIONS,
            item.resolved, itemPath);
        if (error != null) return error;
        return resolveHierarchy(item, itemPath);
    }

    private static UseRestrictionResult parseUseRestrictionMember(JsonObject members, String key,
        String path, DataCompositionSchemaFieldUseRestriction current)
    {
        if (!members.has(key) || members.get(key).isJsonNull())
            return UseRestrictionResult.ok(null);
        JsonObject wrapper = new JsonObject();
        JsonElement supplied = members.get(key);
        if (supplied.isJsonObject() && current != null)
        {
            JsonObject merged = supplied.getAsJsonObject().deepCopy();
            if (!merged.has(RESTRICTION_FIELD))
                merged.addProperty(RESTRICTION_FIELD, current.isField());
            if (!merged.has(RESTRICTION_CONDITION))
                merged.addProperty(RESTRICTION_CONDITION, current.isCondition());
            if (!merged.has(RESTRICTION_GROUP))
                merged.addProperty(RESTRICTION_GROUP, current.isGroup());
            if (!merged.has(RESTRICTION_ORDER))
                merged.addProperty(RESTRICTION_ORDER, current.isOrder());
            supplied = merged;
        }
        wrapper.add(KEY_USE_RESTRICTION, supplied);
        return DcsSchemaParser.parseUseRestriction(wrapper, path + "." + key); //$NON-NLS-1$
    }
}
