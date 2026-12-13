/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsHashChecks.hashRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListMutation.dynamicListExtInfo;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListMutation.dynamicPlanError;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsListMutation.planList;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsReplacementGuard.replaceCatalogues;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsReplacementGuard.replaceRefusal;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.colorsForTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.configurationInTransaction;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.vendorSupportRefusal;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com.ditrix.edt.mcp.server.utils.MetadataBatchValidation;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsDynamicListWriter;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsSchemaContent;
import com.ditrix.edt.mcp.server.utils.FormDynamicListErrors;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;

/** Rechecks the form member and commits the dynamic list in one transaction. */
final class DcsListCommit
{
    private DcsListCommit() { }

    static DynamicWriteOutcome commitList(WriteOperation request, EObject formModel, IBmTransaction tx,
        FormElementWriter.FormMemberRef ref)
    {
        requireEditableOwner(request, tx);
        EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
        if (member == null)
        {
            throw new FormValidationException(ToolResult.error("Form attribute '" //$NON-NLS-1$
                + request.target().normalizedRootFqn()
                + "' disappeared before the write. Re-run dcs action='get'.").toJson()); //$NON-NLS-1$
        }
        DynamicListExtInfo extInfo = dynamicListExtInfo(member);
        checkListReplacement(request, extInfo, tx);
        DcsDynamicListWriter.Result planned = planList(request, extInfo, tx);
        if (!planned.isSuccess())
        {
            throw new FormValidationException(dynamicPlanError(planned));
        }
        validateListTarget(request, tx, formModel, member, extInfo, planned);
        DcsDynamicListWriter.CommitResult committed = planned.plan().commit(formModel,
            member, extInfo, tx, configurationInTransaction(request.context(), tx), request.version());
        // The content form this transaction wrote - the one writeEditableForm exports - and the list
        // settings the list holds now, edited by this write or not: their markers are this write's.
        EObject listMember = FormMemberLookup.resolveFormMember(formModel, ref);
        DynamicListExtInfo after = listMember == null ? null : dynamicListExtInfo(listMember);
        return new DynamicWriteOutcome(committed.modelSnapshot(),
            committed.settingsFqn(), committed.applied(), DcsSchemaContent.attachedFqn(formModel),
            after == null ? null : DcsSchemaContent.attachedFqn(after.getListSettings()));
    }

    private static void validateListTarget(WriteOperation request, IBmTransaction tx, EObject formModel, EObject member,
        DynamicListExtInfo extInfo, DcsDynamicListWriter.Result planned)
    {
        String mainTableError = FormDynamicListErrors.mainTableResolutionError(
            configurationInTransaction(request.context(), tx), planned.plan().mainTable());
        if (mainTableError != null)
        {
            throw new FormValidationException(mainTableError);
        }
        if (extInfo == null && planned.plan().canConvertPlainAttribute())
        {
            String recheck = MetadataBatchValidation.dynamicListRetypeVerdict(
                configurationInTransaction(request.context(), tx), request.version(), formModel, member,
                planned.plan().mainTable());
            if (recheck != null && !recheck.isEmpty())
            {
                throw new FormValidationException(recheck);
            }
        }
    }

    static void requireEditableOwner(WriteOperation request, IBmTransaction tx)
    {
        String locked = vendorSupportRefusal(tx, request.context(), request.target(), request.address());
        if (locked != null)
        {
            throw new FormValidationException(ToolResult.error(locked).toJson());
        }
    }

    private static void checkListReplacement(WriteOperation request, DynamicListExtInfo extInfo, IBmTransaction tx)
    {
        String currentHash = DcsHash.compute(extInfo);
        String hashError = hashRefusal(request.expectedHash(), extInfo != null, currentHash, request.action(),
            request.address(), request.target().normalizedRootFqn(), request.target().kind());
        if (hashError != null)
        {
            throw new FormValidationException(ToolResult.error(hashError).toJson());
        }
        // The same refusal the schema path applies, now that replace actually reaches the
        // settings writer here: an authoritative replacement must not silently discard
        // content this writer cannot reproduce (nested parameter values, nested-object settings)
        // that still lives under the target. A dynamic list's listSettings is the same
        // settings model a report variant uses, so it can hold exactly those subtypes.
        if (ACTION_REPLACE.equals(request.action()))
        {
            String refusal = replaceRefusal(extInfo,
                extInfo == null ? null : extInfo.getListSettings(), request.type(), request.address(),
                replaceCatalogues(request.target().kind(), request.version(), request.languages(), null, colorsForTransaction(request.context(), request.version(), tx, request.namedColors())), request.body());
            if (refusal != null)
            {
                throw new FormValidationException(ToolResult.error(refusal).toJson());
            }
        }
    }

    static final class DynamicWriteOutcome
    {
        final DynamicListExtInfo modelSnapshot;
        final String settingsFqn;
        final List<String> applied;
        /** The content form's top-object FQN the write transaction wrote (and exported), or {@code null}. */
        final String formContentFqn;
        /** The list settings' top-object FQN after the write, whether it edited them or not, or {@code null}. */
        final String liveSettingsFqn;

        DynamicWriteOutcome(DynamicListExtInfo modelSnapshot, String settingsFqn,
            List<String> applied, String formContentFqn, String liveSettingsFqn)
        {
            this.modelSnapshot = modelSnapshot;
            this.settingsFqn = settingsFqn;
            this.applied = applied;
            this.formContentFqn = formContentFqn;
            this.liveSettingsFqn = liveSettingsFqn;
        }
    }
}
