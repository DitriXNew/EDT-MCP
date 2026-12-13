/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putBlockingReferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DeleteWrite;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval.FolderRemoval;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormObjectContent.FormContentSummary;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FormObjectWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/** Deletes an owned form, clears owner references and schedules removal of the folder. */
public final class FormObjectDelete
{
    private final DeleteMetadataService service;

    public FormObjectDelete(DeleteMetadataService service)
    {
        this.service = service;
    }

    /**
     * The owned-FORM branch's authorization step, the twin of {@link #gateFormMemberDelete}: the
     * prompt is built from what the form's content ACTUALLY holds, read before this is called. A
     * constant "1" understated every form delete - the user authorized one element while the whole
     * {@code Form.form} (its items, attributes, columns and commands) went with it, which is exactly
     * what issue #331's acceptance criteria ask the prompt to say.
     *
     * @param normFqn the normalized form FQN being deleted
     * @param content what the form's content model holds
     * @param write this branch's mutation
     * @return the mutation's result, or the refusal error
     */
    public String gateFormObjectDelete(String normFqn, FormContentSummary content, DeleteWrite write)
    {
        return service.deleteWithConsent(new ConsentPreview("Delete form", //$NON-NLS-1$
            "Removes the form and its content" //$NON-NLS-1$
                + (content.isEmpty() ? "" : " (" + content.describe() + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + content.truncationNote()
                + " from the owner, clearing any default-form setting " //$NON-NLS-1$
                + "that pointed at it. Call confirm=false first to see the details.", //$NON-NLS-1$
            1 + content.total(), Collections.singletonList(normFqn)), write);
    }

    // ==================== FORM object (owned BasicForm, symmetric with create) ====================

    /**
     * Deletes an OWNED form OBJECT addressed by a 4-part form FQN ({@code Type.Object.Form.FormName}) -
     * the symmetric counterpart of {@code create_metadata}'s {@link FormObjectWriter#createForm}. An
     * owned form is not a top object (it lives on its owner's {@code forms} collection), so the
     * md-refactoring service cannot see it; it is removed directly by re-fetching the owner inside a
     * write transaction, detaching the content {@code Form} top object (the store created at attach), and
     * removing the {@code BasicForm} from the {@code forms} collection while clearing any default-form
     * reference the owner held to it (so no dangling {@code defaultObjectForm} / {@code defaultListForm}
     * ref is left behind). Two-phase like the rest of the tool: {@code confirm=false} previews (no
     * mutation), {@code confirm=true} removes it and force-exports the owner {@code .mdo}.
     */
    String deleteFormObject(DeleteProject ctx, String normFqn,
        FormElementWriter.FormObjectRef ref, boolean confirm)
    {
        IProject project = ctx.project;

        // Reuse create_metadata's owner + owned-form resolution so create/delete address the SAME object. The
        // resolver expects the 'forms' shape: Type.Object.forms.FormName (FormMemberAddress owns it).
        String formPath = ref.formPath();
        OwnedFormTarget target;
        try
        {
            target = DeleteProject.readPreparation(project, () -> resolveOwnedForm(project, ctx.preparationScope.get(), formPath, ref));
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (target.error != null) return target.error;

        if (!confirm)
        {
            // The SAME content read the consent prompt uses, so the two phases cannot disagree: the
            // prompt counted the content and told the caller to run confirm=false for the details,
            // while this branch still answered with the BasicForm alone (issue #295 review).
            FormContentSummary content = FormObjectContent.readFormObjectContent(target.context);
            List<Map<String, Object>> removed = new ArrayList<>();
            removed.add(FormObjectContent.formItem(ref.formName, target.kind));
            removed.addAll(content.elements);
            // blocking is hardcoded false: an owned form is removed by cascade (not through the
            // md-refactoring service), so unlike top-object previews NO incoming-reference scan
            // runs here — the message says so to keep the preview honest (deep scan is follow-up).
            ToolResult preview = ToolResult.success()
                .put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW)
                .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
                .put(DeleteMetadataService.KEY_REFACTORING_TITLE, "Delete form " + ref.formName) //$NON-NLS-1$
                .put(DeleteMetadataService.KEY_ITEMS, removed)
                .put(DeleteMetadataService.KEY_BLOCKING, false);
            return putBlockingReferences(preview, Collections.emptyList())
                .put(McpKeys.MESSAGE, "Preview: deleting form '" + ref.formName + "' from " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                    + " would remove the form and its content Form.form" //$NON-NLS-1$
                    + (content.isEmpty() ? "" : " (" + content.describe() + ", listed above)") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + content.truncationNote()
                    + ". Cross-references to it " //$NON-NLS-1$
                    + "(a default-form setting) are cleared on the owner. Note: incoming references " //$NON-NLS-1$
                    + "from OTHER top objects (e.g. BSL code opening this form by name) are NOT " //$NON-NLS-1$
                    + "checked for owned forms — verify with find_references if unsure. " //$NON-NLS-1$
                    + "Call confirm=true to apply.") //$NON-NLS-1$
                .toJson();
        }

        // The authorization point: the whole mutation below is the callback, so nothing this branch
        // writes can run without ALLOW - the guarantee is structural, not a matter of statement order
        // (issue #331 review). The form is resolved and its content is READ first, so the prompt names
        // what is really removed; this is the LAST check before the write, outside any transaction.
        return gateFormObjectDelete(normFqn, FormObjectContent.readFormObjectContent(target.context),
            () -> performFormObjectDelete(project, normFqn, ref, target));
    }

    /**
     * Applies the owned-form delete: the BM write transaction, the owner force-export and the physical
     * removal of the form's resource folder, ending in the success payload. Extracted so the WHOLE
     * mutation is the callback {@link DeleteMetadataService#deleteWithConsent} invokes - previously the gate was consulted
     * with an empty callback and the real work sat below it, which left the "nothing is written
     * without ALLOW" guarantee true only by the order of statements (issue #331 review).
     *
     * <p>Call only after consent was granted.</p>
     *
     * @param project the owning EDT project
     * @param normFqn the normalized form FQN being deleted
     * @param ref the parsed form-object ref
     * @param mdForm the resolved MD form
     * @return the tool's JSON result
     */
    private static OwnedFormTarget resolveOwnedForm(IProject project, MetadataScope current, String formPath,
        FormElementWriter.FormObjectRef ref)
    {
        MdObject mdForm = FormStructureReader.resolveMdForm(current, formPath);
        if (mdForm == null) return new OwnedFormTarget(null, null, null, null, null, null,
            formObjectNotFoundError(current, ref));
        if (!(mdForm instanceof IBmObject)) return new OwnedFormTarget(null, null, null, null, null, null,
            ToolResult.error("Form is not a BM object").toJson());
        EObject owner = mdForm.eContainer();
        // The .mdo that registers the form. Every form owner is a top object (an EDS DimensionTable
        // too: DT.mdo), so this is the DIRECT owner's FQN, and the folder cleanup's presence check
        // (formPresenceInModel -> getTopObjectByFqn) reads the direct owner's forms, not an ancestor's.
        String exportFqn = owner == null ? ref.ownerFqn() : FormObjectWriter.exportFqnOf(owner);
        // A nested owner's folder is built from the model's own address, not the caller's spelling.
        String nestedOwner = ref.isNested() && owner instanceof MdObject
            ? MetadataNodeResolver.addressOf((MdObject)owner) : null;
        return new OwnedFormTarget(FormElementWriter.editContextFor(project, mdForm),
            mdForm.eClass().getName(), exportFqn, mdForm.getName(),
            owner instanceof MdObject ? ((MdObject)owner).getName() : null, nestedOwner, null);
    }

    private record OwnedFormTarget(FormElementWriter.FormEditContext context, String kind,
        String ownerFqn, String formName, String ownerName, String nestedOwnerAddress, String error) { }

    private String performFormObjectDelete(IProject project, String normFqn,
        FormElementWriter.FormObjectRef ref, OwnedFormTarget target)
    {
        final String ownerFqn = target.ownerFqn;
        final String formNameOnDisk = resolvedName(target.formName, ref.formName);
        final String ownerNameOnDisk = resolvedName(target.ownerName, ref.ownerName);
        try
        {
            FormElementWriter.writeMdForm(target.context, "DeleteFormObject", //$NON-NLS-1$
                FormObjectDelete::removeFormObjectInTx);
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Log.error("Error deleting form object", e); //$NON-NLS-1$
            return ToolResult.error("Failed to delete form: " + DeleteMetadataService.failureMessage(e)).toJson(); //$NON-NLS-1$
        }

        // The form is out of the model at this point; an owner FQN we could not name only costs
        // the submission, not the fact that this project was written in (#408).
        WriteScope.recordWrite(project);
        boolean persisted = ownerFqn != null && !ownerFqn.isEmpty()
            && BmTransactions.forceExportToDisk(project, ownerFqn);

        // The BM-model delete + owner force-export drop the <forms> entry from the owner .mdo, but the
        // form's own resource folder on disk (src/<TypeDir>/<Owner>/Forms/<FormName>/, holding Form.form
        // and any sub-files) is NOT touched by the export - it would survive as an orphan that still
        // resolves the form FQN ("no editable content model") and clutters a fresh checkout / XML import.
        // Remove it physically through the workspace API (best-effort: never fail the delete the model
        // already committed). Only this EXACT form folder is removed, never the parent Forms/ (siblings)
        // or the owner folder. The path is built from the RESOLVED names captured above.
        //
        // NOT on this thread (#763): this runs on the UI thread, inside the syncExec a job worker posted,
        // and the workbench lets such a runnable be granted the workspace lock on that worker's behalf and
        // run other threads' pending syncExecs while it waits. A workspace delete started here was caught
        // with another operation ending under it ("Illegal attempt to modify an immutable tree"
        // mid-DeleteVisitor). A workspace job does the delete instead, and awaitDiskExport reports it. The
        // job is scheduled HERE, not by awaitDiskExport, because a call that timed out never reaches it
        // while its UI work still commits the model delete - the folder must go either way.
        String folderRel = target.nestedOwnerAddress != null
            ? MetadataPathResolver.resolveFormFolderPath(target.nestedOwnerAddress + ".forms." + formNameOnDisk) //$NON-NLS-1$
            : FormFolderRemoval.formResourceFolderPathOrLog(ref.ownerType, ownerNameOnDisk, formNameOnDisk);
        FolderRemoval removal = folderRel == null ? null
            : service.formFolderCleanup.start(project, folderRel, ownerFqn, formNameOnDisk);

        return deletedFormResult(normFqn, ref, persisted, folderRel, removal);
    }

    private static String resolvedName(String resolved, String requested)
    {
        return resolved == null || resolved.isEmpty() ? requested : resolved;
    }

    private static String deletedFormResult(String normFqn, FormElementWriter.FormObjectRef ref,
        boolean persisted, String folderRel, FolderRemoval removal)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(McpKeys.MESSAGE, "Deleted form '" + ref.formName + "' from " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
                + (persisted ? " and persisted to disk." //$NON-NLS-1$
                    : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                        + "it).") //$NON-NLS-1$
                + (folderRel == null
                    ? FormFolderRemoval.folderCleanupMessage(FormFolderRemoval.ResourceCleanup.FAILED) : "")); //$NON-NLS-1$
        if (folderRel != null)
        {
            result.put(FormFolderRemoval.KEY_FORM_FOLDER, folderRel);
            if (removal != null)
            {
                result.put(FormFolderRemoval.KEY_FORM_FOLDER_REMOVAL, removal.toJson());
            }
        }
        return result.toJson();
    }

