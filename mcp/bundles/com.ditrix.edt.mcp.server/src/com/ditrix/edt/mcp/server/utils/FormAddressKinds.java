/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;

import org.eclipse.emf.ecore.EObject;

/** Resolves the requested namespace and the canonical kind used in corrections. */
final class FormAddressKinds
{
    private FormAddressKinds() {}

    /**
     * The kind a member of this name actually has on the form - the items tree first (its names are
     * form-wide unique), then the attributes and formCommands containments - or {@code null} when no
     * member bears the name or its EClass carries no addressable kind.
     */
    static Kind actualKindOf(EObject formModel, String name)
    {
        if (formModel == null || name == null)
        {
            return null;
        }
        EObject item = FormMemberLookup.findFormItem(formModel, name);
        if (item != null)
        {
            return FormMemberKinds.addressableKindOf(item.eClass());
        }
        if (FormMemberLookup.findFormAttribute(formModel, name) != null)
        {
            return Kind.ATTRIBUTE;
        }
        if (FormMemberLookup.findFormCommand(formModel, name) != null)
        {
            return Kind.COMMAND;
        }
        return FormMemberLookup.findFormParameter(formModel, name) != null ? Kind.PARAMETER : null;
    }

    /**
     * The member of exactly {@code kind} bearing {@code name}, for the three kinds that own a
     * containment of their own ({@code attributes} / {@code formCommands} / {@code parameters}),
     * or {@code null} for any other kind - the visual ones all live in the single items tree.
     */
    static EObject ownNamespaceMemberOf(EObject formModel, Kind kind, String name)
    {
        if (kind == Kind.ATTRIBUTE)
        {
            return FormMemberLookup.findFormAttribute(formModel, name);
        }
        if (kind == Kind.COMMAND)
        {
            return FormMemberLookup.findFormCommand(formModel, name);
        }
        if (kind == Kind.PARAMETER)
        {
            return FormMemberLookup.findFormParameter(formModel, name);
        }
        return null;
    }

    /** The canonical English FQN token for a kind (what the corrected address is spelled with). */
    static String englishTokenOf(Kind kind)
    {
        switch (kind)
        {
            case ATTRIBUTE:
                return "Attribute"; //$NON-NLS-1$
            case COMMAND:
                return "Command"; //$NON-NLS-1$
            case GROUP:
                return "Group"; //$NON-NLS-1$
            case DECORATION:
                return "Decoration"; //$NON-NLS-1$
            case FIELD:
                return "Field"; //$NON-NLS-1$
            case BUTTON:
                return "Button"; //$NON-NLS-1$
            case PARAMETER:
                return "Parameter"; //$NON-NLS-1$
            default:
                return "Table"; //$NON-NLS-1$
        }
    }
}
