/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com.google.gson.JsonObject;

/** Accesses the holders shared by settings roots and groupings. */
final class DcsSettingsSections
{
    private DcsSettingsSections() {}

    /** Both settings roots and groups validate these holders in the same order. */
    static String applySharedSections(SettingsAccess owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        String selection = DcsSelectionWriter.applyMember(owner, body, action, languages, path);
        if (selection != null) return selection;
        String filter = DcsFilterWriter.applyMember(owner, body, action, languages, path);
        if (filter != null) return filter;
        return DcsOrderWriter.applyMember(owner, body, action, languages, path);
    }

    static String missingHolderUpdate(String action, EObject holder, String path)
    {
        if (!ACTION_UPDATE.equals(action) || holder != null) return null;
        return "action='update' cannot find the existing holder at '" + path //$NON-NLS-1$
            + "'. Use action='upsert' to create it."; //$NON-NLS-1$
    }

    static String updateAppendError(String action, String itemType, String path)
    {
        if (!ACTION_UPDATE.equals(action)) return null;
        return "action='update' needs an exact " + itemType + " index at '" + path //$NON-NLS-1$ //$NON-NLS-2$
            + "'. Copy the item address from get; use upsert to append a new item."; //$NON-NLS-1$
    }

    static String removeIndexed(List<?> items, List<String> path, String where)
    {
        if (items == null) return "No collection exists at '" + where + "'. Re-run get."; //$NON-NLS-1$ //$NON-NLS-2$
        if (path.size() != 2 || !KEY_ITEMS.equals(path.get(0)))
            return "Removal at '" + where + "' needs items/<index>. Copy the exact address from get."; //$NON-NLS-1$ //$NON-NLS-2$
        int selected = index(path.get(1), items.size(), where + "/items"); //$NON-NLS-1$
        if (parseScratch().indexError != null) return parseScratch().indexError;
        items.remove(selected);
        return null;
    }

    interface SettingsAccess
    {
        DataCompositionSelectedFields selection();
        void selection(DataCompositionSelectedFields value);
        DataCompositionFilter filter();
        void filter(DataCompositionFilter value);
        DataCompositionOrder order();
        void order(DataCompositionOrder value);
    }

    interface GroupingSettingsAccess extends SettingsAccess
    {
        DataCompositionGroupFields groupFields();
        void groupFields(DataCompositionGroupFields value);
    }

    static final class RootSettingsAccess implements SettingsAccess
    {
        private final DataCompositionSettings settings;
        RootSettingsAccess(DataCompositionSettings settings) { this.settings = settings; }
        @Override public DataCompositionSelectedFields selection() { return settings.getSelection(); }
        @Override public void selection(DataCompositionSelectedFields value) { settings.setSelection(value); }
        @Override public DataCompositionFilter filter() { return settings.getFilter(); }
        @Override public void filter(DataCompositionFilter value) { settings.setFilter(value); }
        @Override public DataCompositionOrder order() { return settings.getOrder(); }
        @Override public void order(DataCompositionOrder value) { settings.setOrder(value); }
    }
}
