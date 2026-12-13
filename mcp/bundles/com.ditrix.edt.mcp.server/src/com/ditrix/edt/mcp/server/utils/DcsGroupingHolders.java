/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.GroupingSettingsAccess;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.removeIndexed;

import java.util.List;

import com.google.gson.JsonObject;

/** Routes child settings shared by groupings and axis groups. */
final class DcsGroupingHolders
{
    private DcsGroupingHolders() {}

    static String applyGroupingHolderPath(GroupingSettingsAccess owner, String member,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String where)
    {
        switch (member)
        {
            case "selection": //$NON-NLS-1$
                return DcsSelectionWriter.applySelectionPath(owner, path, body, action, languages);
            case "filter": //$NON-NLS-1$
                return DcsFilterWriter.applyFilterPath(owner, path, body, action, languages);
            case "order": //$NON-NLS-1$
                return DcsOrderWriter.applyOrderPath(owner, path, body, action, languages);
            case "groupFields": //$NON-NLS-1$
                return DcsGroupFieldWriter.applyGroupFieldsPath(owner, path, body, action, where);
            default:
                return "Grouping path segment '" + member + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is not authorable. Use groupFields, selection, filter, or order."; //$NON-NLS-1$
        }
    }

    static boolean isGroupingHolder(String member)
    {
        return "groupFields".equals(member) || "selection".equals(member) //$NON-NLS-1$ //$NON-NLS-2$
            || "filter".equals(member) || "order".equals(member); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String removeGroupingHolder(GroupingSettingsAccess owner, List<String> path,
        String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (tail.isEmpty() && clearHolder(owner, head)) return null;
        if ("groupFields".equals(head)) //$NON-NLS-1$
            return removeIndexed(owner.groupFields() == null ? null : owner.groupFields().getItems(),
                tail, where + "/groupFields"); //$NON-NLS-1$
        if ("selection".equals(head)) //$NON-NLS-1$
            return DcsSelectionWriter.removeSelectionPath(owner.selection(), tail, where + "/selection"); //$NON-NLS-1$
        if ("filter".equals(head)) //$NON-NLS-1$
            return DcsFilterWriter.removeFilterPath(owner.filter(), tail, where + "/filter"); //$NON-NLS-1$
        if ("order".equals(head)) //$NON-NLS-1$
            return removeIndexed(owner.order() == null ? null : owner.order().getItems(),
                tail, where + "/order"); //$NON-NLS-1$
        return "Grouping child address '" + where + "/" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' does not select exactly one authorable node."; //$NON-NLS-1$
    }

    private static boolean clearHolder(GroupingSettingsAccess owner, String head)
    {
        switch (head)
        {
            case "groupFields": owner.groupFields(null); return true; //$NON-NLS-1$
            case "selection": owner.selection(null); return true; //$NON-NLS-1$
            case "filter": owner.filter(null); return true; //$NON-NLS-1$
            case "order": owner.order(null); return true; //$NON-NLS-1$
            default: return false;
        }
    }
}
