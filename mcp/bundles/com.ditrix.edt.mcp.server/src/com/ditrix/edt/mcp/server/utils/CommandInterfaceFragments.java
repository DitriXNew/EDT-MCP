/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiPredicate;

import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;

/** Effective stored fragments in EDT application order. Reads never mutate the model. */
final class CommandInterfaceFragments
{
    private CommandInterfaceFragments()
    {
        // utility class
    }

    static List<CommandsPlacementFragment> placements(CommandInterface ci)
    {
        return ci == null || ci.getCommandsPlacement() == null ? Collections.emptyList()
            : last(ci.getCommandsPlacement().getPlacementFragments(),
                (a, b) -> CommandInterfaceSupport.sameGroup(a.getGroup(), b.getGroup()));
    }

    static List<CommandsOrderFragment> orders(CommandInterface ci)
    {
        return ci == null || ci.getCommandsOrder() == null ? Collections.emptyList()
            : last(ci.getCommandsOrder().getOrderFragments(),
                (a, b) -> CommandInterfaceSupport.sameGroup(a.getGroup(), b.getGroup()));
    }

    static List<CommandsVisibilityFragment> visibility(CommandInterface ci)
    {
        return ci == null || ci.getCommandsVisibility() == null ? Collections.emptyList()
            : last(ci.getCommandsVisibility().getVisibilityFragments(),
                (a, b) -> CommandInterfaceSupport.sameObject(a.getCommand(), b.getCommand()));
    }

    /** Keep surviving objects in place, including empty fragments that override an earlier nonempty one. */
    static void normalize(CommandInterface ci)
    {
        if (ci.getCommandsPlacement() != null)
        {
            ci.getCommandsPlacement().getPlacementFragments().retainAll(placements(ci));
        }
        if (ci.getCommandsOrder() != null)
        {
            ci.getCommandsOrder().getOrderFragments().retainAll(orders(ci));
        }
        if (ci.getCommandsVisibility() != null)
        {
            ci.getCommandsVisibility().getVisibilityFragments().retainAll(visibility(ci));
        }
    }

    private static <T> List<T> last(List<T> fragments, BiPredicate<T, T> sameKey)
    {
        List<T> effective = new ArrayList<>();
        for (int i = fragments.size() - 1; i >= 0; i--)
        {
            T fragment = fragments.get(i);
            if (effective.stream().noneMatch(later -> sameKey.test(fragment, later)))
            {
                effective.add(fragment);
            }
        }
        Collections.reverse(effective);
        return effective;
    }
}
