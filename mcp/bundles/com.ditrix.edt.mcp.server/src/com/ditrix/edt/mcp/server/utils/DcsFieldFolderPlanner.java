/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.dataSetFields;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.findDataSet;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Extracts field folder plans while flattening regular fields in input order. */
final class DcsFieldFolderPlanner
{
    private static final String AT = "' at '"; //$NON-NLS-1$

    private DcsFieldFolderPlanner() {}

    static FolderPlanResult plan(DataCompositionSchema schema,
        JsonObject payload, Request request)
    {
        JsonObject transformed = payload.deepCopy();
        List<FolderSpec> folders = new ArrayList<>();
        JsonElement raw = transformed.get("dataSets"); //$NON-NLS-1$
        if (raw == null || !raw.isJsonArray())
        {
            return FolderPlanResult.success(transformed, folders);
        }
        String error = extractDataSetFolders(schema.getDataSets(), raw.getAsJsonArray(),
            new ArrayList<String>(), folders, request, "dataSets"); //$NON-NLS-1$
        return error == null ? FolderPlanResult.success(transformed, folders)
            : FolderPlanResult.failure(error);
    }

    private static String extractDataSetFolders(List<DataSet> existingSets, JsonArray dataSets,
        List<String> parentPath, List<FolderSpec> folders, Request request, String where)
    {
        for (int i = 0; i < dataSets.size(); i++)
        {
            JsonElement element = dataSets.get(i);
            if (!(element instanceof JsonObject)) continue;
            JsonObject entry = element.getAsJsonObject();
            String name = DcsSchemaJson.stringMember(entry, KEY_NAME);
            DataSet existing = findDataSet(existingSets, name);
            List<String> dataSetPath = new ArrayList<>(parentPath);
            dataSetPath.add(name);
            String entryWhere = where + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String fieldError = flattenFields(existing, entry, dataSetPath, folders, request, entryWhere);
            if (fieldError != null) return fieldError;
            if (entry.get(KEY_ITEMS) instanceof JsonArray)
            {
                List<DataSet> existingItems = existing instanceof DataCompositionSchemaDataSetUnion
                    ? ((DataCompositionSchemaDataSetUnion)existing).getItems()
                    : Collections.<DataSet>emptyList();
                String error = extractDataSetFolders(existingItems,
                    entry.getAsJsonArray(KEY_ITEMS), dataSetPath, folders, request,
                    entryWhere + ".items"); //$NON-NLS-1$
                if (error != null) return error;
            }
        }
        return null;
    }

    private static String flattenFields(DataSet existing, JsonObject entry, List<String> dataSetPath,
        List<FolderSpec> folders, Request request, String entryWhere)
    {
        if (entry.has(KEY_FIELDS) && entry.get(KEY_FIELDS).isJsonArray())
        {
            JsonArray flattened = new JsonArray();
            Set<String> bodyKeys = new LinkedHashSet<>();
            FolderTree tree = new FolderTree(existing, flattened, dataSetPath, folders, request, bodyKeys);
            String error = tree.extract(null, entry.getAsJsonArray(KEY_FIELDS), entryWhere + ".fields"); //$NON-NLS-1$
            if (error != null) return error;
            if (!entry.getAsJsonArray(KEY_FIELDS).isEmpty() && !entry.has(KEY_AUTO_FILL))
            {
                entry.addProperty(KEY_AUTO_FILL, false);
            }
            entry.add(KEY_FIELDS, flattened);
        }
        return null;
    }

