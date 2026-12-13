/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.removeIndexed;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;

/** Removes addressed holders, fields or parameters from a detached settings tree. */
final class DcsSettingsRemoval
{
    private DcsSettingsRemoval() {}

    static String removeSettingsPath(DataCompositionSettings settings, List<String> path,
        String type)
    {
        EObject target = DcsSettingsPath.resolveSettingsNode(settings, path);
        if (target == null)
        {
            return "action='remove' could not resolve target '" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Re-run dcs action='get' and copy an existing node address."; //$NON-NLS-1$
        }
        boolean additionalProperties = !path.isEmpty()
            && KEY_ADDITIONAL_PROPERTIES.equals(path.get(0)) && TYPE_USER_SETTINGS.equals(type);
        String typeError = additionalProperties ? null
            : DcsSettingsPath.resolvedSettingsTypeError(target, path, ACTION_REMOVE, type);
        if (typeError != null) return typeError;
        String head = path.get(0);
        List<String> tail = path.subList(1, path.size());
        if (KEY_ITEMS.equals(head))
        {
            return DcsStructureWriter.removeStructurePath(settings.getItems(), tail, "settings/items"); //$NON-NLS-1$
        }
        if (tail.isEmpty() && clearSettingsCollection(settings, head)) return null;
        return removeSettingsChild(settings, path, type, head, tail);
    }

    private static boolean clearSettingsCollection(DataCompositionSettings settings, String head)
    {
        switch (head)
        {
            case "selection": settings.setSelection(null); return true; //$NON-NLS-1$
            case "filter": settings.setFilter(null); return true; //$NON-NLS-1$
            case "dataParameters": settings.setDataParameters(null); return true; //$NON-NLS-1$
            case "order": settings.setOrder(null); return true; //$NON-NLS-1$
            case "conditionalAppearance": settings.setConditionalAppearance(null); return true; //$NON-NLS-1$
            case "outputParameters": settings.setOutputParameters(null); return true; //$NON-NLS-1$
            case "userFields": settings.setUserFields(null); return true; //$NON-NLS-1$
            case KEY_ADDITIONAL_PROPERTIES: settings.setAdditionalProperties(null); return true;
            default: return false;
        }
    }

    private static String removeParameterOrField(DataCompositionSettings settings, List<String> path,
        String type, String head, List<String> tail)
    {
        if ("dataParameters".equals(head)) //$NON-NLS-1$
        {
            return removeIndexed(settings.getDataParameters() == null ? null
                : settings.getDataParameters().getItems(), tail, "dataParameters"); //$NON-NLS-1$
        }
        if ("outputParameters".equals(head)) //$NON-NLS-1$
        {
            return removeIndexed(settings.getOutputParameters() == null ? null
                : settings.getOutputParameters().getItems(), tail, "outputParameters"); //$NON-NLS-1$
        }
        if ("userFields".equals(head)) //$NON-NLS-1$
        {
            return DcsUserFieldWriter.removeUserFieldsPath(settings.getUserFields(), tail, "userFields"); //$NON-NLS-1$
        }
        if ("filter".equals(head)) //$NON-NLS-1$
        {
            return DcsFilterWriter.removeFilterPath(settings.getFilter(), tail, "filter"); //$NON-NLS-1$
        }
        return "action='remove' cannot address settings path '" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$
            + "' for type='" + type + "'. Copy an exact node address from dcs action='get'."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String removeSettingsChild(DataCompositionSettings settings, List<String> path,
        String type, String head, List<String> tail)
    {
        if ("selection".equals(head)) //$NON-NLS-1$
        {
            return DcsSelectionWriter.removeSelectionPath(settings.getSelection(), tail, "selection"); //$NON-NLS-1$
        }
        if ("order".equals(head)) //$NON-NLS-1$
        {
            return removeIndexed(settings.getOrder() == null ? null : settings.getOrder().getItems(),
                tail, "order"); //$NON-NLS-1$
        }
        if ("conditionalAppearance".equals(head)) //$NON-NLS-1$
        {
            return DcsConditionalAppearanceWriter.removeConditionalAppearancePath(settings.getConditionalAppearance(), tail,
                "conditionalAppearance"); //$NON-NLS-1$
        }
        return removeParameterOrField(settings, path, type, head, tail);
    }
}
