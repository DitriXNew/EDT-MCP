/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Checks string-valued members before normalizing a schema request. */
final class DcsSchemaStrings
{
    private DcsSchemaStrings() {}

    static String validate(Request request)
    {
        JsonObject body = request.body;
        if (body == null) return null;
        return stringMembersError(request.type, body);
    }

    private static String stringMembersError(String type, JsonObject body)
    {
        switch (type)
        {
            case TYPE_SCHEMA:
                return schemaStringMembersError(body);
            case TYPE_DATA_SOURCE:
                return DcsSchemaJson.stringMembersError(body, "A data source", "body", KEY_NAME); //$NON-NLS-1$ //$NON-NLS-2$
            case TYPE_DATA_SET:
                return dataSetStringMembersError(body, "body"); //$NON-NLS-1$
            case TYPE_FIELD:
                return DcsSchemaJson.stringMembersError(body, "A field", "body", //$NON-NLS-1$ //$NON-NLS-2$
                    KEY_DATA_PATH, KEY_KIND);
            case TYPE_FIELD_FOLDER:
                return folderStringMembersError(body);
            case TYPE_PARAMETER:
                return DcsSchemaJson.stringMembersError(body, "A parameter", "body", KEY_NAME); //$NON-NLS-1$ //$NON-NLS-2$
            case TYPE_CALCULATED_FIELD:
                return DcsSchemaJson.stringMembersError(body, "A calculated field", "body", //$NON-NLS-1$ //$NON-NLS-2$
                    KEY_DATA_PATH);
            case TYPE_TOTAL_FIELD:
                return DcsSchemaJson.stringMembersError(body, "A total field", "body", //$NON-NLS-1$ //$NON-NLS-2$
                    KEY_DATA_PATH);
            default:
                return null;
        }
    }

    private static String folderStringMembersError(JsonObject body)
    {
        String folderError = DcsSchemaJson.stringMembersError(body, "A field folder", "body", //$NON-NLS-1$ //$NON-NLS-2$
            KEY_DATA_PATH, KEY_KIND);
        return folderError != null ? folderError : fieldStringMembersError(body, "body"); //$NON-NLS-1$
    }

    private static String schemaStringMembersError(JsonObject body)
    {
        String error = collectionStringMembersError(body, "dataSources", "A data source", //$NON-NLS-1$ //$NON-NLS-2$
            KEY_NAME);
        if (error != null) return error;
        error = dataSetCollectionStringMembersError(body, "dataSets"); //$NON-NLS-1$
        if (error != null) return error;
        error = collectionStringMembersError(body, "calculatedFields", "A calculated field", //$NON-NLS-1$ //$NON-NLS-2$
            KEY_DATA_PATH);
        if (error != null) return error;
        return collectionStringMembersError(body, "totalFields", "A total field", //$NON-NLS-1$ //$NON-NLS-2$
            KEY_DATA_PATH);
    }

    private static String collectionStringMembersError(JsonObject body, String collection,
        String subject, String... members)
    {
        if (!body.has(collection) || !body.get(collection).isJsonArray()) return null;
        JsonArray entries = body.getAsJsonArray(collection);
        for (int i = 0; i < entries.size(); i++)
        {
            JsonElement element = entries.get(i);
            if (!(element instanceof JsonObject)) continue;
            String error = DcsSchemaJson.stringMembersError(element.getAsJsonObject(), subject,
                collection + "[" + i + "]", members); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private static String dataSetCollectionStringMembersError(JsonObject body, String collection)
    {
        if (!body.has(collection) || !body.get(collection).isJsonArray()) return null;
        JsonArray entries = body.getAsJsonArray(collection);
        for (int i = 0; i < entries.size(); i++)
        {
            JsonElement element = entries.get(i);
            if (!(element instanceof JsonObject)) continue;
            String error = dataSetStringMembersError(element.getAsJsonObject(),
                collection + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private static String dataSetStringMembersError(JsonObject dataSet, String where)
    {
        String error = DcsSchemaJson.stringMembersError(dataSet, "A data set", where, //$NON-NLS-1$
            KEY_NAME, KEY_TYPE);
        if (error != null) return error;
        error = fieldStringMembersError(dataSet, where);
        if (error != null) return error;
        if (!dataSet.has(KEY_ITEMS) || !dataSet.get(KEY_ITEMS).isJsonArray()) return null;
        JsonArray items = dataSet.getAsJsonArray(KEY_ITEMS);
        for (int i = 0; i < items.size(); i++)
        {
            JsonElement element = items.get(i);
            if (!(element instanceof JsonObject)) continue;
            error = dataSetStringMembersError(element.getAsJsonObject(),
                where + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
        }
        return null;
    }

    private static String fieldStringMembersError(JsonObject owner, String where)
    {
        if (!owner.has(KEY_FIELDS) || !owner.get(KEY_FIELDS).isJsonArray()) return null;
        JsonArray fields = owner.getAsJsonArray(KEY_FIELDS);
        for (int i = 0; i < fields.size(); i++)
        {
            JsonElement element = fields.get(i);
            if (!(element instanceof JsonObject)) continue;
            JsonObject field = element.getAsJsonObject();
            String fieldWhere = where + ".fields[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = DcsSchemaJson.stringMembersError(field, "A field", fieldWhere, //$NON-NLS-1$
                KEY_DATA_PATH, KEY_KIND);
            if (error != null) return error;
            error = fieldStringMembersError(field, fieldWhere);
            if (error != null) return error;
        }
        return null;
    }
}
