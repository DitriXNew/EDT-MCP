/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.OwnedFormMetadata;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Resolves assignable property targets, including owned forms and nested subsystems. */
final class AssignableView
{
    private AssignableView()
    {
    }

    /**
     * Renders the ASSIGNABLE-property view for one FQN of the request: a form member is routed
     * through the form resolver (issues #549 / #235); an owned form and a common form render their
     * metadata object's table and then their content root's table (issue #995).
     * Appends the table to {@code sb}, or records a {@code {fqn, reason}} row in {@code failures}
     * when the node cannot be resolved.
     */
    static void appendAssignableView(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx)
    {
        // The configuration ROOT (issue #741): its own address, never the generic resolver's, which
        // has no root to offer (and must not: it backs delete, rename, adopt and reference targets).
        ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(ctx.scope, fqn);
        if (root != null)
        {
            if (root.error != null)
            {
                failures.add(new String[] { fqn, root.error });
                return;
            }
            sb.append(AssignableProperties.formatConfigurationRootAssignable((Configuration)root.node.object, ctx.isExtensionProject,
                ctx.isExtensionProject ? null : ProjectContext.platformVersion(ctx.project)));
            sb.append(MetadataDetailsView.SECTION_SEPARATOR);
            return;
        }
        String normFqn = MetadataTypeUtils.normalizeFqn(fqn);
        // A four-part owned-form FQN names the form's metadata object (a BasicForm in its owner's
        // forms, which the mdclass resolver's grammar has no step to) and the form's content root, and
        // modify_metadata writes either by property name (issue #995). Both tables are rendered, the
        // layout CommonForm.Name has below: the metadata object's first, then the editable form:Form
        // object's own assignable features (inside readEditableForm's BM READ transaction) under their
        // own heading.
        if (FormMemberAddress.parseOwnedFormObject(normFqn) != null)
        {
            appendOwnedForm(fqn, sb, failures, ctx, normFqn);
            return;
        }

        // A form-member FQN (a group / field / table / decoration inside a form's editable content
        // model) is NOT part of the mdclass tree, so MetadataNodeResolver cannot see it and the
        // assignable view used to fail with "Object not found". Route it - BEFORE the mdclass
        // resolver - through the SAME form resolver modify_metadata uses, and render the element's
        // own features UNION its extInfo's layout props (the general reflective extInfo path,
        // issue #235). A plain mdclass FQN yields no FormMemberRef, so its path is unchanged.
        FormElementWriter.FormMemberRef memberRef = FormMemberAddress.parse(normFqn);
        if (memberRef != null)
        {
            appendMember(fqn, sb, failures, ctx, normFqn, memberRef);
            return;
        }
        appendObject(fqn, sb, failures, ctx, normFqn);
    }

    private static void appendOwnedForm(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normFqn)
    {
        String formRootPath = FormMemberAddress.parseFormPath(normFqn);
        MdObject mdForm = FormDetails.resolveFormRootForAssignable(ctx.scope, normFqn);
        if (mdForm == null)
        {
            failures.add(new String[] { fqn, FormDetails.formRootNotFoundReason(formRootPath) });
            return;
        }
        // Only what modify_metadata writes on this FQN: the owned-form rule the write's refusal follows.
        sb.append(AssignableProperties.formatAssignableSection("## Assignable properties: ", normFqn, mdForm, ctx.project, //$NON-NLS-1$
            OwnedFormMetadata::isSettable));
        String rootAssignable = ctx.bmModel == null ? null
            : FormDetails.renderFormRootAssignable(ctx.project, ctx.scope, formRootPath, normFqn);
        if (rootAssignable == null)
        {
            failures.add(new String[] { fqn, "the managed form root has no editable content " //$NON-NLS-1$
                + "model (the project may still be building, or the form may be empty/legacy)" }); //$NON-NLS-1$
        }
        else
        {
            sb.append('\n').append(rootAssignable);
        }
        sb.append(MetadataDetailsView.SECTION_SEPARATOR);
    }

