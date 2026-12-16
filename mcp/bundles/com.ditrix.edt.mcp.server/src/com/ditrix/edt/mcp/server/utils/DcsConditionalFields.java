/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValueWriter.FieldResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAppearanceField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAppearanceFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceItem;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes the field selection of a conditional appearance rule, by body or by path. */
final class DcsConditionalFields
{
    private static final String ITEMS = "/items/"; //$NON-NLS-1$

    private DcsConditionalFields() {}

    static String applyRuleSelection(List<String> path, JsonObject body, String action, String where,
        DataCompositionConditionalAppearanceItem item)
    {
        // A holder-addressed replace is authoritative: starting from the retained holder
        // let omitted items survive, unlike every sibling holder replacement.
        DataCompositionAppearanceFields fields = ACTION_REPLACE.equals(action)
            && path.size() == 3 ? null : copy(item.getSelection());
        if (fields == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find conditional-appearance selection at '" //$NON-NLS-1$
                    + where + ITEMS + path.get(1)
                    + "/selection'. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            fields = DcsFactory.eINSTANCE.createDataCompositionAppearanceFields();
        }
        String error = applyAppearanceFieldsPath(fields, path.subList(3, path.size()), body,
            action, where + ITEMS + path.get(1) + "/selection"); //$NON-NLS-1$
        if (error == null) item.setSelection(fields);
        return error;
    }

    static String applyAppearanceSelection(DataCompositionConditionalAppearanceItem item,
        JsonObject body, String action, String path)
    {
        if (body.has("selection")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "selection", path); //$NON-NLS-1$
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, item.getSelection(),
                path + ".selection"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionAppearanceFields fields = ACTION_REPLACE.equals(action) ? null
                : copy(item.getSelection());
            if (fields == null) fields = DcsFactory.eINSTANCE.createDataCompositionAppearanceFields();
            String error = applyAppearanceFields(fields, value, action, path + ".selection"); //$NON-NLS-1$
            if (error != null) return error;
            item.setSelection(fields);
        }
        return null;
    }

    private static String applyAppearanceFields(DataCompositionAppearanceFields fields, JsonObject body,
        String action, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS);
        if (members != null) return members;
        if (!body.has(KEY_ITEMS)) return null;
        JsonArray array = array(body, KEY_ITEMS, path);
        if (array == null) return parseScratch().arrayError;
        if (ACTION_REPLACE.equals(action)) fields.getItems().clear();
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact appearance-field address. Use upsert to append " //$NON-NLS-1$
                + "a selection field or replace the selection holder."; //$NON-NLS-1$
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonObject itemBody = arrayObject(array, i, path + ".items"); //$NON-NLS-1$
            if (itemBody == null) return parseScratch().arrayObjectError;
            DataCompositionAppearanceField field = DcsFactory.eINSTANCE.createDataCompositionAppearanceField();
            String error = applyAppearanceField(field, itemBody,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
            fields.getItems().add(field);
        }
        return null;
    }

    private static String applyAppearanceFieldsPath(DataCompositionAppearanceFields fields,
        List<String> path, JsonObject body, String action, String holderPath)
    {
        if (path.isEmpty()) return applyAppearanceFields(fields, body, action, holderPath);
        if (path.size() != 2 || !KEY_ITEMS.equals(path.get(0)))
        {
            return "Appearance-field address must end at '" + holderPath //$NON-NLS-1$
                + "' or '" + holderPath + "/items/<index>'. Copy the canonical address from get."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        int selected = index(path.get(1), fields.getItems().size(), holderPath + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        DataCompositionAppearanceField field = fields.getItems().get(selected);
        if (ACTION_REPLACE.equals(action))
        {
            field = DcsFactory.eINSTANCE.createDataCompositionAppearanceField();
            fields.getItems().set(selected, field);
        }
        return applyAppearanceField(field, body, holderPath + ITEMS + path.get(1));
    }

    private static String applyAppearanceField(DataCompositionAppearanceField field, JsonObject body,
        String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_USE, KEY_FIELD);
        if (members != null) return members;
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null) return parseScratch().booleanError;
            field.setUse(use.booleanValue());
        }
        if (body.has(KEY_FIELD))
        {
            FieldResult value = DcsSettingsValueWriter.fieldValue(body.get(KEY_FIELD), path + ".field"); //$NON-NLS-1$
            if (value.error != null) return value.error;
            field.setField(value.value);
        }
        return null;
    }
}
