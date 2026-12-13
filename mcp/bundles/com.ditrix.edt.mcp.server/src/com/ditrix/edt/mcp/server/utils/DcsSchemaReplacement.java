/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.DataSetTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;
import java.util.Locale;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;

/** Prepares authoritative replacements while protecting identities omitted by the request. */
final class DcsSchemaReplacement
{
    private DcsSchemaReplacement() {}

    static String clearReplaceTarget(DataCompositionSchema schema, Request request)
    {
        List<String> path = request.address.segments();
        if (TYPE_SCHEMA.equals(request.type))
        {
            return clearSchema(schema, path);
        }
        if (DcsSchemaIdentity.fieldType(request.type) && DcsSchemaPaths.isFieldPath(path, false))
        {
            return clearFields(schema, request, path);
        }
        return clearCollectionOrNode(schema, request, path);
    }

    private static String clearCollectionOrNode(DataCompositionSchema schema, Request request,
        List<String> path)
    {
        // An exact field address has no collection of its own: it falls through to remove(),
        // which deletes the addressed field so the authoritative body recreates it.
        String collection = DcsSchemaPaths.collection(request.type);
        if (collection == null && !DcsSchemaIdentity.fieldType(request.type))
            return "Type '" + request.type + "' has no replaceable schema collection."; //$NON-NLS-1$ //$NON-NLS-2$
        if (collection != null && path.equals(List.of(collection)))
        {
            return clearCollectionTarget(schema, request, collection);
        }
        if (TYPE_DATA_SET.equals(request.type) && DcsSchemaPaths.isDataSetPath(path))
        {
            return replaceDataSet(schema, request, path);
        }
        return replaceSingleNode(schema, request, collection, path);
    }

    private static String clearSchema(DataCompositionSchema schema, List<String> path)
    {
        if (!path.isEmpty())
            return "type='schema' replace targets the bare root. Remove the '#/...' fragment."; //$NON-NLS-1$
        schema.getDataSources().clear();
        schema.getDataSets().clear();
        schema.getDataSetLinks().clear();
        schema.getParameters().clear();
        schema.getCalculatedFields().clear();
        schema.getTotalFields().clear();
        return null;
    }

    private static String clearFields(DataCompositionSchema schema, Request request, List<String> path)
    {
        FieldTarget target = DcsSchemaTargets.resolveFieldTarget(schema, path);
        if (target.error != null) return target.error;
        String referenceError = DcsSchemaRetention.omittedIdentityReferenceError(schema, request,
            target.fields());
        if (referenceError != null) return referenceError;
        target.dataSet.getFields().removeAll(target.descendants());
        return null;
    }

    private static String replaceDataSet(DataCompositionSchema schema, Request request, List<String> path)
    {
        DataSetTarget target = DcsSchemaTargets.resolveDataSetTarget(schema, path, false);
        if (target.error != null) return target.error;
        DataSet existing = target.dataSet;
        String kind = DcsSchemaJson.stringMember(request.body, KEY_TYPE);
        if (kind == null)
        {
            kind = DcsSchemaLookup.dataSetKind(existing);
        }
        kind = kind.toLowerCase(Locale.ROOT);
        DataSet replacement;
        if ("query".equals(kind)) //$NON-NLS-1$
        {
            replacement = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetQuery();
            if (!request.body.has(KEY_QUERY)) request.body.addProperty(KEY_QUERY, ""); //$NON-NLS-1$
        }
        else if ("object".equals(kind)) //$NON-NLS-1$
        {
            replacement = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetObject();
            // Exact replace rebuilds the data set from this body. Omitting objectName therefore
            // resets it to null; the blank replacement is recorded by normalizeDataSet so the
            // shared shape validator accepts that omission without inventing an empty element.
        }
        else if ("union".equals(kind)) //$NON-NLS-1$
        {
            replacement = DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetUnion();
        }
        else
        {
            return "Data set type '" + kind //$NON-NLS-1$
                + "' is unsupported. Use query, object, or union."; //$NON-NLS-1$
        }
        request.body.addProperty(KEY_TYPE, kind);
        replacement.setName(existing.getName());
        target.owner.set(target.owner.indexOf(existing), replacement);
        return null;
    }

    private static String clearCollectionTarget(DataCompositionSchema schema, Request request,
        String collection)
    {
        if (TYPE_PARAMETER.equals(request.type) || TYPE_CALCULATED_FIELD.equals(request.type)
            || TYPE_TOTAL_FIELD.equals(request.type))
        {
            String referenceError = DcsSchemaRetention.omittedIdentityReferenceError(schema, request,
                DcsSchemaIdentity.identityItems(schema, request.type));
            if (referenceError != null) return referenceError;
        }
        clearCollection(schema, collection);
        return null;
    }

    private static String replaceSingleNode(DataCompositionSchema schema, Request request, String collection,
        List<String> path)
    {
        if (TYPE_CALCULATED_FIELD.equals(request.type) && DcsSchemaIdentity.namedNodePath(collection, path)
            && !request.body.has(KEY_EXPRESSION))
        {
            return "An authoritative action='replace' of " + request.type + " at '" //$NON-NLS-1$ //$NON-NLS-2$
                + request.address + "' must carry 'expression'. Pass an empty string only when " //$NON-NLS-1$
                + "intentionally resetting it."; //$NON-NLS-1$
        }
        if (TYPE_TOTAL_FIELD.equals(request.type) && DcsSchemaIdentity.namedNodePath(collection, path)
            && !request.body.has(KEY_EXPRESSION))
        {
            return "An authoritative action='replace' of " + request.type + " at '" //$NON-NLS-1$ //$NON-NLS-2$
                + request.address + "' must carry 'expression', and it must be non-empty."; //$NON-NLS-1$
        }
        String removed = DcsSchemaRemoval.remove(schema, request);
        if (removed != null && ACTION_REPLACE.equals(request.action))
            return removed.replace("action='remove'", "action='replace'"); //$NON-NLS-1$ //$NON-NLS-2$
        return removed;
    }

    private static void clearCollection(DataCompositionSchema schema, String collection)
    {
        switch (collection)
        {
            case "dataSources": schema.getDataSources().clear(); break; //$NON-NLS-1$
            case "dataSets": schema.getDataSets().clear(); break; //$NON-NLS-1$
            case "parameters": schema.getParameters().clear(); break; //$NON-NLS-1$
            case "calculatedFields": schema.getCalculatedFields().clear(); break; //$NON-NLS-1$
            case "totalFields": schema.getTotalFields().clear(); break; //$NON-NLS-1$
            default: break;
        }
    }
}
