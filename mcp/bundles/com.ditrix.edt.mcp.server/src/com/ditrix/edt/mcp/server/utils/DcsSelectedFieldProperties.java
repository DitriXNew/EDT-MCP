/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsValueWriter.FieldResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com._1c.g5.v8.dt.dcs.model.settings.SelectedItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Validates and applies the properties shared by selected fields and selected groups. */
final class DcsSelectedFieldProperties
{
    private DcsSelectedFieldProperties() {}

    static String apply(SelectedItem item, JsonObject body, DcsPresentationParser.LanguageContext languages,
        String path)
    {
        boolean group = item instanceof DataCompositionSelectedFieldGroup;
        String members = group
            ? JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_FIELD, KEY_TITLE, KEY_USE, KEY_ITEMS,
                "placement", KEY_VIEW_MODE) //$NON-NLS-1$
            : JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_FIELD, KEY_TITLE, KEY_USE, KEY_VIEW_MODE);
        if (members != null)
        {
            return members;
        }
        String mismatch = kindMustBe(body, path, group ? "group" : "field"); //$NON-NLS-1$ //$NON-NLS-2$
        if (mismatch != null)
        {
            return mismatch;
        }
        DataCompositionSelectedField selected = group ? null : (DataCompositionSelectedField)item;
        DataCompositionSelectedFieldGroup selectedGroup = group
            ? (DataCompositionSelectedFieldGroup)item : null;
        String fieldError = applySelectedField(body, languages, path, group, selected, selectedGroup);
        if (fieldError != null) return fieldError;
        return applySelectedState(body, path, group, selected, selectedGroup);
    }

    private static String applySelectedField(JsonObject body, DcsPresentationParser.LanguageContext languages,
        String path, boolean group, DataCompositionSelectedField selected,
        DataCompositionSelectedFieldGroup selectedGroup)
    {
        if (body.has(KEY_FIELD))
        {
            FieldResult field = DcsSettingsValueWriter.fieldValue(body.get(KEY_FIELD), path + ".field"); //$NON-NLS-1$
            if (field.error != null)
            {
                return field.error;
            }
            if (group)
            {
                selectedGroup.setField(field.value);
            }
            else
            {
                selected.setField(field.value);
            }
        }
        if (body.has(KEY_TITLE))
        {
            PresentationResult title = presentation(body.get(KEY_TITLE), languages, path + ".title"); //$NON-NLS-1$
            if (title.error != null)
            {
                return title.error;
            }
            if (group)
            {
                selectedGroup.setTitle(title.value);
            }
            else
            {
                selected.setTitle(title.value);
            }
        }
        return null;
    }

    private static String applySelectedState(JsonObject body, String path, boolean group,
        DataCompositionSelectedField selected, DataCompositionSelectedFieldGroup selectedGroup)
    {
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null)
            {
                return parseScratch().booleanError;
            }
            if (group)
            {
                selectedGroup.setUse(use.booleanValue());
            }
            else
            {
                selected.setUse(use.booleanValue());
            }
        }
        if (body.has(KEY_VIEW_MODE))
        {
            EnumResult<DataCompositionSettingsItemViewMode> view = enumValue(body, KEY_VIEW_MODE,
                path, DataCompositionSettingsItemViewMode.values());
            if (view.error != null)
            {
                return view.error;
            }
            if (group)
            {
                selectedGroup.setViewMode(view.value);
            }
            else
            {
                selected.setViewMode(view.value);
            }
        }
        return null;
    }
}
