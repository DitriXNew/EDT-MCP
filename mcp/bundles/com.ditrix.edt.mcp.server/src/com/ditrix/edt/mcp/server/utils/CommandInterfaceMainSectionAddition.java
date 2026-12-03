/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;

import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.cmi.model.util.CommandInterfaceUtil;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;

/** EDT main-section membership operations over exported model types. Call only inside a BM write. */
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
        CommandGroup oldGroup = group;
        if (ci.getCommandsPlacement() == null)
        {
            ci.setCommandsPlacement(CmiFactory.eINSTANCE.createCommandsPlacement());
        }
        for (CommandsPlacementFragment fragment :
                new ArrayList<>(ci.getCommandsPlacement().getPlacementFragments()))
        {
            if (fragment.getCommands().stream().anyMatch(c -> CommandInterfaceSupport.sameObject(c, command)))
            {
                oldGroup = fragment.getGroup();
                fragment.getCommands().removeIf(c -> CommandInterfaceSupport.sameObject(c, command));
                if (fragment.getCommands().isEmpty())
                {
                    ci.getCommandsPlacement().getPlacementFragments().remove(fragment);
                }
                break;
            }
        }
        removeOrder(ci, command, oldGroup);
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
        if (ci.getCommandsOrder() != null)
        {
            for (CommandsOrderFragment fragment : ci.getCommandsOrder().getOrderFragments())
            {
                if (CommandInterfaceSupport.sameGroup(fragment.getGroup(), group))
                {
                    fragment.getCommands().add(command);
                    break;
                }
            }
        }
    }

    /** Removes placement and this command's visibility/order overrides, matching EDT's remove task. */
    public static void remove(CommandInterface ci, Command command)
    {
        if (ci.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment :
                new ArrayList<>(ci.getCommandsPlacement().getPlacementFragments()))
            {
                if (fragment.getCommands().removeIf(c -> CommandInterfaceSupport.sameObject(c, command)))
                {
                    removeOrder(ci, command, fragment.getGroup());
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

    private static void removeOrder(CommandInterface ci, Command command, CommandGroup group)
    {
        if (ci.getCommandsOrder() == null)
        {
            return;
        }
        for (CommandsOrderFragment fragment : new ArrayList<>(ci.getCommandsOrder().getOrderFragments()))
        {
            if (CommandInterfaceSupport.sameGroup(fragment.getGroup(), group))
            {
                fragment.getCommands().removeIf(c -> CommandInterfaceSupport.sameObject(c, command));
                if (fragment.getCommands().isEmpty())
                {
                    ci.getCommandsOrder().getOrderFragments().remove(fragment);
                }
                break;
            }
        }
        if (ci.getCommandsOrder().getOrderFragments().isEmpty())
        {
            ci.setCommandsOrder(null);
        }
    }
}