    private record FolderTree(DataSet dataSet, JsonArray flattened, List<String> dataSetPath,
        List<FolderSpec> folders, Request request, Set<String> bodyKeys)
    {
        String extract(String parentPath, JsonArray input, String where)
        {
            for (int i = 0; i < input.size(); i++)
            {
                JsonElement element = input.get(i);
                String itemWhere = where + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                if (element == null || !element.isJsonObject())
                {
                    return "Field entry at '" + itemWhere //$NON-NLS-1$
                        + "' must be an object. Replace it with a field or folder object."; //$NON-NLS-1$
                }
                String error = extractField(element.getAsJsonObject(), parentPath, itemWhere, where);
                if (error != null) return error;
            }
            return null;
        }

        private String extractField(JsonObject field, String parentPath, String itemWhere, String where)
        {
            String key = DcsSchemaJson.stringMember(field, KEY_DATA_PATH);
            String kind = DcsSchemaJson.stringMember(field, KEY_KIND);
            if (DcsUnsupportedAuthoring.isNestedDataSetKind(kind))
            {
                return DcsUnsupportedAuthoring.refusal(
                    DcsUnsupportedAuthoring.NESTED_DATA_SET_CLASS, itemWhere);
            }
            List<DataSetField> matches = dataSet == null || key == null
                ? Collections.<DataSetField>emptyList() : dataSetFields(dataSet, key);
            if (matches.size() > 1)
            {
                return "Field natural key '" + key + AT + itemWhere //$NON-NLS-1$
                    + "' matches " + matches.size() //$NON-NLS-1$
                    + " existing nodes. Disambiguate the duplicate dataPath values first."; //$NON-NLS-1$
            }
            DataSetField existing = matches.isEmpty() ? null : matches.get(0);
            String deliberate = DcsUnsupportedAuthoring.refusal(existing, itemWhere);
            if (deliberate != null) return deliberate;
            return flatten(field, key, kind, existing, parentPath, itemWhere, where);
        }

        private String flatten(JsonObject field, String key, String kind, DataSetField existing,
            String parentPath, String itemWhere, String where)
        {
            boolean folder = KIND_FOLDER.equalsIgnoreCase(kind)
                || kind == null && existing instanceof DataCompositionSchemaDataSetFieldFolder;
            String error = validateField(key, kind, existing, folder, parentPath, itemWhere, where);
            if (error != null) return error;
            if (!folder)
            {
                if (existing instanceof DataCompositionSchemaDataSetFieldFolder)
                {
                    return "Field '" + key + AT + itemWhere //$NON-NLS-1$
                        + "' is an existing field folder. Keep kind='folder' or address it with " //$NON-NLS-1$
                        + "type='fieldFolder'."; //$NON-NLS-1$
                }
                JsonObject regular = field.deepCopy();
                regular.remove(KEY_KIND);
                flattened.add(regular);
                return null;
            }
            return extractFolder(field, key, existing, itemWhere);
        }

        private String validateField(String key, String kind, DataSetField existing, boolean folder,
            String parentPath, String itemWhere, String where)
        {
            if (kind != null && !folder && !KIND_FIELD.equalsIgnoreCase(kind))
            {
                return "Field kind '" + kind + AT + itemWhere //$NON-NLS-1$
                    + "' is invalid. Use kind='field' or kind='folder'."; //$NON-NLS-1$
            }
            String parentError = DcsFieldPayload.fieldParentError(folder, key, parentPath, itemWhere);
            if (parentError != null) return parentError;
            if (ACTION_UPDATE.equals(request.action) && existing == null)
            {
                return "action='update' cannot create field '" + key + "' below '" + where //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. Copy its exact address from get, or use action='upsert'."; //$NON-NLS-1$
            }
            if (key != null && !bodyKeys.add(key))
            {
                return "The body names field natural key '" + key + "' more than once below '" //$NON-NLS-1$ //$NON-NLS-2$
                    + where + "'. Keep exactly one entry for that dataPath."; //$NON-NLS-1$
            }
            return null;
        }

        private String extractFolder(JsonObject field, String key, DataSetField existing, String itemWhere)
        {
            String members = folderMembersError(field, itemWhere);
            if (members != null) return members;
            if (key == null || key.isEmpty())
            {
                return "A field folder (" + itemWhere //$NON-NLS-1$
                    + ") needs a non-empty 'dataPath'."; //$NON-NLS-1$
            }
            DcsPresentationParser.Plan title = null;
            if (field.has(DcsWriter.KEY_TITLE))
            {
                DcsPresentationParser.ParseResult parsed = DcsPresentationParser.parse(
                    field.get(DcsWriter.KEY_TITLE), request.languages, itemWhere + ".title"); //$NON-NLS-1$
                if (!parsed.isSuccess()) return parsed.error();
                title = parsed.plan();
            }
            if (existing instanceof DataCompositionSchemaDataSetFieldFolder)
            {
                mergeFolderRestrictionDefaults(field,
                    (DataCompositionSchemaDataSetFieldFolder)existing);
            }
            RestrictionResult restriction = parseFolderRestriction(field, itemWhere);
            if (restriction.error != null) return restriction.error;
            folders.add(new FolderSpec(dataSetPath, key, field.has(DcsWriter.KEY_TITLE), title,
                field.has(KEY_USE_RESTRICTION), restriction.restriction));
            return extractChildren(field, key, itemWhere);
        }

        private String extractChildren(JsonObject field, String key, String itemWhere)
        {
            if (field.has(KEY_FIELDS))
            {
                if (!field.get(KEY_FIELDS).isJsonArray())
                {
                    return "Field folder member 'fields' at '" + itemWhere //$NON-NLS-1$ //$NON-NLS-2$
                        + "' must be an array of field or folder objects."; //$NON-NLS-1$
                }
                return extract(key, field.getAsJsonArray(KEY_FIELDS), itemWhere + ".fields");
            }
            return null;
        }

        private static void mergeFolderRestrictionDefaults(JsonObject body,
            DataCompositionSchemaDataSetFieldFolder folder)
        {
            if (!body.has(KEY_USE_RESTRICTION)
                || !body.get(KEY_USE_RESTRICTION).isJsonObject()
                || folder.getUseRestriction() == null)
            {
                return;
            }
            JsonObject value = body.getAsJsonObject(KEY_USE_RESTRICTION);
            if (!value.has(DcsWriter.RESTRICTION_FIELD)) value.addProperty(DcsWriter.RESTRICTION_FIELD, folder.getUseRestriction().isField());
            if (!value.has(DcsWriter.RESTRICTION_CONDITION)) value.addProperty(DcsWriter.RESTRICTION_CONDITION,
                folder.getUseRestriction().isCondition());
            if (!value.has(DcsWriter.RESTRICTION_GROUP)) value.addProperty(DcsWriter.RESTRICTION_GROUP, folder.getUseRestriction().isGroup());
            if (!value.has(DcsWriter.RESTRICTION_ORDER)) value.addProperty(DcsWriter.RESTRICTION_ORDER, folder.getUseRestriction().isOrder());
        }

        private static String folderMembersError(JsonObject body, String where)
        {
            Set<String> allowed = new LinkedHashSet<>(Arrays.asList(KEY_KIND, KEY_DATA_PATH,
                DcsWriter.KEY_TITLE, KEY_USE_RESTRICTION, KEY_FIELDS));
            for (String member : body.keySet())
            {
                if (!allowed.contains(member))
                {
                    return "Unknown member '" + member + "' in field folder at '" + where //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. Accepted members: " + String.join(", ", allowed) + "."; //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            return null;
        }

        private static RestrictionResult parseFolderRestriction(JsonObject body, String where)
        {
            if (!body.has(KEY_USE_RESTRICTION)) return RestrictionResult.success(null);
            JsonElement raw = body.get(KEY_USE_RESTRICTION);
            if (raw == null || raw.isJsonNull()) return RestrictionResult.success(null);
            if (!raw.isJsonObject())
            {
                return RestrictionResult.failure("Field-folder useRestriction at '" + where //$NON-NLS-1$
                    + "' must be an object with boolean field, condition, group, and order flags."); //$NON-NLS-1$
            }
            JsonObject value = raw.getAsJsonObject();
            Set<String> allowed = new LinkedHashSet<>(Arrays.asList(DcsWriter.RESTRICTION_FIELD, DcsWriter.RESTRICTION_CONDITION, DcsWriter.RESTRICTION_GROUP, DcsWriter.RESTRICTION_ORDER));
            for (String member : value.keySet())
            {
                if (!allowed.contains(member) || !value.get(member).isJsonPrimitive()
                    || !value.get(member).getAsJsonPrimitive().isBoolean())
                {
                    return RestrictionResult.failure("Field-folder useRestriction member '" + member //$NON-NLS-1$
                        + AT + where + "' must be one of " + String.join(", ", allowed) //$NON-NLS-1$ //$NON-NLS-2$
                        + " with a boolean value."); //$NON-NLS-1$
                }
            }
            return buildRestriction(value);
        }

        private static RestrictionResult buildRestriction(JsonObject value)
        {
            DataCompositionSchemaFieldUseRestriction restriction = DcsFactory.eINSTANCE
                .createDataCompositionSchemaFieldUseRestriction();
            if (value.has(DcsWriter.RESTRICTION_FIELD)) restriction.setField(value.get(DcsWriter.RESTRICTION_FIELD).getAsBoolean());
            if (value.has(DcsWriter.RESTRICTION_CONDITION)) restriction.setCondition(value.get(DcsWriter.RESTRICTION_CONDITION).getAsBoolean());
            if (value.has(DcsWriter.RESTRICTION_GROUP)) restriction.setGroup(value.get(DcsWriter.RESTRICTION_GROUP).getAsBoolean());
            if (value.has(DcsWriter.RESTRICTION_ORDER)) restriction.setOrder(value.get(DcsWriter.RESTRICTION_ORDER).getAsBoolean());
            return RestrictionResult.success(restriction);
        }
    }

    private static final class RestrictionResult
    {
        final DataCompositionSchemaFieldUseRestriction restriction;
        final String error;

        private RestrictionResult(DataCompositionSchemaFieldUseRestriction restriction,
            String error)
        {
            this.restriction = restriction;
            this.error = error;
        }

        static RestrictionResult success(DataCompositionSchemaFieldUseRestriction restriction)
        {
            return new RestrictionResult(restriction, null);
        }

        static RestrictionResult failure(String error)
        {
            return new RestrictionResult(null, error);
        }
    }
}
