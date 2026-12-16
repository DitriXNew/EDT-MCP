/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.removeIndexed;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Resolves addressed mutations within a grouping. */
final class DcsGroupingPath
{
    private static final String CONDITIONAL_APPEARANCE = "conditionalAppearance"; //$NON-NLS-1$
    private static final String OUTPUT_PARAMETERS = "outputParameters"; //$NON-NLS-1$

    private DcsGroupingPath() {}

    static String applyGroupChildPath(DataCompositionGroup group, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        switch (head)
        {
            case KEY_ITEMS:
                return DcsStructureWriter.applyStructurePath(group.getItems(), tail, body, action, languages, version,
                    where + "/items"); //$NON-NLS-1$
            case "selection": //$NON-NLS-1$
            case "filter": //$NON-NLS-1$
            case "order": //$NON-NLS-1$
            case "groupFields": //$NON-NLS-1$
                return DcsGroupingHolders.applyGroupingHolderPath(new DcsGroupingWriter.GroupSettingsAccess(group), head, tail, body,
                    action, languages, where);
            case CONDITIONAL_APPEARANCE:
                return applyGroupAppearance(group, tail, body, action, languages, version, where);
            case OUTPUT_PARAMETERS:
                return "Group output-parameter node updates are not addressable separately. Update " //$NON-NLS-1$
                    + "the group body and pass outputParameters there."; //$NON-NLS-1$
            default:
                return "Grouping path segment '" + head + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is not authorable. Use items, groupFields, selection, filter, order, " //$NON-NLS-1$
                    + "conditionalAppearance, or outputParameters."; //$NON-NLS-1$
        }
    }

    private static String applyGroupAppearance(DataCompositionGroup group, List<String> tail,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String where)
    {
        DataCompositionConditionalAppearance existing = group.getConditionalAppearance();
        if (ACTION_UPDATE.equals(action) && existing == null)
        {
            return "action='update' cannot find conditionalAppearance at '" + where //$NON-NLS-1$
                + "/conditionalAppearance'. Use action='upsert' to create it."; //$NON-NLS-1$
        }
        DataCompositionConditionalAppearance holder = ACTION_REPLACE.equals(action)
            && tail.isEmpty() ? null : copy(existing);
        if (holder == null)
        {
            holder = DcsFactory.eINSTANCE.createDataCompositionConditionalAppearance();
        }
        String error = DcsConditionalAppearanceWriter.applyConditionalAppearancePath(holder, tail, body, action,
            languages, version, where + "/conditionalAppearance"); //$NON-NLS-1$
        if (error == null) group.setConditionalAppearance(holder);
        return error;
    }

    static String removeGroupChild(DataCompositionGroup group, List<String> path, String where)
    {
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (DcsGroupingHolders.isGroupingHolder(head))
        {
            return DcsGroupingHolders.removeGroupingHolder(new DcsGroupingWriter.GroupSettingsAccess(group), path, where);
        }
        if (tail.isEmpty())
        {
            switch (head)
            {
                case CONDITIONAL_APPEARANCE: group.setConditionalAppearance(null); return null;
                case OUTPUT_PARAMETERS: group.setOutputParameters(null); return null;
                default: break;
            }
        }
        if (CONDITIONAL_APPEARANCE.equals(head))
            return DcsConditionalAppearanceWriter.removeConditionalAppearancePath(group.getConditionalAppearance(), tail,
                where + "/conditionalAppearance"); //$NON-NLS-1$
        if (OUTPUT_PARAMETERS.equals(head))
            return removeIndexed(group.getOutputParameters() == null ? null
                : group.getOutputParameters().getItems(), tail, where + "/outputParameters"); //$NON-NLS-1$
        return "Grouping child address '" + where + "/" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' does not select exactly one authorable node."; //$NON-NLS-1$
    }
}
