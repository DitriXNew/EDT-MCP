/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.hashRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListCommit.commitList;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListVerification.verifyList;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.NAME;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.colorsForTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.configurationInTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.typesForTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.vendorSupportRefusal;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.tools.dcs.DcsListCommit.DynamicWriteOutcome;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com.ditrix.edt.mcp.server.utils.MetadataBatchValidation;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DcsDynamicListWriter;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsWriter;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;

/** Preflights a dynamic list edit and requests conversion only when necessary. */
final class DcsListMutation
{
    private DcsListMutation() { }

    static String executeDynamicListWrite(WriteOperation request)
    {
        FormElementWriter.FormMemberRef ref = request.target().formMemberRef();
        FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(request.context().project(),
            request.context().scope(), ref.formPath, "Form for dynamic-list target '" //$NON-NLS-1$
                + request.target().normalizedRootFqn() + "' was not found. Verify the form FQN and retry."); //$NON-NLS-1$

        String verdict = FormElementWriter.readEditableForm(fctx, "DcsDynamicListPreflight", //$NON-NLS-1$
            (formModel, tx) -> preflightList(request, formModel, tx, ref));
        if (verdict != null && !verdict.isEmpty())
        {
            return verdict;
        }
        QueryWriteValidation.Batch queryValidation = QueryWriteValidation.validate(request.context().project(),
            QueryWriteValidation.dynamicList(request.type(), request.body()));
        if (queryValidation.errorJson() != null) return queryValidation.errorJson();

        if (verdict == null)
        {
            String refusal = requestConversion(request);
            if (refusal != null) return refusal;
        }

        AtomicReference<DynamicWriteOutcome> outcome = new AtomicReference<>();
        boolean formPersisted = FormElementWriter.writeEditableForm(fctx, "DcsDynamicListWrite", //$NON-NLS-1$
            (formModel, tx) -> outcome.set(commitList(request, formModel, tx, ref)));
        return verifyList(request, fctx, ref, outcome.get(), formPersisted, queryValidation);
    }

    private static String preflightList(WriteOperation request, EObject formModel, IBmTransaction tx, FormElementWriter.FormMemberRef ref)
    {
        EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
        if (member == null)
        {
            return ToolResult.error("Form attribute '" + request.target().normalizedRootFqn() //$NON-NLS-1$
                + "' was not found. Re-run dcs action='get' and copy the current FQN.").toJson(); //$NON-NLS-1$
        }
        DynamicListExtInfo extInfo = dynamicListExtInfo(member);
        // Read-before-write is refused here too, ahead of the query check and the consent
        // window; the write transaction below repeats it against the state it commits on.
        String readFirst = extInfo == null ? null : hashRefusal(request.expectedHash(), true,
            DcsHash.compute(extInfo), request.action(), request.address(), request.target().normalizedRootFqn(), request.target().kind());
        if (readFirst != null)
        {
            // A vendor-locked owner refuses every write, read or not, so that refusal wins.
            String locked = vendorSupportRefusal(tx, request.context(), request.target(), request.address());
            return ToolResult.error(locked != null ? locked : readFirst).toJson();
        }
        DcsDynamicListWriter.Result planned = planList(request, extInfo, tx);
        if (!planned.isSuccess())
        {
            return dynamicPlanError(planned);
        }
        if (extInfo == null && !planned.plan().canConvertPlainAttribute())
        {
            return ToolResult.error("Form attribute '" + request.target().normalizedRootFqn() //$NON-NLS-1$
                + "' is not a dynamic list. Include a non-empty 'queryText' or 'mainTable' " //$NON-NLS-1$
                + "in a type='dynamicList' body to request the guarded conversion.").toJson(); //$NON-NLS-1$
        }
        if (!planned.plan().canConvertPlainAttribute())
        {
            return ""; //$NON-NLS-1$
        }
        return MetadataBatchValidation.dynamicListRetypeVerdict(configurationInTransaction(request.context(), tx), request.version(),
            formModel, member, planned.plan().mainTable());
    }

    static DcsDynamicListWriter.Result planList(WriteOperation request, DynamicListExtInfo extInfo, IBmTransaction tx)
    {
        return DcsDynamicListWriter.plan(extInfo, request.action(), request.type(), request.address(), request.body(),
            new DcsWriter.Vocabulary(typesForTransaction(request.context(), request.version(), tx, request.typeResolver()),
                request.languages(), request.version(),
                colorsForTransaction(request.context(), request.version(), tx, request.namedColors())));
    }

    private static String requestConversion(WriteOperation request)
    {
        ConsentPreview preview = new ConsentPreview(
            "Convert a form attribute into a dynamic list", //$NON-NLS-1$
            "This replaces the attribute's data type with DynamicList. Any value the form held " //$NON-NLS-1$
                + "through it is dropped on the next database update.", //$NON-NLS-1$
            1, List.of(request.target().normalizedRootFqn()));
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME, preview);
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(
                DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        return null;
    }

    static DynamicListExtInfo dynamicListExtInfo(EObject member)
    {
        if (member == null || member.eClass().getEStructuralFeature("extInfo") == null) //$NON-NLS-1$
        {
            return null;
        }
        Object value = member.eGet(member.eClass().getEStructuralFeature("extInfo")); //$NON-NLS-1$
        return value instanceof DynamicListExtInfo ? (DynamicListExtInfo)value : null;
    }

    static String dynamicPlanError(DcsDynamicListWriter.Result result)
    {
        return result.isErrorJson() ? result.error() : ToolResult.error(result.error()).toJson();
    }
}
