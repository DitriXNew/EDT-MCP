/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.refactoring.IFormRefactoringService;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RenameEditorGuard;

/** Prepares a form member rename through the EDT form refactoring service. */
final class FormRename
{
    private final MetadataRenameService service;

    FormRename(MetadataRenameService service)
    {
        this.service = service;
    }

    /**
     * Renames a FORM element (attribute / attribute column / command / field / button / group /
     * decoration / table) addressed by a form FQN, through EDT's OWN
     * {@link IFormRefactoringService} - the exact twin of the mdclass path's
     * {@code createMdObjectRenameRefactoring}. Because the result is the same {@link IRefactoring}
     * type, the preview rendering and the apply path (including the destructive-consent gate) are
     * shared verbatim with the mdclass branch; only the two mdclass-only BSL preview inputs are
     * skipped (see {@link RenamePreview#renderPreview}).
     * <p>
     * Using EDT's refactoring rather than a hand-written name write is what makes the cascade real:
     * it carries the form's internal references and the {@code Items.<Name>} / {@code Элементы.<Имя>}
     * occurrences in the form module, exactly as the designer's own rename does - and, as a side
     * effect that is EDT's and not ours, it refreshes the element's derived title. String literals
     * holding an element name are deliberately NOT rewritten - that was the issue author's explicit
     * scope call (issue #381).
     * <p>
     * Resolve and validate the named element in the editable form read. BM rebinds the element
     * on access, so EDT can initialize the refactoring after the read closes. The native
     * refactoring performs the rename in its own batch session and write transaction.
     *
     * @param project the EDT project
     * @param scope the project's metadata root (an external-objects project's forms live in its own roots)
     * @param normFqn the normalized form FQN
     * @param newName the new element name
     * @param confirm {@code false} previews, {@code true} applies
     * @param disableRequest what the caller asked to skip (see {@link RenameRequest#rename})
     * @param expectedHash the preview's optimistic-lock token
     * @param maxResults cap on the change points listed
     * @param progress the phase sink
     * @param ref the parsed form-member reference
     * @return the Markdown report, or a {@link ToolResult#error} JSON payload
     */
    String renameFormMember(IProject project, MetadataScope scope, String normFqn,
        String newName, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, FormElementWriter.FormMemberRef ref)
    {
        String ineligible = RenameFormRules.formRenameIneligibility(ref);
        if (ineligible != null)
        {
            return ToolResult.error(ineligible).toJson();
        }
        IFormRefactoringService formRefactoringService =
            EdtAccess.editors().getFormRefactoringService();
        if (formRefactoringService == null)
        {
            return ToolResult.error("IFormRefactoringService not available").toJson(); //$NON-NLS-1$
        }
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, scope,
                ref.formPath, "Form not found for '" + normFqn //$NON-NLS-1$
                    + "'. Address a form element as 'Type.Object.Form.FormName.<Kind>.Name' or " //$NON-NLS-1$
                    + "'CommonForm.FormName.<Kind>.Name' (Kind = Attribute / Command / Field / " //$NON-NLS-1$
                    + "Button / Group / Decoration / Table / Column ('...Attribute.A.Column.Name' or " //$NON-NLS-1$
                    + "'...Attribute.A.Column.TabularSection.Name'))."); //$NON-NLS-1$

            NamedElement target = FormElementWriter.readEditableForm(fctx,
                "Prepare form element rename", (formModel, tx) -> resolveFormRenameTarget(formModel, ref, normFqn, newName)); //$NON-NLS-1$

