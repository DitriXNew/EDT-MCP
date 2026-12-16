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
    private static final String SELECTION = "selection"; //$NON-NLS-1$
    private static final String FILTER = "filter"; //$NON-NLS-1$
    private static final String DATA_PARAMETERS = "dataParameters"; //$NON-NLS-1$
    private static final String ORDER = "order"; //$NON-NLS-1$
    private static final String CONDITIONAL_APPEARANCE = "conditionalAppearance"; //$NON-NLS-1$
    private static final String OUTPUT_PARAMETERS = "outputParameters"; //$NON-NLS-1$
    private static final String USER_FIELDS = "userFields"; //$NON-NLS-1$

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
            case SELECTION: settings.setSelection(null); return true;
            case FILTER: settings.setFilter(null); return true;
            case DATA_PARAMETERS: settings.setDataParameters(null); return true;
            case ORDER: settings.setOrder(null); return true;
            case CONDITIONAL_APPEARANCE: settings.setConditionalAppearance(null); return true;
            case OUTPUT_PARAMETERS: settings.setOutputParameters(null); return true;
            case USER_FIELDS: settings.setUserFields(null); return true;
            case KEY_ADDITIONAL_PROPERTIES: settings.setAdditionalProperties(null); return true;
            default: return false;
        }
    }

    private static String removeParameterOrField(DataCompositionSettings settings, List<String> path,
        String type, String head, List<String> tail)
    {
        if (DATA_PARAMETERS.equals(head))
        {
            return removeIndexed(settings.getDataParameters() == null ? null
                : settings.getDataParameters().getItems(), tail, DATA_PARAMETERS);
        }
        if (OUTPUT_PARAMETERS.equals(head))
        {
            return removeIndexed(settings.getOutputParameters() == null ? null
                : settings.getOutputParameters().getItems(), tail, OUTPUT_PARAMETERS);
        }
        if (USER_FIELDS.equals(head))
        {
            return DcsUserFieldWriter.removeUserFieldsPath(settings.getUserFields(), tail, USER_FIELDS);
        }
        if (FILTER.equals(head))
        {
            return DcsFilterWriter.removeFilterPath(settings.getFilter(), tail, FILTER);
        }
        return "action='remove' cannot address settings path '" + String.join("/", path) //$NON-NLS-1$ //$NON-NLS-2$
            + "' for type='" + type + "'. Copy an exact node address from dcs action='get'."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String removeSettingsChild(DataCompositionSettings settings, List<String> path,
        String type, String head, List<String> tail)
    {
        if (SELECTION.equals(head))
        {
            return DcsSelectionWriter.removeSelectionPath(settings.getSelection(), tail, SELECTION);
        }
        if (ORDER.equals(head))
        {
            return removeIndexed(settings.getOrder() == null ? null : settings.getOrder().getItems(),
                tail, ORDER);
        }
        if (CONDITIONAL_APPEARANCE.equals(head))
        {
            return DcsConditionalAppearanceWriter.removeConditionalAppearancePath(settings.getConditionalAppearance(), tail,
                CONDITIONAL_APPEARANCE);
        }
        return removeParameterOrField(settings, path, type, head, tail);
    }
}
