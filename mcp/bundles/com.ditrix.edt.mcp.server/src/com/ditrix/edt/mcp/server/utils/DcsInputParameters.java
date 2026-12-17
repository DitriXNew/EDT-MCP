/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;
import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.BooleanResult;
import static com.ditrix.edt.mcp.server.utils.DcsMemberExpressions.optionalBoolean;
import static com.ditrix.edt.mcp.server.utils.DcsMemberValues.ValuesResult;
import static com.ditrix.edt.mcp.server.utils.DcsMemberValues.values;

import java.util.Collections;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.InputParameters;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates each input parameter before attaching its values to the detached result. */
final class DcsInputParameters
{
    private static final String INPUT_PARAMETER_AT = "Input parameter at '"; //$NON-NLS-1$

    private DcsInputParameters() {}

    static InputParametersResult inputParameters(JsonElement raw,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (raw == null || raw.isJsonNull()) return InputParametersResult.success(null);
        if (!raw.isJsonObject()) return InputParametersResult.failure("Member at '" + path //$NON-NLS-1$
            + "' must be {items:[...]}, or null to clear it."); //$NON-NLS-1$
        JsonObject body = raw.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (unknown != null) return InputParametersResult.failure(unknown);
        if (!body.has(KEY_ITEMS) || !body.get(KEY_ITEMS).isJsonArray())
            return InputParametersResult.failure("Input parameters at '" + path //$NON-NLS-1$
                + "' need an 'items' array."); //$NON-NLS-1$
        InputParameters result = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
            .createInputParameters();
        int index = 0;
        for (JsonElement element : body.getAsJsonArray(KEY_ITEMS))
        {
            String itemPath = path + "." + KEY_ITEMS + "[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = appendInput(element, itemPath, languages, result);
            if (error != null) return InputParametersResult.failure(error);
            index++;
        }
        return InputParametersResult.success(result);
    }

    private static String appendInput(JsonElement element, String itemPath,
        DcsPresentationParser.LanguageContext languages, InputParameters result)
    {
        if (element == null || !element.isJsonObject())
            return INPUT_PARAMETER_AT + itemPath
                + "' must be an object."; //$NON-NLS-1$
        JsonObject item = element.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(item, itemPath, KEY_PARAMETER, KEY_VALUES, KEY_USE);
        if (unknown != null) return unknown;
        if (!item.has(KEY_PARAMETER))
            return INPUT_PARAMETER_AT + itemPath
                + "' needs a parameter ValueSpec."; //$NON-NLS-1$
        DcsSettingsWriter.ValueResult parameter = DcsSettingsValues.buildValue(
            item.get(KEY_PARAMETER), itemPath + "." + KEY_PARAMETER); //$NON-NLS-1$
        if (parameter.error != null) return parameter.error;
        if (!(parameter.value instanceof DataCompositionParameter))
            return INPUT_PARAMETER_AT + itemPath
                + ".parameter' must use kind='parameter'."; //$NON-NLS-1$
        return appendValues(item, itemPath, languages, result, (DataCompositionParameter)parameter.value);
    }

    private static String appendValues(JsonObject item, String itemPath, DcsPresentationParser.LanguageContext languages,
        InputParameters result, DataCompositionParameter parameter)
    {
        ValuesResult values = item.has(KEY_VALUES)
            ? values(item.get(KEY_VALUES), null, languages, itemPath + "." + KEY_VALUES) //$NON-NLS-1$
            : ValuesResult.success(Collections.<Value>emptyList());
        if (values.error != null) return values.error;
        BooleanResult use = optionalBoolean(item, KEY_USE, itemPath);
        if (use.error != null) return use.error;
        DataCompositionParameterValue value =
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
                .createDataCompositionParameterValue();
        value.setParameter(parameter);
        value.getValues().addAll(values.values);
        if (use.value != null) value.setUse(use.value.booleanValue());
        result.getItems().add(value);
        return null;
    }

    static final class InputParametersResult
    {
        final InputParameters value; final String error;
        private InputParametersResult(InputParameters value, String error)
        { this.value = value; this.error = error; }
        static InputParametersResult success(InputParameters value)
        { return new InputParametersResult(value, null); }
        static InputParametersResult failure(String error)
        { return new InputParametersResult(null, error); }
    }
}
