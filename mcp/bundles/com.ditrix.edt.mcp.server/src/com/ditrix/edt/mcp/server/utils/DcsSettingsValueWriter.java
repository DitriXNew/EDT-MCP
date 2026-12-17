/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsParameterChecks.hasExpectedType;
import static com.ditrix.edt.mcp.server.utils.DcsParameterChecks.typedValueMismatch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredPrimitiveString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.LineValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses ValueSpec objects and routes values by their declared parameter types. */
final class DcsSettingsValueWriter
{
    private DcsSettingsValueWriter() {}

    /** Maps a JSON value to the platform-declared parameter type for every typed parameter path. */
    static ValueResult typedParameterValue(JsonElement raw, Value expected,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (expected instanceof LineValue line) return DcsLineValueWriter.lineParameter(raw, line, path);
        if (expected instanceof LocalString)
        {
            return DcsParameterPresentation.localizedParameter(raw, expected, languages, path);
        }
        if (expected instanceof ColorValue || expected instanceof FontValue)
        {
            return DcsParameterPresentation.styleParameter(raw, expected, path);
        }
        if (expected instanceof EnumValue)
        {
            return DcsParameterPresentation.enumParameter(raw, expected, path);
        }
        return scalarParameter(raw, expected, path);
    }

    private static ValueResult scalarParameter(JsonElement raw, Value expected, String path)
    {
        if (raw != null && raw.isJsonPrimitive())
        {
            String kind;
            if (expected instanceof BooleanValue)
            {
                kind = "boolean"; //$NON-NLS-1$
            }
            else if (expected instanceof NumberValue)
            {
                kind = "number"; //$NON-NLS-1$
            }
            else if (expected instanceof DateValue)
            {
                kind = "date"; //$NON-NLS-1$
            }
            else
            {
                kind = "string"; //$NON-NLS-1$
            }
            JsonObject spec = new JsonObject();
            spec.addProperty(ScalarValueCodec.KEY_KIND, kind);
            spec.add(ScalarValueCodec.KEY_VALUE, raw);
            raw = spec;
        }
        ValueResult value = value(raw, path);
        if (value.error != null) return value;
        if (!hasExpectedType(expected, value.value))
        {
            return typedValueMismatch(expected, value.value, path);
        }
        return value;
    }
    // ---- values / enums ---------------------------------------------------------------------

    static FieldResult fieldValue(JsonElement element, String path)
    {
        ValueResult result = value(element, path);
        if (result.error != null)
        {
            return FieldResult.failure(result.error);
        }
        if (!(result.value instanceof DataCompositionField))
        {
            return FieldResult.failure("Value at '" + path //$NON-NLS-1$
                + "' must use kind='field'. Change its kind and pass the field path in 'value'."); //$NON-NLS-1$
        }
        return FieldResult.success((DataCompositionField)result.value);
    }

    static ValueResult value(JsonElement element, String path)
    {
        if (element == null || !element.isJsonObject())
        {
            return ValueResult.failure("ValueSpec at '" + path //$NON-NLS-1$
                + "' must be an object with 'kind' and 'value'."); //$NON-NLS-1$
        }
        JsonObject object = element.getAsJsonObject();
        String members = JsonUtils.unknownMemberError(object, path, ScalarValueCodec.KEY_KIND,
            ScalarValueCodec.KEY_VALUE);
        if (members != null)
        {
            return ValueResult.failure(members);
        }
        String kind = requiredString(object, ScalarValueCodec.KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            return ValueResult.failure(parseScratch().stringError);
        }
        JsonElement raw = object.get(ScalarValueCodec.KEY_VALUE);
        try
        {
            if (isScalar(kind)) return ValueResult.success(ScalarValueCodec.parse(object, path));
            return structuredValue(kind, raw, path);
        }
        catch (IllegalArgumentException e)
        {
            return ValueResult.failure(e.getMessage());
        }
    }

    private static ValueResult structuredValue(String kind, JsonElement raw, String path)
    {
        switch (kind)
        {
            case "field": //$NON-NLS-1$
                return parseField(raw, path);
            case "parameter": //$NON-NLS-1$
                return parseParameter(raw, path);
            case "expression": //$NON-NLS-1$
                return parseExpression(raw, path);
            case KIND_STANDARD_PERIOD:
                return DcsPeriodValueWriter.standardPeriodValue(raw, path);
            case "line":
                return DcsLineValueWriter.lineValue(raw, null, path);
            case KIND_STANDARD_BEGINNING_DATE:
                return DcsPeriodValueWriter.standardBeginningDateValue(raw, path);
            case KIND_VALUE_LIST:
                return DcsValueListWriter.valueListValue(raw, path);
            default:
                return ValueResult.failure("ValueSpec kind '" + kind + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is invalid. Use one of: field, parameter, expression, string, number, " //$NON-NLS-1$
                    + "boolean, date, null, standardPeriod, standardBeginningDate, valueList, line."); //$NON-NLS-1$
        }
    }

    private static boolean isScalar(String kind)
    {
        return switch (kind)
        {
            case "string", "number", "boolean", "date", "null" -> true;
            default -> false;
        };
    }

    private static ValueResult parseField(JsonElement raw, String path)
    {
        DataCompositionField field = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
            .createDataCompositionField();
        field.setValue(requiredPrimitiveString(raw, path));
        return parseScratch().primitiveStringError == null ? ValueResult.success(field)
            : ValueResult.failure(parseScratch().primitiveStringError);
    }

    private static ValueResult parseParameter(JsonElement raw, String path)
    {
        DataCompositionParameter parameter = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
            .createDataCompositionParameter();
        parameter.setValue(requiredPrimitiveString(raw, path));
        return parseScratch().primitiveStringError == null ? ValueResult.success(parameter)
            : ValueResult.failure(parseScratch().primitiveStringError);
    }

    private static ValueResult parseExpression(JsonElement raw, String path)
    {
        String expression = requiredPrimitiveString(raw, path);
        if (parseScratch().primitiveStringError != null)
        {
            return ValueResult.failure(parseScratch().primitiveStringError);
        }
        com._1c.g5.v8.dt.dcs.model.core.DesignTimeValue design =
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDesignTimeValue();
        design.setValue(expression);
        com._1c.g5.v8.dt.dcs.model.core.DesignTimeValueValue designValue =
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDesignTimeValueValue();
        designValue.setValue(design);
        return ValueResult.success(designValue);
    }

    static final class FieldResult
    {
        final DataCompositionField value; final String error;
        private FieldResult(DataCompositionField value, String error) { this.value = value; this.error = error; }
        static FieldResult success(DataCompositionField value) { return new FieldResult(value, null); }
        static FieldResult failure(String error) { return new FieldResult(null, error); }
    }
}
