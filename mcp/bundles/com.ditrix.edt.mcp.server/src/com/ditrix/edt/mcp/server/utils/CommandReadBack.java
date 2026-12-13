/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.effectivePlacement;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.DEFAULT;
import static com.ditrix.edt.mcp.server.utils.CommandModelNames.groupName;
import static com.ditrix.edt.mcp.server.utils.CommandModelNames.nameOf;
import static com.ditrix.edt.mcp.server.utils.CommandPanels.visibilityOf;

import java.util.Map;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.mcore.Command;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Reads customized command properties from the committed section. */
final class CommandReadBack
{
    private CommandReadBack() { }

    /**
     * What the command interface stores for every command an entry named and for the ordered groups,
     * read after the write. Package-visible for tests.
     */
    static JsonObject storedState(IBmTransaction tx, String fqn, Plan plan)
    {
        IBmObject top = fqn == null ? null : tx.getTopObjectByFqn(fqn);
        CommandInterface commandInterface = top instanceof CommandInterface ? (CommandInterface)top : null;
        JsonObject perCommand = new JsonObject();
        for (String command : plan.touched())
        {
            JsonObject entry = new JsonObject();
            entry.add("visible", storedVisibility(commandInterface, command)); //$NON-NLS-1$
            entry.addProperty("group", storedGroup(commandInterface, command)); //$NON-NLS-1$
            perCommand.add(command, entry);
        }
        JsonObject orders = new JsonObject();
        for (Group group : plan.order().keySet())
        {
            orders.add(group.id(), storedOrder(commandInterface, group.id()));
        }
        JsonObject stored = new JsonObject();
        stored.add("commands", perCommand); //$NON-NLS-1$
        stored.add("order", orders); //$NON-NLS-1$
        return stored;
    }

    private static JsonElement storedVisibility(CommandInterface commandInterface, String command)
    {
        if (commandInterface != null && commandInterface.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment : CommandInterfaceFragments.visibility(commandInterface))
            {
                if (command.equals(nameOf(fragment.getCommand())))
                {
                    Visibility v = visibilityOf(fragment.getVisible());
                    JsonObject roles = new JsonObject();
                    for (Map.Entry<String, Boolean> e : v.roles().entrySet())
                    {
                        roles.addProperty(e.getKey(), e.getValue());
                    }
                    JsonObject value = new JsonObject();
                    value.addProperty("common", v.common()); //$NON-NLS-1$
                    value.add("roles", roles); //$NON-NLS-1$
                    return value;
                }
            }
        }
        return new JsonPrimitive(DEFAULT);
    }

    private static String storedGroup(CommandInterface commandInterface, String command)
    {
        if (commandInterface != null && commandInterface.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment : CommandInterfaceFragments.placements(commandInterface))
            {
                for (Command c : fragment.getCommands())
                {
                    if (command.equals(nameOf(c)))
                    {
                        // The last fragment listing it decides, as in the staleness check.
                        return groupName(effectivePlacement(commandInterface, c).getGroup());
                    }
                }
            }
        }
        return DEFAULT;
    }

    private static JsonArray storedOrder(CommandInterface commandInterface, String groupId)
    {
        JsonArray order = new JsonArray();
        if (commandInterface != null && commandInterface.getCommandsOrder() != null)
        {
            for (CommandsOrderFragment fragment : CommandInterfaceFragments.orders(commandInterface))
            {
                if (groupId.equals(groupName(fragment.getGroup())))
                {
                    for (Command c : fragment.getCommands())
                    {
                        order.add(nameOf(c));
                    }
                }
            }
        }
        return order;
    }
}
