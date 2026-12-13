/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.deleteAttributeInTx;
import static com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.readAttributeDeletePreview;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteRequest.platformVersionOf;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedMembers;

import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.AbstractFormAttribute;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.AttributeDeleteOutcome;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DeleteWrite;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.FormAttributeDeleter;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.FormDeletePreview;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.FormDataPathUsage;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Resolves and previews one form member, checks the authorized scope and applies the edit. */
public final class FormMemberDelete
{
    private final DeleteMetadataService service;

    public FormMemberDelete(DeleteMetadataService service)
    {
        this.service = service;
    }

    /** Deletes one form member; attributes/columns also use EDT's designer deletion service. */
    String deleteFormMember(DeleteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean confirm, String expectedHash)
    {
        final boolean handler = FormKindTokens.isHandlerToken(ref.kindToken);
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, ref.formPath,
                "Form not found for '" + normFqn + "'. Address a form member as " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name' " //$NON-NLS-1$
                    + "(Kind = Attribute / Command / Parameter / Field / Button / Group / " //$NON-NLS-1$
                    + "Decoration / Table / Column ('...Attribute.A.Column.Name' or " //$NON-NLS-1$
                    + "'...Attribute.A.Column.TabularSection.Name') / " //$NON-NLS-1$
                    + "Handler)."); //$NON-NLS-1$
            // The #343 advice may quote a corrected handler address, and whether the corrected
            // owner really carries that event is a question only the platform type can answer.
            final Version version = platformVersionOf(ctx);
            if (!confirm)
            {
                return buildFormDeletePreview(fctx, normFqn, ref, handler, version);
            }
            // Resolve and read the real preview BEFORE asking: a typo must answer "not found"
            // without ever raising a destructive dialog, and the prompt must list what will actually
            // be removed. The gate is the LAST check before the write, and runs outside any
            // transaction because it may block on a UI dialog (issue #331 / #295 review).
            FormDeletePreview data = readFormDeletePreview(fctx, ref, handler, normFqn, version);
            if (!data.found)
            {
                return FormMemberTarget.formMemberNotFound(ref, handler, data.kindAdvice);
            }
            // Resolved BEFORE the gate: an unavailable platform service must refuse, not ask the user
            // to authorize a delete that cannot run.
            final FormAttributeDeleter attributeDeleter = attributeDeleterFor(data, normFqn);
            final List<String> authorizedScope = data.scope;
            return gateFormMemberDelete(normFqn, ref, handler, data, expectedHash,
                () -> performFormDelete(fctx, normFqn, ref, handler, version, attributeDeleter,
                    authorizedScope));
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Log.error("Error deleting form member", e); //$NON-NLS-1$
            return ToolResult.error("Failed to delete form member: " + DeleteMetadataService.failureMessage(e)).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * The FORM-MEMBER branch's authorization step: builds the prompt from what the preview actually
     * found and hands the branch's write to {@link DeleteMetadataService#deleteWithConsent}. Package-private and taking the
     * write as a parameter so a unit test can drive THIS branch's prompt and refusal without an EDT
     * context; that the branch REACHES this step - and that no branch reaches a write without it - is
     * pinned separately by {@code DeleteMetadataConsentSinglePointRatchetTest} (issue #331).
     *
     * @param normFqn the normalized FQN being deleted
     * @param ref the parsed form-member ref
     * @param handler whether the FQN addresses an event handler
     * @param data what the read preview found
     * @param write this branch's mutation
     * @return the mutation's result, or the refusal error
     */
    public String gateFormMemberDelete(String normFqn, FormElementWriter.FormMemberRef ref, boolean handler,
        FormDeletePreview data, String expectedHash, DeleteWrite write)
    {
        if (data.scope != null && expectedHash != null && !expectedHash.isBlank()
            && !ContentHash.matches(data.scopeSignature(normFqn), expectedHash))
        {
            return ToolResult.error("The form changed since the preview: expectedHash for '" + normFqn //$NON-NLS-1$
                + "' does not match its current deletion scope. Nothing was changed - run delete_metadata " //$NON-NLS-1$
                + "with confirm=false again, then pass its new contentHash as expectedHash with confirm=true.") //$NON-NLS-1$
                .toJson();
        }
        // The breakdown is DERIVED from what the walk actually found, not a fixed phrase naming the
        // kinds the walk used to follow: the prompt named "nested items, attribute columns" while an
        // event handler and a command's action went along unmentioned (issue #295 review).
        ConsentPreview preview = new ConsentPreview(
            handler ? "Delete form event handler" : "Delete form member", //$NON-NLS-1$ //$NON-NLS-2$
            (data.descendants.isEmpty()
                ? "Removes it from " + ref.formPath + '.' //$NON-NLS-1$
                : "Removes it and its " + data.descendants.size() //$NON-NLS-1$
                    + " contained member(s) (" + data.describeDescendants() + ")" //$NON-NLS-1$ //$NON-NLS-2$
                    + data.truncationNote() + " from " + ref.formPath + '.') //$NON-NLS-1$
                + data.boundItemsSentence(),
            1 + data.descendants.size() + data.removedAlongCount(), Collections.singletonList(normFqn));
        return service.deleteWithConsent(preview, write);
    }

    /**
     * Reads what a form delete would remove, inside a READ transaction: the target's type and, for a
     * non-handler, every contained descendant (items subtree AND attribute columns). Shared by the
     * {@code confirm=false} preview and by the consent prompt, so the dialog lists exactly what the
     * preview promised - and so a typo answers "not found" without ever raising a destructive dialog
     * (issue #295 review).
     *
     * @param fctx the resolved form edit context
     * @param ref the parsed form-member ref
     * @param handler whether the FQN addresses an event handler
     * @return the preview data; {@code found} is false when the target does not exist
     */
    private FormDeletePreview readFormDeletePreview(FormElementWriter.FormEditContext fctx,
        FormElementWriter.FormMemberRef ref, boolean handler, String normFqn, Version version)
    {
        return FormElementWriter.readEditableForm(fctx, "DeleteFormMemberPreview", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject target = FormMemberTarget.resolveFormTarget(formModel, ref, handler);
                if (target == null)
                {
                    FormDeletePreview miss = new FormDeletePreview(); // found stays false
                    // The advice must be read HERE: the model is tx-bound and must not escape.
                    miss.kindAdvice = FormMemberTarget.formTargetAdvice(formModel, ref, handler, normFqn, version);
                    return miss;
                }
                FormDeletePreview d = new FormDeletePreview();
                d.found = true;
                d.type = target.eClass().getName();
                if (!handler)
                {
                    d.truncated = collectRemovedMembers(target, d.descendants);
                }
                if (!handler && target instanceof AbstractFormAttribute)
                {
                    readAttributeDeletePreview(formModel, target, requireAttributeDeleter(normFqn), d);
                }
                return d;
            });
    }

