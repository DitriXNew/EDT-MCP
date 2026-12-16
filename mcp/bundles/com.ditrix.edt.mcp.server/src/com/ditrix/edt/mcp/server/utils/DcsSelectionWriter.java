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

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.SelectedItem;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes selected fields and nested groups on a detached settings tree. */
final class DcsSelectionWriter
{
    private static final String SELECTION = "selection"; //$NON-NLS-1$
    private static final String ITEMS = "/items"; //$NON-NLS-1$
    private static final String ITEMS_2 = "/items/"; //$NON-NLS-1$

    private DcsSelectionWriter() {}

    static String applyMember(SettingsAccess owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(SELECTION))
        {
            JsonObject value = object(body, SELECTION, path);
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, owner.selection(),
                path + ".selection"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionSelectedFields holder = copy(owner.selection());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionSelectedFields();
            }
            String error = applySelection(holder, value, action, languages, path + ".selection"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            owner.selection(holder);
        }
        return null;
    }

    static String applySelectionPath(SettingsAccess owner, List<String> path, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages)
    {
        DataCompositionSelectedFields holder = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? null : copy(owner.selection());
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find selection. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            holder = DcsFactory.eINSTANCE.createDataCompositionSelectedFields();
        }
        String error = applySelectionPath(holder, path, body, action, languages, SELECTION);
        if (error == null)
        {
            owner.selection(holder);
        }
        return error;
    }

    static String applySelectionPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages)
    {
        return applySelectionPath(new RootSettingsAccess(settings), path, body, action, languages);
    }

    static String applySelectionPath(DataCompositionSelectedFields holder, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String where)
    {
        if (path.isEmpty())
        {
            return applySelection(holder, body, action, languages, where);
        }
        return applySelectedItemsPath(holder.getItems(), path, body, action, languages, where);
    }

    private static String applySelectedItemsPath(List<SelectedItem> items, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String where)
    {
        if (!KEY_ITEMS.equals(path.get(0)))
        {
            return "Selection address at '" + where + "' must continue with items/<index>."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (path.size() == 1)
        {
            // The address ends AT the collection, so replace replaces it rather than appending to
            // it - otherwise every existing item survived and the replacement queued up behind it.
            if (ACTION_REPLACE.equals(action))
            {
                items.clear();
            }
            return DcsSelectionItems.append(items, body, action, languages, where + ITEMS);
        }
        int selected = index(path.get(1), items.size(), where + ITEMS);
        if (parseScratch().indexError != null)
        {
            return parseScratch().indexError;
        }
        SelectedItem item = items.get(selected);
        if (path.size() == 2)
        {
            return DcsSelectionItems.applyAt(items, selected, body, action, languages,
                where + ITEMS_2 + path.get(1));
        }
        if (!(item instanceof DataCompositionSelectedFieldGroup))
        {
            return "Selection item index '" + path.get(1) //$NON-NLS-1$
                + "' is not a group. Copy a nested-group address from get."; //$NON-NLS-1$
        }
        return applySelectedItemsPath(((DataCompositionSelectedFieldGroup)item).getItems(),
            path.subList(2, path.size()), body, action, languages,
            where + ITEMS_2 + path.get(1));
    }

    static String applySelection(DataCompositionSelectedFields selection, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS, KEY_VIEW_MODE, KEY_USER_SETTING_ID,
            KEY_USER_SETTING_PRESENTATION);
        if (members != null)
        {
            return members;
        }
        String scaffold = DcsSettingsScaffold.applyHolderScaffold(selection, body, languages, path);
        if (scaffold != null || !body.has(KEY_ITEMS))
        {
            return scaffold;
        }
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_REPLACE.equals(action)) selection.getItems().clear();
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject item = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (item == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = DcsSelectionItems.append(selection.getItems(), item, action, languages,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    static String removeSelectionPath(DataCompositionSelectedFields selection,
        List<String> path, String where)
    {
        if (selection == null) return "No selection exists at '" + where + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        return removeSelectedItems(selection.getItems(), path, where);
    }

    /** Mirrors {@link #applySelectedItemsPath}: selection groups may contain selection groups. */
    private static String removeSelectedItems(List<SelectedItem> items, List<String> path,
        String where)
    {
        if (path.size() < 2 || !KEY_ITEMS.equals(path.get(0)))
            return "Selection removal at '" + where //$NON-NLS-1$
                + "' needs items/<index>. Copy it from get."; //$NON-NLS-1$
        int selected = index(path.get(1), items.size(), where + ITEMS);
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 2)
        {
            items.remove(selected);
            return null;
        }
        SelectedItem item = items.get(selected);
        if (item instanceof DataCompositionSelectedFieldGroup && path.size() > 2
            && KEY_ITEMS.equals(path.get(2)))
        {
            return removeSelectedItems(((DataCompositionSelectedFieldGroup)item).getItems(),
                path.subList(2, path.size()), where + ITEMS_2 + path.get(1));
        }
        return "Selection address at '" + where //$NON-NLS-1$
            + "' does not select exactly one removable node."; //$NON-NLS-1$
    }
}
