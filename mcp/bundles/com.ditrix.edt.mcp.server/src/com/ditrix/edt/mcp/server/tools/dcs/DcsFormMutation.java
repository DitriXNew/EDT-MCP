/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.hashRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListCommit.requireEditableOwner;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsReplacementGuard.replaceCatalogues;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.colorsForTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.localeUnusedNote;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.recheckAddress;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.model.Form;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.DcsFormAppearanceContent;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsMutationGuard;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter;
import com.ditrix.edt.mcp.server.utils.DcsWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;

/** Writes and verifies conditional appearance on a managed form. */
final class DcsFormMutation
{
    private DcsFormMutation() { }

    static String executeFormConditionalAppearanceWrite(WriteOperation request)
    {
        FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(request.context().project(),
            request.context().scope(), request.target().formPath(), "Form target '" + request.target().normalizedRootFqn() //$NON-NLS-1$
                + "' was not found. Verify the form FQN and retry."); //$NON-NLS-1$
        AtomicReference<FormWriteOutcome> outcome = new AtomicReference<>();
        boolean persisted = FormElementWriter.writeEditableForm(fctx,
            "DcsFormConditionalAppearanceWrite", (formModel, tx) ->
                outcome.set(commitFormAppearance(request, formModel, tx)));
        return verifyFormAppearance(request, fctx, outcome.get(), persisted);
    }

    private static FormWriteOutcome commitFormAppearance(WriteOperation request, EObject formModel, IBmTransaction tx)
    {
        requireEditableOwner(request, tx);
        if (!(formModel instanceof Form))
        {
            throw new FormValidationException(ToolResult.error("Form target '" //$NON-NLS-1$
                + request.target().normalizedRootFqn()
                + "' has no editable Form model. Re-run dcs action='get'.").toJson()); //$NON-NLS-1$
        }
        Form form = (Form)formModel;
        DcsFormAppearanceContent.Result resolved =
            DcsFormAppearanceContent.resolve(tx, form);
        if (!resolved.isSuccess())
        {
            throw new FormValidationException(
                ToolResult.error(resolved.error()).toJson());
        }
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance current =
            resolved.appearance();
        checkFormReplacement(request, current, tx);
        DcsSettingsWriter.SettingsResult planned =
            DcsSettingsWriter.planFormConditionalAppearance(
                current, request.action(), request.type(), request.address(), request.body(),
                new DcsWriter.Vocabulary(null, request.languages(), request.version(),
                    colorsForTransaction(request.context(), request.version(), tx, request.namedColors())));
        if (!planned.isSuccess())
        {
            throw new FormValidationException(ToolResult.error(planned.error()).toJson());
        }
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance value =
            planned.settings().getConditionalAppearance();
        DcsFormAppearanceContent.Result committed =
            DcsFormAppearanceContent.commit(tx, form, value);
        if (!committed.isSuccess())
        {
            throw new FormValidationException(
                ToolResult.error(committed.error()).toJson());
        }
        return new FormWriteOutcome(DcsHash.compute(committed.appearance()),
            committed.fqn());
    }

    private static void checkFormReplacement(WriteOperation request,
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance current,
        IBmTransaction tx)
    {
        String currentHash = DcsHash.compute(current);
        String hashError = hashRefusal(request.expectedHash(), current != null, currentHash, request.action(),
            request.address(), request.target().normalizedRootFqn(), request.target().kind());
        if (hashError != null)
        {
            throw new FormValidationException(ToolResult.error(hashError).toJson());
        }
        if (ACTION_REPLACE.equals(request.action()))
        {
            String refusal = DcsMutationGuard.replaceError(
                current, request.address(), replaceCatalogues(request.target().kind(), request.version(), request.languages(), null,
                    colorsForTransaction(request.context(), request.version(), tx, request.namedColors())));
            if (refusal != null)
            {
                throw new FormValidationException(ToolResult.error(refusal).toJson());
            }
        }
    }

