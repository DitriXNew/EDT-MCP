/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.cmi.model.util.CommandInterfaceUtil;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;

/** Main-section membership and shared fragment edits over exported model types. Call only inside a BM write. */
public final class CommandInterfaceMainSectionAddition
{
    private CommandInterfaceMainSectionAddition()
    {
        // utility class
    }

    /** Adds to the command's own group, matching AddCommandToMainSectionTask. */
    public static void add(CommandInterface ci, Command command)
    {
        CommandGroup group = CommandInterfaceUtil.getRealCommandGroup(CmiModelUtil.getDefaultCommandGroup(command));
        clearPlacement(ci, command);
        if (ci.getCommandsPlacement() == null)
        {
            ci.setCommandsPlacement(CmiFactory.eINSTANCE.createCommandsPlacement());
        }
        CommandsPlacementFragment target = null;
        for (CommandsPlacementFragment fragment : ci.getCommandsPlacement().getPlacementFragments())
        {
            if (CommandInterfaceSupport.sameGroup(fragment.getGroup(), group))
            {
                target = fragment;
                break;
            }
        }
        if (target == null)
        {
            target = CmiFactory.eINSTANCE.createCommandsPlacementFragment();
            target.setGroup(group);
            ci.getCommandsPlacement().getPlacementFragments().add(target);
        }
        if (!target.getCommands().contains(command))
        {
            target.getCommands().add(command);
        }
        appendOrder(ci, command, group);
    }

    /** Appends once to the effective target order. */
    static void appendOrder(CommandInterface ci, Command command, CommandGroup group)
    {
        CommandInterfaceFragments.normalize(ci);
        if (ci.getCommandsOrder() != null)
        {
            for (CommandsOrderFragment fragment : ci.getCommandsOrder().getOrderFragments())
            {
                if (CommandInterfaceSupport.sameGroup(fragment.getGroup(), group)
                    && fragment.getCommands().stream().noneMatch(c -> CommandInterfaceSupport.sameObject(c, command)))
                {
                    fragment.getCommands().add(command);
                }
            }
        }
    }

    /** Removes placement and this command's visibility/order overrides, matching EDT's remove task. */
    public static void remove(CommandInterface ci, Command command)
    {
        clearPlacement(ci, command);
        if (ci.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment :
                new ArrayList<>(ci.getCommandsVisibility().getVisibilityFragments()))
            {
                if (CommandInterfaceSupport.sameObject(fragment.getCommand(), command))
                {
                    ci.getCommandsVisibility().getVisibilityFragments().remove(fragment);
                }
            }
            if (ci.getCommandsVisibility().getVisibilityFragments().isEmpty())
            {
                ci.setCommandsVisibility(null);
            }
        }
    }

    /** Clears all old placements and orders before add, remove or the native placement task. */
    static void clearPlacement(CommandInterface ci, Command command)
    {
        // Normalize before removal: deleting the last fragment must not revive an overwritten one.
        CommandInterfaceFragments.normalize(ci);
        if (ci.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment :
                new ArrayList<>(ci.getCommandsPlacement().getPlacementFragments()))
            {
                if (fragment.getCommands().removeIf(c -> CommandInterfaceSupport.sameObject(c, command)))
                {
                    if (fragment.getCommands().isEmpty())
                    {
                        ci.getCommandsPlacement().getPlacementFragments().remove(fragment);
                    }
                }
            }
            if (ci.getCommandsPlacement().getPlacementFragments().isEmpty())
            {
                ci.setCommandsPlacement(null);
            }
        }
        removeOrder(ci, command);
    }

    private static void removeOrder(CommandInterface ci, Command command)
    {
        if (ci.getCommandsOrder() == null)
        {
            return;
        }
        for (CommandsOrderFragment fragment : new ArrayList<>(ci.getCommandsOrder().getOrderFragments()))
        {
            if (fragment.getCommands().removeIf(c -> CommandInterfaceSupport.sameObject(c, command)))
            {
                if (fragment.getCommands().isEmpty())
                {
                    ci.getCommandsOrder().getOrderFragments().remove(fragment);
                }
            }
        }
        if (ci.getCommandsOrder().getOrderFragments().isEmpty())
        {
            ci.setCommandsOrder(null);
        }
    }

    /** Replaces the effective order of this group and collapses obsolete fragments. */
    static void setOrder(CommandInterface ci, CommandGroup group, List<Command> commands)
    {
        CommandInterfaceFragments.normalize(ci);
        if (ci.getCommandsOrder() == null)
        {
            ci.setCommandsOrder(CmiFactory.eINSTANCE.createCommandsOrder());
        }
        boolean found = false;
        for (CommandsOrderFragment fragment : ci.getCommandsOrder().getOrderFragments())
        {
            if (CommandInterfaceSupport.sameGroup(fragment.getGroup(), group))
            {
                fragment.getCommands().clear();
                fragment.getCommands().addAll(commands);
                found = true;
            }
        }
        if (!found)
        {
            CommandsOrderFragment fragment = CmiFactory.eINSTANCE.createCommandsOrderFragment();
            fragment.setGroup(group);
            ci.getCommandsOrder().getOrderFragments().add(fragment);
            // Match SetCommandOrderTask: attach the fragment before populating its command references.
            fragment.getCommands().addAll(commands);
        }
    }
}
