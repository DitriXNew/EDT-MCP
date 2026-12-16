/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsAppearanceWriter.findAppearanceParameter;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.parameterName;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Resolves appearance shorthand and nested parameter names. */
final class DcsAppearanceKeys
{
    private static final String NESTED_PARAMETER_VALUES = "nestedParameterValues"; //$NON-NLS-1$

    private DcsAppearanceKeys() {}

    static AppearanceResult applyAppearanceItems(DataCompositionAppearance result,
        JsonObject body, DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available, Version version, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null) return AppearanceResult.failure(members);
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null) return AppearanceResult.failure(parseScratch().arrayError);
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject supplied = arrayObject(items, i, path + ".items");
            if (supplied == null) return AppearanceResult.failure(parseScratch().arrayObjectError);
            DataCompositionParameterValue item = DcsAppearanceItems.newAppearanceItem(supplied);
            String error = DcsAppearanceItems.applyAppearanceItem(item, supplied, languages, available, version,
                path + ".items[" + i + "]");
            if (error != null) return AppearanceResult.failure(error);
            DcsAvailableParameter declared = findAppearanceParameter(available, item.getParameter().getValue());
            DcsAppearanceStorage.putAppearanceItem(result.getItems(), item, declared, available);
        }
        return AppearanceResult.success(result);
    }

    static String applyAppearanceKey(DataCompositionAppearance result, String key,
        JsonElement raw, DcsPresentationParser.LanguageContext languages,
        DcsAvailableParameterCollection available, Version version, String path)
    {
        DcsAvailableParameter parameter = findAppearanceParameter(available, key);
        if (parameter == null)
        {
            return "Unknown appearance key '" + key + "' at '" //$NON-NLS-1$ //$NON-NLS-2$
                + path + "'. Use one of the typed keys for platform " + version + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + DcsParameterWriter.parameterKeys(available) + ". Remove '" + key + "' or correct its spelling."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonArray nested = null;
        if (raw.isJsonObject() && raw.getAsJsonObject().has(NESTED_PARAMETER_VALUES))
        {
            JsonObject wrapper = raw.getAsJsonObject().deepCopy();
            nested = array(wrapper, NESTED_PARAMETER_VALUES, path + "." + key);
            if (nested == null) return parseScratch().arrayError;
            wrapper.remove(NESTED_PARAMETER_VALUES);
            raw = wrapper;
        }
        AppearanceParameterSpec spec = appearanceParameterSpec(raw,
            path + "." + key); //$NON-NLS-1$
        if (spec.error != null) return spec.error;
        ValueResult mapped = DcsSettingsValueWriter.typedParameterValue(spec.value, parameter.defValue(), languages,
            path + "." + key); //$NON-NLS-1$
        if (mapped.error != null) return mapped.error;
        DataCompositionParameterValue item = com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE
            .createDataCompositionParameterValue();
        item.setUse(spec.use);
        DataCompositionParameter name =
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDataCompositionParameter();
        name.setValue(parameterName(parameter, languages));
        item.setParameter(name);
        item.getValues().add(mapped.value);
        if (nested != null)
        {
            String error = DcsAppearanceItems.applyNestedAppearance(item, nested, languages, parameter.getSubParameters(),
                version, path + "." + key + ".nestedParameterValues");
            if (error != null) return error;
        }
        DcsAppearanceStorage.putAppearanceParameter(result, item, parameter, available);
        return null;
    }

    /** The key of the direct item that holds {@code declared} deeper down, or null when it is direct. */
    static String nestedParentName(DcsAvailableParameterCollection available, DcsAvailableParameter declared)
    {
        for (int i = 0; i < available.itemsCount(); i++)
            if (available.getItemAt(i) == declared) return null;
        for (int i = 0; i < available.itemsCount(); i++)
        {
            DcsAvailableParameter parent = available.getItemAt(i);
            if (findAppearanceParameter(parent.getSubParameters(), declared.key(0)) == declared) return parent.key(0);
        }
        return null;
    }

    /** Extracts the optional per-parameter use flag without passing it to the typed value builder. */
    private static AppearanceParameterSpec appearanceParameterSpec(JsonElement raw, String path)
    {
        if (raw == null || !raw.isJsonObject() || !raw.getAsJsonObject().has(KEY_USE))
        {
            return AppearanceParameterSpec.success(raw, true);
        }
        JsonObject supplied = raw.getAsJsonObject();
        Boolean use = bool(supplied, KEY_USE, path);
        if (use == null) return AppearanceParameterSpec.failure(parseScratch().booleanError);
        JsonObject value = supplied.deepCopy();
        value.remove(KEY_USE);
        if (value.size() == 0)
        {
            return AppearanceParameterSpec.failure("Appearance parameter at '" + path //$NON-NLS-1$
                + "' needs its typed value beside 'use', or in a 'value' member."); //$NON-NLS-1$
        }
        JsonElement typed = value.size() == 1 && value.has("value") //$NON-NLS-1$
            ? value.get("value") : value; //$NON-NLS-1$
        return AppearanceParameterSpec.success(typed, use.booleanValue());
    }

    private static final class AppearanceParameterSpec
    {
        final JsonElement value; final boolean use; final String error;
        private AppearanceParameterSpec(JsonElement value, boolean use, String error)
        { this.value = value; this.use = use; this.error = error; }
        static AppearanceParameterSpec success(JsonElement value, boolean use)
        { return new AppearanceParameterSpec(value, use, null); }
        static AppearanceParameterSpec failure(String error)
        { return new AppearanceParameterSpec(null, false, error); }
    }
}
