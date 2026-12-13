/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.Presentation;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterApplicationType;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemViewMode;
import com._1c.g5.v8.dt.dcs.model.settings.FilterItem;
import com.google.gson.JsonObject;

/** Validates filter view and application options before updating a filter item or group. */
final class DcsSettingsFilterScaffold
{
    private DcsSettingsFilterScaffold() {}

    static String applyFilterItemScaffold(FilterItem item, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        DataCompositionSettingsItemViewMode view = null;
        if (body.has(KEY_VIEW_MODE))
        {
            EnumResult<DataCompositionSettingsItemViewMode> value = enumValue(body, KEY_VIEW_MODE,
                path, DataCompositionSettingsItemViewMode.values());
            if (value.error != null)
            {
                return value.error;
            }
            view = value.value;
        }
        String id = null;
        if (body.has(KEY_USER_SETTING_ID))
        {
            id = optionalString(body, KEY_USER_SETTING_ID, path);
            if (parseScratch().stringError != null)
            {
                return parseScratch().stringError;
            }
        }
        Presentation userPresentation = null;
        if (body.has(KEY_USER_SETTING_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_USER_SETTING_PRESENTATION), languages,
                path + ".userSettingPresentation"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            userPresentation = value.value;
        }
        Presentation itemPresentation = null;
        if (body.has(KEY_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_PRESENTATION), languages,
                path + ".presentation"); //$NON-NLS-1$
            if (value.error != null)
            {
                return value.error;
            }
            itemPresentation = value.value;
        }
        return applyFilterApplication(item, body, path, view, id, userPresentation, itemPresentation);
    }

    private static void setFilterItemScaffold(FilterItem item, JsonObject body,
        DataCompositionSettingsItemViewMode view, String id, Presentation userPresentation,
        Presentation itemPresentation, DataCompositionFilterApplicationType application)
    {
        DataCompositionFilterItem value = (DataCompositionFilterItem)item;
        if (view != null) value.setViewMode(view);
        if (body.has(KEY_USER_SETTING_ID)) value.setUserSettingID(id);
        if (body.has(KEY_USER_SETTING_PRESENTATION)) value.setUserSettingPresentation(userPresentation);
        if (body.has(KEY_PRESENTATION)) value.setPresentation(itemPresentation);
        if (application != null) value.setApplication(application);
    }

    private static void setFilterGroupScaffold(FilterItem item, JsonObject body,
        DataCompositionSettingsItemViewMode view, String id, Presentation userPresentation,
        Presentation itemPresentation, DataCompositionFilterApplicationType application)
    {
        DataCompositionFilterItemGroup value = (DataCompositionFilterItemGroup)item;
        if (view != null) value.setViewMode(view);
        if (body.has(KEY_USER_SETTING_ID)) value.setUserSettingID(id);
        if (body.has(KEY_USER_SETTING_PRESENTATION)) value.setUserSettingPresentation(userPresentation);
        if (body.has(KEY_PRESENTATION)) value.setPresentation(itemPresentation);
        if (application != null) value.setApplication(application);
    }

    private static String applyFilterApplication(FilterItem item, JsonObject body, String path,
        DataCompositionSettingsItemViewMode view, String id, Presentation userPresentation,
        Presentation itemPresentation)
    {
        DataCompositionFilterApplicationType application = null;
        if (body.has("application")) //$NON-NLS-1$
        {
            EnumResult<DataCompositionFilterApplicationType> value = enumValue(body, "application", //$NON-NLS-1$
                path, DataCompositionFilterApplicationType.values());
            if (value.error != null)
            {
                return value.error;
            }
            application = value.value;
        }
        if (item instanceof DataCompositionFilterItem)
        {
            setFilterItemScaffold(item, body, view, id, userPresentation, itemPresentation, application);
        }
        else
        {
            setFilterGroupScaffold(item, body, view, id, userPresentation, itemPresentation, application);
        }
        return null;
    }
}
