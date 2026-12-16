/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.dataSetFields;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaFields.fieldKeys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.dataSetKeys;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.dataSetKind;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.display;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaLookup.matchingDataSets;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;
import java.util.Locale;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;
import com.google.gson.JsonObject;

/** Validates update-only keys and subtypes inside nested data sets. */
final class DcsDataSetUpdates
{
    private static final String BELOW = "' below '"; //$NON-NLS-1$

    private DcsDataSetUpdates() {}

    static String nestedDataSetUpdateError(Request request, DataSet existing,
        JsonObject body, String address)
    {
        String declaredType = DcsSchemaJson.stringMember(body, KEY_TYPE);
        if (declaredType != null)
        {
            String existingType = dataSetKind(existing);
            if (!existingType.equals(declaredType.toLowerCase(Locale.ROOT)))
            {
                return "action='update' cannot change data set '" + existing.getName() //$NON-NLS-1$
                    + "' at '" + address + "' from subtype '" + existingType //$NON-NLS-1$ //$NON-NLS-2$
                    + "' to subtype '" + declaredType + "'. Use action='replace' at the exact " //$NON-NLS-1$ //$NON-NLS-2$
                    + "data-set address to change its subtype."; //$NON-NLS-1$
            }
        }
        if (body.has(KEY_FIELDS) && body.get(KEY_FIELDS).isJsonArray())
        {
            for (JsonObject field : DcsSchemaPayload.objects(body.getAsJsonArray(KEY_FIELDS)))
            {
                String fieldError = nestedFieldError(request, existing, field, address);
                if (fieldError != null) return fieldError;
            }
        }
        return unionUpdateError(request, existing, body, address);
    }

    private static String fieldKindError(String kind, DataSetField matching, String key, String address)
    {
        boolean folderBody = KIND_FOLDER.equalsIgnoreCase(kind)
            || kind == null
                && matching instanceof DataCompositionSchemaDataSetFieldFolder;
        if (folderBody
            && matching instanceof DataCompositionSchemaDataSetFieldFolder)
        {
            return null;
        }
        if (!(matching instanceof DataCompositionSchemaDataSetField))
        {
            return "Field '" + key + BELOW + address + "' has unsupported subtype '" //$NON-NLS-1$ //$NON-NLS-2$
                + matching.eClass().getName() + "' for requested kind '" + kind + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    private static String nestedFieldError(Request request, DataSet existing, JsonObject field,
        String address)
    {
        String key = DcsSchemaJson.stringMember(field, KEY_DATA_PATH);
        if (key == null) return null;
        String requestedKind = DcsSchemaJson.stringMember(field, KEY_KIND);
        if (DcsUnsupportedAuthoring.isNestedDataSetKind(requestedKind))
        {
            return DcsUnsupportedAuthoring.refusal(
                DcsUnsupportedAuthoring.NESTED_DATA_SET_CLASS,
                address + "/fields/" + key); //$NON-NLS-1$
        }
        List<DataSetField> matches = dataSetFields(existing, key);
        if (matches.isEmpty())
        {
            return nestedUpdateMissing(request, "field", key, address, fieldKeys(existing)); //$NON-NLS-1$
        }
        if (matches.size() > 1)
        {
            return nestedUpdateAmbiguous(request, "field", key, address, matches.size()); //$NON-NLS-1$
        }
        DataSetField matching = matches.get(0);
        String deliberate = DcsUnsupportedAuthoring.refusal(matching,
            address + "/fields/" + key); //$NON-NLS-1$
        if (deliberate != null) return deliberate;
        return fieldKindError(requestedKind, matching, key, address);
    }

    private static String unionUpdateError(Request request, DataSet existing, JsonObject body,
        String address)
    {
        if (!body.has(KEY_ITEMS) || !body.get(KEY_ITEMS).isJsonArray()) return null;
        if (!(existing instanceof DataCompositionSchemaDataSetUnion))
        {
            return "Data set '" + existing.getName() + "' at '" + address + "' is kind '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + dataSetKind(existing) + "', not union. Only union data sets have nested 'items'."; //$NON-NLS-1$
        }
        List<DataSet> existingItems = ((DataCompositionSchemaDataSetUnion)existing).getItems();
        for (JsonObject child : DcsSchemaPayload.objects(body.getAsJsonArray(KEY_ITEMS)))
        {
            String key = DcsSchemaJson.stringMember(child, KEY_NAME);
            if (key == null) continue;
            List<DataSet> matches = matchingDataSets(existingItems, key);
            String childAddress = address + "/items/" + key; //$NON-NLS-1$
            if (matches.isEmpty())
            {
                return nestedUpdateMissing(request, "dataSet", key, address, dataSetKeys(existingItems)); //$NON-NLS-1$
            }
            if (matches.size() > 1)
            {
                return nestedUpdateAmbiguous(request, "dataSet", key, address, matches.size()); //$NON-NLS-1$
            }
            String error = nestedDataSetUpdateError(request, matches.get(0), child, childAddress);
            if (error != null) return error;
        }
        return null;
    }

    private static String nestedUpdateMissing(Request request, String type, String key,
        String address, List<String> existing)
    {
        return "action='update' cannot create nested " + type + " '" + key + BELOW //$NON-NLS-1$ //$NON-NLS-2$
            + address + "' while updating '" + request.address + "'. Existing keys at that level: " //$NON-NLS-1$ //$NON-NLS-2$
            + display(existing) + ". Copy an exact existing address from dcs action='get', or use " //$NON-NLS-1$
            + "action='upsert' to create '" + key + "'."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String nestedUpdateAmbiguous(Request request, String type, String key,
        String address, int count)
    {
        return "Cannot update nested " + type + " '" + key + BELOW + address //$NON-NLS-1$ //$NON-NLS-2$
            + "' while updating '" + request.address + "' because natural key '" + key //$NON-NLS-1$ //$NON-NLS-2$
            + "' matches " + count + " existing nodes. The address is ambiguous; disambiguate the " //$NON-NLS-1$
            + "duplicates in the DCS designer first, re-run get, and retry."; //$NON-NLS-1$
    }
}