    private static String verifyFormAppearance(WriteOperation request, FormElementWriter.FormEditContext fctx,
        FormWriteOutcome written, boolean persisted)
    {
        if (written == null)
        {
            return ToolResult.errorAfterMutation("Form conditional-appearance write committed " //$NON-NLS-1$
                + "without a model outcome for '" + request.address() //$NON-NLS-1$
                + "'. Re-run get before retrying.").toJson(); //$NON-NLS-1$
        }
        FormWriteVerification verified = FormElementWriter.readEditableForm(fctx,
            "DcsFormConditionalAppearanceVerify", (formModel, tx) -> //$NON-NLS-1$
            {
                if (!(formModel instanceof Form))
                {
                    return new FormWriteVerification(null,
                        "The committed form no longer has editable Form content."); //$NON-NLS-1$
                }
                DcsFormAppearanceContent.Result effective =
                    DcsFormAppearanceContent.resolve(tx, (Form)formModel);
                return effective.isSuccess()
                    ? new FormWriteVerification(DcsHash.compute(effective.appearance()), null)
                    : new FormWriteVerification(null, effective.error());
            });
        if (verified.error != null || !written.hash.equals(verified.hash))
        {
            return ToolResult.errorAfterMutation("DCS action committed for '" + request.address() //$NON-NLS-1$
                + "', but a post-commit read did not find the form conditional appearance that " //$NON-NLS-1$
                + "was written. " + (verified.error == null ? "" : verified.error + " ") //$NON-NLS-1$ //$NON-NLS-2$
                + "Re-run dcs action='get' before any retry.").toJson(); //$NON-NLS-1$
        }
        return exportAppearance(request, written, verified, persisted);
    }

    private static String exportAppearance(WriteOperation request, FormWriteOutcome written, FormWriteVerification verified,
        boolean persisted)
    {
        boolean appearancePersisted = written.appearanceFqn == null
            || BmTransactions.forceExportToDisk(request.context().project(), written.appearanceFqn);
        if (!persisted || !appearancePersisted)
        {
            return ToolResult.errorAfterMutation("DCS action='" + request.action() //$NON-NLS-1$
                + "' committed in EDT memory for '" + request.address() //$NON-NLS-1$
                + "', but force-export could not be scheduled for " //$NON-NLS-1$
                + (!persisted ? "Form.form" : written.appearanceFqn) //$NON-NLS-1$
                + ". Save or resync the " //$NON-NLS-1$
                + "project, then verify with dcs action='get'.").toJson(); //$NON-NLS-1$
        }
        // The appearance is an external top object of its own, and EDT's conditional-appearance checks
        // index their markers under it; removing the last rule leaves none to validate.
        request.validation().set(new ValidationScope(request.context().project().getName(),
            written.appearanceFqn == null ? List.of() : List.of(written.appearanceFqn),
            List.of(recheckAddress(request.target().normalizedRootFqn(), request.target().formPath())), null));
        return "**Action:** `" + request.action() + "`\n\n**Target:** `" + request.address() //$NON-NLS-1$ //$NON-NLS-2$
            + "`\n\n**Hash:** `" + verified.hash //$NON-NLS-1$
            + "`\n\n**Form.form export scheduled:** `true`\n\n**Applied:** " //$NON-NLS-1$
            + (plannedActionLabel(request.action())) + localeUnusedNote(request.context(), request.languages());
    }
    private static String plannedActionLabel(String action)
    {
        return "conditionalAppearance (" + action + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final class FormWriteOutcome
    {
        final String hash;
        final String appearanceFqn;

        FormWriteOutcome(String hash, String appearanceFqn)
        {
            this.hash = hash;
            this.appearanceFqn = appearanceFqn;
        }
    }

    private static final class FormWriteVerification
    {
        final String hash;
        final String error;

        FormWriteVerification(String hash, String error)
        {
            this.hash = hash;
            this.error = error;
        }
    }
}