            // BM rebinds the element on access; native initialization must run outside the read.
            FormRenamePlan plan = prepareFormRename(project, formRefactoringService, target, newName, normFqn);
            if (plan.refusal != null)
            {
                return plan.refusal;
            }
            IRefactoring refactoring = plan.refactoring;
            service.control.checkCanceled();
            Collection<IRefactoring> refactorings = Collections.singletonList(refactoring);
            String lockedReferrers = ReadToolExecution.readOnHost(project, "Check form rename referrers",
                () -> RenameTargets.supportLockRefusal(normFqn, refactorings));
            if (lockedReferrers != null)
            {
                return ToolResult.error(lockedReferrers).toJson();
            }
            if (!confirm)
            {
                return service.preview.renderPreview(normFqn, newName, refactorings, maxResults,
                    Collections.emptyMap(), Collections.emptyList());
            }
            return new RenameExecution(service).performRename(project, normFqn, newName, refactorings, disableRequest, expectedHash, progress,
                "form element", plan.editors.projects()); //$NON-NLS-1$
        }
        catch (OperationCanceledException e)
        {
            throw e; // a stopped preview is not a failure of the form rename
        }
        catch (Exception e)
        {
            return formRenameFailure(e);
        }
    }

    private static String formRenameFailure(Exception e)
    {
        String ready = FormValidationException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Log.error("Error renaming form element", e); //$NON-NLS-1$
        return ToolResult.error("Failed to rename form element: " //$NON-NLS-1$
            + RenameTargets.causeMessage(e)).toJson();
    }

    private static FormValidationException missingFormMember(EObject formModel, FormElementWriter.FormMemberRef ref,
        String normFqn)
    {
        String advice = FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn);
        return new FormValidationException(ToolResult.error("Form element not found."
            + (advice == null || advice.isEmpty()
                ? " Use get_metadata_details to list the form's elements." : advice)).toJson());
    }

    private record FormRenamePlan(IRefactoring refactoring, RenameEditorGuard.Verification editors,
        String refusal)
    {
        static FormRenamePlan refused(String reason)
        {
            return new FormRenamePlan(null, null, ToolResult.error(reason).toJson());
        }
    }

    private FormRenamePlan prepareFormRename(IProject project, IFormRefactoringService formRefactoringService,
        NamedElement target, String newName, String normFqn)
    {
        IRefactoring refactoring;
        // EDT's form pass takes no monitor: a preview already stopped must not start it.
        service.control.checkCanceled();
        var planningEditors = service.verifyEditors.apply(project, List.of());
        if (planningEditors.refusal() != null)
        {
            return FormRenamePlan.refused(planningEditors.refusal());
        }
        try
        {
            refactoring = formRefactoringService.createFormRenameRefactoring(target, newName);
        }
        catch (RuntimeException failure)
        {
            Log.error("Could not prepare form rename for " + normFqn, failure); //$NON-NLS-1$
            return FormRenamePlan.refused("Could not prepare rename of form element '" + normFqn //$NON-NLS-1$
                + "'. Nothing was renamed; no cascade started. Use get_metadata_details to verify " //$NON-NLS-1$
                + "the element, then retry rename_metadata_object."); //$NON-NLS-1$
        }
        if (refactoring == null)
        {
            return FormRenamePlan.refused("EDT created no rename refactoring for '" + normFqn
                + "'. Nothing was renamed. Use get_metadata_details to verify the element, then retry.");
        }
        return new FormRenamePlan(refactoring, planningEditors, null);
    }

    private static NamedElement resolveFormRenameTarget(EObject formModel, FormElementWriter.FormMemberRef ref,
        String normFqn, String newName)
    {
        EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
        if (member == null)
        {
            throw missingFormMember(formModel, ref, normFqn);
        }
        String designerChild = RenameFormRules.designerChildRefusal(member, ref);
        if (designerChild != null)
        {
            throw new FormValidationException(ToolResult.error(designerChild).toJson());
        }
        if (!(member instanceof NamedElement))
        {
            throw new FormValidationException(ToolResult.error("Form element '" + ref.name //$NON-NLS-1$
                + "' cannot be renamed: its model type carries no renameable name.").toJson()); //$NON-NLS-1$
        }
        String duplicate = RenameFormRules.duplicateNameRefusal(formModel, member, ref, newName);
        if (duplicate != null)
        {
            throw new FormValidationException(ToolResult.error(duplicate).toJson());
        }
        return (NamedElement)member;
    }
}
