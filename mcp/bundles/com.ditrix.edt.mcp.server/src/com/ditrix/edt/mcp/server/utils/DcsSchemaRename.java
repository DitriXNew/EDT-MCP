/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.DataSetTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaCalculatedField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSource;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaParameter;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTotalField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Renames an existing node after checking its sibling keys and selector. */
final class DcsSchemaRename
{
    private static final String TO = "' to '"; //$NON-NLS-1$
    private static final String RENAME = "rename"; //$NON-NLS-1$

    private DcsSchemaRename() {}

    /**
     * Applies an identity-changing {@code action='update'} to the working copy BEFORE the body is
     * planned, so the writer's natural-key lookup finds the same node instead of creating a second
     * one. Only the exact identity address of a renameable type qualifies; every other update is a
     * no-op here. The reference guard has already refused a rename of anything still referred to,
     * so no cascade is needed.
     */
    static String renameForUpdate(DataCompositionSchema schema, Request request)
    {
        if (!ACTION_UPDATE.equals(request.action)) return null;
        List<String> path = request.address.segments();
        String member = DcsSchemaIdentity.keyMember(request.type);
        boolean field = DcsSchemaIdentity.fieldType(request.type);
        boolean dataSet = TYPE_DATA_SET.equals(request.type);
        if (!DcsSchemaPaths.isIdentityPath(request.type, path)) return null;
        String oldKey = path.get(path.size() - 1);
        String newKey = DcsSchemaJson.stringMember(request.body, member);
        if (newKey == null || oldKey.equals(newKey)) return null;
        if (newKey.isEmpty())
        {
            return "Body for type='" + request.type + "' needs a non-empty '" + member //$NON-NLS-1$ //$NON-NLS-2$
                + "' natural key. Add it and retry."; //$NON-NLS-1$
        }
        return resolveRename(schema, new KeyRename(request, oldKey, newKey, member, field, dataSet), path);
    }

    /**
     * One natural-key change under way: the request, the key it replaces and the new key, the body member that
     * carries the key, and whether the type is a field or a data set.
     */
    private record KeyRename(Request request, String oldKey, String newKey, String member, boolean field,
        boolean dataSet)
    {
    }

    private static String renameTarget(Request request, EObject target, String newKey,
        FieldTarget fieldTarget)
    {
        if (TYPE_DATA_SOURCE.equals(request.type))
        {
            ((DataCompositionSchemaDataSource)target).setName(newKey);
        }
        else if (TYPE_DATA_SET.equals(request.type))
        {
            ((DataSet)target).setName(newKey);
        }
        else if (TYPE_PARAMETER.equals(request.type))
        {
            ((DataCompositionSchemaParameter)target).setName(newKey);
        }
        else if (TYPE_CALCULATED_FIELD.equals(request.type))
        {
            ((DataCompositionSchemaCalculatedField)target).setDataPath(newKey);
        }
        else if (TYPE_TOTAL_FIELD.equals(request.type))
        {
            ((DataCompositionSchemaTotalField)target).setDataPath(newKey);
        }
        else if (TYPE_FIELD.equals(request.type))
        {
            ((DataCompositionSchemaDataSetField)target).setDataPath(newKey);
        }
        else if (TYPE_FIELD_FOLDER.equals(request.type))
        {
            DcsFieldFolders.renameSubtree(fieldTarget.dataSet,
                (DataCompositionSchemaDataSetFieldFolder)target, newKey);
        }
        request.renamedTo = newKey;
        return null;
    }

