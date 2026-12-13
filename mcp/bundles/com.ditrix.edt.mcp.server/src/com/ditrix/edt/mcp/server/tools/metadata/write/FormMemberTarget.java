/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormAddressAdvice;
import com.ditrix.edt.mcp.server.utils.FormEventBinding;
import com.ditrix.edt.mcp.server.utils.FormHandlerWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;

/** Resolves form members and describes missing targets using the platform version. */
final class FormMemberTarget
{
    private FormMemberTarget()
    {
    }

    /** Resolves the delete target: a handler (form/item container) or a member (attribute/command/item). */
    static EObject resolveFormTarget(EObject formModel, FormElementWriter.FormMemberRef ref,
        boolean handler)
    {
        if (handler)
        {
            // The container is the form root, a form ITEM, or a form COMMAND (whose single Action
            // handler is its contained action - removing it clears the binding).
            EObject container = FormHandlerWriter.resolveHandlerContainer(formModel, ref);
            return container == null ? null : FormEventBinding.findFormHandler(container, ref.name);
        }
        return FormMemberLookup.resolveFormMember(formModel, ref);
    }

    /**
     * The "not found" error for a form delete target. {@code advice} is the kind-mismatch tail computed
     * INSIDE the transaction (see {@link FormAddressAdvice#kindMismatchAdvice}): the resolution is
     * kind-aware (issue #343), so an address whose kind segment names another element's kind must say
     * which kind the same-named element really has instead of a bare "not found". Empty when there is
     * nothing to add, in which case the generic pointer is kept verbatim.
     */
    static String formMemberNotFound(FormElementWriter.FormMemberRef ref, boolean handler,
        String advice)
    {
        if (handler)
        {
            // A non-empty advice here is only produced when the OWNER itself did not resolve (see
            // formTargetAdvice), so the miss is the owner's, not the handler's - saying "no event
            // handler" would blame the wrong thing about an element that does have one. The subject
            // follows the OWNER's token: a Command address misses a form COMMAND, not an item.
            if (!advice.isEmpty())
            {
                boolean commandOwner = FormKindTokens.kindForToken(ref.itemKindToken)
                    == FormElementWriter.Kind.COMMAND;
                return ToolResult.error((commandOwner ? "Form command not found: " //$NON-NLS-1$
                    : "Form item not found: ") + ref.itemName + " (kind '" //$NON-NLS-1$ //$NON-NLS-2$
                    + ref.itemKindToken + "') on " + ref.formPath + advice).toJson(); //$NON-NLS-1$
            }
            return ToolResult.error("No event handler for '" + ref.name + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + (ref.isItemLevel() ? ref.formPath + "." + ref.itemName : ref.formPath) //$NON-NLS-1$
                + ". Use get_metadata_details to list the handlers.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Form member not found: " + ref.name + " (kind '" + ref.kindToken //$NON-NLS-1$ //$NON-NLS-2$
            + "') on " + ref.formPath //$NON-NLS-1$
            + (advice.isEmpty() ? ". Use get_metadata_details to list the members." : advice)) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The kind-mismatch advice for a delete target that did not resolve, computed on the tx-bound form
     * model: for an ITEM-LEVEL handler address the OWNER's kind segment is the one that can be wrong,
     * for a member address the leaf's. A FORM-LEVEL handler address ({@code ...Form.F.Handler.OnOpen})
     * carries no element kind segment at all - its leaf is an EVENT name - so it has no advice.
     *
     * <p>For a handler the advice is asked for ONLY when the owner itself did not resolve. Otherwise a
     * genuinely missing handler on a resolved owner would pick up advice about a same-named element of
     * another kind ({@code ...Command.Sync.Handler.Action} on an existing command {@code Sync} while a
     * BUTTON {@code Sync} also exists) and report an owner miss that did not happen.</p>
     */
    static String formTargetAdvice(EObject formModel, FormElementWriter.FormMemberRef ref,
        boolean handler, String normFqn, Version version)
    {
        if (handler)
        {
            return FormHandlerWriter.resolveHandlerContainer(formModel, ref) != null
                ? "" //$NON-NLS-1$
                : FormAddressAdvice.handlerOwnerKindMismatchAdvice(formModel, ref, normFqn, version);
        }
        return FormAddressAdvice.kindMismatchAdvice(formModel, ref, normFqn);
    }
}
