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

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes sort keys on a detached settings tree. */
final class DcsOrderWriter
{
    private DcsOrderWriter() {}

    static String applyMember(SettingsAccess owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(DcsSettingsWriter.TYPE_ORDER))
        {
            JsonObject value = object(body, DcsSettingsWriter.TYPE_ORDER, path);
            if (value == null)
            {
                return parseScratch().objectError;
            }
            String missing = missingHolderUpdate(action, owner.order(), path + ".order"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionOrder holder = copy(owner.order());
            if (holder == null)
            {
                holder = DcsFactory.eINSTANCE.createDataCompositionOrder();
            }
            String error = applyOrder(holder, value, action, languages, path + ".order"); //$NON-NLS-1$
            if (error != null)
            {
                return error;
            }
            owner.order(holder);
        }
        return null;
    }

    static String applyOrderPath(SettingsAccess owner, List<String> path, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages)
    {
        DataCompositionOrder holder = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? null : copy(owner.order());
        if (holder == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return "action='update' cannot find order. Use action='upsert' to create it."; //$NON-NLS-1$
            }
            holder = DcsFactory.eINSTANCE.createDataCompositionOrder();
        }
        String error = applyOrderPath(holder, path, body, action, languages, DcsSettingsWriter.TYPE_ORDER);
        if (error == null)
        {
            owner.order(holder);
        }
        return error;
    }

    static String applyOrderPath(DataCompositionSettings settings, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages)
    {
        return applyOrderPath(new RootSettingsAccess(settings), path, body, action, languages);
    }

    static String applyOrderPath(DataCompositionOrder holder, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, String where)
    {
        if (path.isEmpty())
        {
            return applyOrder(holder, body, action, languages, where);
        }
        if (!KEY_ITEMS.equals(path.get(0)))
        {
            return "Order address at '" + where + "' must continue with items/<index>."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (path.size() == 1)
        {
            if (ACTION_REPLACE.equals(action))
            {
                holder.getItems().clear();
            }
            return DcsOrderItems.append(holder.getItems(), body, action, where + "/items"); //$NON-NLS-1$
        }
        if (path.size() != 2)
        {
            return "Order item address at '" + where + "' has extra segments. Copy it from get."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        int selected = index(path.get(1), holder.getItems().size(), where + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null)
        {
            return parseScratch().indexError;
        }
        String at = where + "/items/" + path.get(1); //$NON-NLS-1$
        return DcsOrderItems.applyAt(holder, selected, body, action, at);
    }

    static String applyOrder(DataCompositionOrder order, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String members = JsonUtils.unknownMemberError(body, path, KEY_ITEMS, KEY_VIEW_MODE, KEY_USER_SETTING_ID,
            KEY_USER_SETTING_PRESENTATION);
        if (members != null)
        {
            return members;
        }
        String scaffold = DcsSettingsScaffold.applyHolderScaffold(order, body, languages, path);
        if (scaffold != null || !body.has(KEY_ITEMS))
        {
            return scaffold;
        }
        JsonArray items = array(body, KEY_ITEMS, path);
        if (items == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_REPLACE.equals(action)) order.getItems().clear();
        for (int i = 0; i < items.size(); i++)
        {
            JsonObject item = arrayObject(items, i, path + ".items"); //$NON-NLS-1$
            if (item == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = DcsOrderItems.append(order.getItems(), item, action,
                path + ".items[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }
}
