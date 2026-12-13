/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandIdentity.containsObject;
import static com.ditrix.edt.mcp.server.utils.CommandIdentity.sameGroup;
import static com.ditrix.edt.mcp.server.utils.CommandIdentity.sameObject;
import static com.ditrix.edt.mcp.server.utils.CommandPanels.visibilityOf;

import java.util.List;

import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItem;
import com._1c.g5.v8.dt.cmi.model.deriveddata.UnresolvedCommand;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;

/** Checks effective placements, visibility overrides and ordered fragments. */
final class CommandFragmentsView
{
    private CommandFragmentsView() { }

    /**
     * Whether the item's computed group agrees with the stored placement: a placed command sits in its
     * effective fragment's group, an unplaced one is not customized. A fragment naming the group the
     * command already sits in leaves it uncustomized, and the managed main section stores such fragments.
     */
    static boolean placementAgrees(CommandInterface stored, Object derivedItem)
    {
        if (!(derivedItem instanceof CommandItem))
        {
            return true;
        }
        CommandItem item = (CommandItem)derivedItem;
        CommandsPlacementFragment fragment = effectivePlacement(stored, storedCommand(item));
        if (fragment == null)
        {
            return !item.isGroupCustomized();
        }
        return item.getGroup() != null && sameGroup(fragment.getGroup(), item.getGroup().getCommandGroup());
    }

    /**
     * EDT keeps the last fragment per group, then the last effective fragment naming a command wins.
     */
    static CommandsPlacementFragment effectivePlacement(CommandInterface stored, Command command)
    {
        CommandsPlacementFragment effective = null;
        if (stored != null && stored.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment : CommandInterfaceFragments.placements(stored))
            {
                if (containsObject(fragment.getCommands(), command))
                {
                    effective = fragment;
                }
            }
        }
        return effective;
    }

    /** Whether the item's computed visibility agrees with the stored one: customized exactly when stored, same value. */
    static boolean visibilityAgrees(CommandInterface stored, Object derivedItem)
    {
        if (!(derivedItem instanceof CommandItem))
        {
            return true;
        }
        CommandItem item = (CommandItem)derivedItem;
        Command command = storedCommand(item);
        if (stored != null && stored.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment : CommandInterfaceFragments.visibility(stored))
            {
                if (sameObject(fragment.getCommand(), command))
                {
                    return item.isVisibilityCustomized()
                        && visibilityOf(fragment.getVisible()).equals(visibilityOf(item.getVisibility()));
                }
            }
        }
        return !item.isVisibilityCustomized();
    }

    static CommandsOrderFragment orderFragment(CommandInterface stored, CommandGroup group)
    {
        CommandsOrderFragment effective = null;
        if (stored != null && stored.getCommandsOrder() != null)
        {
            for (CommandsOrderFragment fragment : CommandInterfaceFragments.orders(stored))
            {
                if (sameGroup(fragment.getGroup(), group))
                {
                    effective = fragment; // EDT keeps the last processed fragment as the group's order copy.
                }
            }
        }
        return effective;
    }

    static boolean sameCommands(CommandsOrderFragment a, CommandsOrderFragment b)
    {
        if (a == null || b == null)
        {
            return a == b;
        }
        List<Command> left = a.getCommands();
        List<Command> right = b.getCommands();
        if (left.size() != right.size())
        {
            return false;
        }
        for (int i = 0; i < left.size(); i++)
        {
            if (!sameObject(left.get(i), right.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    /** The command as the stored section references it: an unresolved one by its stored proxy. */
    static Command storedCommand(CommandItem item)
    {
        Command command = item.getCommand();
        return command instanceof UnresolvedCommand ? ((UnresolvedCommand)command).getProxyCommand() : command;
    }

    /** The visibility the section stores for a command, or {@code null}. */
    static AdjustableBoolean storedVisible(CommandInterface commandInterface, Command command)
    {
        if (commandInterface != null && commandInterface.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment : CommandInterfaceFragments.visibility(commandInterface))
            {
                if (sameObject(fragment.getCommand(), command))
                {
                    return fragment.getVisible();
                }
            }
        }
        return null;
    }
}
