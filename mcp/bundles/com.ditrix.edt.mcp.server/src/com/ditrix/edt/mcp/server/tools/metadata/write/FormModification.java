/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.google.gson.JsonObject;

final class FormModification
{
    private final ModifyMetadataService service;

    FormModification(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Dispatches a FORM-member FQN through the form writer, which refuses Role and membership payloads.
     */
    String dispatchFormMemberFqn(WriteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef formRef, ModifyArgs args)
    {
        return dispatchFormMember(ctx, normFqn, formRef, args.properties, args.normReport,
            args.hasRolePayload, args.hasContentPayload);
    }

    /**
     * Dispatches an EXISTING managed-form MODEL ROOT. Unlike a form member, the root has no
     * structural side channels (handler/button rebind, move/reorder, dynamic-list query), so the
     * only accepted payload is the ordinary {@code properties} list and it routes directly to the
     * shared form-property apply loop. {@code nonAssignableHint} names the form's metadata object in
     * the refusal of a property the content root does not have either.
     */
    String dispatchFormRootFqn(WriteProject ctx, String normFqn, String formRootPath,
        ModifyArgs args, String nonAssignableHint)
    {
        if (args.hasRolePayload || args.hasContentPayload)
        {
            return ToolResult.error("'" + normFqn //$NON-NLS-1$
                + "' addresses a managed FORM root, which only " //$NON-NLS-1$
                + "accepts the 'properties' payload. Role payloads and membership 'content' " //$NON-NLS-1$
                + "apply to their respective metadata objects, not " //$NON-NLS-1$
                + "to the form model root.").toJson(); //$NON-NLS-1$
        }
        return modifyFormRoot(ctx, normFqn, formRootPath, args.properties, args.normReport,
            nonAssignableHint);
    }

    /**
     * Dispatches a FORM-member FQN (item / attribute / command): the member lives on the editable Form
     * content model (a cross-model hop), not the mdclass tree, and the validation + change pipeline is
     * reused as-is. A Role payload ('rights' / 'templates' / 'roleProperties') or a membership 'content'
     * payload addressed to a FORM-member FQN is refused here, BEFORE the form dispatch: a form member is
     * neither a Role nor a membership-list owner (CommonAttribute / ExchangePlan / Catalog / Document),
     * so those siblings do not apply to it. Without this guard the form branch would apply only
     * 'properties' (or nothing) and report success while the sibling payload vanished silently. Both
     * siblings are rejected together to keep them symmetric. Extracted verbatim from
     * {@link ModifyMetadataService#executeOnUiThread}.
     */
    private String dispatchFormMember(WriteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef formRef, List<JsonObject> properties,
        MdNameNormalizer.Report normReport, boolean hasRolePayload, boolean hasContentPayload)
    {
        if (hasRolePayload || hasContentPayload)
        {
            return ToolResult.error("'" + normFqn + "' addresses a FORM member, which cannot " //$NON-NLS-1$ //$NON-NLS-2$
                + "take a Role payload ('rights' / 'templates' / 'roleProperties') or a " //$NON-NLS-1$
                + "membership 'content' payload. 'rights' / 'templates' / 'roleProperties' " //$NON-NLS-1$
                + "are valid only for a Role.<Name> FQN, and 'content' only for a " //$NON-NLS-1$
                + "CommonAttribute / ExchangePlan / Catalog / Document / Subsystem FQN. Use " //$NON-NLS-1$
                + "'properties' to change a form member.").toJson(); //$NON-NLS-1$
        }
        return modifyFormMember(ctx, normFqn, formRef, properties, normReport);
    }

    /**
     * Modifies the editable {@code form:Form} ROOT addressed by a form FQN. The MD-form has already
     * been proven to exist by the dispatch; {@link FormElementWriter#resolveForEdit} establishes the
     * canonical form-write context, and the root then uses the same validation, localized reporting,
     * one-transaction apply, normalization and content-form export as an ordinary form member.
     */
    private String modifyFormRoot(WriteProject ctx, String normFqn, String formRootPath,
        List<JsonObject> properties, MdNameNormalizer.Report normReport, String nonAssignableHint)
    {
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, formRootPath, FormModificationRoute.formRootNotFoundMessage(formRootPath));
            Version version = ctx.platformVersion();
            return new FormPropertyWrite(service).applyFormProperties(ctx, normFqn, properties, normReport, fctx, version,
                "ModifyFormRoot", formModel -> formModel, nonAssignableHint); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            String validationJson = FormValidationException.jsonOf(e);
            if (validationJson != null)
            {
                return validationJson;
            }
            Refusals.log("Error modifying form root", e); //$NON-NLS-1$
            return ToolResult.error("Failed to modify form root: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Modifies a FORM member (item / attribute / command) addressed by a form FQN. The member lives on
     * the editable Form content model (reached via the cross-model hop), so this branch resolves the
     * member there, reuses the shared {@link #prepare} validation + {@link PreparedChange} pipeline
     * (the introspector is EClass-driven, so an item's title / visible / readOnly and an attribute's
     * valueType / enums classify the same way mdclass properties do), then applies the changes inside a
     * BM write transaction and force-exports the CONTENT form to its {@code Form.form} on disk.
     *
     * <p>Validation and mutation run inside ONE BM write transaction: every property is validated
     * first and a failure throws {@link FormValidationException} (carrying a ready JSON error) BEFORE
     * any {@code eSet}, so the transaction rolls back with no partial mutation; building the change
     * values and setting them in the same transaction avoids any cross-transaction detached-object
     * concern. The member is re-navigated by name inside the transaction.</p>
     */
    private String modifyFormMember(WriteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        FormStructuralEdit edit = new FormStructuralEdit(ctx.project, ctx.scope, normFqn, ref,
            WriteProject::failureMessage);
        // A handler FQN ('...Handler.Event' at form / item level) is not a property-bag member: the only
        // supported change is REBINDING its BSL procedure ('procedure' / 'handler' property). Binding a
        // NEW event stays in create_metadata, removing it in delete_metadata; any other property on a
        // handler FQN is refused with that pointer.
        if (FormKindTokens.isHandlerToken(ref.kindToken) || ref.isItemLevel())
        {
            String procName = FormCommandBinding.handlerProcedureValue(properties);
            String rebindErr = FormCommandBinding.validateHandlerRebind(properties, procName);
            if (rebindErr != null)
            {
                return rebindErr;
            }
            return edit.rebindFormHandler(procName);
        }

        // A button's command targets a FormCommand (a form-model object, not an mdclass object), so it
        // is not introspector-assignable; a 'command' property on a Button FQN RE-POINTS it at an
        // existing form command.
        if (FormKindTokens.kindForToken(ref.kindToken) == FormElementWriter.Kind.BUTTON
            && FormStructuralEdit.hasCommandProperty(properties))
        {
            return edit.rebindButtonCommand(properties);
        }

        // A MOVE / REORDER is expressed through the 'parent' and/or 'position' properties on a form
        // ITEM (a field / group / decoration / button / table - anything in the items tree). It is a
        // structural re-parent/reorder, not an eSet property change, so it is routed to its own branch
        // (and must not be mixed with ordinary property changes in the same call).
        if (FormStructuralEdit.hasMoveProperty(properties))
        {
            return edit.moveFormItem(properties);
        }

        // A DynamicList custom query is set through 'queryText' / 'customQuery' on a form ATTRIBUTE.
        // These live on the attribute's DynamicListExtInfo - a sub-object the generic introspector does
        // not reach - so they route to their own branch that creates / configures the ext-info
        // reflectively, turning a plain form attribute into a custom-query dynamic list.
        if (DynamicListQueryRequest.matches(ref, properties))
        {
            return new DynamicListQueryEdit(service).configureDynamicListQuery(ctx, normFqn, ref, properties, normReport);
        }

        // Ordinary property modify: the remaining (non-handler, non-command, non-move) case.
        return modifyFormMemberProperties(ctx, normFqn, ref, properties, normReport);
    }

    /**
     * Modifies the ordinary (non-handler, non-command, non-move) properties of a form member, the
     * remaining case of {@link #modifyFormMember} once those three structural branches are ruled out.
     * Resolves the platform version, then validates + applies every property inside ONE BM write
     * transaction (the member is re-navigated by name inside the tx; a validation failure throws
     * {@link FormValidationException} carrying its JSON error BEFORE any {@code eSet}, so the tx rolls
     * back with no partial mutation) and force-exports the CONTENT form to disk. Extracted verbatim
     * from {@link #modifyFormMember}: the BM write transaction (apply loop + forceExport via
     * {@code writeEditableForm}) stays INLINE here, and the early-returns return the SAME JSON in the
     * SAME case.
     */
    private String modifyFormMemberProperties(WriteProject ctx, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        try
        {
            // Retyping a form ATTRIBUTE ('type' / 'valueType') is the destructive case for a form
            // member, so the order is resolve -> read/validate -> ask -> write: the form is resolved
            // first (a typo answers "form not found" without a dialog), the retype is validated against
            // the CURRENT model, and only a retype that can really be applied reaches the gate - which
            // runs outside any transaction, because it may block on a UI dialog (issue #295 review).
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(ctx.project,
                ctx.scope, ref.formPath,
                ModifyMetadataService.ERR_FORM_NOT_FOUND_PREFIX + normFqn + "'. Address a form member as " //$NON-NLS-1$
                    + "'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name' " //$NON-NLS-1$
                    + "(Kind = Attribute / Command / Parameter / Field / Button / Group / " //$NON-NLS-1$
                    + "Decoration / Table, " //$NON-NLS-1$
                    + "or Column: '...Attribute.AttrName.Column.ColName' / " //$NON-NLS-1$
                    + "'...Attribute.AttrName.Column.TabularSection.ColName')."); //$NON-NLS-1$
            // The version the type payload is built for: resolved BEFORE the gate, because the
            // pre-check validates that payload (it is the same one the write then uses).
            final Version version = ctx.platformVersion();
            // Written by the pre-check, read by the preview - in that order, which is the order
            // gateFormRetype runs them in.
            final boolean[] gateFlags = new boolean[2];
            return service.consent.gateFormRetype(
                () -> FormRetypeCheck.formRetypePreview(normFqn, ref, gateFlags[FormRetypeCheck.GATE_RETYPE],
                    gateFlags[FormRetypeCheck.GATE_EXT_INFO_LOSS]),
                () -> new FormRetypeCheck(service).formRetypePreflight(ctx, version, fctx, ref, properties, normReport,
                    gateFlags),
                () -> applyFormMemberProperties(ctx, normFqn, ref, properties, normReport, fctx,
                    version));
        }
        catch (Exception e)
        {
            // A property-validation failure carries a ready JSON error (possibly wrapped by the tx
            // runner) - surface it directly; anything else is a genuine failure.
            String validationJson = FormValidationException.jsonOf(e);
            if (validationJson != null)
            {
                return validationJson;
            }
            Refusals.log("Error modifying form member", e); //$NON-NLS-1$
            return ToolResult.error("Failed to modify form member: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Applies the validated form-member property changes: ONE BM write transaction (resolve the member,
     * validate every property, apply) plus the force-export and the success payload. Split out of
     * {@link #modifyFormMemberProperties} so the WHOLE mutation is the callback
     * {@link ModificationConsent#gateFormRetype} invokes - a destructive retype cannot be written by statement order
     * alone (issue #295 review). Throws like the code it was extracted from; the caller maps the
     * exception.
     *
     * @param ctx the resolved project context
     * @param normFqn the normalized member FQN
     * @param ref the parsed form-member ref
     * @param properties the requested property changes
     * @param normReport the name-normalization report
     * @param fctx the already-resolved form edit context
     * @param version the platform version the pre-check already validated the type payload against
     * @return the tool's JSON result
     */
    private String applyFormMemberProperties(WriteProject ctx, String normFqn, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport, FormElementWriter.FormEditContext fctx, Version version)
    {
        return new FormPropertyWrite(service).applyFormProperties(ctx, normFqn, properties, normReport, fctx, version,
            "ModifyFormMember", formModel -> //$NON-NLS-1$
            {
                EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
                if (member == null)
                {
                    // The KIND is part of the resolution (issue #343), so a member that exists under
                    // another kind is reported as exactly that, with the corrected address -
                    // otherwise "not found" contradicts what get_metadata_details lists.
                    throw new FormValidationException(ToolResult.error("Form member not found: " //$NON-NLS-1$
                        + ref.name + " (kind '" + ref.kindToken + "') on " + ref.formPath //$NON-NLS-1$ //$NON-NLS-2$
                        + FormStructuralEdit.advisedOr(FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn),
                            ". Use get_metadata_details to list the members.")).toJson()); //$NON-NLS-1$
                }
                // A form COMMAND's action is its handler member ('...Command.<Name>.Handler.Action'),
                // not a property-bag value (issue #628): its property spellings are refused with that
                // member's route instead of the bare assignable list, which read as "impossible
                // here". Decided on the RESOLVED command, so a missing form / command / wrong kind
                // keeps its own answer above; any other kind has no action, so there the same names
                // go on to the ordinary pipeline and its own assignable list.
                String actionProperty = FormCommandBinding.commandActionPropertyOf(
                    FormKindTokens.kindForToken(ref.kindToken), properties);
                if (actionProperty != null)
                {
                    throw new FormValidationException(
                        FormCommandBinding.commandActionPropertyRefusal(normFqn, actionProperty));
                }
                return member;
            }, null);
    }
}
