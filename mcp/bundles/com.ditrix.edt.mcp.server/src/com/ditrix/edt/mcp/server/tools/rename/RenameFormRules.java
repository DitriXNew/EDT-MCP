/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.FormAttributeUsage;
import com.ditrix.edt.mcp.server.utils.FormColumnLookup;
import com.ditrix.edt.mcp.server.utils.FormColumnWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;

/** Checks designer ownership and member namespace constraints before form refactoring. */
final class RenameFormRules
{
    private RenameFormRules()
    {
    }

    /**
     * Form-model EClasses the DESIGNER owns: the platform derives each one's name from the element
     * that owns it and refuses a direct rename ({@code FormItemNamingService} rejects a predefined
     * item). Addressable through their kind tokens (an AutoCommandBar / ContextMenu IS a Group, an
     * ExtendedTooltip IS a Decoration), so the rename branch has to recognize and refuse them by
     * EClass rather than by address (issue #381).
     */
    private static final Set<String> DESIGNER_OWNED_ECLASSES =
        Set.of("AutoCommandBar", "ContextMenu", "ExtendedTooltip"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * The refusal for a form FQN shape this branch cannot rename, or {@code null} when the address is
     * eligible. Checked BEFORE anything is resolved, so a shape that could never work says so without
     * opening a transaction.
     */
    static String formRenameIneligibility(FormElementWriter.FormMemberRef ref)
    {
        if (FormKindTokens.isHandlerToken(ref.kindToken)
            || FormKindTokens.isHandlerToken(ref.itemKindToken))
        {
            // A handler address names an EVENT BINDING, not a named element: its leaf is the event
            // name, which the platform owns. Renaming the BSL procedure behind it is a different
            // operation with its own path.
            return "This FQN addresses a form event handler, not a renameable form element. " //$NON-NLS-1$
                + "An event name is fixed by the platform; to point the handler at a different BSL " //$NON-NLS-1$
                + "procedure use modify_metadata with the 'procedure' property, or rename the " //$NON-NLS-1$
                + "procedure itself in the form module."; //$NON-NLS-1$
        }
        return FormAttributeUsage.columnAddressingError(ref);
    }

    /**
     * The refusal for a DESIGNER-OWNED child whose name the platform derives from its owner - an
     * auto command bar, a context menu, an extended tooltip. EDT's own naming service refuses to
     * rename a predefined item, so this says why (and what to rename instead) rather than letting the
     * refactoring fail with a platform message. Returns {@code null} for an ordinary element.
     */
    static String designerChildRefusal(EObject member, FormElementWriter.FormMemberRef ref)
    {
        String eClassName = member.eClass().getName();
        if (!DESIGNER_OWNED_ECLASSES.contains(eClassName))
        {
            return null;
        }
        return "Form element '" + ref.name + "' is a designer-owned " + eClassName //$NON-NLS-1$ //$NON-NLS-2$
            + ": the platform derives its name from the element that owns it, and refuses a direct " //$NON-NLS-1$
            + "rename. Rename the OWNING element instead - its auto children follow."; //$NON-NLS-1$
    }

    /**
     * The refusal when {@code newName} is already taken IN THE SAME NAMESPACE, or {@code null}.
     * <p>
     * A form has FOUR independent name spaces, and each addressed kind must be checked against its
     * own: attributes, form commands, an attribute's columns, and the visual item tree. Checking a
     * command or a column against the ITEM tree got it wrong in both directions - it refused a
     * command whose new name merely matched some field (a false refusal on a healthy rename), and it
     * let a genuine duplicate command through.
     * <p>
     * The element BEING RENAMED is excluded by identity, so a case-only rename ({@code Price} to
     * {@code price}) is not refused as a clash with itself: every lookup here is case-INSENSITIVE, so
     * without that exclusion the target always finds itself. EDT's own naming service does the same.
     *
     * @param formModel the tx-bound form model
     * @param member the element being renamed - excluded from the clash search
     * @param ref the parsed form-member ref
     * @param newName the proposed name
     * @return the refusal, or {@code null} when the name is free
     */
    static String duplicateNameRefusal(EObject formModel, EObject member,
        FormElementWriter.FormMemberRef ref, String newName)
    {
        FormElementWriter.Kind kind = FormKindTokens.kindForToken(ref.kindToken);
        EObject clash;
        if (kind == FormElementWriter.Kind.ATTRIBUTE)
        {
            clash = FormMemberLookup.findFormAttribute(formModel, newName);
        }
        else if (kind == FormElementWriter.Kind.COLUMN)
        {
            clash = FormColumnLookup.findColumn(formModel, ref, newName);
        }
        else if (kind == FormElementWriter.Kind.COMMAND)
        {
            clash = FormMemberLookup.findFormCommand(formModel, newName);
        }
        else if (kind == FormElementWriter.Kind.PARAMETER)
        {
            // A parameter lives in the form's own parameters containment, so the item lookup
            // below never sees one: without this arm a rename onto an EXISTING parameter's name
            // is not refused and the form ends up with two parameters of the same name
            // (issue #396 - reproduced on the stand before this arm existed).
            clash = FormMemberLookup.findFormParameter(formModel, newName);
        }
        else
        {
            clash = FormMemberLookup.findFormItem(formModel, newName);
        }
        if (clash == null || clash == member)
        {
            return FormColumnWriter.additionalColumnNameError(formModel, ref, newName);
        }
        return "Form element '" + newName + "' already exists on " + ref.formPath //$NON-NLS-1$ //$NON-NLS-2$
            + ". Pick a different name."; //$NON-NLS-1$
    }
}
