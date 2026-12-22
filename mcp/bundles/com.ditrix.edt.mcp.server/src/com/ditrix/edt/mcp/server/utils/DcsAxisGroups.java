/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.GroupingSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilter;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOrder;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.DcsAxisWriter.AxisItemKind;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Writes the ordered tree of axis groups for a table or chart. */
final class DcsAxisGroups
{
    private DcsAxisGroups() {}

    static String applyAxisGroupsMember(AxisItemKind kind, List<EObject> groups,
        JsonObject body, String member, DcsAuthoring authoring, String path)
    {
        String action = authoring.action();
        if (!body.has(member))
        {
            return null;
        }
        JsonArray array = array(body, member, path);
        if (array == null)
        {
            return parseScratch().arrayError;
        }
        if (ACTION_REPLACE.equals(action))
        {
            groups.clear();
        }
        return appendAxisGroups(kind, groups, array, action, authoring.languages(), authoring.version(),
            path + "." + member); //$NON-NLS-1$
    }

    static String applyAxisGroupsPath(AxisItemKind kind, List<EObject> groups,
        List<String> path, JsonObject body, DcsAuthoring authoring, String where)
    {
        String action = authoring.action();
        DcsPresentationParser.LanguageContext languages = authoring.languages();
        Version version = authoring.version();
        if (path.isEmpty())
        {
            return applyAxisCollection(kind, groups, body, action, languages, version, where);
        }
        int selected = index(path.get(0), groups.size(), where);
        if (parseScratch().indexError != null) return parseScratch().indexError;
        EObject group = groups.get(selected);
        String at = where + "/" + path.get(0); //$NON-NLS-1$
        if (path.size() == 1)
        {
            if (ACTION_REPLACE.equals(action))
            {
                group = kind.createGroup();
                groups.set(selected, group);
            }
            return DcsAxisGroupWriter.applyAxisGroup(kind, group, body, action, languages, version, at);
        }
        String member = path.get(1);
        List<String> tail = path.subList(2, path.size());
        if (DcsGroupingHolders.isGroupingHolder(member))
        {
            return DcsGroupingHolders.applyGroupingHolderPath(new AxisGroupSettingsAccess(group), member, tail, body,
                action, languages, at);
        }
        if (DcsAxisHolders.isAxisHolder(member))
        {
            return DcsAxisHolders.applyAxisHolderPath(group, member, tail, body, authoring, at,
                kind.groupCatalogue);
        }
        if (!KEY_ITEMS.equals(member))
        {
            return kind.label + "-axis path '" + where + "/" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "' is invalid. Use items, groupFields, selection, filter, order, " //$NON-NLS-1$
                + "conditionalAppearance, or outputParameters."; //$NON-NLS-1$
        }
        return applyAxisGroupsPath(kind, DcsStructureWriter.axisGroups(group, KEY_ITEMS), tail, body, authoring,
            at + "/items"); //$NON-NLS-1$
    }

    private static String applyAxisCollection(AxisItemKind kind, List<EObject> groups, JsonObject body,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        String members = JsonUtils.unknownMemberError(body, where, KEY_ITEMS);
        if (members != null) return members;
        JsonArray array = array(body, KEY_ITEMS, where);
        if (array == null) return parseScratch().arrayError;
        if (ACTION_REPLACE.equals(action)) groups.clear();
        return appendAxisGroups(kind, groups, array, action, languages, version, where);
    }

    static String appendAxisGroups(AxisItemKind kind, List<EObject> groups, JsonArray array,
        String action, DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        if (ACTION_UPDATE.equals(action))
        {
            return "action='update' needs an exact " + kind.token + "-axis group index at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use upsert to append a group."; //$NON-NLS-1$
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonObject item = arrayObject(array, i, where);
            if (item == null) return parseScratch().arrayObjectError;
            EObject group = kind.createGroup();
            String error = DcsAxisGroupWriter.applyAxisGroup(kind, group, item, action, languages, version,
                where + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null) return error;
            groups.add(group);
        }
        return null;
    }

    static String removeAxisGroupPath(AxisItemKind kind, List<EObject> groups,
        List<String> path, String where)
    {
        if (path.isEmpty()) return "action='remove' needs one " + kind.token //$NON-NLS-1$
            + "-axis group index after '" + where + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        int selected = index(path.get(0), groups.size(), where);
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 1)
        {
            groups.remove(selected);
            return null;
        }
        EObject group = groups.get(selected);
        List<String> tail = path.subList(1, path.size());
        String at = where + "/" + path.get(0); //$NON-NLS-1$
        if (KEY_ITEMS.equals(tail.get(0)))
            return removeAxisGroupPath(kind, DcsStructureWriter.axisGroups(group, KEY_ITEMS), tail.subList(1, tail.size()),
                at + "/items"); //$NON-NLS-1$
        if (DcsGroupingHolders.isGroupingHolder(tail.get(0)))
            return DcsGroupingHolders.removeGroupingHolder(new AxisGroupSettingsAccess(group), tail, at);
        if (DcsAxisHolders.isAxisHolder(tail.get(0)))
            return DcsAxisHolders.removeAxisHolder(group, tail.get(0), tail.subList(1, tail.size()), at);
        return kind.label + "-axis child removal at '" + where //$NON-NLS-1$
            + "' currently supports items, groupFields, selection, filter, order, " //$NON-NLS-1$
            + "conditionalAppearance, or outputParameters. Remove the group or update its body."; //$NON-NLS-1$
    }

    /** Grouping holders of a table or chart axis group, reached through their shared feature names. */
    private static final class AxisGroupSettingsAccess implements GroupingSettingsAccess
    {
        private final EObject group;
        AxisGroupSettingsAccess(EObject group) { this.group = group; }
        @Override public DataCompositionSelectedFields selection()
        { return (DataCompositionSelectedFields)DcsStructureWriter.feature(group, "selection"); } //$NON-NLS-1$
        @Override public void selection(DataCompositionSelectedFields value)
        { DcsStructureWriter.setFeature(group, "selection", value); } //$NON-NLS-1$
        @Override public DataCompositionFilter filter()
        { return (DataCompositionFilter)DcsStructureWriter.feature(group, "filter"); } //$NON-NLS-1$
        @Override public void filter(DataCompositionFilter value)
        { DcsStructureWriter.setFeature(group, "filter", value); } //$NON-NLS-1$
        @Override public DataCompositionOrder order()
        { return (DataCompositionOrder)DcsStructureWriter.feature(group, "order"); } //$NON-NLS-1$
        @Override public void order(DataCompositionOrder value)
        { DcsStructureWriter.setFeature(group, "order", value); } //$NON-NLS-1$
        @Override public DataCompositionGroupFields groupFields()
        { return (DataCompositionGroupFields)DcsStructureWriter.feature(group, "groupFields"); } //$NON-NLS-1$
        @Override public void groupFields(DataCompositionGroupFields value)
        { DcsStructureWriter.setFeature(group, "groupFields", value); } //$NON-NLS-1$
    }
}
