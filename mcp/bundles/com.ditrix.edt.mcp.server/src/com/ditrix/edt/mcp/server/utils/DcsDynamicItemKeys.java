/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates update keys against the current dynamic list. */
final class DcsDynamicItemKeys
{
    private DcsDynamicItemKeys() {}

    static String dynamicUpdateKeysError(List<DataSetField> fields,
        List<DataCompositionSchemaCalculatedField> calculatedFields,
        List<DataCompositionSchemaParameter> parameters, String action, JsonObject body)
    {
        if (!"update".equals(action)) //$NON-NLS-1$
        {
            return null;
        }
        String error = missingDynamicKey(body, KEY_FIELDS, KEY_DATA_PATH,
            dynamicFieldKeys(fields));
        if (error != null)
        {
            return error;
        }
        error = missingDynamicKey(body, KEY_CALCULATED_FIELDS, KEY_DATA_PATH,
            dynamicCalculatedFieldKeys(calculatedFields));
        return error != null ? error
            : missingDynamicKey(body, KEY_PARAMETERS, KEY_NAME, dynamicParameterKeys(parameters));
    }

    private static String missingDynamicKey(JsonObject body, String collection, String keyMember,
        Set<String> existing)
    {
        if (!body.has(collection) || !body.get(collection).isJsonArray())
        {
            return null;
        }
        JsonArray array = body.getAsJsonArray(collection);
        for (int i = 0; i < array.size(); i++)
        {
            JsonElement element = array.get(i);
            if (!element.isJsonObject())
            {
                continue;
            }
            String key = stringMember(element.getAsJsonObject(), keyMember);
            if (key != null && !existing.contains(key))
            {
                return "action='update' cannot create " + collection + " entry '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. Existing keys: " + (existing.isEmpty() ? "(none)" //$NON-NLS-1$ //$NON-NLS-2$
                        : String.join(", ", existing)) //$NON-NLS-1$
                    + ". Copy an existing address from dcs action='get', or use action='upsert'."; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static Set<String> dynamicFieldKeys(List<DataSetField> fields)
    {
        Set<String> result = new LinkedHashSet<>();
        if (fields != null)
        {
            for (DataSetField field : fields)
            {
                org.eclipse.emf.ecore.EStructuralFeature feature =
                    field.eClass().getEStructuralFeature(KEY_DATA_PATH);
                Object value = feature == null ? null : field.eGet(feature);
                if (value instanceof String) result.add((String)value);
            }
        }
        return result;
    }

    private static Set<String> dynamicCalculatedFieldKeys(
        List<DataCompositionSchemaCalculatedField> fields)
    {
        Set<String> result = new LinkedHashSet<>();
        if (fields != null)
        {
            for (DataCompositionSchemaCalculatedField field : fields)
            {
                result.add(field.getDataPath());
            }
        }
        return result;
    }

    private static Set<String> dynamicParameterKeys(List<DataCompositionSchemaParameter> parameters)
    {
        Set<String> result = new LinkedHashSet<>();
        if (parameters != null)
        {
            for (DataCompositionSchemaParameter parameter : parameters)
            {
                result.add(parameter.getName());
            }
        }
        return result;
    }
}
