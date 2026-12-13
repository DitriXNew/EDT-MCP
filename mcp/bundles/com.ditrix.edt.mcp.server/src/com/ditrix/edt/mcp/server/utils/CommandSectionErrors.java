/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Policy;

/** Explains unavailable commands, invalid groups and pending membership changes. */
final class CommandSectionErrors
{
    private CommandSectionErrors() { }

    /** How many section commands an unknown-command error lists. */
    private static final int LISTED_COMMANDS = 40;

    static String membershipPendingError(String at, Item item)
    {
        return at + " depends on '" + item.fqn //$NON-NLS-1$
            + "' after its stored placement was removed in this batch. " //$NON-NLS-1$
            + "Submit the removal separately, then read the recomputed section with get_metadata_details " //$NON-NLS-1$
            + "and apply dependent edits in a separate call."; //$NON-NLS-1$
    }

    static String foreignCommandError(CommandInterfaceSection section, String at, Item item, Policy policy)
    {
        List<String> own = new ArrayList<>();
        for (Group group : section.groups())
        {
            for (Item candidate : group.items)
            {
                if (candidate.resolved && candidate.own)
                {
                    own.add(candidate.fqn);
                }
            }
        }
        return at + ".command '" + item.fqn + "' belongs to " + commandOwnerFqn(item.fqn) //$NON-NLS-1$ //$NON-NLS-2$
            + ", an object adopted from the base configuration: in an adopted section (" //$NON-NLS-1$
            + policy.sectionFqn + ") an extension changes only its own commands here. Its own commands in " //$NON-NLS-1$
            + "this section: " + (own.isEmpty() ? "none" : String.join(", ", own)) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    /** The object a command FQN belongs to: {@code Catalog.X.StandardCommand.Y} gives {@code Catalog.X}. */
    private static String commandOwnerFqn(String commandFqn)
    {
        for (String infix : new String[] { ".StandardCommand.", ".Command." }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            int at = commandFqn.indexOf(infix);
            if (at > 0)
            {
                return commandFqn.substring(0, at);
            }
        }
        return commandFqn;
    }

    static String unknownCommandError(CommandInterfaceSection section, String at, String commandRef, Policy policy)
    {
        if ("Configuration.MainSectionCommandInterface".equals(section.addressFqn)) //$NON-NLS-1$
        {
            return at + " '" + MetadataTypeUtils.toCanonicalEnglishFqn(commandRef) //$NON-NLS-1$
                + "' is not in the command interface of Configuration. With included subsystems, the " //$NON-NLS-1$
                + "main section lists stored placements. Use mainSection:'add' with a resolved " //$NON-NLS-1$
                + "command of this project (only an extension's own commands in an extension)."; //$NON-NLS-1$
        }
        List<String> listed = new ArrayList<>();
        int total = listCommands(section, listed);
        StringBuilder sb = new StringBuilder();
        sb.append(at).append(" '").append(commandRef).append("' is not in the command interface of ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(section.ownerFqn()).append(". A section shows the commands of its content objects and the " //$NON-NLS-1$
                + "common commands in its content; address a command as 'Report.<Name>.StandardCommand.Open', " //$NON-NLS-1$
                + "'<Type>.<Name>.Command.<Name>' or 'CommonCommand.<Name>'. If the object is not in the " //$NON-NLS-1$
                + "content yet, add it first with modify_metadata(fqn='").append(section.ownerFqn()) //$NON-NLS-1$
            .append("', content=[{op:'add', metadata:'<Type>.<Name>'}]) - the section is recomputed a " //$NON-NLS-1$
                + "moment later. "); //$NON-NLS-1$
        return describeUnknownCommand(section, policy, listed, total, sb);
    }

    private static int listCommands(CommandInterfaceSection section, List<String> listed)
    {
        int total = 0;
        for (Group group : section.groups())
        {
            for (Item item : group.items)
            {
                if (!item.resolved)
                {
                    continue;
                }
                total++;
                if (listed.size() < LISTED_COMMANDS)
                {
                    listed.add(item.fqn);
                }
            }
        }
        return total;
    }

    private static String describeUnknownCommand(CommandInterfaceSection section, Policy policy, List<String> listed, int total, StringBuilder sb)
    {
        if (total == 0)
        {
            sb.append("The section has no commands yet."); //$NON-NLS-1$
        }
        else
        {
            sb.append("Commands of the section: ").append(String.join(", ", listed)); //$NON-NLS-1$ //$NON-NLS-2$
            if (total > listed.size())
            {
                sb.append(" ... (").append(total - listed.size()) //$NON-NLS-1$
                    .append(" more; get_metadata_details on '").append(section.addressFqn).append("' lists all)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append('.');
        }
        if (policy.unknownCommandHint != null)
        {
            sb.append(' ').append(policy.unknownCommandHint);
        }
        return sb.toString();
    }

    static String unknownGroupError(CommandInterfaceSection section, String at, String groupRef)
    {
        List<String> names = new ArrayList<>();
        for (Group group : section.groups())
        {
            names.add(group.displayName());
        }
        return at + " '" + groupRef + "' is not a panel group of " + section.ownerFqn() + ". Use one of: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join(", ", names) + ". A configuration command group is addressed as " //$NON-NLS-1$ //$NON-NLS-2$
            + "'CommandGroup.<Name>' and must belong to the navigation or actions panel."; //$NON-NLS-1$
    }
}
