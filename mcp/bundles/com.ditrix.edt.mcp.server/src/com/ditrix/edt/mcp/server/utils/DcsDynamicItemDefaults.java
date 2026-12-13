/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Carries forward omitted dynamic list member properties. */
final class DcsDynamicItemDefaults
{
    private DcsDynamicItemDefaults() {}

    static void mergeDynamicItemDefaults(JsonObject body, List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields)
    {
        if (DcsDynamicItems.hasArray(body, KEY_FIELDS) && fields != null)
        {
            for (JsonElement element : body.getAsJsonArray(KEY_FIELDS))
            {
                if (!element.isJsonObject()) continue;
                JsonObject entry = element.getAsJsonObject();
                String key = stringMember(entry, KEY_DATA_PATH);
                mergeFieldSource(fields, key, entry);
            }
        }
        if (DcsDynamicItems.hasArray(body, KEY_CALCULATED_FIELDS) && calculatedFields != null)
        {
            for (JsonElement element : body.getAsJsonArray(KEY_CALCULATED_FIELDS))
            {
                if (!element.isJsonObject()) continue;
                JsonObject entry = element.getAsJsonObject();
                String key = stringMember(entry, KEY_DATA_PATH);
                mergeFieldExpression(calculatedFields, key, entry);
            }
        }
    }

    private static void mergeFieldSource(List<DataSetField> fields, String key, JsonObject entry)
    {
        for (DataSetField current : fields)
        {
            org.eclipse.emf.ecore.EStructuralFeature path =
                current.eClass().getEStructuralFeature(KEY_DATA_PATH);
            org.eclipse.emf.ecore.EStructuralFeature source =
                current.eClass().getEStructuralFeature(KEY_FIELD);
            Object currentPath = path == null ? null : current.eGet(path);
            Object currentSource = source == null ? null : current.eGet(source);
            if (key != null && key.equals(currentPath) && !entry.has(KEY_FIELD)
                && currentSource instanceof String && !((String)currentSource).isEmpty())
            {
                entry.addProperty(KEY_FIELD, (String)currentSource);
            }
        }
    }

    private static void mergeFieldExpression(List<DataCompositionSchemaCalculatedField> calculatedFields,
        String key, JsonObject entry)
    {
        for (DataCompositionSchemaCalculatedField current : calculatedFields)
        {
            if (key != null && key.equals(current.getDataPath())
                && !entry.has(KEY_EXPRESSION) && current.getExpression() != null)
            {
                entry.addProperty(KEY_EXPRESSION, current.getExpression());
            }
        }
    }
}
