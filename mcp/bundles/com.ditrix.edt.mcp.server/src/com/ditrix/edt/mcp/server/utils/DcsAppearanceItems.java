/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsAppearanceWriter.findAppearanceParameter;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Applies typed appearance items and nested value arrays. */
final class DcsAppearanceItems
{
    private static final String NESTED_PARAMETER_VALUES = "nestedParameterValues";
    private static final String APPEARANCE_KEY = "Appearance key '";
    private static final String VALUE = "value";

    private DcsAppearanceItems() {}

    static DataCompositionParameterValue newAppearanceItem(JsonObject body)
    {
        return body.has(KEY_VIEW_MODE) || body.has(KEY_USER_SETTING_ID) || body.has(KEY_USER_SETTING_PRESENTATION)
            ? DcsFactory.eINSTANCE.createSettingsParameterValue()
            : com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDataCompositionParameterValue();
    }

    static String applyAppearanceItem(DataCompositionParameterValue item, JsonObject body,
        DcsPresentationParser.LanguageContext languages, DcsAvailableParameterCollection available,
        Version version, String path)
    {
        JsonObject scalar = body.deepCopy();
        JsonArray nested = null;
        if (scalar.has(NESTED_PARAMETER_VALUES))
        {
            nested = array(scalar, NESTED_PARAMETER_VALUES, path);
            if (nested == null) return parseScratch().arrayError;
            scalar.remove(NESTED_PARAMETER_VALUES);
        }
        ValueResult parameter = DcsSettingsValueWriter.value(scalar.get("parameter"), path + ".parameter");
        if (parameter.error != null) return parameter.error;
        if (!(parameter.value instanceof DataCompositionParameter))
            return "Appearance parameter at '" + path + "' needs kind='parameter'; copy its name from options.";
        String name = ((DataCompositionParameter)parameter.value).getValue();
        DcsAvailableParameter declared = findAppearanceParameter(available, name);
        String keyError = appearanceKeyError(available, declared, name, path);
        if (keyError != null) return keyError;
        String shapeError = normalizeAppearanceValue(scalar, nested, name, path);
        if (shapeError != null) return shapeError;
        String error = applyAppearanceScalar(item, scalar, languages, available, version, path);
        if (error != null) return error;
        return nested == null ? null : applyNestedAppearance(item, nested, languages,
            declared.getSubParameters(), version, path + ".nestedParameterValues");
    }

    private static String appearanceKeyError(DcsAvailableParameterCollection available,
        DcsAvailableParameter declared, String name, String path)
    {
        if (declared == null) return "Unknown appearance key '" + name + "' at '" + path
            + "'. Copy a parameter name from dcs action='options'.";
        // EDT keeps a nested leaf under its parent; a flattened copy would duplicate it.
        String parent = DcsAppearanceKeys.nestedParentName(available, declared);
        if (parent != null) return APPEARANCE_KEY + name + "' at '" + path + "' is nested under '" + parent
            + "'. Put it in that item's nestedParameterValues, or use the dotted shorthand key.";
        return null;
    }

    private static String applyAppearanceScalar(DataCompositionParameterValue item, JsonObject scalar,
        DcsPresentationParser.LanguageContext languages, DcsAvailableParameterCollection available,
        Version version, String path)
    {
        SettingsParameterValue parsed = item instanceof SettingsParameterValue ? (SettingsParameterValue)item
            : DcsFactory.eINSTANCE.createSettingsParameterValue();
        String error = DcsParameterWriter.applyParameterItem(parsed, scalar, languages, available, version, path, true);
        if (error != null) return error;
        if (parsed != item)
        {
            item.setParameter(parsed.getParameter());
            item.setUse(parsed.isUse());
            item.getValues().addAll(new ArrayList<>(parsed.getValues()));
        }
        return null;
    }

    private static String normalizeAppearanceValue(JsonObject scalar, JsonArray nested,
        String name, String path)
    {
        if (!scalar.has(VALUE) && !scalar.has(KEY_VALUES) && (nested == null || nested.isEmpty()))
            return APPEARANCE_KEY + name + "' needs a value or nestedParameterValues. Pass a typed value or nested items.";
        if (scalar.has(KEY_VALUES))
        {
            JsonArray values = array(scalar, KEY_VALUES, path);
            if (values == null) return parseScratch().arrayError;
            if (scalar.has(VALUE) || values.size() != 1)
                return APPEARANCE_KEY + name + "' needs exactly one value. Use value or a one-element values array.";
            scalar.add(VALUE, values.get(0));
            scalar.remove(KEY_VALUES);
        }
        return null;
    }

    static String applyNestedAppearance(DataCompositionParameterValue owner, JsonArray nested,
        DcsPresentationParser.LanguageContext languages, DcsAvailableParameterCollection available,
        Version version, String path)
    {
        for (int i = 0; i < nested.size(); i++)
        {
            JsonObject body = arrayObject(nested, i, path);
            if (body == null) return parseScratch().arrayObjectError;
            DataCompositionParameterValue child = newAppearanceItem(body);
            String error = applyAppearanceItem(child, body, languages, available, version, path + "[" + i + "]");
            if (error != null) return error;
            owner.getNestedParameterValues().add(child);
        }
        return null;
    }
}