    /**
     * Builds the "form object not found" error for {@link #deleteFormObject}: distinguishes a missing
     * owner from a missing form (the form lookup failed) for a sharper message. Pure message selection,
     * no mutation.
     */
    private static String formObjectNotFoundError(MetadataScope scope, FormElementWriter.FormObjectRef ref)
    {
        // Distinguish a missing owner from a missing form for a sharper message.
        MdObject owner = ref.isNested()
            ? MetadataNodeResolver.resolveUniqueAddress(scope, ref.ownerFqn(), false)
            : scope.findObject(ref.ownerType, ref.ownerName);
        if (owner == null)
        {
            return ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.isNested()
                    ? "External data source members cannot be listed by get_metadata_objects; use " //$NON-NLS-1$
                        + "get_metadata_details on the data source to see its tables and cubes." //$NON-NLS-1$
                    : "Use get_metadata_objects to list available objects.") //$NON-NLS-1$
                + DeleteProject.readPreparation(scope.project(), () -> scope.addressingHint(ref.ownerFqn()))).toJson();
        }
        return ToolResult.error("Form '" + ref.formName + "' not found on " + ref.ownerFqn() //$NON-NLS-1$ //$NON-NLS-2$
            + ". Use get_metadata_details to list the object's forms.").toJson(); //$NON-NLS-1$
    }

    /**
     * The {@code confirm=true} write-transaction body for {@link #deleteFormObject}: detaches the
     * content {@code Form} top object, clears any default-form reference the owner held to this form,
     * and removes the MD-form from the owner's {@code forms} containment list. Runs inside the BM write
     * transaction supplied by {@link FormElementWriter#writeMdForm}.
     */
    private static void removeFormObjectInTx(EObject txMdForm, IBmTransaction tx)
    {
        EObject owner = txMdForm.eContainer();
        // Detach the content Form top object (the BM store the attach created) before removing the
        // MD-form, so no store-less top object is left orphaned in the namespace.
        EObject content = FormElementWriter.getEditableForm(txMdForm);
        if (content instanceof IBmObject)
        {
            tx.detachTopObject((IBmObject)content);
        }
        // Clear any single-valued default-form reference on the owner that points at this form
        // (defaultObjectForm / defaultListForm / ...), so removing the form leaves no dangling ref.
        if (owner != null)
        {
            clearReferencesTo(owner, txMdForm);
        }
        // Remove the MD-form from the owner's 'forms' containment list.
        EcoreUtil.remove(txMdForm);
    }

    /**
     * Nulls out every single-valued (non-containment) reference on {@code holder} whose value is
     * {@code target}. For a form owner these are the {@code defaultObjectForm} / {@code defaultListForm}
     * / {@code defaultChoiceForm} / ... settings - all declared on the direct owner pointing at one of
     * its own {@code BasicForm}s - so checking the owner's own features is sufficient to avoid a dangling
     * reference once the form is removed. Containment / many-valued references (the {@code forms} list
     * itself) are left to {@link EcoreUtil#remove}.
     */
    private static void clearReferencesTo(EObject holder, EObject target)
    {
        for (EReference reference : holder.eClass().getEAllReferences())
        {
            if (reference.isContainment() || reference.isMany() || !reference.isChangeable())
            {
                continue;
            }
            if (holder.eGet(reference) == target)
            {
                holder.eUnset(reference);
            }
        }
    }
}
