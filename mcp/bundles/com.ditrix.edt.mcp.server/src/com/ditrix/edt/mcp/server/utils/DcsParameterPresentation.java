/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumParameterLiteral;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumeratorValues;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.findEnumerator;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.namedColors;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.mcore.AutoColor;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Converts localized text, colors and fonts to the declared settings parameter type. */
final class DcsParameterPresentation
{
    private static final String VALUE = "value"; //$NON-NLS-1$
    private static final String PARAMETER_AT = "Parameter at '"; //$NON-NLS-1$

    private DcsParameterPresentation() {}

    private static ValueResult parseLocalizedParameter(JsonElement raw,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        JsonElement localized = raw;
        if (raw != null && raw.isJsonPrimitive()
            && raw.getAsJsonPrimitive().isString())
        {
            JsonObject map = new JsonObject();
            map.addProperty(languages == null ? "en" : languages.writeLanguageCode(), //$NON-NLS-1$
                raw.getAsString());
            localized = map;
        }
        DcsPresentationParser.ParseResult parsed =
            DcsPresentationParser.parse(localized, languages, path);
        if (!parsed.isSuccess()) return ValueResult.failure(parsed.error());
        if (parsed.plan() == null)
        {
            return ValueResult.failure("Localized parameter value at '" + path //$NON-NLS-1$
                + "' must be a string, a {languageCode:text} object, or {} for an " //$NON-NLS-1$
                + "empty localized text."); //$NON-NLS-1$
        }
        LocalString value = DcsPresentationParser.build(parsed.plan()).getLocalValue();
        return value == null ? ValueResult.failure("Localized parameter value at '" + path //$NON-NLS-1$
            + "' could not be represented as LocalString. Pass a string or " //$NON-NLS-1$
            + "{languageCode:text} object.") : ValueResult.success(value); //$NON-NLS-1$
    }

    static ValueResult localizedParameter(JsonElement raw, Value expected,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        JsonObject spec = raw instanceof JsonObject object ? object : null;
        if (spec != null && spec.has(KEY_KIND) && spec.has(VALUE))
        {
            ValueResult supplied = DcsSettingsValueWriter.value(raw, path);
            if (supplied.error != null) return supplied;
            if (!(supplied.value instanceof StringValue))
                return ValueResult.failure(PARAMETER_AT + path + "' expects LocalString, but got " //$NON-NLS-1$
                    + supplied.value.eClass().getName()
                    + ". Pass a string, {kind:'string',value:'text'}, or {languageCode:text}."); //$NON-NLS-1$
            return DcsSettingsValueWriter.typedParameterValue(new JsonPrimitive(((StringValue)supplied.value).getValue()),
                expected, languages, path);
        }
        if (spec != null && spec.size() == 0)
        {
            // {} is the empty localized text: what EDT stores for a cleared Title, Format or
            // Text (<dcscor:value xsi:type="v8:LocalStringType"/>) and how a read restates it.
            return ValueResult.success(
                com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createLocalString());
        }
        return parseLocalizedParameter(raw, languages, path);
    }

    static ValueResult styleParameter(JsonElement raw, Value expected, String path)
    {
        String kind = expected instanceof ColorValue ? "color" : "font"; //$NON-NLS-1$ //$NON-NLS-2$
        if (raw != null && raw.isJsonObject() && raw.getAsJsonObject().has(KEY_KIND))
        {
            JsonObject spec = raw.getAsJsonObject();
            String error = JsonUtils.unknownMemberError(spec, path, KEY_KIND, VALUE);
            if (error != null) return ValueResult.failure(error);
            if (!kind.equals(DcsSchemaJson.stringMember(spec, KEY_KIND)) || !spec.has(VALUE))
                return ValueResult.failure(PARAMETER_AT + path + "' expects kind='" //$NON-NLS-1$
                    + kind + "' with a value. Use the matching appearance value kind."); //$NON-NLS-1$
            raw = spec.get(VALUE);
        }
        return buildStyle(raw, kind, expected, path);
    }

    private static ValueResult buildStyle(JsonElement raw, String kind, Value expected, String path)
    {
        if (raw != null && (!raw.isJsonObject() || !raw.getAsJsonObject().has(kind)))
        {
            JsonObject wrapped = new JsonObject();
            wrapped.add(kind, raw);
            raw = wrapped;
        }
        StyleValueBuilder.Result built = StyleValueBuilder.build(raw, namedColors());
        if (built.error != null)
        {
            return ValueResult.failure("Typed parameter value at '" + path + "' is invalid: " //$NON-NLS-1$ //$NON-NLS-2$
                + built.error);
        }
        if (expected instanceof ColorValue != built.value instanceof ColorValue)
        {
            return ValueResult.failure(PARAMETER_AT + path + "' expects " //$NON-NLS-1$
                + (expected instanceof ColorValue ? "a color" : "a font") //$NON-NLS-1$ //$NON-NLS-2$
                + ". Pass the matching {color:...} or {font:...} object."); //$NON-NLS-1$
        }
        if (built.value instanceof ColorValue && ((ColorValue)built.value).getValue() instanceof AutoColor)
        {
            // In a DCS value the automatic color is a ColorValue with no color: EDT's XML reader
            // turns "auto" into exactly that, while its color writer saves an AutoColor - a
            // ColorDef - as "#000000", so keeping the AutoColor would store black.
            ((ColorValue)built.value).setValue(null);
        }
        return ValueResult.success(built.value);
    }

    static ValueResult enumParameter(JsonElement raw, Value expected, String path)
    {
        String literal = enumParameterLiteral(raw);
        if (literal == null)
        {
            return ValueResult.failure("Enum parameter value at '" + path //$NON-NLS-1$
                + "' must be either a bare platform literal string or a ValueSpec " //$NON-NLS-1$
                + "{\"kind\":\"string\",\"value\":\"<literal>\"}. Allowed literals: " //$NON-NLS-1$
                + enumeratorValues(((EnumValue)expected).getValue()) + "."); //$NON-NLS-1$
        }
        Enumerator selected = findEnumerator(((EnumValue)expected).getValue(), literal);
        if (selected == null)
        {
            return ValueResult.failure("Enum parameter value '" + literal + "' at '" //$NON-NLS-1$ //$NON-NLS-2$
                + path + "' is invalid. Use one of: " //$NON-NLS-1$
                + enumeratorValues(((EnumValue)expected).getValue()) + "."); //$NON-NLS-1$
        }
        EnumValue value = McoreFactory.eINSTANCE.createEnumValue();
        value.setValue(selected);
        return ValueResult.success(value);
    }
}
