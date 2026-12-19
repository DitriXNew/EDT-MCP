/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.DcsAxisWriter.AxisItemKind;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Creates, appends or replaces a grouping, table or chart in its owning collection. */
final class DcsStructureItems
{
    private DcsStructureItems() {}

    static String applyStructureCollection(List<StructureItem> items, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        // The address ends AT this collection, so an authoritative replace replaces the
        // collection - it does not append to it. Missing this made replace with type='grouping'
        // at a bare root add a second copy of every grouping instead of swapping them.
        if (ACTION_REPLACE.equals(action))
        {
            items.clear();
        }
        if (body.has(KEY_ITEMS))
        {
            String members = JsonUtils.unknownMemberError(body, where, KEY_ITEMS);
            if (members != null)
            {
                return members;
            }
            JsonArray array = array(body, KEY_ITEMS, where);
            return array == null ? parseScratch().arrayError
                : DcsStructureWriter.appendGroupings(items, array, action, languages, version, where);
        }
        return appendGrouping(items, body, action, languages, version, where);
    }

    static String replaceStructureItem(List<StructureItem> items, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where, String selector,
        int index, StructureItem selected, AxisItemKind selectedAxisKind)
    {
        if (!(selected instanceof DataCompositionGroup) && selectedAxisKind == null)
        {
            return "Structure item '" + selector + "' is " + selected.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ", not a supported grouping, table, or chart. Replace a grouping, table, or " //$NON-NLS-1$
                + "chart address returned by get."; //$NON-NLS-1$
        }
        String kind = optionalString(body, KEY_KIND, where + "/" + selector); //$NON-NLS-1$
        if (parseScratch().stringError != null)
        {
            return parseScratch().stringError;
        }
        if (kind == null)
        {
            kind = selectedAxisKind != null ? selectedAxisKind.token : DcsSettingsWriter.TYPE_GROUPING;
        }
        AxisItemKind axisKind = AxisItemKind.ofToken(kind);
        if (axisKind != null)
        {
            StructureItem item = axisKind.create();
            items.set(index, item);
            return DcsAxisWriter.applyAxisItem(axisKind, item, body, new DcsAuthoring(action, languages, version),
                where + "/" + selector, items); //$NON-NLS-1$
        }
        if (DcsSettingsWriter.TYPE_GROUPING.equalsIgnoreCase(kind))
        {
            DataCompositionGroup group = DcsFactory.eINSTANCE.createDataCompositionGroup();
            items.set(index, group);
            return DcsGroupingWriter.applyGrouping(group, body, action, languages, version,
                where + "/" + selector, items); //$NON-NLS-1$
        }
        return "Structure item kind '" + kind + "' at '" + where + "/" + selector //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' is invalid. Use kind='grouping', kind='table', or kind='chart'."; //$NON-NLS-1$
    }

    static String appendGrouping(List<StructureItem> items, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact structure-item index at '" + where //$NON-NLS-1$
                + "'. Copy the grouping address from get; use upsert to append a new grouping."; //$NON-NLS-1$
        }
        String kind = optionalString(body, KEY_KIND, where);
        if (parseScratch().stringError != null)
        {
            return parseScratch().stringError;
        }
        AxisItemKind axisKind = AxisItemKind.ofToken(kind);
        if (axisKind != null)
        {
            StructureItem item = axisKind.create();
            items.add(item);
            return DcsAxisWriter.applyAxisItem(axisKind, item, body, new DcsAuthoring(action, languages, version),
                where, items);
        }
        String kindError = groupingKindError(kind, body, where);
        if (kindError != null) return kindError;
        DataCompositionGroup group = DcsFactory.eINSTANCE.createDataCompositionGroup();
        items.add(group);
        return DcsGroupingWriter.applyGrouping(group, body, action, languages, version, where, items);
    }

    private static String groupingKindError(String kind, JsonObject body, String where)
    {
        if (kind != null && !DcsSettingsWriter.TYPE_GROUPING.equalsIgnoreCase(kind))
        {
            return "Structure item kind '" + kind + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                + "' is invalid. Use kind='grouping', kind='table', or kind='chart'."; //$NON-NLS-1$
        }
        for (AxisItemKind candidate : AxisItemKind.values())
        {
            if (kind == null && (body.has(candidate.firstAxis) || body.has(candidate.secondAxis)))
            {
                return "Structure item at '" + where + "' has " + candidate.token //$NON-NLS-1$ //$NON-NLS-2$
                    + " axes but no kind, and an item appended without kind is a grouping. Add kind='" //$NON-NLS-1$
                    + candidate.token + "'."; //$NON-NLS-1$
            }
        }
        return null;
    }
}
