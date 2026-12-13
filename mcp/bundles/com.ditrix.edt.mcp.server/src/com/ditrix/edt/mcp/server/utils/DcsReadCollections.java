/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.MODEL_FEATURE_VARIANTS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.featureValue;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadSelectors.selector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Enumerates root collections and field folders, including union descendants. */
final class DcsReadCollections
{
    private DcsReadCollections() {}

    static CollectionRef rootCollection(String rootFqn, TargetKind kind, EObject root,
        String type)
    {
        if (kind == TargetKind.FORM)
        {
            return DcsSettingsCollections.unsupportedCollection(rootFqn, type, kind);
        }
        return switch (type)
        {
            case "field" -> kind == TargetKind.DYNAMIC_LIST ? DcsSettingsCollections.directCollection(rootFqn, root, "fields") //$NON-NLS-1$ //$NON-NLS-2$
                : schemaFields(rootFqn, root);
            case "parameter" -> DcsSettingsCollections.directCollection(rootFqn, root, "parameters"); //$NON-NLS-1$ //$NON-NLS-2$
            case "calculatedField" -> DcsSettingsCollections.directCollection(rootFqn, root, "calculatedFields"); //$NON-NLS-1$ //$NON-NLS-2$
            default -> schemaOrSettingsCollection(rootFqn, kind, root, type);
        };
    }

    private static CollectionRef schemaOrSettingsCollection(String rootFqn, TargetKind kind, EObject root,
        String type)
    {
        if (!SCHEMA_ONLY_TYPES.contains(type)) return DcsSettingsCollections.settingsCollection(rootFqn, kind, root, type);
        if (kind == TargetKind.DYNAMIC_LIST) return DcsSettingsCollections.unsupportedCollection(rootFqn, type, kind);
        return switch (type)
        {
            case "fieldFolder" -> schemaFieldFolders(rootFqn, root); //$NON-NLS-1$
            case "variant" -> DcsSettingsCollections.directCollection(rootFqn, root, DataCompositionSchema.class, //$NON-NLS-1$
                MODEL_FEATURE_VARIANTS);
            default -> DcsSettingsCollections.directCollection(rootFqn, root, type + "s"); //$NON-NLS-1$
        };
    }

    private static final Set<String> SCHEMA_ONLY_TYPES = Set.of("fieldFolder", "variant", //$NON-NLS-1$ //$NON-NLS-2$
        "dataSource", "dataSet", "totalField"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static CollectionRef schemaFields(String rootFqn, EObject root)
    {
        return schemaFields(rootFqn, root, false);
    }

    private static CollectionRef schemaFieldFolders(String rootFqn, EObject root)
    {
        return schemaFields(rootFqn, root, true);
    }

    private static CollectionRef schemaFields(String rootFqn, EObject root, boolean foldersOnly)
    {
        List<NodeRef> result = new ArrayList<>();
        Object value = featureValue(root, "dataSets"); //$NON-NLS-1$
        if (value instanceof List<?>)
        {
            List<?> dataSets = (List<?>)value;
            for (int i = 0; i < dataSets.size(); i++)
            {
                Object dataSet = dataSets.get(i);
                if (!(dataSet instanceof EObject))
                {
                    continue;
                }
                String dataSetSelector = selector("dataSets", null, (EObject)dataSet, i); //$NON-NLS-1$
                String dataSetAddress = child(child(rootFqn, "dataSets"), dataSetSelector); //$NON-NLS-1$
                collectDataSetFields((EObject)dataSet, dataSetAddress, result, foldersOnly);
            }
        }
        return CollectionRef.success(child(rootFqn, "dataSets"), result); //$NON-NLS-1$
    }

    private static void collectDataSetFields(EObject dataSet, String dataSetAddress,
        List<NodeRef> result, boolean foldersOnly)
    {
        if (dataSet instanceof DataSet)
        {
            collectFieldLevel((DataSet)dataSet, null, child(dataSetAddress, "fields"), //$NON-NLS-1$
                result, foldersOnly);
        }
        if (!(dataSet instanceof DataCompositionSchemaDataSetUnion))
        {
            return;
        }
        Object value = featureValue(dataSet, FEATURE_ITEMS);
        if (!(value instanceof List<?>))
        {
            return;
        }
        List<?> items = (List<?>)value;
        String itemsAddress = child(dataSetAddress, FEATURE_ITEMS);
        for (int i = 0; i < items.size(); i++)
        {
            Object item = items.get(i);
            if (item instanceof EObject)
            {
                EObject member = (EObject)item;
                collectDataSetFields(member,
                    child(itemsAddress, selector(FEATURE_ITEMS, dataSet, member, i)), result,
                    foldersOnly);
            }
        }
    }

    private static void collectFieldLevel(DataSet dataSet,
        DataCompositionSchemaDataSetFieldFolder parent, String collectionAddress,
        List<NodeRef> result, boolean foldersOnly)
    {
        List<DataSetField> fields = DcsFieldFolders.children(dataSet, parent);
        EObject owner = parent == null ? dataSet : parent;
        for (int i = 0; i < fields.size(); i++)
        {
            DataSetField field = fields.get(i);
            String address = child(collectionAddress, selector("fields", owner, field, i)); //$NON-NLS-1$
            if (!foldersOnly || field instanceof DataCompositionSchemaDataSetFieldFolder)
            {
                result.add(new NodeRef(field, address, "fields", owner, //$NON-NLS-1$
                    Collections.<NodeRef>emptyList()));
            }
            if (field instanceof DataCompositionSchemaDataSetFieldFolder)
            {
                collectFieldLevel(dataSet, (DataCompositionSchemaDataSetFieldFolder)field,
                    child(address, "fields"), result, foldersOnly); //$NON-NLS-1$
            }
        }
    }

    static final class CollectionRef
    {
        final String address;
        final List<NodeRef> items;
        final String error;

        private CollectionRef(String address, List<NodeRef> items, String error)
        {
            this.address = address;
            this.items = items;
            this.error = error;
        }

        static CollectionRef success(String address, List<NodeRef> items)
        {
            return new CollectionRef(address, items, null);
        }

        static CollectionRef failure(String error)
        {
            return new CollectionRef(null, Collections.<NodeRef> emptyList(), error);
        }
    }
}
