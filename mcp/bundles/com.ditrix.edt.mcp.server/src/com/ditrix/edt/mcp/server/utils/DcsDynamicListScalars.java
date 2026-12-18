/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.form.model.DynamicListKeyType;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses dynamic-list query options, boolean flags and key fields in request scope. */
final class DcsDynamicListScalars
{
    private static final String DYNAMIC_LIST_BODY = "dynamic-list body"; //$NON-NLS-1$
    private static final String KEY_TYPE = "keyType"; //$NON-NLS-1$
    private static final String MEMBER = "Member '"; //$NON-NLS-1$

    private DcsDynamicListScalars() {}

    static final class ParseScratch
    {
        private String valueError;

        ScalarResult parseScalars(JsonObject body)
        {
            ScalarResult result = new ScalarResult();
            parseQuery(body, result);
            if (valueError == null) parseFlags(body, result);
            if (valueError != null) return ScalarResult.failure(valueError);
            return parseKey(body, result);
        }

        private void parseQuery(JsonObject body, ScalarResult result)
        {
            valueError = null;
            if (body.has("queryText")) //$NON-NLS-1$
            {
                result.queryText = stringValue(body, "queryText", DYNAMIC_LIST_BODY); //$NON-NLS-1$
                if (valueError != null) return;
                result.queryTextTouched = true;
            }
            if (body.has("customQuery")) //$NON-NLS-1$
            {
                result.customQuery = bool(body, "customQuery", DYNAMIC_LIST_BODY); //$NON-NLS-1$
                if (valueError != null) return;
            }
            if (body.has("mainTable")) //$NON-NLS-1$
            {
                result.mainTable = requiredString(body, "mainTable", DYNAMIC_LIST_BODY); //$NON-NLS-1$
            }
        }

        private void parseFlags(JsonObject body, ScalarResult result)
        {
            result.dynamicDataRead = optionalBool(body, "dynamicDataRead", DYNAMIC_LIST_BODY); //$NON-NLS-1$
            if (valueError != null) return;
            result.autoFillAvailableFields = optionalBool(body, "autoFillAvailableFields", //$NON-NLS-1$
                DYNAMIC_LIST_BODY);
            if (valueError != null) return;
            result.autoSaveUserSettings = optionalBool(body, "autoSaveUserSettings", //$NON-NLS-1$
                DYNAMIC_LIST_BODY);
            if (valueError != null) return;
            result.getInvisibleFieldPresentations = optionalBool(body,
                "getInvisibleFieldPresentations", DYNAMIC_LIST_BODY); //$NON-NLS-1$
        }

        private ScalarResult parseKey(JsonObject body, ScalarResult result)
        {
            if (body.has(KEY_TYPE))
            {
                String token = requiredString(body, KEY_TYPE, DYNAMIC_LIST_BODY);
                if (valueError != null) return ScalarResult.failure(valueError);
                result.keyType = resolveEnum(token, DynamicListKeyType.values());
                if (result.keyType == null)
                {
                    return ScalarResult.failure(enumError(KEY_TYPE, token, DynamicListKeyType.values()));
                }
            }
            if (!body.has("keyField")) return result; //$NON-NLS-1$
            return parseKeyFields(body.get("keyField"), result); //$NON-NLS-1$
        }

        private ScalarResult parseKeyFields(JsonElement raw, ScalarResult result)
        {
            if (!raw.isJsonArray())
            {
                return ScalarResult.failure("Member 'dynamic-list body.keyField' must be an array of " //$NON-NLS-1$
                    + "field-path strings, e.g. ['Ref']."); //$NON-NLS-1$
            }
            result.keyFields = new ArrayList<>();
            for (int i = 0; i < raw.getAsJsonArray().size(); i++)
            {
                JsonElement value = raw.getAsJsonArray().get(i);
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                    || value.getAsString().trim().isEmpty())
                {
                    return ScalarResult.failure("keyField entry '" + value + "' at index " + i //$NON-NLS-1$ //$NON-NLS-2$
                        + " is invalid. Pass a non-empty field-path string."); //$NON-NLS-1$
                }
                result.keyFields.add(value.getAsString());
            }
            return result;
        }

        private String requiredString(JsonObject body, String member, String path)
        {
            JsonElement value = body.get(member);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().trim().isEmpty())
            {
                valueError = MEMBER + path + "." + member + "' must be a non-empty string."; //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
            valueError = null;
            return value.getAsString();
        }

        private String stringValue(JsonObject body, String member, String path)
        {
            JsonElement value = body.get(member);
            if (value == null || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString())
            {
                valueError = MEMBER + path + "." + member + "' must be a string."; //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
            valueError = null;
            return value.getAsString();
        }

        private Boolean bool(JsonObject body, String member, String path)
        {
            JsonElement value = body.get(member);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            {
                valueError = MEMBER + path + "." + member + "' must be true or false."; //$NON-NLS-1$ //$NON-NLS-2$
                return Boolean.FALSE; // the caller reads valueError and discards the result
            }
            valueError = null;
            return Boolean.valueOf(value.getAsBoolean());
        }

        private Boolean optionalBool(JsonObject body, String member, String path)
        {
            if (!body.has(member))
            {
                valueError = null;
                return null; // NOSONAR tri-state: null = member not given
            }
            return bool(body, member, path);
        }

        private static <T extends Enum<T> & Enumerator> T resolveEnum(String token, T[] values)
        {
            for (T value : values)
            {
                if (value.getLiteral().equalsIgnoreCase(token) || value.getName().equalsIgnoreCase(token)
                    || value.name().equalsIgnoreCase(token))
                {
                    return value;
                }
            }
            return null;
        }

        private static <T extends Enum<T> & Enumerator> String enumError(String member, String bad,
            T[] values)
        {
            List<String> allowed = new ArrayList<>();
            for (T value : values) allowed.add(value.getLiteral());
            return "Enum value '" + bad + "' for dynamic-list '" + member //$NON-NLS-1$ //$NON-NLS-2$
                + "' is invalid. Use one of the platform literals: " + String.join(", ", allowed) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    static final class ScalarResult
    {
        String queryText;
        boolean queryTextTouched;
        Boolean customQuery;
        String mainTable;
        Boolean dynamicDataRead;
        Boolean autoFillAvailableFields;
        Boolean autoSaveUserSettings;
        Boolean getInvisibleFieldPresentations;
        DynamicListKeyType keyType;
        List<String> keyFields;
        String error;
        static ScalarResult failure(String error)
        {
            ScalarResult result = new ScalarResult();
            result.error = error;
            return result;
        }
    }
}
