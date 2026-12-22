/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Creates a button or rebinds its command while respecting its command-bar context. */
public final class FormButtonWriter
{
    private FormButtonWriter()
    {
    }

    /** A Button bound to a custom or platform-standard form command. */
    static String createButton(EObject formModel, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String cmdName, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        if (cmdName == null || cmdName.isEmpty())
        {
            return "A form button needs a 'command' property naming the form command it runs " //$NON-NLS-1$
                + "(e.g. {name:'command', value:'Refresh'})."; //$NON-NLS-1$
        }
        if (FormItemLookup.findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = FormItemPlacement.containerFor(formModel, parentName);
        if (container == null)
        {
            return FormItemPlacement.parentNotFound(parentName);
        }
        String invalid = FormItemPlacement.validatePlacement(Kind.BUTTON, container, parentName);
        if (invalid != null)
        {
            return invalid;
        }
        String ambiguous = FormButtonCommand.formPrefixAmbiguity(formModel, container, cmdName);
        if (ambiguous != null)
        {
            return ambiguous;
        }
        EObject command = FormButtonCommand.resolveButtonCommand(formModel, container, cmdName);
        if (command == null)
        {
            return FormCommandAdvice.buttonCommandNotFound(formModel, container, cmdName);
        }
        EObject item = newButton(formModel, container, command, name);
        FormModelValues.applyTitle(item, titleLanguage, title);
        return attachButton(formModel, container, item, russianAutoNames, createdKind);
    }

    /** A new button bound to {@code command}, with the designer's defaults, not yet in {@code container}. */
    private static EObject newButton(EObject formModel, EObject container, EObject command, String name)
    {
        EObject item = FormModelAccess.createFromClassifier(formModel, ELEM_BUTTON);
        if (item == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form button for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(item, FEATURE_NAME, name);
        FormItemChildren.applyVisibleDefaults(item);
        FormModelValues.setIntFeature(item, FEATURE_ID, FormIdAllocation.nextItemId(formModel));
        // The button type depends on the container (the platform allows ONLY CommandBarButton /
        // CommandBarHyperlink inside a command bar, context menu, button group or popup) - mirror
        // FormItemTypeInformationService.getDefaultButtonType. Buttons have no extInfo.
        FormEnumValues.setEnumFeature(item, FEATURE_TYPE,
            FormItemChildren.isCommandBarContext(container) ? "CommandBarButton" : "UsualButton"); //$NON-NLS-1$ //$NON-NLS-2$
        EStructuralFeature cmdFeat = item.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (cmdFeat instanceof EReference)
        {
            item.eSet(cmdFeat, command);
        }
        // The platform factory's remaining new-button defaults (FormObjectFactory.newButton); without
        // them the exported button diverges from a designer-created one (e.g. AutoMaxWidth=false).
        FormModelValues.setBooleanFeature(item, KEY_AUTO_MAX_WIDTH, true);
        FormModelValues.setBooleanFeature(item, KEY_AUTO_MAX_HEIGHT, true);
        FormModelValues.setBooleanFeature(item, "commandUniqueness", true); //$NON-NLS-1$
        FormEnumValues.setEnumFeature(item, "representation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "shape", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "shapeRepresentation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "pictureLocation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "representationInContextMenu", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "locationInCommandBar", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormEnumValues.setEnumFeature(item, "placementArea", "UserCmds"); //$NON-NLS-1$ //$NON-NLS-2$
        return item;
    }

    private static String attachButton(EObject formModel, EObject container, EObject item, boolean russianAutoNames,
        String[] createdKind)
    {
        FormModelAccess.addToList(container, FEATURE_ITEMS, item);
        // A button carries only the extended-tooltip auto-child (FormObjectFactory.newButton).
        FormItemChildren.addAutoChildren(formModel, item, false, russianAutoNames);
        FormModelValues.recordKind(item, createdKind);
        return null;
    }

    /**
     * Re-points an EXISTING button at a different custom or platform-standard form command. Custom
     * {@code FormCommand}s win over inferred {@code FormStandardCommand}s for an unqualified name;
     * standard commands are read explicitly from the transient {@code commands} feature of the
     * button's owning Table/FormField and the form root. Reflective, so no compile-time form-model
     * dependency. Call on the tx-bound form model.
     *
     * @param formModel the editable form content model (tx-bound)
     * @param button the button form item (already resolved on the tx-bound model)
     * @param commandName the name of the existing form command to point the button at
     * @return {@code null} on success, or a human-readable error message
     */
    public static String rebindButtonCommand(EObject formModel, EObject button, String commandName)
    {
        EStructuralFeature cmdFeat = button.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (!(cmdFeat instanceof EReference))
        {
            if (FormMemberKinds.isOrInherits(button.eClass(), ELEM_BUTTON))
            {
                // A Button always refers its command: a missing reference is the model's shape.
                throw FormModelAccess.modelLacks("The form model's " + button.eClass().getName() //$NON-NLS-1$
                    + ".commandName is not a reference."); //$NON-NLS-1$
            }
            return "The form item '" + button.eClass().getName() //$NON-NLS-1$
                + "' has no 'commandName' reference; only a Button runs a form command."; //$NON-NLS-1$
        }
        if (commandName == null || commandName.isEmpty())
        {
            return "Provide the form command to point the button at in the 'command' property " //$NON-NLS-1$
                + "(e.g. {name:'command', value:'Refresh'})."; //$NON-NLS-1$
        }
        String ambiguous = FormButtonCommand.formPrefixAmbiguity(formModel, button, commandName);
        if (ambiguous != null)
        {
            return ambiguous;
        }
        EObject command = FormButtonCommand.resolveButtonCommand(formModel, button, commandName);
        if (command == null)
        {
            return FormCommandAdvice.buttonCommandNotFound(formModel, button, commandName);
        }
        button.eSet(cmdFeat, command);
        return null;
    }
}
