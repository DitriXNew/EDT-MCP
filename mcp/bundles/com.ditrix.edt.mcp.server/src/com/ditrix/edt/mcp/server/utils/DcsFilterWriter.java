/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.RootSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.SettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.FilterItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes filter expressions and groups on a detached settings tree. */
final class DcsFilterWriter
{
    private static final String ITEMS = "/items"; //$NON-NLS-1$
    private static final String ITEMS_2 = "/items/"; //$NON-NLS-1$

    private DcsFilterWriter() {}

    static String applyMember(SettingsAccess owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(DcsSettingsWriter.TYPE_FILTER))
        {
            JsonObject value = object(body, DcsSettingsWriter.TYPE_FILTER, path);
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, owner.filter(), path + ".filter"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionFilter holder = copy(owner.filter());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionFilter();
            }
            String error = applyFilter(holder, value, action, languages, path + ".filter"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            owner.filter(holder);
        }
        return null;
    }

    static String applyFilterPath(SettingsAccess owner, List<String> path, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages)
    {
        DataCompositionFilter holder = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? null : copy(owner.filter());
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find filter. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            holder = DcsFactory.eINSTANCE.createDataCompositionFilter();
        }
        String error = applyFilterPath(holder, path, body, action, languages, DcsSettingsWriter.TYPE_FILTER);
        if (error == null)
        {
            owner.filter(holder);
        }
        return error;
    }

    static String applyFilterPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages)
    {
        return applyFilterPath(new RootSettingsAccess(settings), path, body, action, languages);
    }

    static String applyFilterPath(DataCompositionFilter holder, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String where)
    {
        if (path.isEmpty())
        {
            return applyFilter(holder, body, action, languages, where);
        }
        return applyFilterItemsPath(holder.getItems(), path, body, action, languages, where);
    }

    private static String applyFilterItemsPath(List<FilterItem> items, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String where)
    {
        if (!KEY_ITEMS.equals(path.get(0)))
        {
            return "Filter address at '" + where + "' must continue with items/<index>."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (path.size() == 1)
        {
            if (ACTION_REPLACE.equals(action))
            {
                items.clear();
            }
            return DcsFilterItems.append(items, body, action, languages, where + ITEMS);
        }
        int selected = index(path.get(1), items.size(), where + ITEMS);
        if (parseScratch().indexError != null)
        {
            return parseScratch().indexError;
        }
        FilterItem item = items.get(selected);
        if (path.size() == 2)
        {
            return DcsFilterItems.applyAt(items, selected, body, action, languages,
                where + ITEMS_2 + path.get(1));
        }
        if (!(item instanceof DataCompositionFilterItemGroup))
        {
            return "Filter item index '" + path.get(1) //$NON-NLS-1$
                + "' is not a group. Copy a nested-group address from get."; //$NON-NLS-1$
        }
        return applyFilterItemsPath(((DataCompositionFilterItemGroup)item).getItems(),
            path.subList(2, path.size()), body, action, languages,
            where + ITEMS_2 + path.get(1));
    }

    static String applyFilter(DataCompositionFilter filter, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS, KEY_VIEW_MODE, KEY_USER_SETTING_ID,
            KEY_USER_SETTING_PRESENTATION);
        if (members != null)
        {
            return members;
        }
        String scaffold = DcsSettingsScaffold.applyHolderScaffold(filter, body, languages, path);
        if (scaffold != null || !body.has(KEY_ITEMS))
        {
            return scaffold;
        }
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_REPLACE.equals(action)) filter.getItems().clear();
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject item = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (item == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = DcsFilterItems.append(filter.getItems(), item, action, languages,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    static String removeFilterPath(DataCompositionFilter filter, List<String> path, String where)
    {
        if (filter == null) return "No filter exists at '" + where + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        return removeFilterItems(filter.getItems(), path, where);
    }

    private static String removeFilterItems(List<FilterItem> items, List<String> path, String where)
    {
        if (path.size() < 2 || !KEY_ITEMS.equals(path.get(0)))
            return "Filter removal at '" + where + "' needs items/<index>. Copy it from get."; //$NON-NLS-1$ //$NON-NLS-2$
        int selected = index(path.get(1), items.size(), where + ITEMS);
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 2)
        {
            items.remove(selected);
            return null;
        }
        FilterItem item = items.get(selected);
        if (item instanceof DataCompositionFilterItemGroup && path.size() > 2
            && KEY_ITEMS.equals(path.get(2)))
        {
            return removeFilterItems(((DataCompositionFilterItemGroup)item).getItems(),
                path.subList(2, path.size()), where + ITEMS_2 + path.get(1));
        }
        return "Filter address at '" + where + "' does not select exactly one removable node."; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
