/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonObject;

/** Merges declared field, role and use restriction defaults. */
final class DcsFieldDefaults
{
    private static final String USE_RESTRICTION = "useRestriction"; //$NON-NLS-1$

    private DcsFieldDefaults() {}

    static void mergeDataSetFields(JsonObject entry, DataSet dataSet)
    {
        if (!entry.has(KEY_FIELDS) || !entry.get(KEY_FIELDS).isJsonArray()) return;
        for (JsonObject field : DcsSchemaPayload.objects(entry.getAsJsonArray(KEY_FIELDS)))
        {
            String path = DcsSchemaJson.stringMember(field, KEY_DATA_PATH);
            DataCompositionSchemaDataSetField current = findField(dataSet, path);
            if (current != null) mergeFieldDefaults(field, current);
        }
    }

    private static DataCompositionSchemaDataSetField findField(DataSet dataSet,
        String path)
    {
        for (DataSetField field : dataSet.getFields())
        {
            if (field instanceof DataCompositionSchemaDataSetField
                && path != null && path.equals(((DataCompositionSchemaDataSetField)field).getDataPath()))
            {
                return (DataCompositionSchemaDataSetField)field;
            }
        }
        return null;
    }

    static void mergeFieldDefaults(JsonObject body, DataCompositionSchemaDataSetField current)
    {
        if (!body.has(KEY_FIELD) && current.getField() != null)
        {
            body.addProperty(KEY_FIELD, current.getField());
        }
        if (body.has("role") && body.get("role").isJsonObject() && current.getRole() != null) //$NON-NLS-1$ //$NON-NLS-2$
        {
            mergeRole(body.getAsJsonObject("role"), current);
        }
        if (body.has(USE_RESTRICTION) && body.get(USE_RESTRICTION).isJsonObject()
            && current.getUseRestriction() != null)
        {
            JsonObject restriction = body.getAsJsonObject(USE_RESTRICTION);
            addMissing(restriction, "field", current.getUseRestriction().isField()); //$NON-NLS-1$
            addMissing(restriction, "condition", current.getUseRestriction().isCondition()); //$NON-NLS-1$
            addMissing(restriction, "group", current.getUseRestriction().isGroup()); //$NON-NLS-1$
            addMissing(restriction, "order", current.getUseRestriction().isOrder()); //$NON-NLS-1$
        }
    }

    private static void mergeRole(JsonObject role, DataCompositionSchemaDataSetField current)
    {
        addMissing(role, "dimension", current.getRole().isDimension()); //$NON-NLS-1$
        addMissing(role, "main", current.getRole().isMain()); //$NON-NLS-1$
        addMissing(role, "required", current.getRole().isRequired()); //$NON-NLS-1$
        addMissing(role, "ignoreNullValues", current.getRole().isIgnoreNullValues()); //$NON-NLS-1$
        addMissing(role, "dimensionAttribute", current.getRole().isDimensionAttribute()); //$NON-NLS-1$
        addMissing(role, "account", current.getRole().isAccount()); //$NON-NLS-1$
        addMissing(role, "balance", current.getRole().isBalance()); //$NON-NLS-1$
        if (!role.has("periodType") && current.getRole().getPeriodType() != null) //$NON-NLS-1$
        {
            role.addProperty("periodType", current.getRole().getPeriodType().getLiteral()); //$NON-NLS-1$
        }
        if (!role.has("periodNumber")) //$NON-NLS-1$
        {
            role.addProperty("periodNumber", current.getRole().getPeriodNumber()); //$NON-NLS-1$
        }
    }

    private static void addMissing(JsonObject object, String member, boolean value)
    {
        if (!object.has(member))
        {
            object.addProperty(member, value);
        }
    }
}
