/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.NodeSelector;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Reports ambiguous, duplicated and unsupported schema selections. */
final class DcsSchemaSelectors
{
    private static final String AT = "' at '"; //$NON-NLS-1$

    private DcsSchemaSelectors() {}

    static String ambiguousIdentity(Request request, String operation, String key,
        int count)
    {
        return "Cannot " + operation + " " + request.type + " '" + key + AT //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + request.address
            + "' because natural key '" + key + "' matches " + count //$NON-NLS-1$ //$NON-NLS-2$
            + " existing nodes. The address is ambiguous; disambiguate the duplicates in the DCS " //$NON-NLS-1$
            + "designer first, re-run get, and retry."; //$NON-NLS-1$
    }

    static String ambiguousSelector(Request request, String operation, String selector,
        int count)
    {
        return "Cannot " + operation + " " + request.type + " '" + selector + AT //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + request.address + "' because selector '" + selector + "' identifies " + count //$NON-NLS-1$ //$NON-NLS-2$
            + " existing nodes. The address is ambiguous; disambiguate the conflicting natural " //$NON-NLS-1$
            + "key and index fallback in the DCS designer first, re-run get, and retry."; //$NON-NLS-1$
    }

    static String selectorAmbiguityError(DataCompositionSchema schema, Request request)
    {
        List<String> path = request.address.segments();
        if (TYPE_DATA_SET.equals(request.type) && DcsSchemaPaths.isDataSetPath(path))
        {
            return dataSetSelectorAmbiguityError(schema, request, path);
        }
        if (DcsSchemaIdentity.fieldType(request.type)
            && DcsSchemaPaths.isFieldPath(path, true))
        {
            return fieldSelectorAmbiguityError(schema, request, path);
        }
        String collection = DcsSchemaPaths.collection(request.type);
        if (!DcsSchemaIdentity.namedNodePath(collection, path)) return null;
        NodeSelector selected = DcsSchemaTargets.resolveSelector(DcsSchemaIdentity.identityItems(schema, request.type), path.get(1),
            DcsSchemaIdentity.keyMember(request.type));
        return selected.ambiguous()
            ? selectorAmbiguity(request, path.get(1), selected) : null;
    }

    private static String fieldSelectorAmbiguityError(DataCompositionSchema schema, Request request,
        List<String> path)
    {
        FieldTarget parent = DcsSchemaTargets.resolveFieldTarget(schema, path);
        if (parent.error != null) return parent.error.contains("address is ambiguous") //$NON-NLS-1$
            ? parent.error : null;
        NodeSelector selected = DcsSchemaTargets.resolveSelector(parent.fields(),
            path.get(path.size() - 1), KEY_DATA_PATH);
        return selected.ambiguous()
            ? selectorAmbiguity(request, path.get(path.size() - 1), selected)
            : null;
    }

    private static String dataSetSelectorAmbiguityError(DataCompositionSchema schema,
        Request request, List<String> path)
    {
        List<DataSet> level = schema.getDataSets();
        for (int selectorIndex = 1; selectorIndex < path.size(); selectorIndex += 2)
        {
            String selector = path.get(selectorIndex);
            NodeSelector selected = DcsSchemaTargets.resolveSelector(level, selector, KEY_NAME);
            if (selected.ambiguous()) return selectorAmbiguity(request, selector, selected);
            if (!(selected.target instanceof DataSet)) return null;
            if (selectorIndex + 2 < path.size())
            {
                if (!(selected.target instanceof DataCompositionSchemaDataSetUnion)) return null;
                level = ((DataCompositionSchemaDataSetUnion)selected.target).getItems();
            }
        }
        return null;
    }

    private static String selectorAmbiguity(Request request, String selector,
        NodeSelector selected)
    {
        String operation = request.action;
        if (ACTION_UPDATE.equals(request.action))
        {
            String replacement = DcsSchemaJson.stringMember(request.body, DcsSchemaIdentity.keyMember(request.type));
            if (replacement != null && !selector.equals(replacement)) operation = "rename"; //$NON-NLS-1$
        }
        return selected.naturalCount > 1
            ? ambiguousIdentity(request, operation, selector, selected.naturalCount)
            : ambiguousSelector(request, operation, selector, selected.count);
    }

    static String unsupportedField(Request request, String key, DataSetField field)
    {
        String deliberate = DcsUnsupportedAuthoring.refusal(field, request.address.toString());
        if (deliberate != null) return deliberate;
        return "Field '" + key + AT + request.address //$NON-NLS-1$
            + "' has unsupported subtype '" + field.eClass().getName() //$NON-NLS-1$
            + "' for type='" + request.type + "'. Re-run get and pass the public type shown " //$NON-NLS-1$ //$NON-NLS-2$
            + "for that node."; //$NON-NLS-1$
    }

    static boolean fieldSubtypeMatches(String type, DataSetField field)
    {
        return TYPE_FIELD.equals(type) && field instanceof DataCompositionSchemaDataSetField
            || TYPE_FIELD_FOLDER.equals(type)
                && field instanceof DataCompositionSchemaDataSetFieldFolder;
    }

    static String dataSetAddress(List<DataSet> dataSets, String rootFqn,
        List<String> prefix, String key)
    {
        for (int i = 0; i < dataSets.size(); i++)
        {
            DataSet dataSet = dataSets.get(i);
            List<String> address = new ArrayList<>(prefix);
            String name = dataSet.getName();
            address.add(name == null || name.isEmpty() ? Integer.toString(i) : name);
            if (key.equals(dataSet.getName()))
            {
                return DcsAddress.render(rootFqn, address);
            }
            if (dataSet instanceof DataCompositionSchemaDataSetUnion)
            {
                address.add(KEY_ITEMS);
                String nested = dataSetAddress(
                    ((DataCompositionSchemaDataSetUnion)dataSet).getItems(), rootFqn, address, key);
                if (nested != null) return nested;
            }
        }
        return null;
    }
}
