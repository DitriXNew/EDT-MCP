/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

/** Resolves a visual parent and enforces its placement rules. */
final class FormItemPlacement
{
    private FormItemPlacement()
    {
    }

    /** The Designer-XML child-collection token, tolerated (and ignored) at the end of a parent path. */
    private static final String CHILD_ITEMS_TOKEN = "ChildItems"; //$NON-NLS-1$
    /** The parent token addressing the form's auto command bar (its {@code ChildItems} in Designer XML). */
    private static final String AUTO_COMMAND_BAR_TOKEN = "AutoCommandBar"; //$NON-NLS-1$

    /** Where the item now lives, for the move result: the container label + the final 0-based index. */
    @SuppressWarnings("unchecked")
    static String destinationOf(EObject formModel, EObject item)
    {
        EObject container = item.eContainer();
        int index = ((EList<EObject>)container.eGet(item.eContainmentFeature())).indexOf(item);
        return containerLabel(formModel, container) + " at index " + index; //$NON-NLS-1$
    }

    /** "the form root" / "group 'X'" / "'X' (AutoCommandBar)" - the user-facing container label. */
    static String containerLabel(EObject formModel, EObject container)
    {
        if (container == formModel)
        {
            return "the form root"; //$NON-NLS-1$
        }
        if (ECLASS_FORM_GROUP.equals(container.eClass().getName()))
        {
            return "group '" + FormModelValues.stringFeature(container, FEATURE_NAME) + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "'" + FormModelValues.stringFeature(container, FEATURE_NAME) + "' (" + container.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
            + ")"; //$NON-NLS-1$
    }

    /** The placement-rule {@link Kind} for a concrete item EClass name, or {@code null} when none. */
    static Kind kindForEClass(String eClassName)
    {
        if (ELEM_BUTTON.equals(eClassName))
        {
            return Kind.BUTTON;
        }
        if (ECLASS_DECORATION.equals(eClassName))
        {
            return Kind.DECORATION;
        }
        return null;
    }

    /**
     * Rejects an item-kind / parent-container combination the designer forbids, mirroring the
     * platform's {@code FormItemTypeInformationService} predicates ({@code isNotSupportedButtonContext}
     * / {@code isContextNotSupportDecoration}). Returns {@code null} when the placement is allowed.
     */
    static String validatePlacement(Kind kind, EObject container, String parentName)
    {
        String containerClass = container.eClass().getName();
        if (kind == Kind.BUTTON
            && (ECLASS_TABLE.equals(containerClass)
                || isGroupOfTypeLiteral(container, TYPE_LITERAL_PAGES, TYPE_LITERAL_COLUMN_GROUP)))
        {
            return "A button cannot be placed in '" + parentName + "' (" + containerClass //$NON-NLS-1$ //$NON-NLS-2$
                + "): the platform does not allow buttons in tables, pages groups or column groups. " //$NON-NLS-1$
                + "Use the form root, a usual/popup group, or 'AutoCommandBar'."; //$NON-NLS-1$
        }
        if (kind == Kind.DECORATION
            && (ECLASS_TABLE.equals(containerClass) || ECLASS_AUTO_COMMAND_BAR.equals(containerClass)
                || ECLASS_CONTEXT_MENU.equals(containerClass)
                || isGroupOfTypeLiteral(container, TYPE_LITERAL_COMMAND_BAR, TYPE_LITERAL_POPUP,
                    TYPE_LITERAL_PAGES, TYPE_LITERAL_BUTTON_GROUP, TYPE_LITERAL_COLUMN_GROUP)))
        {
            return "A decoration cannot be placed in '" + parentName + "' (" + containerClass //$NON-NLS-1$ //$NON-NLS-2$
                + "): tables, command bars, context menus and popup/pages/button/column groups " //$NON-NLS-1$
                + "cannot hold decorations. Use the form root or a usual group."; //$NON-NLS-1$
        }
        return null;
    }

    /** Whether {@code container} is a FormGroup whose {@code type} matches one of the literals. */
    static boolean isGroupOfTypeLiteral(EObject container, String... literals)
    {
        if (!ECLASS_FORM_GROUP.equals(container.eClass().getName()))
        {
            return false;
        }
        String groupType = FormEnumValues.enumLiteralOf(container, FEATURE_TYPE);
        for (String literal : literals)
        {
            if (literal.equals(groupType))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves the parent container for a new visual item: the form root for a blank parent, the
     * form's (or a named item's, e.g. a table's) auto command bar for the {@code AutoCommandBar}
     * token, the named item otherwise, or {@code null} if not found. A dotted parent path
     * ({@code Form.X.AutoCommandBar.ChildItems}) is tolerated: item names cannot contain dots, so only
     * the trailing segments matter (the Designer-XML {@code ChildItems} collection token is ignored).
     */
    static EObject containerFor(EObject formModel, String parentName)
    {
        if (parentName == null || parentName.isEmpty())
        {
            return formModel;
        }
        String[] segments = parentName.split("\\."); //$NON-NLS-1$
        int last = segments.length - 1;
        if (last > 0 && CHILD_ITEMS_TOKEN.equalsIgnoreCase(segments[last]))
        {
            last--;
        }
        String token = segments[last];
        if (AUTO_COMMAND_BAR_TOKEN.equalsIgnoreCase(token))
        {
            EObject bar = commandBar(formModel, segments, last);
            if (bar != null)
            {
                return bar;
            }
        }
        return FormItemLookup.findItem(formModel, token);
    }

    private static EObject commandBar(EObject formModel, String[] segments, int last)
    {
        // A path carrying a form token before the owner segment ('Form.X.AutoCommandBar',
        // 'Catalog.O.Form.F.AutoCommandBar') ALWAYS addresses the FORM's bar - there the
        // preceding segment is the form name, which may coincide with an item name. Only
        // 'MyTable.AutoCommandBar' (no form token) probes the named item's own bar, falling
        // back to the form's bar when the item has none.
        boolean formPathPrefix = last > 1 && FormMemberAddress.isFormToken(segments[last - 2]);
        EObject owner = (last > 0 && !formPathPrefix)
            ? FormItemLookup.findItem(formModel, segments[last - 1]) : null;
        EObject bar = owner != null ? FormModelAccess.singleReference(owner, FEATURE_AUTO_COMMAND_BAR) : null;
        if (bar == null)
        {
            bar = FormModelAccess.singleReference(formModel, FEATURE_AUTO_COMMAND_BAR);
        }
        return bar;
    }

    static String parentNotFound(String parentName)
    {
        return "Parent form item not found: " + parentName //$NON-NLS-1$
            + ". Use an existing item's name (see the form structure via get_metadata_details), " //$NON-NLS-1$
            + "'AutoCommandBar' for the form's command bar, or omit 'parent' to add at the form root."; //$NON-NLS-1$
    }
}
