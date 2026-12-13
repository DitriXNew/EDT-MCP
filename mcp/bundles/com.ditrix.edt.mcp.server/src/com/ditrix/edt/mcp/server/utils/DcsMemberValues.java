/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;
import static com.ditrix.edt.mcp.server.utils.DcsDeclaredValues.ValueBuildResult;
import static com.ditrix.edt.mcp.server.utils.DcsDeclaredValues.declaredValue;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.AvailableValue;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Builds detached lists of default and available schema values in supplied order. */
final class DcsMemberValues
{
    private DcsMemberValues() {}

    static AvailableValuesResult availableValues(JsonElement raw, TypeDescription declared,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (raw == null || !raw.isJsonArray())
            return AvailableValuesResult.failure("Member at '" + path //$NON-NLS-1$
                + "' must be an array of {value, presentation} objects."); //$NON-NLS-1$
        List<AvailableValue> result = new ArrayList<>();
        int index = 0;
        for (JsonElement element : raw.getAsJsonArray())
        {
            String itemPath = path + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = appendAvailableValue(element, declared, languages, itemPath, result);
            if (error != null) return AvailableValuesResult.failure(error);
            index++;
        }
        return AvailableValuesResult.success(result);
    }

    private static String appendAvailableValue(JsonElement element, TypeDescription declared,
        DcsPresentationParser.LanguageContext languages, String itemPath, List<AvailableValue> result)
    {
        if (element == null || !element.isJsonObject())
            return "Available value at '" + itemPath //$NON-NLS-1$
                + "' must be an object with 'value' and optional 'presentation'."; //$NON-NLS-1$
        JsonObject item = element.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(item, itemPath, KEY_VALUE, KEY_PRESENTATION);
        if (unknown != null) return unknown;
        if (!item.has(KEY_VALUE)) return "Available value at '" //$NON-NLS-1$
            + itemPath + "' needs a 'value' ValueSpec."; //$NON-NLS-1$
        ValueBuildResult built = declaredValue(item.get(KEY_VALUE), declared, languages,
            itemPath + "." + KEY_VALUE); //$NON-NLS-1$
        if (built.error != null) return built.error;
        AvailableValue value = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createAvailableValue();
        value.setValue(built.value);
        if (item.has(KEY_PRESENTATION))
        {
            DcsPresentationParser.ParseResult presentation = DcsPresentationParser.parse(
                item.get(KEY_PRESENTATION), languages, itemPath + "." + KEY_PRESENTATION); //$NON-NLS-1$
            if (!presentation.isSuccess())
                return presentation.error();
            value.setPresentation(DcsPresentationParser.build(presentation.plan()));
        }
        result.add(value);
        return null;
    }

    static ValuesResult values(JsonElement raw, TypeDescription declared,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (raw == null || !raw.isJsonArray())
            return ValuesResult.failure("Member at '" + path + "' must be an array of ValueSpec objects."); //$NON-NLS-1$ //$NON-NLS-2$
        List<Value> result = new ArrayList<>();
        int index = 0;
        for (JsonElement element : raw.getAsJsonArray())
        {
            ValueBuildResult built = declaredValue(element, declared, languages,
                path + "[" + index + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (built.error != null) return ValuesResult.failure(built.error);
            result.add(built.value);
            index++;
        }
        return ValuesResult.success(result);
    }

    static final class ValuesResult
    {
        final List<Value> values; final String error;
        private ValuesResult(List<Value> values, String error) { this.values = values; this.error = error; }
        static ValuesResult success(List<Value> values) { return new ValuesResult(values, null); }
        static ValuesResult failure(String error) { return new ValuesResult(null, error); }
    }

    static final class AvailableValuesResult
    {
        final List<AvailableValue> values; final String error;
        private AvailableValuesResult(List<AvailableValue> values, String error)
        { this.values = values; this.error = error; }
        static AvailableValuesResult success(List<AvailableValue> values)
        { return new AvailableValuesResult(values, null); }
        static AvailableValuesResult failure(String error)
        { return new AvailableValuesResult(null, error); }
    }
}
