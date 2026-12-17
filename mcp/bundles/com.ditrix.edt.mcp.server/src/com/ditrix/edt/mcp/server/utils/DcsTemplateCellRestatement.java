/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_APPEARANCE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_KIND;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_USE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KIND_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateRestatement.placeholder;

import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.TemplateKey;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateField;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableCell;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.TemplateItem;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Restates stored cells, field items and their appearance in canonical JSON. */
final class DcsTemplateCellRestatement
{
    private static final String APPEARANCE_ITEM = "appearance item '"; //$NON-NLS-1$

    private DcsTemplateCellRestatement() { }

    static JsonElement restateCell(DataCompositionAreaTemplateTableCell cell, List<String> unsupported)
    {
        if (cell.getAppIndex() != 0)
        {
            return placeholder(cell, "appearance index " + cell.getAppIndex() //$NON-NLS-1$
                + " is a runtime value with no body form", unsupported); //$NON-NLS-1$
        }
        JsonObject body = new JsonObject();
        if (!cell.getItem().isEmpty())
        {
            JsonArray items = new JsonArray();
            for (TemplateItem item : cell.getItem())
            {
                items.add(item instanceof DataCompositionAreaTemplateField
                    ? restateField((DataCompositionAreaTemplateField)item, unsupported)
                    : placeholder(item, "a cell item other than a field has no body form", unsupported)); //$NON-NLS-1$
            }
            body.add(KEY_ITEMS, items);
        }
        if (cell.getAppearance() != null)
        {
            body.add(KEY_APPEARANCE, restateAppearance(cell.getAppearance(), unsupported));
        }
        return body;
    }

    private static JsonElement restateField(DataCompositionAreaTemplateField field, List<String> unsupported)
    {
        JsonObject body = new JsonObject();
        Value value = field.getValue();
        if (value instanceof LocalString)
        {
            return restateFieldText(field, unsupported, value, body);
        }
        else if (value instanceof DataCompositionParameter)
        {
            String name = ((DataCompositionParameter)value).getValue();
            if (name == null || name.isEmpty())
            {
                return placeholder(field, "its parameter has no name", unsupported); //$NON-NLS-1$
            }
            body.addProperty(KEY_PARAMETER, name);
        }
        else
        {
            return placeholder(field, (value == null ? "the field has no value" //$NON-NLS-1$
                : "its value is a " + value.eClass().getName()) //$NON-NLS-1$
                + "; a template field holds a text or a template parameter", unsupported); //$NON-NLS-1$
        }
        return restateFieldAppearance(field, unsupported, body);
    }

    private static JsonElement restateFieldAppearance(DataCompositionAreaTemplateField field,
        List<String> unsupported, JsonObject body)
    {
        if (field.getAppearance() != null)
        {
            body.add(KEY_APPEARANCE, restateAppearance(field.getAppearance(), unsupported));
        }
        return body;
    }

    private static JsonElement restateFieldText(DataCompositionAreaTemplateField field,
        List<String> unsupported, Value value, JsonObject body)
    {
        LocalString text = (LocalString)value;
        if (text.isFormattedString())
        {
            return placeholder(field, "a formatted text has no body form", unsupported); //$NON-NLS-1$
        }
        JsonObject localized = new JsonObject();
        for (Map.Entry<String, String> entry : text.getContent())
        {
            if (entry.getValue() == null)
            {
                return placeholder(field, "language '" + entry.getKey() + "' of its text holds no value", //$NON-NLS-1$ //$NON-NLS-2$
                    unsupported);
            }
            localized.addProperty(entry.getKey(), entry.getValue());
        }
        if (localized.size() == 0)
        {
            return placeholder(field, "an empty text has no body form", unsupported); //$NON-NLS-1$
        }
        body.add(KEY_TEXT, localized);
        return restateFieldAppearance(field, unsupported, body);
    }

    private static JsonObject restateAppearance(ParameterValues appearance, List<String> unsupported)
    {
        JsonArray items = new JsonArray();
        for (DataCompositionParameterValue item : appearance.getItems())
        {
            items.add(restateAppearanceItem(item, unsupported));
        }
        JsonObject body = new JsonObject();
        body.add(KEY_ITEMS, items);
        return body;
    }

    private static JsonElement restateAppearanceItem(DataCompositionParameterValue item,
        List<String> unsupported)
    {
        String name = item.getParameter() == null ? null : item.getParameter().getValue();
        if (item instanceof SettingsParameterValue)
        {
            return placeholder(item, APPEARANCE_ITEM + name
                + "' is a settings parameter value; EDT writes core parameter values into a template", //$NON-NLS-1$
                unsupported);
        }
        TemplateKey key = TemplateKey.of(name);
        if (key != null)
        {
            if (item.getValues().size() != 1 || !item.getNestedParameterValues().isEmpty())
            {
                return placeholder(item, APPEARANCE_ITEM + name + "' does not hold exactly one value", //$NON-NLS-1$
                    unsupported);
            }
            JsonElement value = DcsSettingsValues.valueSpec(item.getValues().get(0));
            if (value == null)
            {
                return placeholder(item, APPEARANCE_ITEM + name + "': " //$NON-NLS-1$
                    + DcsSettingsValues.untypedValueRefusal(item.getValues().get(0)), unsupported);
            }
            JsonObject body = new JsonObject();
            JsonObject parameter = new JsonObject();
            parameter.addProperty(KEY_KIND, KIND_PARAMETER);
            parameter.addProperty(KEY_VALUE, name);
            body.add(KEY_PARAMETER, parameter);
            body.addProperty(KEY_USE, item.isUse());
            JsonArray values = new JsonArray();
            values.add(value);
            body.add(KEY_VALUES, values);
            return body;
        }
        JsonObject body = DcsAppearanceBody.appearanceItemBody(item);
        return body != null ? body
            : placeholder(item, APPEARANCE_ITEM + name + "' has a value with no body form", unsupported); //$NON-NLS-1$
    }
}
