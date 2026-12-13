/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormEditContext;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.FEATURE_ITEMS;

import java.lang.reflect.Method;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Resolves editable form identities and obtains the model for the owning project. */
final class FormEditLookup
{
    private FormEditLookup()
    {
    }

    static EObject getEditableForm(EObject txMdForm)
    {
        try
        {
            Method getForm = txMdForm.getClass().getMethod("getForm"); //$NON-NLS-1$
            Object form = getForm.invoke(txMdForm);
            if (form instanceof EObject
                && ((EObject)form).eClass().getEStructuralFeature(FEATURE_ITEMS) != null)
            {
                return (EObject)form;
            }
        }
        catch (ReflectiveOperationException e)
        {
            // No getForm() / inaccessible - treated as "no editable model".
        }
        return null;
    }

    static FormEditContext resolveForEdit(IProject project, MetadataScope scope,
        String formPath, String formNotFoundMessage)
    {
        FormEditContext context = resolveForEditOrNull(project, scope, formPath);
        if (context == null) throw new FormValidationException(ToolResult.error(formNotFoundMessage).toJson());
        return context;
    }

    static FormEditContext resolveForEditOrNull(IProject project, MetadataScope scope, String formPath)
    {
        return ReadToolExecution.readOnHost(project, "Resolve editable form", () -> {
            MetadataScope current = com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? ProjectContext.of(project.getName()).resolveMetadataRoot().scope() : scope;
            MdObject mdForm = FormStructureReader.resolveMdForm(current, formPath);
            return mdForm == null ? null : editContext(project, mdForm, formPath);
        });
    }

    static FormEditContext editContextFor(IProject project, MdObject mdForm)
    {
        return editContext(project, mdForm, null);
    }

    private static FormEditContext editContext(IProject project, MdObject mdForm, String formPath)
    {
        if (!(mdForm instanceof IBmObject))
        {
            throw new FormValidationException(ToolResult.error("Form is not a BM object").toJson()); //$NON-NLS-1$
        }
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            throw new FormValidationException(
                ToolResult.error("IBmModelManager not available").toJson()); //$NON-NLS-1$
        }
        IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
        if (bmModel == null)
        {
            throw new FormValidationException(ToolResult.error("BM model not available for project: " //$NON-NLS-1$
                + project.getName()).toJson());
        }
        return new FormEditContext(project, bmModel, mdForm, ((IBmObject)mdForm).bmGetId(), formPath);
    }
}