    private static String renameCollision(DataCompositionSchema schema, KeyRename rename, List<String> existing,
        FieldTarget fieldTarget)
    {
        Request request = rename.request();
        String newKey = rename.newKey();
        String oldKey = rename.oldKey();
        if (TYPE_DATA_SET.equals(request.type) && !existing.contains(newKey))
        {
            String collisionAddress = DcsSchemaSelectors.dataSetAddress(schema.getDataSets(), request.address.rootFqn(),
                Arrays.asList("dataSets"), newKey); //$NON-NLS-1$
            if (collisionAddress != null)
            {
                return "Cannot rename dataSet '" + oldKey + TO + newKey //$NON-NLS-1$
                    + "' at '" + request.address + "' because data set '" + newKey //$NON-NLS-1$ //$NON-NLS-2$
                    + "' already exists at '" + collisionAddress //$NON-NLS-1$
                    + "'. Choose an unused 'name' and retry."; //$NON-NLS-1$
            }
        }
        if (existing.contains(newKey))
        {
            return "Cannot rename " + request.type + " '" + oldKey + TO + newKey //$NON-NLS-1$ //$NON-NLS-2$
                + "' at '" + request.address + "' because sibling '" + newKey //$NON-NLS-1$ //$NON-NLS-2$
                + "' already exists. Choose an unused '" + rename.member() + "' and retry."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (rename.field() && fieldTarget.parent != null
            && !newKey.startsWith(fieldTarget.parent.getDataPath() + ".")) //$NON-NLS-1$
        {
            return "Cannot rename " + request.type + " '" + oldKey + TO + newKey //$NON-NLS-1$ //$NON-NLS-2$
                + "' because it would move the node outside parent folder '" //$NON-NLS-1$
                + fieldTarget.parent.getDataPath() + "'. Keep that dataPath prefix."; //$NON-NLS-1$
        }
        return null;
    }

    private static String renameExisting(DataCompositionSchema schema, KeyRename rename, FieldTarget fieldTarget,
        DataSetTarget dataSetTarget, List<String> existing)
    {
        Request request = rename.request();
        String oldKey = rename.oldKey();
        EObject target;
        if (rename.field())
        {
            List<DataSetField> matches = DcsSchemaFields.dataSetFields(fieldTarget.fields(), oldKey);
            if (matches.size() != 1)
            {
                return DcsSchemaSelectors.ambiguousIdentity(request, RENAME, oldKey, matches.size());
            }
            DataSetField addressed = matches.get(0);
            if (!DcsSchemaSelectors.fieldSubtypeMatches(request.type, addressed))
            {
                return DcsSchemaSelectors.unsupportedField(request, oldKey, addressed);
            }
            target = addressed;
        }
        else if (rename.dataSet())
        {
            List<DataSet> matches = DcsSchemaLookup.matchingDataSets(dataSetTarget.owner, oldKey);
            if (matches.size() != 1)
            {
                return DcsSchemaSelectors.ambiguousIdentity(request, RENAME, oldKey, matches.size());
            }
            target = matches.get(0);
        }
        else
        {
            List<EObject> matches = DcsSchemaIdentity.identityMatches(schema, request.type, oldKey);
            if (matches.size() != 1)
            {
                return DcsSchemaSelectors.ambiguousIdentity(request, RENAME, oldKey, matches.size());
            }
            target = matches.get(0);
        }
        String collisionError = renameCollision(schema, rename, existing, fieldTarget);
        if (collisionError != null) return collisionError;
        return renameTarget(request, target, rename.newKey(), fieldTarget);
    }

    private static String resolveRename(DataCompositionSchema schema, KeyRename rename, List<String> path)
    {
        FieldTarget fieldTarget = rename.field() ? DcsSchemaTargets.resolveFieldTarget(schema, path) : null;
        if (fieldTarget != null && fieldTarget.error != null) return fieldTarget.error;
        DataSetTarget dataSetTarget = rename.dataSet() ? DcsSchemaTargets.resolveDataSetTarget(schema, path, true) : null;
        if (dataSetTarget != null && dataSetTarget.error != null) return dataSetTarget.error;
        List<String> existing = renameKeys(schema, rename.request().type, fieldTarget, dataSetTarget);
        if (!existing.contains(rename.oldKey()))
        {
            return DcsSchemaLookup.missing(rename.request(), rename.oldKey(), existing);
        }
        return renameExisting(schema, rename, fieldTarget, dataSetTarget, existing);
    }

    private static List<String> renameKeys(DataCompositionSchema schema, String type, FieldTarget field,
        DataSetTarget dataSet)
    {
        if (field != null) return DcsSchemaFields.fieldKeys(field.fields());
        if (dataSet != null) return DcsSchemaLookup.dataSetKeys(dataSet.owner);
        return DcsSchemaLookup.keys(schema, DcsSchemaPaths.collection(type), null);
    }
}
