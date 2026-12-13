/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.DataSetTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.NodeSelector;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Removes a selected schema node or link from the detached working copy. */
final class DcsSchemaRemoval
{
    private DcsSchemaRemoval() {}

    static String remove(DataCompositionSchema schema, Request request)
    {
        List<String> path = request.address.segments();
        if (path.isEmpty())
            return "action='remove' refuses the bare DCS root. Address exactly one '#/...' node."; //$NON-NLS-1$
        if (DcsSchemaPaths.isDataSetLinkPath(request.type, path))
        {
            return removeDataSetLink(schema, path);
        }
        if (DcsSchemaIdentity.fieldType(request.type)
            && DcsSchemaPaths.isFieldPath(path, true))
        {
            return removeField(schema, request, path);
        }
        if (TYPE_DATA_SET.equals(request.type) && DcsSchemaPaths.isDataSetPath(path))
        {
            DataSetTarget target = DcsSchemaTargets.resolveDataSetTarget(schema, path, false);
            if (target.error != null) return target.error;
            target.owner.remove(target.dataSet);
            return null;
        }
        return removeNamedNode(schema, request, path);
    }

    private static String removeDataSetLink(DataCompositionSchema schema, List<String> path)
    {
        if (!DcsAddress.isZeroBasedIndex(path.get(1))) return "Data-set link selector '" //$NON-NLS-1$
            + path.get(1) + "' must be a zero-based index copied from get."; //$NON-NLS-1$
        int index = Integer.parseInt(path.get(1));
        if (index >= schema.getDataSetLinks().size()) return "Data-set link index '" //$NON-NLS-1$
            + path.get(1) + "' is out of range. Re-run get."; //$NON-NLS-1$
        schema.getDataSetLinks().remove(index);
        return null;
    }

    private static String removeField(DataCompositionSchema schema, Request request, List<String> path)
    {
        FieldTarget target = DcsSchemaTargets.resolveFieldTarget(schema, path);
        if (target.error != null) return target.error;
        String fieldKey = path.get(path.size() - 1);
        NodeSelector selected = DcsSchemaTargets.resolveSelector(target.fields(), fieldKey,
            KEY_DATA_PATH);
        if (selected.ambiguous())
        {
            return DcsSchemaSelectors.ambiguousSelector(request, removeOperation(request), fieldKey,
                selected.count);
        }
        if (selected.target == null) return "Field '" + fieldKey + "' was not found in data set '" //$NON-NLS-1$ //$NON-NLS-2$
            + target.dataSet.getName() + "'. Re-run get."; //$NON-NLS-1$
        DataSetField field = (DataSetField)selected.target;
        if (!DcsSchemaSelectors.fieldSubtypeMatches(request.type, field))
        {
            return DcsSchemaSelectors.unsupportedField(request, fieldKey, field);
        }
        target.dataSet.getFields().remove(field);
        if (field instanceof DataCompositionSchemaDataSetFieldFolder)
        {
            target.dataSet.getFields().removeAll(DcsFieldFolders.descendants(target.dataSet,
                (DataCompositionSchemaDataSetFieldFolder)field));
        }
        return null;
    }

    private static String removeNamedNode(DataCompositionSchema schema, Request request, List<String> path)
    {
        String collection = DcsSchemaPaths.collection(request.type);
        if (!DcsSchemaIdentity.namedNodePath(collection, path))
            return "action='remove' for type='" + request.type //$NON-NLS-1$
                + "' needs one exact canonical node address; got '" + request.address + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        String key = path.get(1);
        NodeSelector selected = DcsSchemaTargets.resolveSelector(DcsSchemaIdentity.identityItems(schema, request.type), key,
            DcsSchemaIdentity.keyMember(request.type));
        if (selected.ambiguous())
        {
            return DcsSchemaSelectors.ambiguousSelector(request, removeOperation(request), key, selected.count);
        }
        if (selected.target == null)
        {
            return "No " + request.type + " named '" + key //$NON-NLS-1$ //$NON-NLS-2$
                + "' exists at '" + request.address //$NON-NLS-1$
                + "'. Re-run get and copy an existing address."; //$NON-NLS-1$
        }
        removeResolvedNode(schema, selected.target);
        return null;
    }

    private static void removeResolvedNode(DataCompositionSchema schema, EObject target)
    {
        if (target instanceof DataCompositionSchemaDataSource) schema.getDataSources().remove(target);
        else if (target instanceof DataSet) schema.getDataSets().remove(target);
        else if (target instanceof DataCompositionSchemaParameter) schema.getParameters().remove(target);
        else if (target instanceof DataCompositionSchemaCalculatedField) schema.getCalculatedFields().remove(target);
        else if (target instanceof DataCompositionSchemaTotalField) schema.getTotalFields().remove(target);
    }

    private static String removeOperation(Request request)
    {
        return ACTION_REPLACE.equals(request.action) ? "replace" : "remove"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
