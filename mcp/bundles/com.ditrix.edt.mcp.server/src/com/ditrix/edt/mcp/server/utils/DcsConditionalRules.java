/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsAppearanceWriter.appearance;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceUse;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Applies conditional appearance rules, including their filters, styles and scope flags. */
final class DcsConditionalRules
{
    private static final String FILTER = "filter"; //$NON-NLS-1$
    private static final String APPEARANCE = "appearance"; //$NON-NLS-1$

    private DcsConditionalRules() {}

    static String applyItems(DataCompositionConditionalAppearance holder, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_REPLACE.equals(action))
        {
            holder.getItems().clear();
        }
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact conditional-appearance item address at '" //$NON-NLS-1$
                + path + "'. Use upsert to append a rule."; //$NON-NLS-1$
        }
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject itemBody = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (itemBody == null)
            {
                return parseScratch().arrayObjectError;
            }
            DataCompositionConditionalAppearanceItem item =
                DcsFactory.eINSTANCE.createDataCompositionConditionalAppearanceItem();
            String error = applyItem(item, itemBody, action, languages,
                version, path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
            holder.getItems().add(item);
        }
        return null;
    }

    static String applyItem(DataCompositionConditionalAppearanceItem item,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_USE, "selection", FILTER, APPEARANCE, //$NON-NLS-1$
            KEY_PRESENTATION, KEY_VIEW_MODE, KEY_USER_SETTING_ID, KEY_USER_SETTING_PRESENTATION,
            "useInGroup", "useInHierarchicalGroup", "useInOverall", "useInFieldsHeader", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "useInHeader", "useInParameters", "useInFilter", "useInResourceFieldsHeader", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "useInOverallHeader", "useInOverallResourceFieldsHeader"); //$NON-NLS-1$ //$NON-NLS-2$
        if (members != null) return members;
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null) return parseScratch().booleanError;
            item.setUse(use.booleanValue());
        }
        String selectionError = DcsConditionalFields.applyAppearanceSelection(item, body, action, path);
        if (selectionError != null) return selectionError;
        String filterError = applyAppearanceFilter(item, body, action, languages, path);
        if (filterError != null) return filterError;
        String styleError = applyAppearanceStyle(item, body, action, languages, version, path);
        if (styleError != null) return styleError;
        return applyAppearanceFlags(item, body, languages, path);
    }

    static String applyRuleFilter(List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String where,
        DataCompositionConditionalAppearanceItem item)
    {
        DataCompositionFilter filter = ACTION_REPLACE.equals(action) && path.size() == 3
            ? null : copy(item.getFilter());
        if (filter == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find conditional-appearance filter at '" //$NON-NLS-1$
                    + where + "/items/" + path.get(1) //$NON-NLS-1$
                    + "/filter'. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            filter = DcsFactory.eINSTANCE.createDataCompositionFilter();
        }
        String error = DcsFilterWriter.applyFilterPath(filter, path.subList(3, path.size()), body, action,
            languages, where + "/items/" + path.get(1) + "/filter"); //$NON-NLS-1$ //$NON-NLS-2$
        if (error == null) item.setFilter(filter);
        return error;
    }

    private static String applyAppearanceFilter(DataCompositionConditionalAppearanceItem item,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(FILTER))
        {
            JsonObject value = object(body, FILTER, path);
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, item.getFilter(), path + ".filter"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionFilter filter = ACTION_REPLACE.equals(action) ? null : copy(item.getFilter());
            if (filter == null) filter = DcsFactory.eINSTANCE.createDataCompositionFilter();
            String error = DcsFilterWriter.applyFilter(filter, value, action, languages, path + ".filter"); //$NON-NLS-1$
            if (error != null) return error;
            item.setFilter(filter);
        }
        return null;
    }

    private static String applyAppearanceStyle(DataCompositionConditionalAppearanceItem item, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String path)
    {
        if (body.has(APPEARANCE))
        {
            JsonObject value = object(body, APPEARANCE, path);
            if (value == null) return parseScratch().objectError;
            DataCompositionAppearance current = ACTION_REPLACE.equals(action)
                ? null : item.getAppearance();
            AppearanceResult appearance = appearance(value, current, languages, version,
                path + ".appearance"); //$NON-NLS-1$
            if (appearance.error != null) return appearance.error;
            item.setAppearance(appearance.value);
        }
        return null;
    }

    private static String applyAppearanceFlags(DataCompositionConditionalAppearanceItem item, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(KEY_PRESENTATION))
        {
            PresentationResult value = presentation(body.get(KEY_PRESENTATION), languages,
                path + ".presentation"); //$NON-NLS-1$
            if (value.error != null) return value.error;
            item.setPresentation(value.value);
        }
        String scaffold = DcsSettingsScaffold.applyConditionalAppearanceItemScaffold(item, body, languages, path);
        if (scaffold != null) return scaffold;
        String[] flags = {"useInGroup", "useInHierarchicalGroup", "useInOverall", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "useInFieldsHeader", "useInHeader", "useInParameters", "useInFilter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "useInResourceFieldsHeader", "useInOverallHeader", //$NON-NLS-1$ //$NON-NLS-2$
            "useInOverallResourceFieldsHeader"}; //$NON-NLS-1$
        for (String flag : flags)
        {
            if (!body.has(flag)) continue;
            EnumResult<DataCompositionConditionalAppearanceUse> value = enumValue(body, flag, path,
                DataCompositionConditionalAppearanceUse.values());
            if (value.error != null) return value.error;
            DcsSettingsScaffold.setAppearanceUse(item, flag, value.value);
        }
        return null;
    }
}
