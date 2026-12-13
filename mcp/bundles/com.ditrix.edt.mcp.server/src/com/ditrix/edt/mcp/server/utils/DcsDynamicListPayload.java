/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsDynamicListWriter.ACTION_UPDATE;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Normalizes root and singular dynamic-list requests into a collection payload. */
final class DcsDynamicListPayload
{
    private DcsDynamicListPayload() {}

    private static final String TYPE_FIELD = "field"; //$NON-NLS-1$
    private static final String TYPE_PARAMETER = "parameter"; //$NON-NLS-1$
    private static final String TYPE_CALCULATED_FIELD = "calculatedField"; //$NON-NLS-1$

    static final String KEY_FIELDS = "fields"; //$NON-NLS-1$
    static final String KEY_CALCULATED_FIELDS = "calculatedFields"; //$NON-NLS-1$
    static final String KEY_PARAMETERS = "parameters"; //$NON-NLS-1$
    private static final String KEY_DATA_PATH = "dataPath"; //$NON-NLS-1$
    private static final String KEY_NAME = "name"; //$NON-NLS-1$

    static NormalizeResult normalizeRoot(DcsAddress address, JsonObject body)
    {
        if (address.hasPointer())
        {
            return NormalizeResult.failure("type='dynamicList' targets the bare form-attribute root; got '" //$NON-NLS-1$
                + address + "'. Remove the '#/...' fragment."); //$NON-NLS-1$
        }
        String members = JsonUtils.unknownMemberError(body, "dynamic-list body", //$NON-NLS-1$
            "queryText", "customQuery", "mainTable", "dynamicDataRead", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "autoFillAvailableFields", "autoSaveUserSettings", //$NON-NLS-1$ //$NON-NLS-2$
            "getInvisibleFieldPresentations", "keyType", "keyField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            KEY_FIELDS, KEY_CALCULATED_FIELDS, KEY_PARAMETERS, "listSettings"); //$NON-NLS-1$
        if (members != null)
        {
            return NormalizeResult.failure(members);
        }
        return NormalizeResult.success(body.deepCopy());
    }

    /** Singular mutations are normalized to the collection shape consumed by the schema writer. */
    record ItemTarget(String type, String collection, String keyMember)
    {
        static ItemTarget forType(String type)
        {
            if (TYPE_FIELD.equals(type)) return new ItemTarget(type, KEY_FIELDS, KEY_DATA_PATH);
            if (TYPE_PARAMETER.equals(type)) return new ItemTarget(type, KEY_PARAMETERS, KEY_NAME);
            if (TYPE_CALCULATED_FIELD.equals(type)) return new ItemTarget(type, KEY_CALCULATED_FIELDS, KEY_DATA_PATH);
            return null;
        }

        NormalizeResult normalize(DynamicListExtInfo current, String action, DcsAddress address, JsonObject body)
        {
            List<String> segments = address.segments();
            if (!segments.isEmpty() && (segments.size() > 2 || !collection.equals(segments.get(0))))
            {
                return NormalizeResult.failure("type='" + type + "' needs the root, '#/" + collection //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "', or an exact '#/" + collection + "/<naturalKey>' address; got '" //$NON-NLS-1$ //$NON-NLS-2$
                    + address + "'. Copy a matching address from dcs action='get'."); //$NON-NLS-1$
            }
            String pointerKey = segments.size() == 2 ? segments.get(1) : null;
            String bodyKey = string(body, keyMember);
            String key = pointerKey != null ? pointerKey : bodyKey;
            String error = keyError(pointerKey, bodyKey, key);
            if (error != null) return NormalizeResult.failure(error);
            return normalizeItem(current, action, body, key);
        }

        private String keyError(String pointerKey, String bodyKey, String key)
        {
            if (pointerKey != null && bodyKey != null && !pointerKey.equals(bodyKey))
            {
                return "Body natural key '" + bodyKey //$NON-NLS-1$
                    + "' does not match address key '" + pointerKey + "'. Make '" + keyMember //$NON-NLS-1$ //$NON-NLS-2$
                    + "' match the pointer, or omit it."; //$NON-NLS-1$
            }
            if (key == null || key.isEmpty())
            {
                return "Body for type='" + type + "' needs a non-empty '" //$NON-NLS-1$ //$NON-NLS-2$
                    + keyMember + "' natural key. Add it and retry."; //$NON-NLS-1$
            }
            return null;
        }

        private NormalizeResult normalizeItem(DynamicListExtInfo current, String action, JsonObject body, String key)
        {
            List<String> existing = keys(current);
            if (ACTION_UPDATE.equals(action) && !existing.contains(key))
            {
                return NormalizeResult.failure("action='update' could not find " + type + " '" + key //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "'. Existing keys: " + (existing.isEmpty() ? "(none)" : String.join(", ", existing)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ". Copy an address from get, or use action='upsert' to create it."); //$NON-NLS-1$
            }
            JsonObject entry = body.deepCopy();
            entry.addProperty(keyMember, key);
            JsonArray values = new JsonArray();
            values.add(entry);
            JsonObject normalized = new JsonObject();
            normalized.add(collection, values);
            return NormalizeResult.success(normalized);
        }

        private List<String> keys(DynamicListExtInfo current)
        {
            List<String> result = new ArrayList<>();
            if (TYPE_FIELD.equals(type))
            {
                for (DataSetField field : current.getFields())
                {
                    Object value = feature(field, KEY_DATA_PATH);
                    if (value instanceof String) result.add((String)value);
                }
            }
            else if (TYPE_CALCULATED_FIELD.equals(type))
            {
                for (DataCompositionSchemaCalculatedField field : current.getCalculatedFields())
                {
                    result.add(field.getDataPath());
                }
            }
            else
            {
                for (DataCompositionSchemaParameter parameter : current.getParameters())
                {
                    result.add(parameter.getName());
                }
            }
            return result;
        }

        private static Object feature(DataSetField field, String name)
        {
            org.eclipse.emf.ecore.EStructuralFeature feature = field.eClass().getEStructuralFeature(name);
            return feature == null ? null : field.eGet(feature);
        }

        private static String string(JsonObject body, String member)
        {
            JsonElement value = body.get(member);
            return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
        }
    }

    static JsonObject itemMembers(JsonObject body)
    {
        JsonObject result = new JsonObject();
        copy(body, result, KEY_FIELDS);
        copy(body, result, KEY_CALCULATED_FIELDS);
        copy(body, result, KEY_PARAMETERS);
        return result;
    }

    private static void copy(JsonObject source, JsonObject target, String member)
    {
        if (source.has(member)) target.add(member, source.get(member).deepCopy());
    }

    static final class NormalizeResult
    {
        final JsonObject body; final String error;
        private NormalizeResult(JsonObject body, String error) { this.body = body; this.error = error; }
        static NormalizeResult success(JsonObject body) { return new NormalizeResult(body, null); }
        static NormalizeResult failure(String error) { return new NormalizeResult(null, error); }
    }
}
