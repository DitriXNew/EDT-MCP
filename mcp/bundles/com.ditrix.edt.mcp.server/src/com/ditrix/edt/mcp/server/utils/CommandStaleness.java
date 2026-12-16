/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.effectivePlacement;
import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.orderFragment;
import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.placementAgrees;
import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.sameCommands;
import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.visibilityAgrees;
import static com.ditrix.edt.mcp.server.utils.CommandIdentity.itemOutside;
import static com.ditrix.edt.mcp.server.utils.CommandIdentity.sameGroup;

import java.util.Map;

import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItemGroup;
import com._1c.g5.v8.dt.mcore.Command;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;

/** Rejects a change when the computed section lags the stored interface. */
final class CommandStaleness
{
    private static final String THE_GROUP_OF = "the group of "; //$NON-NLS-1$

    private CommandStaleness() { }

    /**
     * Why a plan built from EDT's computed command interface would overwrite a newer stored
     * customization, or {@code null}. The computed view is recomputed asynchronously, and it keeps
     * copies of the stored fragments it was computed from, so a copy that differs from the stored
     * fragment in the same transaction proves the view lags. Checked for everything the plan writes:
     * the order of each reordered group and the placement of its commands, each placed command, and
     * each command whose visibility changes; and whatever an entry asked for even when it changes
     * nothing. Package-visible for tests.
     *
     * @param stored the section's stored command interface, or {@code null} when it stores nothing
     * @param plan the plan built in the same transaction
     * @return the reason, or {@code null} when the view agrees
     */
    static String staleReason(CommandInterface stored, Plan plan)
    {
        String membership = staleMembership(stored, plan);
        if (membership != null) return membership;
        String changed = staleChanges(stored, plan);
        if (changed != null) return changed;
        return staleRequests(stored, plan);
    }

    private static String staleMembership(CommandInterface stored, Plan plan)
    {
        for (Item item : plan.mainSectionAsked)
        {
            CommandsPlacementFragment placement = effectivePlacement(stored, (Command)item.handle());
            if (item.derived == null && placement != null
                || item.derived != null && plan.section.managedMainSection && placement == null
                || !placementAgrees(stored, item.derived))
            {
                return staleView("the main-section placement of " + item.fqn()); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String staleChanges(CommandInterface stored, Plan plan)
    {
        for (Group group : plan.order().keySet())
        {
            String reason = staleOrder(stored, plan, group);
            if (reason != null)
            {
                return reason;
            }
        }
        for (Item item : plan.placement().keySet())
        {
            if (!placementAgrees(stored, item.derived))
            {
                return staleView(THE_GROUP_OF + item.fqn());
            }
        }
        for (Item item : plan.visibility().keySet())
        {
            if (!visibilityAgrees(stored, item.derived))
            {
                return staleView("the visibility of " + item.fqn()); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String staleRequests(CommandInterface stored, Plan plan)
    {
        // What an entry asked for is checked even when it changes nothing, so a lagging view cannot pass
        // a request off as already done: a visibility entry by that command's visibility, a group or
        // anchor entry by the group it lands in.
        for (Item item : plan.visibilityAsked)
        {
            if (!visibilityAgrees(stored, item.derived))
            {
                return staleView("the visibility of " + item.fqn()); //$NON-NLS-1$
            }
        }
        for (Map.Entry<Item, Group> e : plan.layoutAsked.entrySet())
        {
            String reason = plan.order().containsKey(e.getValue()) ? null : staleOrder(stored, plan, e.getValue());
            if (reason == null && !placementAgrees(stored, e.getKey().derived))
            {
                reason = staleView(THE_GROUP_OF + e.getKey().fqn());
            }
            if (reason != null)
            {
                return reason;
            }
        }
        return null;
    }

    private static String staleOrder(CommandInterface stored, Plan plan, Group group)
    {
        if (!(group.derived instanceof CommandItemGroup))
        {
            return null;
        }
        CommandItemGroup derived = (CommandItemGroup)group.derived;
        CommandsOrderFragment storedOrder = orderFragment(stored, derived.getCommandGroup());
        CommandsOrderFragment derivedOrder = derived.isItemsOrderCustomized() ? derived.getOrderFragment() : null;
        if (!sameCommands(storedOrder, derivedOrder))
        {
            return staleView("the order of " + group.id()); //$NON-NLS-1$
        }
        for (Item item : group.items)
        {
            if (!placementAgrees(stored, item.derived))
            {
                return staleView(THE_GROUP_OF + item.fqn());
            }
        }
        return stalePlacement(stored, plan, group, derived);
    }

    private static String stalePlacement(CommandInterface stored, Plan plan, Group group, CommandItemGroup derived)
    {
        // A command the stored section places here must not be shown in another group.
        if (stored != null && stored.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment : CommandInterfaceFragments.placements(stored))
            {
                if (!sameGroup(fragment.getGroup(), derived.getCommandGroup()))
                {
                    continue;
                }
                String reason = staleFragment(stored, plan, group, fragment);
                if (reason != null) return reason;
            }
        }
        return null;
    }

    private static String staleFragment(CommandInterface stored, Plan plan, Group group,
        CommandsPlacementFragment fragment)
    {
        for (Command command : fragment.getCommands())
        {
            if (effectivePlacement(stored, command) != fragment)
            {
                continue; // a later fragment places it elsewhere
            }
            Item elsewhere = itemOutside(plan.section, group, command);
            if (elsewhere != null)
            {
                return staleView(THE_GROUP_OF + elsewhere.fqn());
            }
        }
        return null;
    }

    private static String staleView(String what)
    {
        return "EDT has not yet recomputed its view of this section after another change to " + what //$NON-NLS-1$
            + ", so this batch was checked against an outdated state."; //$NON-NLS-1$
    }
}
