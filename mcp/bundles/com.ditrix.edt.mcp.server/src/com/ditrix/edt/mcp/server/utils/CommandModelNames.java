/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MainSectionCommands.STANDARD_COMMAND_INFIX;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;

/** Identifies commands and groups by their canonical and localized names. */
final class CommandModelNames
{
    private CommandModelNames() { }

    static final String COMMAND_GROUP_PREFIX = "CommandGroup."; //$NON-NLS-1$

    /**
     * The canonical English FQN of a command and, for a standard command, the same address with its
     * Russian name.
     *
     * @param command the command
     * @return {fqn, russianFqnOrNull}, or {@code null} for a command this cannot address
     */
    static String[] commandNames(Command command)
    {
        if (command == null || command.eIsProxy())
        {
            return null; // NOSONAR null signals "not addressable"
        }
        if (command instanceof StandardCommand)
        {
            StandardCommand standard = (StandardCommand)command;
            EObject owner = standard.eContainer();
            if (!(owner instanceof MdObject) || standard.getName() == null)
            {
                return null; // NOSONAR null signals "not addressable"
            }
            String prefix = mdObjectFqn((MdObject)owner) + STANDARD_COMMAND_INFIX;
            String russian = standard.getNameRu();
            return new String[] { prefix + standard.getName(),
                russian == null || russian.isEmpty() ? null : prefix + russian };
        }
        if (command instanceof MdObject)
        {
            return new String[] { mdObjectFqn((MdObject)command), null };
        }
        return null; // NOSONAR null signals "not addressable"
    }

    private static String mdObjectFqn(MdObject object)
    {
        if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
        {
            return ((IBmObject)object).bmGetFqn();
        }
        EObject parent = object.eContainer();
        if (parent instanceof MdObject)
        {
            return mdObjectFqn((MdObject)parent) + '.' + kindToken(object) + '.' + object.getName();
        }
        return object.eClass().getName() + '.' + object.getName();
    }

    /** The singular kind token of a nested object, from its containment ({@code commands} -> {@code Command}). */
    private static String kindToken(MdObject object)
    {
        EStructuralFeature feature = object.eContainingFeature();
        String name = feature == null ? object.eClass().getName() : feature.getName();
        if (feature != null && name.length() > 1 && name.endsWith("s")) //$NON-NLS-1$
        {
            name = name.substring(0, name.length() - 1);
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String nameOf(Command command)
    {
        String[] names = commandNames(command);
        if (names != null)
        {
            return names[0];
        }
        return command == null ? "" : String.valueOf(EcoreUtil.getURI(command)); //$NON-NLS-1$
    }

    static String groupName(CommandGroup group)
    {
        if (group instanceof StandardCommandGroup && !group.eIsProxy())
        {
            return ((StandardCommandGroup)group).getName();
        }
        if (group instanceof com._1c.g5.v8.dt.metadata.mdclass.CommandGroup && !group.eIsProxy())
        {
            return COMMAND_GROUP_PREFIX + ((MdObject)group).getName();
        }
        return group == null ? "" : String.valueOf(EcoreUtil.getURI(group)); //$NON-NLS-1$
    }
}
