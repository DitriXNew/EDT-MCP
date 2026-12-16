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

/** Resolves custom and standard commands against the button's owning form or item. */
public final class FormButtonCommand
{
    private static final String STANDARD_COMMAND = "StandardCommand"; //$NON-NLS-1$

    private FormButtonCommand()
    {
    }

    /**
     * Custom-first command resolution shared by button creation and rebinding. Accepted spellings:
     * the bare form-command name, {@code Form.Command.<Name>} (what EDT stores in
     * {@code <commandName>}), the full form-command FQN of THIS form, and the standard-command
     * addresses with or without a leading {@code Form.}. The full FQN of ANOTHER form never resolves.
     */
    static EObject resolveButtonCommand(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        EObject custom = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS), commandName);
        if (custom != null)
        {
            return custom;
        }

        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        String localName = FormCommandAddress.ownFormCommandName(formModel, parts);
        if (localName != null)
        {
            return FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS), localName);
        }
        if (FormCommandAddress.formCommandAddress(parts) != null)
        {
            // The full FQN of a command of another form (or of an unverifiable one): never the local
            // command of the same name.
            return null;
        }

        if (parts.length > 2 && FormMemberAddress.isFormToken(parts[0]))
        {
            // Form.StandardCommand.<Name> / Form.Item.<Item>.StandardCommand.<Name>: the documented
            // Form.-prefixed meaning wins; the legacy reading (an item literally named "Form") only
            // when the prefixed one does not resolve. Both resolving differently is refused earlier by
            // formPrefixAmbiguity.
            String stripped = commandName.substring(parts[0].length() + 1);
            EObject prefixed = resolveStandardCommand(formModel, buttonOrContainer, stripped,
                stripped.split("\\.", -1)); //$NON-NLS-1$
            return prefixed != null ? prefixed
                : resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
        }
        return resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
    }

    /**
     * Refusal text when a {@code Form.}-prefixed standard-command address has two different
     * resolutions (the form-root meaning and the legacy {@code <Item>.StandardCommand.<Name>} reading
     * with an item named {@code Form}); {@code null} otherwise.
     */
    static String formPrefixAmbiguity(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        if (commandName == null)
        {
            return null;
        }
        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        if (parts.length <= 2 || !FormMemberAddress.isFormToken(parts[0]))
        {
            return null;
        }
        String stripped = commandName.substring(parts[0].length() + 1);
        EObject prefixed = resolveStandardCommand(formModel, buttonOrContainer, stripped,
            stripped.split("\\.", -1)); //$NON-NLS-1$
        EObject legacy = resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
        if (prefixed == null || legacy == null || prefixed == legacy)
        {
            return null;
        }
        return "Button command '" + commandName + "' is ambiguous: it reads both as '" + stripped //$NON-NLS-1$ //$NON-NLS-2$
            + "' (the form's own standard command) and as a standard command of the form item named '" //$NON-NLS-1$
            + parts[0] + "'. Use '" + stripped + "' for the form command or 'Item." + commandName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' for the item command."; //$NON-NLS-1$
    }

    private static EObject resolveStandardCommand(EObject formModel, EObject buttonOrContainer,
        String commandName, String[] parts)
    {
        if (parts.length == 2 && STANDARD_COMMAND.equalsIgnoreCase(parts[0]))
        {
            return findStandardCommand(formModel, parts[1]);
        }

        EObject itemSource = owningItemStandardCommandSource(formModel, buttonOrContainer);
        if (parts.length == 4 && "Item".equalsIgnoreCase(parts[0]) //$NON-NLS-1$
            && STANDARD_COMMAND.equalsIgnoreCase(parts[2]))
        {
            return standardCommandFromNamedSource(formModel, parts[1], parts[3]);
        }
        if (parts.length == 3 && STANDARD_COMMAND.equalsIgnoreCase(parts[1]))
        {
            return standardCommandFromNamedSource(formModel, parts[0], parts[2]);
        }

        EObject itemCommand = findStandardCommand(itemSource, commandName);
        return itemCommand != null ? itemCommand : findStandardCommand(formModel, commandName);
    }

    /** The nearest Table/FormField ancestor whose standard commands are relevant to the button. */
    static EObject owningItemStandardCommandSource(EObject formModel, EObject object)
    {
        for (EObject current = object; current != null && current != formModel; current = current.eContainer())
        {
            String className = current.eClass().getName();
            if (ECLASS_TABLE.equals(className) || ECLASS_FORM_FIELD.equals(className))
            {
                return current;
            }
        }
        return null;
    }

    /**
     * Resolves {@code Item.<name>.StandardCommand.<command>}: the standard command of the form item
     * NAMED by the address, found anywhere in the form.
     * <p>
     * Deliberately not restricted to the button's own ancestor. Naming a source explicitly is what
     * the qualified spelling is FOR - a button placed in a group beside a table still binds that
     * table's {@code AddFilterItem}, which is the shape the designer produces. The unqualified
     * spelling is the one that means "my own source".
     *
     * @param formModel the form the button belongs to
     * @param sourceName the named form item that owns the standard command
     * @param commandName the standard command's English or Russian name
     * @return the resolved command, or {@code null} when the item or the command does not exist
     */
    private static EObject standardCommandFromNamedSource(EObject formModel, String sourceName,
        String commandName)
    {
        EObject source = FormMemberLookup.findFormItem(formModel, sourceName);
        return source != null ? findStandardCommand(source, commandName) : null;
    }

    /** Reads, but never mutates, one source's inferred standard commands. */
    private static EObject findStandardCommand(EObject source, String commandName)
    {
        if (source == null || commandName == null)
        {
            return null;
        }
        for (EObject command : FormModelAccess.referenceList(source, FEATURE_STANDARD_COMMANDS))
        {
            if (ECLASS_FORM_STANDARD_COMMAND.equals(command.eClass().getName())
                && (commandName.equalsIgnoreCase(FormModelValues.stringFeature(command, FEATURE_NAME))
                    || commandName.equalsIgnoreCase(FormModelValues.stringFeature(command, FEATURE_NAME_RU))))
            {
                return command;
            }
        }
        return null;
    }

    /**
     * The form-level spelling stored for the button's command ({@code Form.Command.<Name>}) when it
     * points at a custom form command, else {@code null} (a standard command keeps the caller's spelling).
     */
    public static String storedCustomCommandRef(EObject formModel, EObject button)
    {
        EStructuralFeature cmdFeat = button.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (!(cmdFeat instanceof EReference) || cmdFeat.isMany())
        {
            return null;
        }
        Object target = button.eGet(cmdFeat);
        if (target instanceof EObject && FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS).contains(target))
        {
            return "Form.Command." + FormModelValues.stringFeature((EObject)target, FEATURE_NAME); //$NON-NLS-1$
        }
        return null;
    }
}
