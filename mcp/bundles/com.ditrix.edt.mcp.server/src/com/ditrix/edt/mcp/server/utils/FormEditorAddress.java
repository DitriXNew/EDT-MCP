/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The form a WYSIWYG tool opens, resolved through the model by its FQN in the project's own scope
 * (configuration, extension or external objects): the canonical address and the file EDT keeps the
 * form's content in. The file is the editor's input only; no answer names it.
 */
public final class FormEditorAddress
{
    /** The address shape every refusal names. */
    public static final String SHAPE = "'Type.Object.Form.FormName' (e.g. 'Catalog.Products.Form.ItemForm') " //$NON-NLS-1$
        + "or 'CommonForm.Name'"; //$NON-NLS-1$

    private final IFile file;
    private final String fqn;
    private final String error;
    private final String errorJson;

    private FormEditorAddress(IFile file, String fqn, String error, String errorJson)
    {
        this.file = file;
        this.fqn = fqn;
        this.error = error;
        this.errorJson = errorJson;
    }

    private static FormEditorAddress failed(String message)
    {
        return new FormEditorAddress(null, null, message, ToolResult.error(message).toJson());
    }

    /** A refusal another helper already built as error JSON; its text is kept for non-JSON answers. */
    private static FormEditorAddress failedJson(String errorJson)
    {
        return new FormEditorAddress(null, null, errorTextOf(errorJson), errorJson);
    }

    static String errorTextOf(String errorJson)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(errorJson);
            JsonElement text = parsed.isJsonObject() ? ((JsonObject)parsed).get(McpKeys.ERROR) : null;
            return text != null && text.isJsonPrimitive() ? text.getAsString() : errorJson;
        }
        catch (RuntimeException e)
        {
            return errorJson;
        }
    }

    /** @return {@code true} when the form resolved and has a content file */
    public boolean ok()
    {
        return errorJson == null;
    }

    /** @return the refusal text, or {@code null} when {@link #ok()} */
    public String error()
    {
        return error;
    }

    /** @return the form's content file, the editor input; never printed */
    public IFile file()
    {
        return file;
    }

    /** @return the canonical English form FQN built from the model's Names */
    public String fqn()
    {
        return fqn;
    }

    /** @return the refusal to return from {@code execute}, or {@code null} when {@link #ok()} */
    public String errorJson()
    {
        return errorJson;
    }

    /**
     * Resolves {@code fqn} to a form of {@code projectName}. Type and kind tokens are bilingual, Names are
     * programmatic Names. Must not run on the UI thread: the lookup opens a BM read.
     *
     * @param projectName the project name (not empty)
     * @param fqn the form FQN as the caller wrote it (not empty)
     * @param product what the caller returns, named in the nested-form refusal (e.g. "screenshot")
     * @return the resolved form or its refusal
     */
    public static FormEditorAddress resolve(String projectName, String fqn, String product)
    {
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn.trim());
        if (FormAddress.isNestedForm(normFqn))
        {
            return failed(FormAddress.notSupportedYet("the " + product)); //$NON-NLS-1$
        }
        String formPath = formPathOf(fqn);
        if (formPath == null)
        {
            return failed(notAFormMessage(fqn));
        }
        String building = ProjectStateChecker.buildingErrorOrNull(projectName);
        if (building != null)
        {
            return failed(building);
        }
        ProjectContext.ConfigurationResult root = ProjectContext.resolveMetadataRoot(projectName);
        if (!root.ok())
        {
            return failedJson(root.errorJson());
        }
        IProject project = root.project();
        try
        {
            FormElementWriter.FormEditContext context =
                FormElementWriter.resolveForEditOrNull(project, root.scope(), formPath);
            if (context == null)
            {
                return failed(FormAddress.notFoundMessage(formPath) + root.scope().addressingHint(normFqn));
            }
            Located located = context.read(mdForm -> {
                EObject content = FormEditLookup.getEditableForm(mdForm);
                return new Located(MetadataNodeResolver.addressOf(mdForm),
                    content == null ? null : FormSourceCheck.sourcePathOf(project, content));
            });
            IFile file = located.sourcePath() == null ? null : project.getFile(located.sourcePath());
            if (file == null || !file.exists())
            {
                return failed("Form '" + located.fqn() + "' has no managed form content in project '" //$NON-NLS-1$ //$NON-NLS-2$
                    + project.getName() + "' to open: an ordinary form, or an adopted form whose content was " //$NON-NLS-1$
                    + "not adopted. get_metadata_details on the form shows its kind."); //$NON-NLS-1$
            }
            return new FormEditorAddress(file, located.fqn(), null, null);
        }
        catch (RuntimeException e)
        {
            return failedResolving(fqn, e);
        }
    }

    /** The refusal for a runtime failure while resolving {@code fqn}. */
    private static FormEditorAddress failedResolving(String fqn, RuntimeException e)
    {
        String ready = FormValidationException.jsonOf(e);
        if (ready != null)
        {
            return failedJson(ready);
        }
        MetadataNodeResolver.AmbiguousAddressException ambiguous =
            MetadataNodeResolver.AmbiguousAddressException.in(e);
        if (ambiguous != null)
        {
            return failed(ambiguous.getMessage());
        }
        return failed("Could not resolve form '" + fqn + "': " //$NON-NLS-1$ //$NON-NLS-2$
            + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
    }

    /**
     * The internal form path {@link FormStructureReader#resolveMdForm} resolves, parsed from a form FQN
     * whose type and forms tokens may be English or Russian, singular or plural.
     *
     * @param fqn the form FQN as the caller wrote it
     * @return the form path, or {@code null} when {@code fqn} does not have a form's shape
     */
    public static String formPathOf(String fqn)
    {
        return fqn == null ? null : FormMemberAddress.parseFormPath(MetadataTypeUtils.normalizeFqn(fqn.trim()));
    }

    /**
     * The refusal of an FQN that does not have a form's shape.
     *
     * @param fqn the FQN as the caller wrote it
     * @return the message
     */
    public static String notAFormMessage(String fqn)
    {
        return "'" + fqn + "' is not a form FQN. Address a form as " + SHAPE //$NON-NLS-1$ //$NON-NLS-2$
            + "; get_metadata_objects lists the forms an object owns."; //$NON-NLS-1$
    }

    /** What the model read keeps: the canonical address and the content's project-relative file. */
    private record Located(String fqn, String sourcePath)
    {
    }
}
