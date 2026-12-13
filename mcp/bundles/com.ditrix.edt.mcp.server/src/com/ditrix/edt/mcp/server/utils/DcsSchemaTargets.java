/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.KEY_DATA_PATH;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.KEY_FIELDS;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.KEY_NAME;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Resolves schema paths through data sets, union items and field folders. */
final class DcsSchemaTargets
{
    private DcsSchemaTargets() {}

    static FieldTarget resolveFieldTarget(DataCompositionSchema schema, List<String> path)
    {
        boolean exact = DcsSchemaPaths.isFieldPath(path, true);
        int fieldsIndex = path.indexOf(KEY_FIELDS);
        DataSetTarget target = resolveDataSetTarget(schema, path.subList(0, fieldsIndex), false);
        if (target.error != null) return FieldTarget.failure(target.error);
        DataCompositionSchemaDataSetFieldFolder parent = null;
        int end = path.size() - (exact ? 1 : 0);
        for (int selectorIndex = fieldsIndex + 1; selectorIndex < end; selectorIndex += 2)
        {
            String selector = path.get(selectorIndex);
            List<DataSetField> siblings = DcsFieldFolders.children(target.dataSet, parent);
            NodeSelector selected = resolveSelector(siblings, selector, KEY_DATA_PATH);
            if (selected.ambiguous())
            {
                return FieldTarget.failure("Field-folder selector '" + selector //$NON-NLS-1$
                    + "' identifies " + selected.count + " existing nodes at one address level. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "The address is ambiguous; disambiguate the duplicate dataPath values in " //$NON-NLS-1$
                    + "the DCS designer, re-run get, and retry."); //$NON-NLS-1$
            }
            if (selected.target == null)
            {
                return FieldTarget.failure("Field folder '" + selector //$NON-NLS-1$
                    + "' was not found while resolving the address. Existing keys at that level: " //$NON-NLS-1$
                    + DcsSchemaLookup.display(DcsSchemaFields.fieldKeys(siblings)) + ". Re-run get and copy the current address."); //$NON-NLS-1$
            }
            if (!(selected.target instanceof DataCompositionSchemaDataSetFieldFolder))
            {
                String deliberate = DcsUnsupportedAuthoring.refusal(selected.target,
                    requestAddress(path, selectorIndex));
                if (deliberate != null) return FieldTarget.failure(deliberate);
                return FieldTarget.failure("Field path segment '" + selector //$NON-NLS-1$
                    + "' is not a field folder. Re-run get and copy a folder's /fields address."); //$NON-NLS-1$
            }
            parent = (DataCompositionSchemaDataSetFieldFolder)selected.target;
        }
        return FieldTarget.success(target.dataSets, parent, exact);
    }

    private static String requestAddress(List<String> path, int through)
    {
        return String.join("/", path.subList(0, through + 1)); //$NON-NLS-1$
    }

    static DataSetTarget resolveDataSetTarget(DataCompositionSchema schema,
        List<String> path, boolean allowMissingLeaf)
    {
        List<DataSet> level = schema.getDataSets();
        List<DataSet> resolved = new ArrayList<>();
        for (int selectorIndex = 1; selectorIndex < path.size(); selectorIndex += 2)
        {
            String selector = path.get(selectorIndex);
            NodeSelector selected = resolveSelector(level, selector, KEY_NAME);
            if (selected.ambiguous())
            {
                return DataSetTarget.failure("Data set selector '" + selector //$NON-NLS-1$
                    + "' identifies " + selected.count + " existing nodes at one address level. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "The address is ambiguous; disambiguate the conflicting natural key and " //$NON-NLS-1$
                    + "index fallback in the DCS designer first, re-run get, and retry."); //$NON-NLS-1$
            }
            DataSet dataSet = (DataSet)selected.target;
            if (dataSet == null)
            {
                if (allowMissingLeaf && selectorIndex == path.size() - 1)
                {
                    return DataSetTarget.success(resolved, level, null);
                }
                return DataSetTarget.failure("Data set selector '" + selector //$NON-NLS-1$
                    + "' was not found while resolving the address. Existing data sets at that " //$NON-NLS-1$
                    + "level: " + DcsSchemaLookup.display(DcsSchemaLookup.dataSetKeys(level)) //$NON-NLS-1$
                    + ". Re-run dcs action='get' and copy the current data-set address."); //$NON-NLS-1$
            }
            resolved.add(dataSet);
            if (selectorIndex + 2 >= path.size()) continue;
            if (!(dataSet instanceof DataCompositionSchemaDataSetUnion union))
            {
                return DataSetTarget.failure("Data set '" + dataSet.getName() + "' in the address " //$NON-NLS-1$ //$NON-NLS-2$
                    + "is kind '" + DcsSchemaLookup.dataSetKind(dataSet) + "', not union. Only union data sets " //$NON-NLS-1$ //$NON-NLS-2$
                    + "have nested 'items'. Re-run dcs action='get' and copy the current address."); //$NON-NLS-1$
            }
            level = union.getItems();
        }
        return DataSetTarget.success(resolved, level,
            resolved.isEmpty() ? null : resolved.get(resolved.size() - 1));
    }

