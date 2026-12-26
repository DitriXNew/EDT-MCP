/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormHandlerSummary;
import com.ditrix.edt.mcp.server.utils.FormHandlerWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormStructurePages;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Reads form structure and assignable properties from the form content model. */
public final class FormDetails
{
    /** How many bound events a missing handler's refusal names. */
    private static final int MAX_LISTED_EVENTS = 25;

    private FormDetails()
    {
    }

    /**
     * Renders a form's structure for a form FQN, whole or by pages (see {@link FormStructurePages}).
     * Returns {@code null} when the form has no editable content model (empty / legacy / not built) or the
     * BM model is unavailable.
     */
    static String renderFormStructure(RenderContext ctx, String formPath)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(formPath);
        return readForm(ctx.scope, ctx.bmModel, formPath, "GetMetadataDetailsForm", //$NON-NLS-1$
            formModel -> FormStructurePages.form(normalized, formModel, ctx.effectiveLanguage, ctx.formPage()));
    }

    /**
     * Renders ONE form member - an element with everything inside it, an attribute, a command, a parameter,
     * a column - or the handler bound to one event.
     *
     * @param ctx the request's context
     * @param normFqn the normalized address
     * @param ref the parsed address
     * @param refusal a one-slot out-parameter: why nothing is rendered, when the form itself could be read
     * @return the Markdown document, or {@code null}
     */
    static String renderFormMember(RenderContext ctx, String normFqn, FormElementWriter.FormMemberRef ref,
        String[] refusal)
    {
        Version version = ProjectContext.platformVersion(ctx.project);
        return readForm(ctx.scope, ctx.bmModel, ref.formPath, "GetMetadataDetailsFormMember", formModel -> //$NON-NLS-1$
        {
            if (FormKindTokens.isHandlerToken(ref.kindToken))
            {
                return renderHandler(ctx, normFqn, ref, formModel, version, refusal);
            }
            EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
            if (member == null)
            {
                refusal[0] = notInForm(ref.formPath, ref.name)
                    + FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn);
                return null;
            }
            return FormStructurePages.member(normFqn, member, AssignableProperties.setPropertiesTable(member),
                ctx.effectiveLanguage, ctx.formPage());
        });
    }

    private static String renderHandler(RenderContext ctx, String normFqn, FormElementWriter.FormMemberRef ref,
        EObject formModel, Version version, String[] refusal)
    {
        EObject container = FormHandlerWriter.resolveHandlerContainer(formModel, ref);
        if (container == null)
        {
            refusal[0] = notInForm(ref.formPath, ref.itemName)
                + FormAddressAdvice.handlerOwnerKindMismatchAdvice(formModel, ref, normFqn, version);
            return null;
        }
        String rendered = FormStructurePages.handler(normFqn, container, !ref.isItemLevel(), ref.name,
            ctx.effectiveLanguage);
        if (rendered == null)
        {
            List<String> bound = FormHandlerSummary.boundHandlers(container).stream()
                .map(handler -> handler[0]).distinct().toList();
            refusal[0] = "no handler is bound to '" + ref.name + "' here. Bound events: " //$NON-NLS-1$ //$NON-NLS-2$
                + (bound.isEmpty() ? "none" : Pagination.boundedListing(bound, MAX_LISTED_EVENTS)) //$NON-NLS-1$
                + ". create_metadata on this address binds one."; //$NON-NLS-1$
        }
        return rendered;
    }

    private static String notInForm(String formPath, String name)
    {
        return "no such member '" + name + "' in " + MetadataTypeUtils.toCanonicalEnglishFqn(formPath); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Runs {@code read} on a form's editable content inside a BM read; {@code null} when it has none. */
    private static String readForm(MetadataScope scope, IBmModel bmModel, String formPath, String task,
        Function<EObject, String> read)
    {
        MdObject mdForm = bmModel == null ? null : FormStructureReader.resolveMdForm(scope, formPath);
        if (!(mdForm instanceof IBmObject))
        {
            return null;
        }
        final long mdFormBmId = ((IBmObject)mdForm).bmGetId();
        return BmTransactions.read(bmModel, task, (tx, monitor) ->
        {
            EObject txMdForm = tx.getObjectById(mdFormBmId);
            EObject formModel = txMdForm == null ? null : FormElementWriter.getEditableForm(txMdForm);
            return formModel == null ? null : read.apply(formModel);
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
        return readForm(scope, bmModel, ref.formPath, "GetMetadataDetailsFormMember", formModel -> //$NON-NLS-1$
        {
            EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
            if (member == null)
            {
                kindAdviceOut[0] = FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn);
                return null;
            }
            return AssignableProperties.formatAssignable(normFqn, member);
        });
    }
}
