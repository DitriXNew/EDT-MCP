/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.keys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.missing;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com.google.gson.JsonObject;

/** Normalizes calculated and total field expressions. */
final class DcsExpressionPayload
{
    private DcsExpressionPayload() {}

    static PayloadResult expressionPayload(DataCompositionSchema schema, Request request,
        String collection, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        KeyResult keyed = DcsSchemaKeys.naturalKey(request, collection, KEY_DATA_PATH);
        if (keyed.error != null)
        {
            return PayloadResult.failure(keyed.error);
        }
        boolean exists = keys(schema, collection, null).contains(keyed.key);
        String current = expression(schema, collection, keyed.key);
        if (ACTION_UPDATE.equals(request.action) && !exists)
        {
            return PayloadResult.failure(missing(request, keyed.key, keys(schema, collection, null)));
        }
        JsonObject entry = request.body.deepCopy();
        entry.addProperty(KEY_DATA_PATH, keyed.key);
        if (!entry.has(KEY_EXPRESSION))
        {
            if (!exists)
            {
                return PayloadResult.failure("Creating " + request.type + " '" + keyed.key //$NON-NLS-1$ //$NON-NLS-2$
                    + "' requires an 'expression' member. Pass an empty string only when " //$NON-NLS-1$
                    + "intentionally resetting it."); //$NON-NLS-1$
            }
            if (current != null)
            {
                entry.addProperty(KEY_EXPRESSION, current);
            }
            else
            {
                dataSetValidation.allowMissingExpression(collection, keyed.key);
            }
        }
        return PayloadResult.success(DcsSchemaPayload.wrap(collection, entry));
    }

    static PayloadResult normalizeExpressions(DataCompositionSchema schema, JsonObject body,
        String collection, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        if (!body.has(collection) || !body.get(collection).isJsonArray())
        {
            return PayloadResult.success(body);
        }
        for (JsonObject entry : DcsSchemaPayload.objects(body.getAsJsonArray(collection)))
        {
            if (entry.has(KEY_EXPRESSION))
            {
                continue;
            }
            String key = DcsSchemaJson.stringMember(entry, KEY_DATA_PATH);
            String current = expression(schema, collection, key);
            if (!keys(schema, collection, null).contains(key))
            {
                return PayloadResult.failure("Creating " + collection + " entry '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "' requires an 'expression' member. Pass an empty string only when " //$NON-NLS-1$
                    + "intentionally resetting it."); //$NON-NLS-1$
            }
            if (current != null)
            {
                entry.addProperty(KEY_EXPRESSION, current);
            }
            else
            {
                dataSetValidation.allowMissingExpression(collection, key);
            }
        }
        return PayloadResult.success(body);
    }

    private static String expression(DataCompositionSchema schema, String collection, String key)
    {
        if (key == null)
        {
            return null;
        }
        if ("calculatedFields".equals(collection)) //$NON-NLS-1$
        {
            for (DataCompositionSchemaCalculatedField field : schema.getCalculatedFields())
            {
                if (key.equals(field.getDataPath()))
                {
                    return field.getExpression();
                }
            }
        }
        else
        {
            for (DataCompositionSchemaTotalField field : schema.getTotalFields())
            {
                if (key.equals(field.getDataPath()))
                {
                    return field.getExpression();
                }
            }
        }
        return null;
    }
}
