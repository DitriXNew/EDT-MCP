/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.removeIndexed;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonObject;

/** Writes conditional appearance rules on a detached settings tree. */
final class DcsConditionalAppearanceWriter
{
    private DcsConditionalAppearanceWriter() {}

    static String applyConditionalAppearancePath(DataCompositionSettings settings,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version)
    {
        DataCompositionConditionalAppearance holder = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? null : copy(settings.getConditionalAppearance());
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find conditionalAppearance. Use action='upsert' " //$NON-NLS-1$
                    + "to create it."; //$NON-NLS-1$
            }
            holder = DcsFactory.eINSTANCE.createDataCompositionConditionalAppearance();
        }
        String error = applyConditionalAppearancePath(holder, path, body, action, languages, version,
            "conditionalAppearance"); //$NON-NLS-1$
        if (error == null)
        {
            settings.setConditionalAppearance(holder);
        }
        return error;
    }

    static String applyConditionalAppearancePath(DataCompositionConditionalAppearance holder,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        if (path.isEmpty())
        {
            return applyConditionalAppearance(holder, body, action, languages, version, where);
        }
        if (path.size() >= 2 && KEY_ITEMS.equals(path.get(0)))
        {
            int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
            if (parseScratch().indexError != null)
            {
                return parseScratch().indexError;
            }
            DataCompositionConditionalAppearanceItem item = holder.getItems().get(selected);
            if (path.size() == 2)
            {
                if (ACTION_REPLACE.equals(action))
                {
                    item = DcsFactory.eINSTANCE.createDataCompositionConditionalAppearanceItem();
                    holder.getItems().set(selected, item);
                }
                return DcsConditionalRules.applyItem(item, body, action,
                    languages, version, where + "/items/" + path.get(1)); //$NON-NLS-1$
            }
            else if (DcsSettingsWriter.TYPE_SELECTION.equals(path.get(2)))
            {
                return DcsConditionalFields.applyRuleSelection(path, body, action, where, item);
            }
            else if (DcsSettingsWriter.TYPE_FILTER.equals(path.get(2)))
            {
                return DcsConditionalRules.applyRuleFilter(path, body, action, languages, where, item);
            }
            else
            {
                return "Conditional-appearance item address must continue through selection/items/" //$NON-NLS-1$
                    + "<index> or filter/items/<index>. Copy the canonical address from get."; //$NON-NLS-1$
            }
        }
        return "Conditional-appearance address must end at " + where + ", " + where //$NON-NLS-1$ //$NON-NLS-2$
            + "/items/<index>, or an exact selection/items/<index> or filter/items/<index> " //$NON-NLS-1$
            + "below a rule. Copy the canonical address from get."; //$NON-NLS-1$
    }

    static String applyConditionalAppearance(DataCompositionConditionalAppearance holder,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS, KEY_VIEW_MODE, KEY_USER_SETTING_ID,
            KEY_USER_SETTING_PRESENTATION);
        if (members != null)
        {
            return members;
        }
        if (body.has(KEY_ITEMS))
        {
            String error = DcsConditionalRules.applyItems(holder, body, action, languages, version, path);
            if (error != null) return error;
        }
        return DcsSettingsScaffold.applyHolderScaffold(holder, body, languages, path);
    }

    static String removeConditionalAppearancePath(
        DataCompositionConditionalAppearance holder, List<String> path, String where)
    {
        if (holder == null)
            return "No conditional appearance exists at '" + where + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        if (path.size() < 2 || !KEY_ITEMS.equals(path.get(0)))
            return "Conditional-appearance removal at '" + where //$NON-NLS-1$
                + "' needs items/<index>. Copy it from get."; //$NON-NLS-1$
        int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 2)
        {
            holder.getItems().remove(selected);
            return null;
        }
        return removeAppearanceChild(holder, path, where, selected);
    }

    private static String removeAppearanceChild(DataCompositionConditionalAppearance holder,
        List<String> path, String where, int selected)
    {
        DataCompositionConditionalAppearanceItem item = holder.getItems().get(selected);
        String child = path.get(2);
        String childWhere = where + "/items/" + path.get(1) + "/" + child; //$NON-NLS-1$ //$NON-NLS-2$
        if (path.size() == 3)
        {
            if (DcsSettingsWriter.TYPE_SELECTION.equals(child)) { item.setSelection(null); return null; }
            if (DcsSettingsWriter.TYPE_FILTER.equals(child)) { item.setFilter(null); return null; }
            if ("appearance".equals(child)) { item.setAppearance(null); return null; } //$NON-NLS-1$
        }
        List<String> tail = path.subList(3, path.size());
        if (DcsSettingsWriter.TYPE_SELECTION.equals(child))
            return removeIndexed(item.getSelection() == null ? null : item.getSelection().getItems(),
                tail, childWhere);
        if (DcsSettingsWriter.TYPE_FILTER.equals(child))
            return DcsFilterWriter.removeFilterPath(item.getFilter(), tail, childWhere);
        return "Conditional-appearance child address at '" + childWhere //$NON-NLS-1$
            + "' does not select exactly one removable node."; //$NON-NLS-1$
    }
}
