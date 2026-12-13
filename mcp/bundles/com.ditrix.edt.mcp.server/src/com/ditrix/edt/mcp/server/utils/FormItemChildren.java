/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Adds the context menu and tooltip children expected by the designer. */
final class FormItemChildren
{
    private FormItemChildren()
    {
    }

    private static final String SUFFIX_CONTEXT_MENU = "ContextMenu"; //$NON-NLS-1$
    private static final String SUFFIX_EXTENDED_TOOLTIP = "ExtendedTooltip"; //$NON-NLS-1$
    private static final String FEATURE_CONTEXT_MENU = "contextMenu"; //$NON-NLS-1$
    private static final String FEATURE_EXTENDED_TOOLTIP = "extendedTooltip"; //$NON-NLS-1$
    private static final String FEATURE_USER_VISIBLE = "userVisible"; //$NON-NLS-1$
    private static final String FEATURE_VISIBLE = "visible"; //$NON-NLS-1$

    /**
     * Attaches the designer's auto-children to a freshly created (and already container-attached)
     * visual item: an {@code ExtendedTooltip} (a Label-typed decoration) and - for fields and
     * decorations - a {@code ContextMenu}. Their names are the item name + the script-variant
     * localized suffix (unique-ified against the form-wide namespace) and their ids come from the
     * same form-wide allocator, the way {@code FormObjectFactory}/{@code FormItemManagementService}
     * build them. Best-effort: an absent feature/classifier is skipped.
     */
    static void addAutoChildren(EObject formModel, EObject item, boolean withContextMenu,
        boolean russianAutoNames)
    {
        String base = FormModelValues.stringFeature(item, FEATURE_NAME);
        if (base == null)
        {
            return;
        }
        if (withContextMenu)
        {
            addContextMenu(formModel, item, base, russianAutoNames);
        }
        EStructuralFeature tooltipFeat = item.eClass().getEStructuralFeature(FEATURE_EXTENDED_TOOLTIP);
        EObject tooltip = FormModelAccess.createFromClassifier(formModel, ECLASS_EXTENDED_TOOLTIP);
        if (tooltip != null && tooltipFeat instanceof EReference && !tooltipFeat.isMany())
        {
            FormModelValues.setStringFeature(tooltip, FEATURE_NAME, uniqueChildName(formModel, base,
                russianAutoNames ? RU_SUFFIX_EXTENDED_TOOLTIP : SUFFIX_EXTENDED_TOOLTIP));
            FormEnumValues.setEnumFeature(tooltip, FEATURE_TYPE, TYPE_LITERAL_LABEL);
            FormModelValues.setBooleanFeature(tooltip, KEY_AUTO_MAX_WIDTH, true);
            FormModelValues.setBooleanFeature(tooltip, KEY_AUTO_MAX_HEIGHT, true);
            FormItemExtInfo.setExtInfoClassifier(formModel, tooltip, ECLASS_LABEL_DECORATION_EXT_INFO);
            EObject tooltipExtInfo = FormModelAccess.singleReference(tooltip, FEATURE_EXT_INFO);
            if (tooltipExtInfo != null)
            {
                FormEnumValues.setEnumFeature(tooltipExtInfo, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
            }
            item.eSet(tooltipFeat, tooltip);
            FormModelValues.setIntFeature(tooltip, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        }
    }

    private static void addContextMenu(EObject formModel, EObject item, String base, boolean russianAutoNames)
    {
        EStructuralFeature menuFeat = item.eClass().getEStructuralFeature(FEATURE_CONTEXT_MENU);
        EObject menu = FormModelAccess.createFromClassifier(formModel, ECLASS_CONTEXT_MENU);
        if (menu != null && menuFeat instanceof EReference && !menuFeat.isMany())
        {
            FormModelValues.setStringFeature(menu, FEATURE_NAME, uniqueChildName(formModel, base,
                russianAutoNames ? RU_SUFFIX_CONTEXT_MENU : SUFFIX_CONTEXT_MENU));
            FormModelValues.setBooleanFeature(menu, FEATURE_AUTO_FILL, true);
            item.eSet(menuFeat, menu);
            FormModelValues.setIntFeature(menu, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        }
    }

    /** {@code base + suffix}, unique-ified against the form-wide item namespace with a counter. */
    static String uniqueChildName(EObject formModel, String base, String suffix)
    {
        String candidate = base + suffix;
        int counter = 1;
        while (FormItemLookup.findItem(formModel, candidate) != null)
        {
            candidate = base + suffix + counter++;
        }
        return candidate;
    }

    /**
     * Whether {@code container}'s child buttons are command-bar buttons: an auto command bar, a
     * context menu, or a group typed CommandBar / ButtonGroup / Popup (the platform's
     * {@code isCommandBarButtonSupport}).
     */
    static boolean isCommandBarContext(EObject container)
    {
        String eClassName = container.eClass().getName();
        if (ECLASS_AUTO_COMMAND_BAR.equals(eClassName) || ECLASS_CONTEXT_MENU.equals(eClassName))
        {
            return true;
        }
        if (ECLASS_FORM_GROUP.equals(eClassName))
        {
            String groupType = FormEnumValues.enumLiteralOf(container, FEATURE_TYPE);
            return TYPE_LITERAL_COMMAND_BAR.equals(groupType)
                || TYPE_LITERAL_BUTTON_GROUP.equals(groupType)
                || TYPE_LITERAL_POPUP.equals(groupType);
        }
        return false;
    }

    /**
     * Sets the new-item defaults every visual form item shares with the platform factory: visible AND
     * enabled (the {@code enabled} EAttribute defaults to {@code false} in the model, so a created item
     * would otherwise export as {@code <Enabled>false</Enabled>} and render disabled in the client),
     * plus the {@code userVisible} AdjustableBoolean the model requires.
     */
    static void applyVisibleDefaults(EObject item)
    {
        FormModelValues.setBooleanFeature(item, FEATURE_VISIBLE, true);
        FormModelValues.setBooleanFeature(item, FEATURE_ENABLED, true);
        FormModelValues.setAdjustableBooleanFeature(item, FEATURE_USER_VISIBLE);
    }
}
