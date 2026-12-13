/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Resolves identity paths and guards references before renaming or removing a node. */
final class DcsSchemaIdentity
{
    private DcsSchemaIdentity() {}

    static boolean fieldType(String type)
    {
        return TYPE_FIELD.equals(type) || TYPE_FIELD_FOLDER.equals(type);
    }

    static boolean namedNodePath(String collection, List<String> path)
    {
        return collection != null && path.size() == 2 && collection.equals(path.get(0));
    }

    private static String guardedIdentity(String type, List<String> path)
    {
        if (fieldType(type)) return DcsSchemaPaths.isFieldPath(path, true) ? path.get(path.size() - 1) : null;
        if (TYPE_DATA_SET.equals(type)) return DcsSchemaPaths.isDataSetPath(path) ? path.get(path.size() - 1) : null;
        // Even a malformed two-segment address must pass the conservative reference guard.
        return DcsSchemaPaths.collection(type) != null && path.size() == 2 ? path.get(1) : null;
    }

    static String identityReferenceError(DataCompositionSchema schema, Request request)
    {
        if (!ACTION_REMOVE.equals(request.action) && !ACTION_UPDATE.equals(request.action)) return null;
        List<String> segments = request.address.segments();
        String identity = guardedIdentity(request.type, segments);
        if (identity == null) return null;
        if (ACTION_UPDATE.equals(request.action))
        {
            String member = keyMember(request.type);
            String replacement = DcsSchemaJson.stringMember(request.body, member);
            if (replacement == null || identity.equals(replacement)) return null;
        }
        if (TYPE_FIELD_FOLDER.equals(request.type))
        {
            return folderReferenceError(schema, request, segments, identity);
        }
        return DcsMutationGuard.referenceError(schema, request.address, request.type, identity);
    }

    private static String folderReferenceError(DataCompositionSchema schema, Request request,
        List<String> segments, String identity)
    {
        FieldTarget target = DcsSchemaTargets.resolveFieldTarget(schema, segments);
        if (target.error != null) return target.error;
        List<DataSetField> matches = DcsSchemaFields.dataSetFields(target.fields(), identity);
        if (matches.size() != 1
            || !(matches.get(0) instanceof DataCompositionSchemaDataSetFieldFolder))
        {
            return null;
        }
        DataCompositionSchemaDataSetFieldFolder folder =
            (DataCompositionSchemaDataSetFieldFolder)matches.get(0);
        List<DataSetField> removed = new ArrayList<>();
        removed.add(folder);
        removed.addAll(DcsFieldFolders.descendants(target.dataSet, folder));
        for (DataSetField field : removed)
        {
            String kind = field instanceof DataCompositionSchemaDataSetFieldFolder
                ? TYPE_FIELD_FOLDER : TYPE_FIELD;
            String error = DcsMutationGuard.referenceError(schema, request.address, kind,
                DcsFieldFolders.key(field));
            if (error != null) return error;
        }
        return null;
    }

    static String keyMember(String type)
    {
        return TYPE_DATA_SOURCE.equals(type) || TYPE_DATA_SET.equals(type)
            || TYPE_PARAMETER.equals(type) ? KEY_NAME : KEY_DATA_PATH;
    }

    static List<EObject> identityMatches(DataCompositionSchema schema, String type,
        String key)
    {
        List<EObject> result = new ArrayList<>();
        for (EObject item : identityItems(schema, type))
        {
            org.eclipse.emf.ecore.EStructuralFeature feature = item.eClass()
                .getEStructuralFeature(keyMember(type));
            Object value = feature == null ? null : item.eGet(feature);
            if (key.equals(value)) result.add(item);
        }
        return result;
    }

    static List<EObject> identityItems(DataCompositionSchema schema, String type)
    {
        List<EObject> result = new ArrayList<>();
        if (TYPE_DATA_SOURCE.equals(type))
        {
            result.addAll(schema.getDataSources());
        }
        else if (TYPE_DATA_SET.equals(type))
        {
            result.addAll(schema.getDataSets());
        }
        else if (TYPE_PARAMETER.equals(type))
        {
            result.addAll(schema.getParameters());
        }
        else if (TYPE_CALCULATED_FIELD.equals(type))
        {
            result.addAll(schema.getCalculatedFields());
        }
        else if (TYPE_TOTAL_FIELD.equals(type)) result.addAll(schema.getTotalFields());
        return result;
    }
}
