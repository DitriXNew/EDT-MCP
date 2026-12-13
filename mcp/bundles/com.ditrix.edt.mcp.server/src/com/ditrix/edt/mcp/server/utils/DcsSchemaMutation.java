/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.platform.version.Version;

/** Applies guarded changes to a working copy and commits the validated schema layer. */
final class DcsSchemaMutation
{
    private DcsSchemaMutation() {}

    static Result applyGuardedMutation(DataCompositionSchema schema, Request request,
        DcsWriter.TypeResolver resolver, Version version, StyleValueBuilder.NamedColorResolver namedColors,
        DcsTemplateWriter.Plan rootTemplates)
    {
        String selectorError = DcsSchemaSelectors.selectorAmbiguityError(schema, request);
        if (selectorError != null) return Result.failure(selectorError);
        String referenceError = DcsSchemaIdentity.identityReferenceError(schema, request);
        if (referenceError != null) return Result.failure(referenceError);

        return applySchemaMutation(schema, request, resolver, version, namedColors, rootTemplates);
    }

    private static Result applyPayload(DataCompositionSchema schema, Request request,
        DcsWriter.TypeResolver resolver, Version version, StyleValueBuilder.NamedColorResolver namedColors,
        DataCompositionSchema working, DcsTemplateWriter.Plan rootTemplates)
    {
        DcsWriter.DataSetValidationContext dataSetValidation =
            new DcsWriter.DataSetValidationContext();
        PayloadResult payload = DcsSchemaPayload.payload(working, request, dataSetValidation);
        if (payload.error != null)
        {
            return Result.failure(payload.error);
        }
        FolderPlanResult folders = DcsSchemaPayload.extractFieldFolders(working, payload.payload, request);
        if (folders.error != null) return Result.failure(folders.error);
        DcsWriter.Result applied = DcsSchemaApplication.apply(working, folders.payload, resolver,
            request.languages, version, namedColors, dataSetValidation);
        if (applied.hasError()) return Result.failureJson(applied.error);
        String folderError = DcsSchemaPayload.applyFieldFolders(working, folders.folders);
        if (folderError != null) return Result.failure(folderError);
        return commitValidated(schema, working, request, applied, rootTemplates);
    }

    static Result commitValidated(DataCompositionSchema schema, DataCompositionSchema working,
        Request request, DcsWriter.Result applied, DcsTemplateWriter.Plan rootTemplates)
    {
        String assembledError = DcsSchemaReferences.assembledReferenceError(working, request.address.rootFqn());
        if (assembledError != null) return Result.failure(assembledError);
        commitSchemaLayer(schema, working);
        if (rootTemplates != null) rootTemplates.commit(schema);
        return Result.success(applied, rootTemplates == null ? null : rootTemplates.summary());
    }

    private static Result applyRemoval(DataCompositionSchema schema, Request request,
        DataCompositionSchema working)
    {
        String error = DcsSchemaRemoval.remove(working, request);
        if (error != null) return Result.failure(error);
        return commitValidated(schema, working, request, null, null);
    }

    private static Result applySchemaMutation(DataCompositionSchema schema, Request request,
        DcsWriter.TypeResolver resolver, Version version, StyleValueBuilder.NamedColorResolver namedColors,
        DcsTemplateWriter.Plan rootTemplates)
    {
        DataCompositionSchema working = EcoreUtil.copy(schema);
        String renameError = DcsSchemaRename.renameForUpdate(working, request);
        if (renameError != null) return Result.failure(renameError);
        if (DcsSchemaLinks.editsDataSetLink(request))
        {
            return DcsSchemaLinks.applyDataSetLinkMutation(schema, working, request, resolver, version, namedColors);
        }
        if (ACTION_REMOVE.equals(request.action))
        {
            return applyRemoval(schema, request, working);
        }
        if (ACTION_REPLACE.equals(request.action))
        {
            String error = DcsSchemaReplacement.clearReplaceTarget(working, request);
            if (error != null) return Result.failure(error);
            if (TYPE_SCHEMA.equals(request.type) && request.body.entrySet().isEmpty())
            {
                return commitValidated(schema, working, request, null, rootTemplates);
            }
        }
        return applyPayload(schema, request, resolver, version, namedColors, working, rootTemplates);
    }

    private static void commitSchemaLayer(DataCompositionSchema target, DataCompositionSchema source)
    {
        target.getDataSources().clear();
        target.getDataSources().addAll(EcoreUtil.copyAll(source.getDataSources()));
        target.getDataSets().clear();
        target.getDataSets().addAll(EcoreUtil.copyAll(source.getDataSets()));
        target.getDataSetLinks().clear();
        target.getDataSetLinks().addAll(EcoreUtil.copyAll(source.getDataSetLinks()));
        target.getParameters().clear();
        target.getParameters().addAll(EcoreUtil.copyAll(source.getParameters()));
        target.getCalculatedFields().clear();
        target.getCalculatedFields().addAll(EcoreUtil.copyAll(source.getCalculatedFields()));
        target.getTotalFields().clear();
        target.getTotalFields().addAll(EcoreUtil.copyAll(source.getTotalFields()));
    }
}
