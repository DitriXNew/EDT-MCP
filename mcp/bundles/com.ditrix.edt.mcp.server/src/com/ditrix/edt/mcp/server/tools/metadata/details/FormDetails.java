/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Reads form structure and assignable properties from the form content model. */
public final class FormDetails
{
    private FormDetails()
    {
    }

    /**
     * Renders a form's structure (items / attributes / commands) for a form FQN, reusing
     * {@code FormStructureReader}'s resolver + renderer: resolve the {@code BasicForm}, then inside a
     * BM READ transaction reach its editable {@code Form} content and render it to markdown (the
     * EObjects must not escape the read task). Returns {@code null} when the form has no editable
     * content model (empty / legacy / not built) or the BM model is unavailable.
     */
    static String renderFormStructure(MetadataScope scope, IBmModel bmModel, String formPath,
        String language)
    {
        if (bmModel == null)
        {
            return null;
        }
        MdObject mdForm = FormStructureReader.resolveMdForm(scope, formPath);
        if (!(mdForm instanceof IBmObject))
        {
            return null;
        }
        final long mdFormBmId = ((IBmObject)mdForm).bmGetId();
        final String normalized = MetadataTypeUtils.normalizeFqn(formPath);
        return BmTransactions.read(bmModel, "GetMetadataDetailsForm", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txMdForm = tx.getObjectById(mdFormBmId);
            if (txMdForm == null)
            {
                return null;
            }
            EObject formModel = FormElementWriter.getEditableForm(txMdForm);
            if (formModel == null)
            {
                return null;
            }
            return FormStructureReader.render(normalized, formModel, language);
        });
    }

    /**
     * Describes a missing syntactically-valid form-root address. Owned forms name their owner so the
     * failure cannot be mistaken for the mdclass resolver's generic object miss. Package-visible for
     * the headless routing tests.
     */
    public static String formRootNotFoundReason(String formPath)
    {
        return FormAddress.notFoundMessage(formPath);
    }

    /**
     * Resolves only the existing managed-form root accepted by the assignable branch. Token parsing
     * and scope-aware MD-form lookup stay delegated to the shared form seams. Package-visible so the
     * exact pre-BM dispatch decision is testable headlessly.
     */
    public static MdObject resolveFormRootForAssignable(MetadataScope scope, String normFqn)
    {
        String formPath = FormMemberAddress.parseFormPath(normFqn);
        return formPath == null ? null : FormStructureReader.resolveMdForm(scope, formPath);
    }

    /**
     * Renders the editable {@code form:Form} ROOT's assignable properties. Resolution uses the same
     * form-write context as modify_metadata; the root EObject is consumed wholly inside
     * {@link FormElementWriter#readEditableForm}, so no transaction-bound model object escapes.
     */
    static String renderFormRootAssignable(IProject project, MetadataScope scope,
        String formRootPath, String normFqn)
    {
        if (project == null)
        {
            return null;
        }
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, scope,
                formRootPath, formRootNotFoundReason(formRootPath));
            return FormElementWriter.readEditableForm(fctx, "GetMetadataDetailsFormRoot", //$NON-NLS-1$
                (formModel, tx) -> AssignableProperties.formatFormContentRootAssignable(normFqn, formModel));
        }
        catch (RuntimeException e)
        {
            if (FormValidationException.jsonOf(e) != null)
            {
                return null;
            }
            throw e;
        }
    }

    /**
     * Renders the ASSIGNABLE-property table for a FORM MEMBER (a group / field / table / decoration /
     * attribute / command inside a form's editable content model). A form member is NOT in the mdclass
     * tree, so {@link com.ditrix.edt.mcp.server.utils.MetadataNodeResolver} cannot see it; this reuses modify_metadata's proven form
     * resolver instead - the SAME BM-read hop {@link #renderFormStructure} uses. It resolves the
     * {@code BasicForm} from {@code ref.formPath}, then INSIDE a BM READ transaction hops to the
     * editable content form, resolves the member and renders its assignable table (the element's own
     * features UNION its {@code extInfo}'s layout properties, issue #235). The member EObject must not
     * escape the read task, so the whole render runs inside it.
     *
     * @param scope the resolution root of the project (configuration, or external-objects roots)
     * @param bmModel the (best-effort) BM model; {@code null} yields {@code null}
     * @param normFqn the normalized member FQN, for the section heading
     * @param ref the parsed form-member reference (see {@link FormMemberAddress#parse})
     * @param kindAdviceOut a one-slot out-parameter that receives the kind-mismatch advice (issue
     *     #343) when the member does not resolve; the model is tx-bound, so it must be read INSIDE the
     *     read task. Left as the caller's empty default when there is nothing to add.
     * @return the Markdown assignable table, or {@code null} when the BM model is unavailable, the form
     *     has no editable content model, or the member does not exist
     */
    static String renderFormMemberAssignable(MetadataScope scope, IBmModel bmModel,
        String normFqn, FormElementWriter.FormMemberRef ref, String[] kindAdviceOut)
    {
        if (bmModel == null)
        {
            return null;
        }
        MdObject mdForm = FormStructureReader.resolveMdForm(scope, ref.formPath);
        if (!(mdForm instanceof IBmObject))
        {
            return null;
        }
        final long mdFormBmId = ((IBmObject)mdForm).bmGetId();
        return BmTransactions.read(bmModel, "GetMetadataDetailsFormMember", (tx, monitor) -> //$NON-NLS-1$
        {
            EObject txMdForm = tx.getObjectById(mdFormBmId);
            if (txMdForm == null)
            {
                return null;
            }
            EObject formModel = FormElementWriter.getEditableForm(txMdForm);
            if (formModel == null)
            {
                return null;
            }
            EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
            if (member == null)
            {
                // A handler FQN has no element kind segment at its leaf (the leaf is the EVENT), and
                // this view never renders handlers anyway - only a MEMBER address gets kind advice.
                if (!FormKindTokens.isHandlerToken(ref.kindToken))
                {
                    kindAdviceOut[0] = FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn);
                }
                return null;
            }
            return AssignableProperties.formatAssignable(normFqn, member);
        });
    }
}
