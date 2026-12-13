/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

/** Lists valid command alternatives when a button binding cannot be resolved. */
final class FormCommandAdvice
{
    private FormCommandAdvice()
    {
    }

    /** Maximum number of the form's own commands named in a missing-command error. */
    private static final int MAX_LISTED_FORM_COMMANDS = 20;

    /**
     * Missing-command error: the form's own commands, the standard commands actually visible from this
     * button and the accepted value formats. A foreign-form FQN gets its own message, and the advice to
     * create a command is given only when no form command of that name exists.
     */
    static String buttonCommandNotFound(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        if (FormCommandAddress.formCommandAddress(parts) != null && FormCommandAddress.ownFormCommandName(formModel, parts) == null)
        {
            String[] own = FormCommandAddress.ownFormAddress(formModel);
            String named = commandName.substring(0, commandName.length() - parts[parts.length - 1].length() - 1);
            return "Button command '" + commandName + "' addresses a command of '" + named //$NON-NLS-1$ //$NON-NLS-2$
                + "', which is not the form being edited" //$NON-NLS-1$
                + (own == null ? " (the form's own address could not be determined)" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + ". A button runs a command of its own form: pass the bare name or " //$NON-NLS-1$
                + "'Form.Command.<Name>'" //$NON-NLS-1$
                + (own != null && own.length >= 3
                    ? " (or '" + String.join(".", Arrays.copyOf(own, own.length - 1)) + ".Form." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + own[own.length - 1] + ".Command.<Name>')" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + ". Form commands: " + formCommandNames(formModel) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String leaf = parts[parts.length - 1];
        // The "pass the bare name" hint is only right for bare-dotted / Form.Command.* shapes; a
        // StandardCommand address that failed to resolve names a STANDARD command, and steering it to
        // a same-named custom command would silently pick a different one.
        boolean leafIsFormCommand = !hasStandardCommandSegment(parts)
            && FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS), leaf) != null;
        EObject itemSource = FormButtonCommand.owningItemStandardCommandSource(formModel, buttonOrContainer);
        List<String> available = new ArrayList<>();
        appendAvailableStandardCommands(available, itemSource, false);
        appendAvailableStandardCommands(available, formModel, true);
        return "Button command '" + commandName + "' not found. Form commands: " //$NON-NLS-1$ //$NON-NLS-2$
            + formCommandNames(formModel) + ". Available standard commands: " //$NON-NLS-1$
            + (available.isEmpty() ? "(none)" : String.join(", ", available)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Accepted formats: a form command as '<Name>' or 'Form.Command.<Name>' or this form's full Command FQN; a standard " //$NON-NLS-1$
            + "command by its English or Russian name, qualified as 'StandardCommand.<Name>' or " //$NON-NLS-1$
            + "'Item.<ItemName>.StandardCommand.<Name>' (a leading 'Form.' is optional). " //$NON-NLS-1$
            + (leafIsFormCommand
                ? "A form command named '" + leaf + "' exists on this form: pass '" + leaf //$NON-NLS-1$ //$NON-NLS-2$
                    + "' or 'Form.Command." + leaf + "'." //$NON-NLS-1$ //$NON-NLS-2$
                : "To use a new command, create it first with create_metadata on the form's " //$NON-NLS-1$
                    + "Command FQN."); //$NON-NLS-1$
    }

    private static boolean hasStandardCommandSegment(String[] parts)
    {
        for (String part : parts)
        {
            if ("StandardCommand".equalsIgnoreCase(part)) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /** The form's own command names (the format to pass), bounded; {@code (none)} when it has none. */
    private static String formCommandNames(EObject formModel)
    {
        List<String> names = new ArrayList<>();
        for (EObject command : FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS))
        {
            String name = FormModelValues.stringFeature(command, FEATURE_NAME);
            if (name != null && !name.isEmpty())
            {
                names.add(name);
            }
        }
        if (names.isEmpty())
        {
            return "(none)"; //$NON-NLS-1$
        }
        if (names.size() <= MAX_LISTED_FORM_COMMANDS)
        {
            return String.join(", ", names); //$NON-NLS-1$
        }
        return String.join(", ", names.subList(0, MAX_LISTED_FORM_COMMANDS)) + " (+" //$NON-NLS-1$ //$NON-NLS-2$
            + (names.size() - MAX_LISTED_FORM_COMMANDS) + " more)"; //$NON-NLS-1$
    }

    private static void appendAvailableStandardCommands(List<String> available, EObject source,
        boolean formRoot)
    {
        if (source == null)
        {
            return;
        }
        String sourceName = FormModelValues.stringFeature(source, FEATURE_NAME);
        String prefix = formRoot ? "StandardCommand." //$NON-NLS-1$
            : "Item." + sourceName + ".StandardCommand."; //$NON-NLS-1$ //$NON-NLS-2$
        for (EObject command : FormModelAccess.referenceList(source, FEATURE_STANDARD_COMMANDS))
        {
            if (!ECLASS_FORM_STANDARD_COMMAND.equals(command.eClass().getName()))
            {
                continue;
            }
            appendStandardCommand(available, prefix, command);
        }
    }

    private static void appendStandardCommand(List<String> available, String prefix, EObject command)
    {
        String name = FormModelValues.stringFeature(command, FEATURE_NAME);
        String nameRu = FormModelValues.stringFeature(command, FEATURE_NAME_RU);
        String displayName = name != null && !name.isEmpty() ? name : nameRu;
        if (displayName == null || displayName.isEmpty())
        {
            return;
        }
        StringBuilder entry = new StringBuilder(prefix).append(displayName);
        if (nameRu != null && !nameRu.isEmpty() && !nameRu.equalsIgnoreCase(displayName))
        {
            entry.append(" (Russian: ").append(nameRu).append(')'); //$NON-NLS-1$
        }
        available.add(entry.toString());
    }
}
