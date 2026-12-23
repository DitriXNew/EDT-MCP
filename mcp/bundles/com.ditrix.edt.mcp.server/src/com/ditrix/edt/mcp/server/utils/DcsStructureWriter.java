/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.index;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.StructureItem;
import com._1c.g5.v8.dt.mcore.NullValue;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.DcsAxisWriter.AxisItemKind;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Routes structure mutations to grouping, table and chart writers. */
final class DcsStructureWriter
{
    private DcsStructureWriter() {}

    static String applyStructurePath(List<StructureItem> items, List<String> path,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version,
        String where)
    {
        if (path.isEmpty())
        {
            return DcsStructureItems.applyStructureCollection(items, body, action, languages, version, where);
        }
        String selector = path.get(0);
        if (!DcsAddress.isZeroBasedIndex(selector))
        {
            return "Structure item selector '" + selector + "' at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                + "' must be a zero-based index. Re-run dcs action='get', copy the indexed " //$NON-NLS-1$
                + "address, and pass its hash as expectedHash."; //$NON-NLS-1$
        }
        int index = findStructure(items, selector);
        if (index < 0)
        {
            return "Structure item index '" + selector + "' was not found at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Existing indices: " + structureSelectors(items) //$NON-NLS-1$
                + ". Re-run dcs action='get' and copy the new address."; //$NON-NLS-1$
        }
        StructureItem selected = items.get(index);
        AxisItemKind selectedAxisKind = AxisItemKind.of(selected);
        if (ACTION_REPLACE.equals(action) && path.size() == 1)
        {
            return DcsStructureItems.replaceStructureItem(items, body, new DcsAuthoring(action, languages, version),
                where, selector, index);
        }
        if (selectedAxisKind != null)
        {
            return DcsAxisWriter.applyAxisPath(selectedAxisKind, selected, path.subList(1, path.size()), body,
                new DcsAuthoring(action, languages, version), where + "/" + selector, items); //$NON-NLS-1$
        }
        if (!(selected instanceof DataCompositionGroup))
        {
            return "Structure item '" + selector + "' is " + selected.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ", not a grouping, table, or chart. Nested-object settings are not authorable; " //$NON-NLS-1$
                + "address a structure item returned by get."; //$NON-NLS-1$
        }
        DataCompositionGroup group = (DataCompositionGroup)selected;
        if (path.size() == 1)
        {
            return DcsGroupingWriter.applyGrouping(group, body, action, languages, version, where + "/" + selector, items); //$NON-NLS-1$
        }
        return DcsGroupingPath.applyGroupChildPath(group, path.subList(1, path.size()), body, action, languages, version,
            where + "/" + selector); //$NON-NLS-1$
    }

    static String appendGroupings(List<StructureItem> items, JsonArray array, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String where)
    {
        for (int i = 0; i < array.size(); i++)
        {
            JsonObject body = arrayObject(array, i, where);
            if (body == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = DcsStructureItems.appendGrouping(items, body, action, languages, version,
                where + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    static Object feature(EObject owner, String name)
    {
        return owner.eGet(owner.eClass().getEStructuralFeature(name));
    }

    static void setFeature(EObject owner, String name, Object value)
    {
        owner.eSet(owner.eClass().getEStructuralFeature(name), value);
    }

    @SuppressWarnings("unchecked")
    static EList<EObject> axisGroups(EObject owner, String name)
    {
        return (EList<EObject>)feature(owner, name);
    }

    /** Shared by the period-bound assignment and its replace dry run, including the clear form. */
    static ValueResult periodBoundValue(JsonElement raw, String path)
    {
        if (raw.isJsonNull()) return ValueResult.success(null);
        ValueResult built = DcsSettingsValueWriter.value(raw, path);
        return built.error == null && built.value instanceof NullValue ? ValueResult.success(null) : built;
    }

    static String removeStructurePath(List<StructureItem> items, List<String> path, String where)
    {
        if (path.isEmpty())
        {
            return "action='remove' needs one structure-item index after '" + where //$NON-NLS-1$
                + "'. Copy the exact node address from get."; //$NON-NLS-1$
        }
        int selected = index(path.get(0), items.size(), where);
        if (parseScratch().indexError != null) return parseScratch().indexError;
        if (path.size() == 1)
        {
            items.remove(selected);
            return null;
        }
        StructureItem item = items.get(selected);
        List<String> tail = path.subList(1, path.size());
        if (item instanceof DataCompositionGroup)
        {
            DataCompositionGroup group = (DataCompositionGroup)item;
            if (KEY_ITEMS.equals(tail.get(0)))
                return removeStructurePath(group.getItems(), tail.subList(1, tail.size()),
                    where + "/" + path.get(0) + "/items"); //$NON-NLS-1$ //$NON-NLS-2$
            return DcsGroupingPath.removeGroupChild(group, tail, where + "/" + path.get(0)); //$NON-NLS-1$
        }
        AxisItemKind kind = AxisItemKind.of(item);
        if (kind != null)
        {
            return DcsAxisWriter.removeAxisItemChild(kind, item, tail, where + "/" + path.get(0)); //$NON-NLS-1$
        }
        return "Structure subtype '" + item.eClass().getName() + "' at '" + where + "/" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + path.get(0) + "' has no authorable child at the requested address."; //$NON-NLS-1$
    }

    private static int findStructure(List<StructureItem> items, String selector)
    {
        if (DcsAddress.isZeroBasedIndex(selector))
        {
            int index = Integer.parseInt(selector);
            return index < items.size() ? index : -1;
        }
        return -1;
    }

    private static String structureSelectors(List<StructureItem> items)
    {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < items.size(); i++)
        {
            result.add(Integer.toString(i));
        }
        return result.isEmpty() ? "(none)" : String.join(", ", result); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
