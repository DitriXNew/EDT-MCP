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
    private static final String SELECTION = "selection"; //$NON-NLS-1$
    private static final String FILTER = "filter"; //$NON-NLS-1$
    private static final String ORDER = "order"; //$NON-NLS-1$
    private static final String GROUP_FIELDS = "groupFields"; //$NON-NLS-1$

    private DcsGroupingHolders() {}

    static String applyGroupingHolderPath(GroupingSettingsAccess owner, String member,
        List<String> path, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String where)
    {
        switch (member)
        {
            case SELECTION:
                return DcsSelectionWriter.applySelectionPath(owner, path, body, action, languages);
            case FILTER:
                return DcsFilterWriter.applyFilterPath(owner, path, body, action, languages);
            case ORDER:
                return DcsOrderWriter.applyOrderPath(owner, path, body, action, languages);
            case GROUP_FIELDS:
                return DcsGroupFieldWriter.applyGroupFieldsPath(owner, path, body, action, where);
            default:
                return "Grouping path segment '" + member + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is not authorable. Use groupFields, selection, filter, or order."; //$NON-NLS-1$
        }
    }

    static boolean isGroupingHolder(String member)
    {
        return GROUP_FIELDS.equals(member) || SELECTION.equals(member)
            || FILTER.equals(member) || ORDER.equals(member);
    }

    static String removeGroupingHolder(GroupingSettingsAccess owner, List<String> path,
        String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (tail.isEmpty() && clearHolder(owner, head)) return null;
        if (GROUP_FIELDS.equals(head))
            return removeIndexed(owner.groupFields() == null ? null : owner.groupFields().getItems(),
                tail, where + "/groupFields"); //$NON-NLS-1$
        if (SELECTION.equals(head))
            return DcsSelectionWriter.removeSelectionPath(owner.selection(), tail, where + "/selection"); //$NON-NLS-1$
        if (FILTER.equals(head))
            return DcsFilterWriter.removeFilterPath(owner.filter(), tail, where + "/filter"); //$NON-NLS-1$
        if (ORDER.equals(head))
            return removeIndexed(owner.order() == null ? null : owner.order().getItems(),
                tail, where + "/order"); //$NON-NLS-1$
        return "Grouping child address '" + where + "/" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' does not select exactly one authorable node."; //$NON-NLS-1$
    }

    private static boolean clearHolder(GroupingSettingsAccess owner, String head)
    {
        switch (head)
        {
            case GROUP_FIELDS: owner.groupFields(null); return true;
            case SELECTION: owner.selection(null); return true;
            case FILTER: owner.filter(null); return true;
            case ORDER: owner.order(null); return true;
            default: return false;
        }
    }
}
