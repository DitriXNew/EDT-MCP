/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com.google.gson.JsonObject;

/** Validates addresses and resolved node types before a mutation. */
public final class DcsSettingsPath
{
    private DcsSettingsPath() {}

    static String validateCommon(String action, String type, DcsAddress address, JsonObject body,
        DcsPresentationParser.LanguageContext languages)
    {
        if (!isWriteAction(action))
        {
            return "Settings authoring does not support action='" + action //$NON-NLS-1$
                + "'. Use upsert, update, replace, or remove."; //$NON-NLS-1$
        }
        if (address == null || body == null && !ACTION_REMOVE.equals(action))
        {
            return "A parsed DCS address and one body object are required for settings authoring."; //$NON-NLS-1$
        }
        if (!TYPE_SCHEMA.equals(type) && !TYPE_DYNAMIC_LIST.equals(type) && !DcsSettingsInput.supports(type))
        {
            return "Type '" + type + "' is not a settings type. Use variant, grouping, table, chart, " //$NON-NLS-1$ //$NON-NLS-2$
                + "selection, filter, dataParameter, order, conditionalAppearance, userField, " //$NON-NLS-1$
                + "outputParameter, or userSettings."; //$NON-NLS-1$
        }
        return body == null ? null
            : DcsPresentationParser.validateRecursively(body, languages);
    }

    private static boolean isWriteAction(String action)
    {
        return ACTION_UPSERT.equals(action) || ACTION_UPDATE.equals(action)
            || ACTION_REPLACE.equals(action) || ACTION_REMOVE.equals(action);
    }

    /**
     * The settings segments a concrete type resolves to when the caller addressed a bare root, so
     * a caller-facing guard can scope itself to the node the planner will actually rewrite instead
     * of to the whole document. Empty for a type that addresses the settings root itself.
     *
     * @param type the settings type token
     * @return the default segments, possibly empty
     */
    public static List<String> defaultPath(String type)
    {
        if (isStructureType(type)) return Collections.singletonList(KEY_ITEMS);
        switch (type)
        {
            case TYPE_SELECTION:
                return Collections.singletonList("selection"); //$NON-NLS-1$
            case TYPE_FILTER:
                return Collections.singletonList("filter"); //$NON-NLS-1$
            case TYPE_DATA_PARAMETER:
                return Collections.singletonList("dataParameters"); //$NON-NLS-1$
            case TYPE_ORDER:
                return Collections.singletonList("order"); //$NON-NLS-1$
            case TYPE_CONDITIONAL_APPEARANCE:
                return Collections.singletonList("conditionalAppearance"); //$NON-NLS-1$
            case TYPE_USER_FIELD:
                return Collections.singletonList("userFields"); //$NON-NLS-1$
            case TYPE_OUTPUT_PARAMETER:
                return Collections.singletonList("outputParameters"); //$NON-NLS-1$
            default:
                return Collections.emptyList();
        }
    }

    static EObject resolveSettingsNode(EObject root, List<String> path)
    {
        EObject current = root;
        int next = 0;
        while (next < path.size())
        {
            EStructuralFeature feature = current.eClass().getEStructuralFeature(path.get(next++));
            if (feature == null)
            {
                return null;
            }
            Object value = current.eGet(feature);
            if (feature.isMany())
            {
                if (!(value instanceof List<?>) || next >= path.size()
                    || !DcsAddress.isZeroBasedIndex(path.get(next)))
                {
                    return null;
                }
                List<?> values = (List<?>)value;
                int selected = Integer.parseInt(path.get(next++));
                if (selected >= values.size())
                {
                    return null;
                }
                value = values.get(selected);
            }
            if (!(value instanceof EObject))
            {
                return null;
            }
            current = (EObject)value;
        }
        return current;
    }

    static String resolvedMutationTypeError(DataCompositionSettings settings,
        List<String> path, String action, String type, DcsAddress targetAddress)
    {
        if (settings == null) return null;
        if (!path.isEmpty() && KEY_ADDITIONAL_PROPERTIES.equals(path.get(0))
            && TYPE_USER_SETTINGS.equals(type))
        {
            return null;
        }
        EObject target = resolveSettingsNode(settings, path);
        if (target == null)
        {
            // An upsert may be addressing a node that does not exist yet. Leave unresolved paths
            // to the action-specific dispatch, which creates for upsert and refuses for update.
            return null;
        }
        return resolvedSettingsTypeError(target, path, action, type,
            targetAddress == null ? null : targetAddress.toString());
    }

    static String resolvedSettingsTypeError(EObject target, List<String> path,
        String action, String type)
    {
        return resolvedSettingsTypeError(target, path, action, type, null);
    }

    static String resolvedSettingsTypeError(EObject target, List<String> path,
        String action, String type, String targetAddress) // NOSONAR DCS callers thread the address through; dropping it cascades
    {
        String renderedPath = path.isEmpty() ? "settings root" : String.join("/", path); //$NON-NLS-1$ //$NON-NLS-2$
        String actualType = DcsReadProjection.typeOf(target, target.eContainer());
        if (actualType == null)
        {
            return "action='" + action + "' resolved target '" + renderedPath + "' as " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + target.eClass().getName() + ", which has no public DCS type. " //$NON-NLS-1$
                + (ACTION_REMOVE.equals(action) ? "Remove" : "Address") //$NON-NLS-1$ //$NON-NLS-2$
                + " a parent node " //$NON-NLS-1$
                + "rendered by dcs action='get' instead."; //$NON-NLS-1$
        }
        if (!type.equals(actualType))
        {
            // Structure slots are polymorphic, so exact replace may swap grouping, table and chart.
            if (isStructureReplacement(action, target, type, actualType))
            {
                return null;
            }
            return "action='" + action + "' declared type='" + type + "', but resolved target '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + renderedPath + "' has type='" + actualType + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                + (ACTION_REMOVE.equals(action) ? "Removing is not reversible, so pass" : "Pass") //$NON-NLS-1$ //$NON-NLS-2$
                + " type='" + actualType //$NON-NLS-1$
                + "' or copy another exact address from dcs action='get'."; //$NON-NLS-1$
        }
        return null;
    }

    private static boolean isStructureReplacement(String action, EObject target, String type,
        String actualType)
    {
        return ACTION_REPLACE.equals(action) && target instanceof StructureItem
            && isStructureType(type) && isStructureType(actualType);
    }

    private static boolean isStructureType(String type)
    {
        return TYPE_GROUPING.equals(type) || TYPE_TABLE.equals(type) || TYPE_CHART.equals(type);
    }
}