    private String buildFormDeletePreview(FormElementWriter.FormEditContext fctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean handler, Version version)
    {
        FormDeletePreview data = readFormDeletePreview(fctx, ref, handler, normFqn, version);
        return FormDeleteResult.formDeletePreviewResult(normFqn, ref, handler, data);
    }

    /**
     * Delete inside a WRITE transaction, then export. A form attribute or column goes through EDT's
     * form-attribute service ({@code attributeDeleter}), which also removes the items bound to it and
     * unbinds the ones whose path no longer resolves - the designer's delete; any other member is
     * removed directly, with the symmetric form-binding cleanup. {@code authorizedScope} is what the
     * consent covered ({@link FormDeletePreview#scope}); an attribute delete whose scope differs now
     * is refused before anything changes.
     */
    public String performFormDelete(FormElementWriter.FormEditContext fctx, String normFqn,
        FormElementWriter.FormMemberRef ref, boolean handler, Version version,
        FormAttributeDeleter attributeDeleter, List<String> authorizedScope)
    {
        final String[] capturedType = new String[1];
        final AttributeDeleteOutcome[] outcome = new AttributeDeleteOutcome[1];
        // An attribute delete commits through the global editing context, as the designer's does, so
        // EDT's own save also deletes the file of an extInfo object it detaches.
        boolean persisted = FormElementWriter.writeEditableForm(fctx, "DeleteFormMember", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject target = FormMemberTarget.resolveFormTarget(formModel, ref, handler);
                if (target == null)
                {
                    // Thrown (not flagged): rolls the unchanged tx back and skips the export.
                    throw new FormValidationException(FormMemberTarget.formMemberNotFound(ref, handler,
                        FormMemberTarget.formTargetAdvice(formModel, ref, handler, normFqn, version)));
                }
                capturedType[0] = target.eClass().getName();
                if (!handler && target instanceof AbstractFormAttribute)
                {
                    // The deleter was resolved before the gate for an attribute PREVIEW; a target that
                    // only turned into an attribute since then is refused rather than half-handled.
                    if (attributeDeleter == null)
                    {
                        throw new FormValidationException(attributeServiceUnavailable(normFqn));
                    }
                    outcome[0] = deleteAttributeInTx(formModel, target, tx, attributeDeleter, normFqn,
                        authorizedScope);
                    return;
                }
                // Items are containments, so removing a Group/Table cascades its contained subtree.
                // The writer also prunes dynamic-list UseAlways paths no remaining item references.
                FormDataPathUsage.removeFormMember(formModel, target);
            }, attributeDeleter != null);

