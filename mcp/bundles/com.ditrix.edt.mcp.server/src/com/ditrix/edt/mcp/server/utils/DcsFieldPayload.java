/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.dataSetFields;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.fieldKeys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.missing;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPaths.isFieldPath;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaSelectors.ambiguousIdentity;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaSelectors.unsupportedField;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.resolveFieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Resolves fields and folders and assembles their enclosing data sets. */
final class DcsFieldPayload
{
    private DcsFieldPayload() {}

    static PayloadResult fieldPayload(DataCompositionSchema schema, Request request,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        List<String> segments = request.address.segments();
        if (!isFieldPath(segments, false) && !isFieldPath(segments, true))
        {
            return PayloadResult.failure("type='field' needs " //$NON-NLS-1$
                + "'#/dataSets/<dataSet>(/items/<dataSet>)*/fields' or an exact address with " //$NON-NLS-1$
                + "a trailing '/<dataPath>'; got '" //$NON-NLS-1$
                + request.address + "'. Copy the parent or node address from dcs action='get'."); //$NON-NLS-1$
        }
        return addressedField(schema, request, segments, false, dataSetValidation);
    }

    static PayloadResult fieldFolderPayload(DataCompositionSchema schema, Request request,
        DcsWriter.DataSetValidationContext dataSetValidation)
    {
        List<String> segments = request.address.segments();
        if (!isFieldPath(segments, false) && !isFieldPath(segments, true))
        {
            return PayloadResult.failure("type='fieldFolder' needs " //$NON-NLS-1$
                + "'#/dataSets/<dataSet>(/items/<dataSet>)*/fields' (optionally below another " //$NON-NLS-1$
                + "folder) or an exact address with a trailing '/<dataPath>'; got '" //$NON-NLS-1$
                + request.address + "'. Copy the parent or folder address from dcs action='get'."); //$NON-NLS-1$
        }
        return addressedField(schema, request, segments, true, dataSetValidation);
    }

    private static PayloadResult addressedField(DataCompositionSchema schema, Request request,
        List<String> segments, boolean folder, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        FieldTarget target = resolveFieldTarget(schema, segments);
        if (target.error != null) return PayloadResult.failure(target.error);
        String pointerKey = target.exact ? segments.get(segments.size() - 1) : null;
        KeyResult keyed = DcsSchemaKeys.key(request, KEY_DATA_PATH, pointerKey);
        if (keyed.error != null) return PayloadResult.failure(keyed.error);
        List<DataSetField> matches = dataSetFields(target.fields(), keyed.key);
        if (matches.size() > 1)
        {
            return PayloadResult.failure(ambiguousIdentity(request, request.action, keyed.key,
                matches.size()));
        }
        DataSetField existing = matches.isEmpty() ? null : matches.get(0);
        if (!matchesFieldKind(existing, folder))
            return PayloadResult.failure(unsupportedField(request, keyed.key, existing));
        if (ACTION_UPDATE.equals(request.action) && existing == null)
            return PayloadResult.failure(missing(request, keyed.key, fieldKeys(target.fields())));
        return fieldEntry(request, target, keyed.key, folder, existing, dataSetValidation);
    }

    private static PayloadResult fieldEntry(Request request, FieldTarget target, String key,
        boolean folder, DataSetField existing, DcsWriter.DataSetValidationContext dataSetValidation)
    {
        String parentError = fieldParentError(folder, key,
            target.parent == null ? null : target.parent.getDataPath(), request.address.toString());
        if (parentError != null) return PayloadResult.failure(parentError);
        JsonObject field = request.body.deepCopy();
        if (folder) field.addProperty(KEY_KIND, KIND_FOLDER);
        field.addProperty(KEY_DATA_PATH, key);
        if (!folder && existing != null)
            DcsFieldDefaults.mergeFieldDefaults(field, (DataCompositionSchemaDataSetField)existing);
        JsonArray fields = new JsonArray();
        fields.add(field);
        JsonObject leaf = new JsonObject();
        leaf.addProperty(KEY_NAME, target.dataSet.getName());
        leaf.add(KEY_FIELDS, fields);
        JsonObject dataSet = DcsDataSetPayload.nestedDataSetPayload(
            target.dataSets.subList(0, target.dataSets.size() - 1), leaf);
        DataSet root = target.dataSets.get(0);
        String normalizeError = DcsDataSetDefaults.normalizeDataSet(dataSet, root, root.getName(), dataSetValidation);
        if (normalizeError != null) return PayloadResult.failure(normalizeError);
        return PayloadResult.success(DcsSchemaPayload.wrap("dataSets", dataSet)); //$NON-NLS-1$
    }

    private static boolean matchesFieldKind(DataSetField existing, boolean folder)
    {
        if (existing == null) return true;
        return folder ? existing instanceof DataCompositionSchemaDataSetFieldFolder
            : existing instanceof DataCompositionSchemaDataSetField;
    }

    static String fieldParentError(boolean folder, String dataPath, String parentPath,
        String address)
    {
        if (dataPath == null || parentPath == null || dataPath.startsWith(parentPath + ".")) //$NON-NLS-1$
        {
            return null;
        }
        return (folder ? "Field-folder" : "Field") + " dataPath '" + dataPath //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' is not below parent folder '" + parentPath + "' at '" + address //$NON-NLS-1$ //$NON-NLS-2$
            + "'. Prefix it with the parent dataPath and a dot."; //$NON-NLS-1$
    }
}
