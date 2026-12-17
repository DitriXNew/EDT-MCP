/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.CORE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETER;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_USE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_VALUES;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.isBoolean;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateJson.isString;

import java.util.List;

import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.Context;
import com.ditrix.edt.mcp.server.utils.DcsTemplateBody.TemplateKey;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.mcore.BooleanValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses and writes typed template appearance values. */
final class DcsTemplateItems
{
    private static final String APPEARANCE_KEY = "Appearance key '"; //$NON-NLS-1$
    private static final String AT = "' at '"; //$NON-NLS-1$

    private DcsTemplateItems() { }

    static ItemResult templateItem(TemplateKey key, JsonObject entry, Context context, String path)
    {
        boolean use = true;
        JsonElement raw;
        if (!entry.has(KEY_ITEMS))
        {
            return parseTemplateValue(key, context, path, entry.get(entry.keySet().iterator().next()), use);
        }
        JsonObject item = entry.getAsJsonArray(KEY_ITEMS).get(0).getAsJsonObject();
        String members = JsonUtils.unknownMemberError(item, path, KEY_PARAMETER, KEY_USE, KEY_VALUE,
            KEY_VALUES);
        if (members != null) return ItemResult.failure(members);
        if (item.has(KEY_USE))
        {
            if (!isBoolean(item.get(KEY_USE))) return ItemResult.failure("'" + path + ".use' must be a boolean."); //$NON-NLS-1$ //$NON-NLS-2$
            use = item.get(KEY_USE).getAsBoolean();
        }
        if (item.has(KEY_VALUES))
        {
            JsonElement values = item.get(KEY_VALUES);
            if (item.has(KEY_VALUE) || !values.isJsonArray() || values.getAsJsonArray().size() != 1)
            {
                return ItemResult.failure(APPEARANCE_KEY + key.english() + AT + path
                    + "' needs exactly one value. Use value or a one-element values array."); //$NON-NLS-1$
            }
            raw = values.getAsJsonArray().get(0);
        }
        else
        {
            raw = item.get(KEY_VALUE);
        }
        return parseTemplateValue(key, context, path, raw, use);
    }

    private static ItemResult buildTemplateItem(TemplateKey key, Context context, String path, Value value,
        boolean use)
    {
        if (key.merge && !(value instanceof BooleanValue))
        {
            return ItemResult.failure(APPEARANCE_KEY + key.english() + AT + path
                + "' takes a boolean: true merges the cell with its neighbour."); //$NON-NLS-1$
        }
        if (!key.merge && (!(value instanceof DataCompositionParameter)
            || ((DataCompositionParameter)value).getValue() == null
            || ((DataCompositionParameter)value).getValue().isEmpty()))
        {
            return ItemResult.failure(APPEARANCE_KEY + key.english() + AT + path
                + "' takes the name of a template parameter (a string), the one that carries the " //$NON-NLS-1$
                + "cell's details."); //$NON-NLS-1$
        }
        DataCompositionParameterValue item = CORE.createDataCompositionParameterValue();
        DataCompositionParameter name = CORE.createDataCompositionParameter();
        name.setValue(key.spelled(context.languages));
        item.setParameter(name);
        item.setUse(use);
        item.getValues().add(value);
        return ItemResult.success(item);
    }

    private static ItemResult parseTemplateValue(TemplateKey key, Context context, String path,
        JsonElement raw, boolean use)
    {
        Value value;
        if (raw != null && raw.isJsonObject())
        {
            DcsSettingsWriter.ValueResult parsed = DcsSettingsValues.buildValue(raw, path);
            if (parsed.error != null) return ItemResult.failure(parsed.error);
            value = parsed.value;
        }
        else if (key.merge && isBoolean(raw))
        {
            BooleanValue flag = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createBooleanValue();
            flag.setValue(raw.getAsBoolean());
            value = flag;
        }
        else if (!key.merge && isString(raw))
        {
            DataCompositionParameter parameter = CORE.createDataCompositionParameter();
            parameter.setValue(raw.getAsString());
            value = parameter;
        }
        else
        {
            value = null;
        }
        return buildTemplateItem(key, context, path, value, use);
    }

    static void putTemplateItem(List<DataCompositionParameterValue> items, TemplateKey key,
        DataCompositionParameterValue item)
    {
        for (int i = 0; i < items.size(); i++)
        {
            DataCompositionParameter parameter = items.get(i).getParameter();
            if (parameter != null && TemplateKey.of(parameter.getValue()) == key)
            {
                items.set(i, item);
                return;
            }
        }
        items.add(item);
    }
    static final class ItemResult
    {
        final DataCompositionParameterValue value;
        final String error;

        private ItemResult(DataCompositionParameterValue value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static ItemResult success(DataCompositionParameterValue value)
        {
            return new ItemResult(value, null);
        }

        static ItemResult failure(String error)
        {
            return new ItemResult(null, error);
        }
    }
}