    private static void appendMember(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normFqn, FormElementWriter.FormMemberRef memberRef)
    {
        if (FormKindTokens.isHandlerToken(memberRef.kindToken))
        {
            failures.add(new String[] { fqn, "an event handler has no settable schema: read the binding without " //$NON-NLS-1$
                + "assignable, set its procedure with modify_metadata" }); //$NON-NLS-1$
            return;
        }
        // The resolution is kind-aware (issue #343), so a wrong / misspelt kind segment is a MISS
        // here too; the advice (read inside the transaction) names the kind the same-named element
        // really has, so the reason is not "does not exist" about something the caller can see.
        String[] kindAdvice = new String[] { "" }; //$NON-NLS-1$
        String memberAssignable =
            FormDetails.renderFormMemberAssignable(ctx.scope, ctx.bmModel, normFqn, memberRef, kindAdvice);
        if (memberAssignable == null)
        {
            // With advice the element DOES exist under another kind, so the generic "or the
            // element does not exist" would contradict the very next clause - drop it there.
            failures.add(new String[] { fqn, kindAdvice[0].isEmpty()
                ? "the form member could not be resolved (the form may have no editable content " //$NON-NLS-1$
                    + "model, or the element does not exist)" //$NON-NLS-1$
                : "the form member could not be resolved" + kindAdvice[0] }); //$NON-NLS-1$
            return;
        }
        sb.append(memberAssignable);
        sb.append(MetadataDetailsView.SECTION_SEPARATOR);
    }

    private static void appendObject(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normFqn)
    {
        // grammar below has no step to it: it resolves by its chain, by the very rule modify_metadata
        // writes it with (MetadataNodeResolver.resolveNestedSubsystem, yo retry included), and is named
        // by its canonical chain - this view lists what that write sets (issue #929). A malformed chain
        // is refused as the plain view refuses it, never rendered by its trimmed reading.
        if (MetadataResolution.isMalformedSubsystemChain(fqn) && !ctx.scope.isExternalObjects())
        {
            String segment = SubsystemUtils.malformedSegmentError(normFqn);
            failures.add(new String[] { fqn, segment != null ? segment : MetadataResolution.MALFORMED_SUBSYSTEM_CHAIN });
            return;
        }
        if (SubsystemUtils.nestedChain(normFqn) != null && !ctx.scope.isExternalObjects())
        {
            MetadataNodeResolver.ResolvedNode nested = MetadataNodeResolver.resolveNestedSubsystem(ctx.scope, normFqn, true);
            if (nested.node == null || nested.node.object == null)
            {
                failures.add(new String[] { fqn, MetadataResolution.NESTED_SUBSYSTEM_NOT_FOUND });
                return;
            }
            sb.append(AssignableProperties.formatAssignable(nested.fqn, nested.node.object));
            sb.append(MetadataDetailsView.SECTION_SEPARATOR);
            return;
        }
        appendExisting(fqn, sb, failures, ctx, normFqn);
    }

    private static void appendExisting(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normFqn)
    {
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(ctx.scope, fqn);
        if (node == null || node.object == null)
        {
            failures.add(new String[] { fqn, MetadataResolution.describeResolutionFailure(fqn, ctx.scope) });
            return;
        }
        // CommonForm.Name is BOTH a first-class mdclass top object and a form root. Keep the mdclass
        // assignable table byte-for-byte first, then add the content root under an unmistakable
        // heading. Every other mdclass FQN remains the single-table path.
        sb.append(AssignableProperties.formatAssignableSection("## Assignable properties: ", normFqn, node.object, ctx.project));
        if (node.object instanceof CommonForm)
        {
            String formRootPath = FormMemberAddress.parseFormPath(normFqn);
            String rootAssignable = formRootPath == null || ctx.bmModel == null ? null
                : FormDetails.renderFormRootAssignable(ctx.project, ctx.scope, formRootPath, normFqn);
            if (rootAssignable == null)
            {
                failures.add(new String[] { fqn, "the common form's content root has no editable " //$NON-NLS-1$
                    + "model (the project may still be building, or the form may be empty/legacy)" }); //$NON-NLS-1$
            }
            else
            {
                sb.append('\n').append(rootAssignable);
            }
        }
        sb.append(MetadataDetailsView.SECTION_SEPARATOR);
    }
}
