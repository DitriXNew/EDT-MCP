/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.canonicalFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.child;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.stringFeature;
import static com.ditrix.edt.mcp.server.utils.DcsReadKeys.DATA_PATH_COLLECTIONS;
import static com.ditrix.edt.mcp.server.utils.DcsReadKeys.NATURAL_NAME_COLLECTIONS;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeResolution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Selects collection children by natural key or index and reports invalid segments. */
final class DcsReadSelectors
{
    private DcsReadSelectors() {}

    private static final int ERROR_KEY_LIMIT = 20;

    static NodeResolution failedSegment(String segment, String address, List<String> existing)
    {
        String available = boundedExisting(existing);
        return NodeResolution.failure("Pointer segment '" + segment + "' could not be resolved at '" //$NON-NLS-1$ //$NON-NLS-2$
            + address + "'. Existing keys/indices at that level: " + available //$NON-NLS-1$
            + ". Copy one of those into the address, or get its parent collection first."); //$NON-NLS-1$
    }

    static NodeResolution unsetFeature(String segment, String ownerAddress,
        String featureAddress)
    {
        return NodeResolution.failure("Pointer segment '" + segment + "' names a feature on '" //$NON-NLS-1$ //$NON-NLS-2$
            + ownerAddress + "', but that feature is not set. Create it with action='upsert' at '" //$NON-NLS-1$
            + featureAddress + "', then retry the read."); //$NON-NLS-1$
    }

    private static String boundedExisting(List<String> existing)
    {
        if (existing.isEmpty())
        {
            return "none"; //$NON-NLS-1$
        }
        int shown = Math.min(ERROR_KEY_LIMIT, existing.size());
        String available = String.join(", ", existing.subList(0, shown)); //$NON-NLS-1$
        int remaining = existing.size() - shown;
        return remaining == 0 ? available : available + ", ... (" + remaining + " more)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static int find(List<?> list, String collection, EObject owner, String requested,
        boolean indexFallback)
    {
        for (int i = 0; i < list.size(); i++)
        {
            Object value = list.get(i);
            if (value instanceof EObject
                && requested.equals(selector(collection, owner, (EObject)value, i)))
            {
                return i;
            }
        }
        if (indexFallback && DcsAddress.isZeroBasedIndex(requested))
        {
            int index = Integer.parseInt(requested);
            if (index < list.size()) return index;
        }
        return -1;
    }

    static List<String> selectors(List<?> list, String collection, EObject owner)
    {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < list.size(); i++)
        {
            Object item = list.get(i);
            if (item instanceof EObject)
            {
                result.add(selector(collection, owner, (EObject)item, i));
            }
        }
        return result;
    }

    static List<String> navigationKeys(EObject object)
    {
        List<String> result = new ArrayList<>();
        if (object instanceof DataCompositionSchemaDataSetFieldFolder)
        {
            result.add("fields"); //$NON-NLS-1$
        }
        for (EReference reference : object.eClass().getEAllReferences())
        {
            if (reference.isContainment())
            {
                result.add(canonicalFeature(object, reference.getName()));
            }
        }
        return result;
    }

    static List<DataSetField> fieldChildren(EObject owner, String featureName)
    {
        if (!"fields".equals(featureName)) return null; //$NON-NLS-1$ // NOSONAR null = not a virtual field list, callers fall back to the model feature
        if (owner instanceof DataSet)
        {
            return DcsFieldFolders.children((DataSet)owner, null);
        }
        if (owner instanceof DataCompositionSchemaDataSetFieldFolder
            && owner.eContainer() instanceof DataSet)
        {
            return DcsFieldFolders.children((DataSet)owner.eContainer(),
                (DataCompositionSchemaDataSetFieldFolder)owner);
        }
        return null; // NOSONAR null = not a virtual field list, callers fall back to the model feature
    }

    static List<NodeRef> nodeRefs(String collectionAddress, EObject owner,
        String collection, List<?> list)
    {
        List<NodeRef> result = new ArrayList<>();
        for (int i = 0; i < list.size(); i++)
        {
            Object item = list.get(i);
            if (item instanceof EObject)
            {
                result.add(new NodeRef(item,
                    child(collectionAddress, selector(collection, owner, (EObject)item, i)),
                    collection, owner, Collections.<NodeRef> emptyList()));
            }
        }
        return result;
    }

    static String selector(String collection, EObject owner, EObject item, int index)
    {
        if (DcsTemplateProjection.TEMPLATES.equals(collection) && owner instanceof DataCompositionSchema)
        {
            // Not a NATURAL_NAME_COLLECTIONS member: that set also drives the writer's key checks.
            return DcsTemplateProjection.templateSelector((DataCompositionSchema)owner, item, index);
        }
        boolean unionItems = FEATURE_ITEMS.equals(collection)
            && owner instanceof DataCompositionSchemaDataSetUnion;
        if (NATURAL_NAME_COLLECTIONS.contains(collection) || unionItems)
        {
            String name = stringFeature(item, "name"); //$NON-NLS-1$
            if (!name.isEmpty())
            {
                return name;
            }
        }
        if (DATA_PATH_COLLECTIONS.contains(collection))
        {
            String dataPath = stringFeature(item, "dataPath"); //$NON-NLS-1$
            if (!dataPath.isEmpty())
            {
                return dataPath;
            }
        }
        return Integer.toString(index);
    }
}
