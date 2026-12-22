/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.Set;

import org.eclipse.emf.ecore.EObject;

/** Creates groups and decorations, choosing the group type from its parent when omitted. */
final class FormGroupWriter
{
    private FormGroupWriter()
    {
    }

    private static final Set<String> WITHOUT_EXT_INFO = Set.of(
        "ContextMenu", "AutoCommandBar", "Navigator", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "RowActionsPanel", "SelectedItemsActionsPanel"); //$NON-NLS-1$ //$NON-NLS-2$

    private static final String TYPE_LITERAL_PAGE = "Page"; //$NON-NLS-1$

    static String createItem(EObject formModel, Kind kind, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String groupTypeLiteral, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        if (FormItemLookup.findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = FormItemPlacement.containerFor(formModel, parentName);
        if (container == null)
        {
            return FormItemPlacement.parentNotFound(parentName);
        }
        String invalid = FormItemPlacement.validatePlacement(kind, container, parentName);
        if (invalid != null)
        {
            return invalid;
        }
        EObject item = newItem(formModel, kind);
        // An explicit group type ({name:'type', value:'Popup'}) is validated against the model's
        // ManagedFormGroupType literals (case-insensitive); the container default applies otherwise.
        String requestedType = null;
        if (kind == Kind.GROUP && groupTypeLiteral != null && !groupTypeLiteral.isEmpty())
        {
            requestedType = FormEnumValues.resolveEnumLiteral(item, FEATURE_TYPE, groupTypeLiteral);
            if (requestedType == null)
            {
                return "Unknown group type '" + groupTypeLiteral + "'. Allowed group types: " //$NON-NLS-1$ //$NON-NLS-2$
                    + FormEnumValues.enumLiteralsOf(item, FEATURE_TYPE) + "."; //$NON-NLS-1$
            }
        }
        initItem(formModel, item, container, kind, name, requestedType);
        FormModelValues.applyTitle(item, titleLanguage, title);
        return attachItem(formModel, item, container, kind, russianAutoNames, createdKind);
    }

    private static EObject newItem(EObject formModel, Kind kind)
    {
        String classifier = kind == Kind.GROUP ? ECLASS_FORM_GROUP : ECLASS_DECORATION;
        EObject item = FormModelAccess.createFromClassifier(formModel, classifier);
        if (item == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form " + classifier + " for this form model."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return item;
    }

    /** Names the new item and applies the designer's defaults and its type, before its title. */
    private static void initItem(EObject formModel, EObject item, EObject container, Kind kind, String name,
        String requestedType)
    {
        FormModelValues.setStringFeature(item, FEATURE_NAME, name);
        FormItemChildren.applyVisibleDefaults(item);
        FormModelValues.setIntFeature(item, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        if (kind == Kind.DECORATION)
        {
            FormModelValues.setBooleanFeature(item, KEY_AUTO_MAX_WIDTH, true);
            FormModelValues.setBooleanFeature(item, KEY_AUTO_MAX_HEIGHT, true);
        }
        initManagedItem(formModel, item, kind, container, requestedType);
    }

    private static String attachItem(EObject formModel, EObject item, EObject container, Kind kind,
        boolean russianAutoNames, String[] createdKind)
    {
        FormModelAccess.addToList(container, FEATURE_ITEMS, item);
        // The designer's auto-children: a decoration carries a context menu + an extended tooltip,
        // a group only the tooltip (FormObjectFactory.newDecoration / newFormGroup).
        FormItemChildren.addAutoChildren(formModel, item, kind == Kind.DECORATION, russianAutoNames);
        FormModelValues.recordKind(item, createdKind);
        return null;
    }

    /**
     * Sets the managed item's type enum + a default extInfo, the way FormObjectFactory does. A
     * GROUP's type is the validated explicit {@code requestedGroupType} when given, otherwise it is
     * derived from the container (the platform's {@code getDefaultGroupType}): a Popup submenu
     * inside command bars / popups / button groups, a Page inside a Pages group, a ColumnGroup
     * inside tables and column groups, a UsualGroup elsewhere.
     */
    private static void initManagedItem(EObject formModel, EObject item, Kind kind, EObject container,
        String requestedGroupType)
    {
        String typeLiteral;
        if (kind == Kind.GROUP)
        {
            typeLiteral = requestedGroupType != null ? requestedGroupType
                : defaultGroupTypeFor(container);
        }
        else
        {
            typeLiteral = TYPE_LITERAL_LABEL;
        }
        String extInfoClassifier = kind == Kind.GROUP
            ? groupExtInfoClassifierFor(typeLiteral) : ECLASS_LABEL_DECORATION_EXT_INFO;
        FormEnumValues.setEnumFeature(item, FEATURE_TYPE, typeLiteral);
        FormItemExtInfo.setExtInfoClassifier(formModel, item, extInfoClassifier);
        if (kind == Kind.DECORATION)
        {
            // The factory's label decoration default (newLabelDecorationExtInfo).
            EObject extInfo = FormModelAccess.singleReference(item, FEATURE_EXT_INFO);
            if (extInfo != null)
            {
                FormEnumValues.setEnumFeature(extInfo, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
            }
        }
    }

    /** The platform's default group type literal for a container ({@code getDefaultGroupType}). */
    private static String defaultGroupTypeFor(EObject container)
    {
        if (FormItemChildren.isCommandBarContext(container))
        {
            return TYPE_LITERAL_POPUP;
        }
        if (FormItemPlacement.isGroupOfTypeLiteral(container, TYPE_LITERAL_PAGES))
        {
            return TYPE_LITERAL_PAGE;
        }
        if (ECLASS_TABLE.equals(container.eClass().getName())
            || FormItemPlacement.isGroupOfTypeLiteral(container, TYPE_LITERAL_COLUMN_GROUP))
        {
            return TYPE_LITERAL_COLUMN_GROUP;
        }
        return TYPE_LITERAL_USUAL_GROUP;
    }

    /**
     * The concrete extInfo EClass name matching a group type literal (FormObjectFactory's pairs), or
     * {@code null} for the five group types the platform pairs with NO extInfo at all - ContextMenu,
     * AutoCommandBar, Navigator, RowActionsPanel, SelectedItemsActionsPanel ({@code
     * ExtInfoManagementService.createGroupExtInfo} has no case for them). They must answer null rather
     * than fall into the UsualGroup default: {@link FormItemPairing#syncItemExtInfo} would otherwise hand a
     * ContextMenu a {@code UsualGroupExtInfo} it must not carry.
     * <p>UsualGroup stays the default for an UNSET / unrecognized literal - a group with no type is a
     * usual group, which is what the create path relies on.
     */
    static String groupExtInfoClassifierFor(String groupTypeLiteral)
    {
        switch (groupTypeLiteral)
        {
            case TYPE_LITERAL_POPUP:
                return "PopupGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_PAGE:
                return "PageGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_PAGES:
                return "PagesGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_COLUMN_GROUP:
                return "ColumnGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_COMMAND_BAR:
                return "CommandBarExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_BUTTON_GROUP:
                return "ButtonGroupExtInfo"; //$NON-NLS-1$
            default:
                if (WITHOUT_EXT_INFO.contains(groupTypeLiteral))
                {
                    return null;
                }
                return ECLASS_USUAL_GROUP_EXT_INFO;
        }
    }
}
