/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsListMutation.dynamicListExtInfo;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.localeUnusedNote;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.dynamicListValidationObjects;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.recheckAddress;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.tools.dcs.DcsListCommit.DynamicWriteOutcome;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsModelComparison;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;

/** Verifies the committed dynamic list before export and validation. */
final class DcsListVerification
{
    private DcsListVerification() { }

    static String verifyList(WriteOperation request, FormElementWriter.FormEditContext fctx, FormElementWriter.FormMemberRef ref,
        DynamicWriteOutcome written, boolean formPersisted, QueryWriteValidation.Batch queryValidation)
    {
        if (written == null)
        {
            return ToolResult.errorAfterMutation(
                "DCS dynamic-list write committed without a model outcome for '" //$NON-NLS-1$
                + request.address() + "'. Applied is withheld; re-run get before retrying.").toJson(); //$NON-NLS-1$
        }
        DynamicWriteVerification verified = FormElementWriter.readEditableForm(fctx,
            "DcsDynamicListVerify", (formModel, tx) -> //$NON-NLS-1$
            {
                EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
                DynamicListExtInfo effective = member == null ? null : dynamicListExtInfo(member);
                String error = dynamicCommitVerificationError(written.modelSnapshot,
                    effective, request.address().toString());
                return new DynamicWriteVerification(effective == null ? null
                    : DcsHash.compute(effective), error);
            });
        if (verified.error != null)
        {
            return ToolResult.errorAfterMutation(verified.error).toJson();
        }
        return exportList(request, ref, written, verified, formPersisted, queryValidation);
    }

    private static String exportList(WriteOperation request, FormElementWriter.FormMemberRef ref, DynamicWriteOutcome written,
        DynamicWriteVerification verified, boolean formPersisted, QueryWriteValidation.Batch queryValidation)
    {
        boolean settingsPersisted = written.settingsFqn == null
            || BmTransactions.forceExportToDisk(request.context().project(), written.settingsFqn);
        if (!formPersisted || !settingsPersisted)
        {
            return ToolResult.errorAfterMutation("DCS action='" + request.action()
                + "' committed in EDT memory for '" //$NON-NLS-1$ //$NON-NLS-2$
                + request.address() + "', but force-export could not be scheduled for " //$NON-NLS-1$
                + (!formPersisted ? "Form.form" : written.settingsFqn) //$NON-NLS-1$
                + ". Save or resync the project, then verify with dcs action='get'.").toJson(); //$NON-NLS-1$
        }
        // A dynamic list's query, fields and main table live in the content form's top object, and EDT
        // indexes markers per top object only, so the form's markers are the finest slice that holds
        // the list's problems; its settings are a top object of their own.
        request.validation().set(new ValidationScope(request.context().project().getName(),
            dynamicListValidationObjects(request.target().exportTargets(), written.formContentFqn,
                written.liveSettingsFqn != null ? written.liveSettingsFqn : written.settingsFqn),
            List.of(recheckAddress(request.target().normalizedRootFqn(), ref.formPath)), "A dynamic list is validated with the form that holds it, so these " //$NON-NLS-1$
                + "are the markers of that form and of the list settings.")); //$NON-NLS-1$
        return "**Action:** `" + request.action() + "`\n\n**Target:** `" + request.address() //$NON-NLS-1$ //$NON-NLS-2$
            + "`\n\n**Hash:** `" + verified.modelHash //$NON-NLS-1$
            + "`\n\n**Form.form export scheduled:** `true`" //$NON-NLS-1$
            + "\n\n**ListSettings.dcss export scheduled:** `" //$NON-NLS-1$
            + (written.settingsFqn != null) + "`\n\n**Applied:** " //$NON-NLS-1$
            + (written.applied.isEmpty() ? "none" : String.join(", ", written.applied)) //$NON-NLS-1$ //$NON-NLS-2$
            + queryValidation.note() + localeUnusedNote(request.context(), request.languages());
    }

    static String dynamicCommitVerificationError(DynamicListExtInfo expected,
        DynamicListExtInfo actual, String address)
    {
        String difference = DcsModelComparison.firstDifference(expected, actual);
        if (difference == null)
        {
            return null;
        }
        return "DCS action committed for '" + address //$NON-NLS-1$
            + "', but a post-commit read did not find the exact dynamic-list model that was " //$NON-NLS-1$
            + "written. Applied is withheld because the response cannot prove the requested " //$NON-NLS-1$
            + "content is attached. First differing model path: " + difference //$NON-NLS-1$
            + ". Re-run dcs action='get' before any retry."; //$NON-NLS-1$
    }

    private static final class DynamicWriteVerification
    {
        final String modelHash;
        final String error;

        DynamicWriteVerification(String modelHash, String error)
        {
            this.modelHash = modelHash;
            this.error = error;
        }
    }
}
