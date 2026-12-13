/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsValues.valueSpec;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Projects model appearance settings to their structured body. */
final class DcsAppearanceBody
{
    private DcsAppearanceBody() {}

    static JsonObject appearanceBody(DataCompositionAppearance appearance)
    {
        JsonArray items = new JsonArray();
        for (DataCompositionParameterValue item : appearance.getItems())
        {
            JsonObject body = appearanceItemBody(item);
            if (body == null) return null;
            items.add(body);
        }
        JsonObject body = new JsonObject();
        body.add(KEY_ITEMS, items);
        return body;
    }

    static JsonObject appearanceItemBody(DataCompositionParameterValue item)
    {
        if (item.getParameter() == null) return null;
        JsonObject body = new JsonObject();
        body.add("parameter", valueSpec(item.getParameter()));
        body.addProperty(KEY_USE, item.isUse());
        if (!item.getValues().isEmpty())
        {
            JsonArray values = new JsonArray();
            for (Value value : item.getValues())
            {
                JsonElement style = DcsTypedBodies.styleBody(value);
                List<JsonElement> forms = style == null ? DcsTypedBodies.typedBodies(value) : List.of(style);
                if (forms.isEmpty()) return null;
                values.add(forms.get(0));
            }
            body.add(KEY_VALUES, values);
        }
        return appendAppearanceSettings(item, body);
    }

    private static JsonObject appendAppearanceSettings(DataCompositionParameterValue item, JsonObject body)
    {
        if (item instanceof SettingsParameterValue)
        {
            SettingsParameterValue settings = (SettingsParameterValue)item;
            body.addProperty(KEY_VIEW_MODE, settings.getViewMode().getLiteral());
            if (settings.getUserSettingID() != null) body.addProperty(KEY_USER_SETTING_ID, settings.getUserSettingID());
            Presentation presentation = settings.getUserSettingPresentation();
            if (presentation != null)
            {
                if (presentation.getLocalValue() == null) return null;
                body.add(KEY_USER_SETTING_PRESENTATION, DcsTypedBodies.typedBodies(presentation.getLocalValue()).get(0));
            }
        }
        if (!item.getNestedParameterValues().isEmpty())
        {
            JsonArray nested = new JsonArray();
            for (DataCompositionParameterValue child : item.getNestedParameterValues())
            {
                JsonObject value = appearanceItemBody(child);
                if (value == null) return null;
                nested.add(value);
            }
            body.add("nestedParameterValues", nested);
        }
        return body;
    }
}
