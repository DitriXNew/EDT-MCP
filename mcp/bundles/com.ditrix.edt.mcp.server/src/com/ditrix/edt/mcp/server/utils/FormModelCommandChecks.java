/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

/** Procedure bindings on base and extension form commands. */
final class FormModelCommandChecks
{
    private FormModelCommandChecks() { }

    private static final String FEATURE_ACTION = "action"; //$NON-NLS-1$
    private static final String FEATURE_HANDLER = "handler"; //$NON-NLS-1$

    /**
     * A form command runs a BSL procedure through its {@code action} container, in either of two
     * shapes: the base {@code FormCommandHandlerContainer} with a single {@code handler}, or the
     * extension {@code FormExtensionCommandHandlerContainer} with a {@code handlers} list.
     */
    static void checkCommandActions(EObject formModel, List<Finding> findings)
    {
        for (EObject command : list(formModel, FEATURE_FORM_COMMANDS))
        {
            EObject action = single(command, FEATURE_ACTION);
            if (action == null)
            {
                continue;
            }
            String address = "Command." + nameOf(command); //$NON-NLS-1$
            if (!actionNamesAProcedure(action))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_EMPTY_COMMAND_ACTION, address,
                    "This command has an action but names no BSL procedure to run.")); //$NON-NLS-1$
            }
            else
            {
                checkActionHandlerNames(action, address, findings);
            }
        }
    }

    /**
     * Every entry of an extension action's {@code handlers} list is a binding of its own, and
     * {@code CommandHandlerExtension} declares {@code name} as {@code String[1]} - required - so a
     * named entry says nothing about its neighbours. Reported per ENTRY, and only for an action
     * that names a procedure somewhere: one that names none is already reported as a whole.
     */
    private static void checkActionHandlerNames(EObject action, String address,
        List<Finding> findings)
    {
        for (EObject handler : list(action, FEATURE_HANDLERS))
        {
            if (nameOf(handler).isEmpty())
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_EMPTY_HANDLER_NAME, address,
                    "This command's action carries a handler entry that names no BSL procedure.")); //$NON-NLS-1$
            }
        }
    }

    /**
     * Whether a command action names a procedure. An action has TWO shapes: the singular
     * {@code handler} slot, and - for an extension command - a {@code handlers} LIST. Reading only
     * the singular one calls a fully populated extension action empty, so both are read here, the
     * same way {@code FormStructureReader.actionHandlerOf} reads them.
     */
    private static boolean actionNamesAProcedure(EObject action)
    {
        EObject single = single(action, FEATURE_HANDLER);
        if (single != null && !nameOf(single).isEmpty())
        {
            return true;
        }
        for (EObject handler : list(action, FEATURE_HANDLERS))
        {
            if (!nameOf(handler).isEmpty())
            {
                return true;
            }
        }
        return false;
    }
}