        return FormDeleteResult.formDeleteResult(normFqn, ref, handler, capturedType[0], outcome[0], persisted);
    }

    /**
     * The deleter for an attribute target, resolved inside the preview read; refuses when EDT's
     * delete is unavailable - there is no own predictor or remover to fall back to. The refusal is
     * logged through {@link Refusals}: the reflection or injection failure behind it was already
     * logged at ERROR where {@code EdtServices} caught it.
     *
     * @param normFqn the normalized FQN being deleted
     * @return the deleter
     * @throws FormValidationException carrying the refusal when it is unavailable
     */
    public FormAttributeDeleter requireAttributeDeleter(String normFqn)
    {
        FormAttributeDeleter deleter = service.formAttributeDeleters.get();
        if (deleter == null)
        {
            FormValidationException refusal = new FormValidationException(attributeServiceUnavailable(normFqn));
            Refusals.log("delete_metadata: EDT's form-attribute delete is unavailable", refusal); //$NON-NLS-1$
            throw refusal;
        }
        return deleter;
    }

    /**
     * The deleter for a confirmed attribute delete, resolved before the consent gate; {@code null}
     * for a member that is not an attribute (it never needs the service).
     *
     * @param data what the preview read found
     * @param normFqn the normalized FQN being deleted
     * @return the deleter, or {@code null} for a non-attribute member
     * @throws FormValidationException carrying the refusal when the platform service is unavailable
     */
    public FormAttributeDeleter attributeDeleterFor(FormDeletePreview data, String normFqn)
    {
        if (!data.attribute)
        {
            return null;
        }
        return data.deleter != null ? data.deleter : requireAttributeDeleter(normFqn);
    }

    /** The refusal when EDT's form-attribute service cannot be reached. */
    public static String attributeServiceUnavailable(String normFqn)
    {
        return ToolResult.error("Cannot delete form attribute '" + normFqn + "': EDT's form-attribute " //$NON-NLS-1$ //$NON-NLS-2$
            + "service (the designer's delete, which also removes the items bound to the attribute) " //$NON-NLS-1$
            + "is unavailable, so nothing was changed. Wait for the form bundle to start (get_server_status) " //$NON-NLS-1$
            + "and retry, or delete the attribute in the EDT form editor.").toJson(); //$NON-NLS-1$
    }
}