    static NodeSelector resolveSelector(List<? extends EObject> items, String selector,
        String featureName)
    {
        List<EObject> named = new ArrayList<>();
        for (EObject item : items)
        {
            org.eclipse.emf.ecore.EStructuralFeature feature = item.eClass()
                .getEStructuralFeature(featureName);
            Object value = feature == null ? null : item.eGet(feature);
            if (selector.equals(value)) named.add(item);
        }
        EObject indexed = null;
        if (DcsAddress.isZeroBasedIndex(selector))
        {
            int index = Integer.parseInt(selector);
            if (index < items.size()) indexed = items.get(index);
        }
        Set<EObject> candidates = new LinkedHashSet<>(named);
        if (indexed != null) candidates.add(indexed);
        if (candidates.size() > 1)
            return NodeSelector.ambiguous(candidates.size(), named.size());
        if (!named.isEmpty()) return NodeSelector.success(named.get(0), named.size());
        return NodeSelector.success(indexed, 0);
    }

    static final class NodeSelector
    {
        final EObject target;
        final int count;
        final int naturalCount;

        private NodeSelector(EObject target, int count, int naturalCount)
        {
            this.target = target;
            this.count = count;
            this.naturalCount = naturalCount;
        }

        static NodeSelector success(EObject target, int naturalCount)
        {
            return new NodeSelector(target, target == null ? 0 : 1, naturalCount);
        }

        static NodeSelector ambiguous(int count, int naturalCount)
        {
            return new NodeSelector(null, count, naturalCount);
        }

        boolean ambiguous()
        {
            return count > 1;
        }
    }

    static final class FieldTarget
    {
        final List<DataSet> dataSets;
        final DataSet dataSet;
        final DataCompositionSchemaDataSetFieldFolder parent;
        final boolean exact;
        final String error;

        private FieldTarget(List<DataSet> dataSets,
            DataCompositionSchemaDataSetFieldFolder parent, boolean exact, String error)
        {
            this.dataSets = dataSets;
            this.dataSet = dataSets.isEmpty() ? null : dataSets.get(dataSets.size() - 1);
            this.parent = parent;
            this.exact = exact;
            this.error = error;
        }

        static FieldTarget success(List<DataSet> dataSets,
            DataCompositionSchemaDataSetFieldFolder parent, boolean exact)
        {
            return new FieldTarget(dataSets, parent, exact, null);
        }

        static FieldTarget failure(String error)
        {
            return new FieldTarget(Collections.<DataSet> emptyList(), null, false, error);
        }

        List<DataSetField> fields()
        {
            return DcsFieldFolders.children(dataSet, parent);
        }

        List<DataSetField> descendants()
        {
            return parent == null ? new ArrayList<>(dataSet.getFields())
                : DcsFieldFolders.descendants(dataSet, parent);
        }
    }

    static final class DataSetTarget
    {
        final List<DataSet> dataSets;
        final List<DataSet> owner;
        final DataSet dataSet;
        final String error;

        private DataSetTarget(List<DataSet> dataSets, List<DataSet> owner, DataSet dataSet,
            String error)
        {
            this.dataSets = dataSets;
            this.owner = owner;
            this.dataSet = dataSet;
            this.error = error;
        }

        static DataSetTarget success(List<DataSet> dataSets, List<DataSet> owner, DataSet dataSet)
        {
            return new DataSetTarget(dataSets, owner, dataSet, null);
        }

        static DataSetTarget failure(String error)
        {
            return new DataSetTarget(Collections.<DataSet> emptyList(),
                Collections.<DataSet> emptyList(), null, error);
        }
    }
}
