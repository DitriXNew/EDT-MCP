/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetLink;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Updates one data set link while preserving the unset state of omitted attributes. */
final class DcsSchemaLinks
{
    private static final String PARAMETER = "parameter"; //$NON-NLS-1$
    private static final String PARAMETER_LIST_ALLOWED = "parameterListAllowed"; //$NON-NLS-1$
    private static final String START_EXPRESSION = "startExpression"; //$NON-NLS-1$
    private static final String REQUIRED = "required"; //$NON-NLS-1$

    private DcsSchemaLinks() {}

    private static final String KEY_LINK_CONDITION_EXPRESSION = "linkConditionExpression"; //$NON-NLS-1$
    private static final String KEY_LEGACY_LINK_CONDITION = "linkCondition"; //$NON-NLS-1$

    static boolean editsDataSetLink(Request request)
    {
        return (ACTION_UPDATE.equals(request.action) || ACTION_REPLACE.equals(request.action))
            && DcsSchemaPaths.isDataSetLinkPath(request.type, request.address.segments());
    }

    static Result applyDataSetLinkMutation(DataCompositionSchema schema,
        DataCompositionSchema working, Request request, DcsWriter.TypeResolver resolver,
        Version version, StyleValueBuilder.NamedColorResolver namedColors)
    {
        String selector = request.address.segments().get(1);
        if (!DcsAddress.isZeroBasedIndex(selector))
        {
            return Result.failure("Data-set link selector '" + selector //$NON-NLS-1$
                + "' must be a zero-based index copied from get."); //$NON-NLS-1$
        }
        int index = Integer.parseInt(selector);
        if (index >= working.getDataSetLinks().size())
        {
            return Result.failure("Data-set link index '" + selector //$NON-NLS-1$
                + "' is out of range. Re-run get."); //$NON-NLS-1$
        }
        JsonObject entry = request.body.deepCopy();
        DataCompositionSchemaDataSetLink existing = working.getDataSetLinks().get(index);
        if (ACTION_UPDATE.equals(request.action))
        {
            mergeDataSetLinkDefaults(entry, existing);
        }
        int previousSize = working.getDataSetLinks().size();
        DcsWriter.Result applied = DcsWriter.apply(working, DcsSchemaPayload.wrap(KEY_DATA_SET_LINKS, entry),
            resolver, request.languages, version, namedColors);
        if (applied.hasError()) return Result.failureJson(applied.error);
        DataCompositionSchemaDataSetLink replacement = working.getDataSetLinks()
            .remove(previousSize);
        if (ACTION_UPDATE.equals(request.action))
        {
            restoreUnsetDataSetLinkFeatures(request.body, existing, replacement);
        }
        working.getDataSetLinks().set(index, replacement);
        return DcsSchemaMutation.commitValidated(schema, working, request, applied, null);
    }

    private static void mergeDataSetLinkDefaults(JsonObject body,
        DataCompositionSchemaDataSetLink link)
    {
        addMissingFeature(body, "sourceDataSet", link, "sourceDataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        addMissingFeature(body, "destinationDataSet", link, "destinationDataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        addMissingFeature(body, "sourceExpression", link, "sourceExpression"); //$NON-NLS-1$ //$NON-NLS-2$
        addMissingFeature(body, "destinationExpression", link, "destinationExpression"); //$NON-NLS-1$ //$NON-NLS-2$
        addMissingFeature(body, PARAMETER, link, PARAMETER);
        addMissingFeature(body, PARAMETER_LIST_ALLOWED, link, PARAMETER_LIST_ALLOWED);
        if (!body.has(KEY_LEGACY_LINK_CONDITION))
            addMissingFeature(body, KEY_LINK_CONDITION_EXPRESSION, link,
                KEY_LINK_CONDITION_EXPRESSION);
        addMissingFeature(body, START_EXPRESSION, link, START_EXPRESSION);
        addMissingFeature(body, REQUIRED, link, REQUIRED);
    }

    private static void restoreUnsetDataSetLinkFeatures(JsonObject requested,
        DataCompositionSchemaDataSetLink existing, DataCompositionSchemaDataSetLink replacement)
    {
        restoreUnsetFeature(requested, PARAMETER, existing, replacement, PARAMETER);
        restoreUnsetFeature(requested, PARAMETER_LIST_ALLOWED, existing, replacement,
            PARAMETER_LIST_ALLOWED);
        if (!requested.has(KEY_LEGACY_LINK_CONDITION))
            restoreUnsetFeature(requested, KEY_LINK_CONDITION_EXPRESSION, existing, replacement,
                KEY_LINK_CONDITION_EXPRESSION);
        restoreUnsetFeature(requested, START_EXPRESSION, existing, replacement,
            START_EXPRESSION);
        restoreUnsetFeature(requested, REQUIRED, existing, replacement, REQUIRED);
    }

    private static void restoreUnsetFeature(JsonObject requested, String member, EObject existing,
        EObject replacement, String featureName)
    {
        org.eclipse.emf.ecore.EStructuralFeature existingFeature = existing.eClass()
            .getEStructuralFeature(featureName);
        org.eclipse.emf.ecore.EStructuralFeature replacementFeature = replacement.eClass()
            .getEStructuralFeature(featureName);
        if (!requested.has(member) && existingFeature != null && replacementFeature != null
            && !existing.eIsSet(existingFeature))
        {
            replacement.eUnset(replacementFeature);
        }
    }

    private static void addMissingFeature(JsonObject body, String member, EObject object,
        String featureName)
    {
        if (body.has(member)) return;
        org.eclipse.emf.ecore.EStructuralFeature feature = object.eClass()
            .getEStructuralFeature(featureName);
        Object value = feature == null ? null : object.eGet(feature);
        if (value instanceof Boolean)
        {
            body.addProperty(member, (Boolean)value);
        }
        else if (value instanceof String)
        {
            body.addProperty(member, (String)value);
        }
    }
}
