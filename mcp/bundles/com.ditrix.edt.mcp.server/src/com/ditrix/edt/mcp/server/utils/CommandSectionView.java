/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;

/** Renders effective section membership and unresolved stored commands. */
final class CommandSectionView
{
    private CommandSectionView() { }

    static String render(CommandInterfaceSection section, String note, boolean extensionView)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Command interface: ").append(section.ownerFqn()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("Commands by panel group in display order. 'Visible' is the common visibility; role " //$NON-NLS-1$
            + "overrides follow it. Edit with modify_metadata(fqn='").append(section.addressFqn) //$NON-NLS-1$
            .append("', commands=[...]).\n\n"); //$NON-NLS-1$
        if (note != null && !note.isEmpty())
        {
            sb.append("> ").append(note).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!section.mainSectionPlacements.isEmpty())
        {
            sb.append("Stored main-section placement can be removed with mainSection:'remove'; this also " //$NON-NLS-1$
                + "clears that command's visibility/order overrides. Without included subsystems, an " //$NON-NLS-1$
                + "automatically listed command remains in the section.\n\n"); //$NON-NLS-1$
        }
        List<Item> unresolved = new ArrayList<>();
        for (Group group : section.groups())
        {
            appendGroup(section, sb, group, unresolved, extensionView);
        }
        if (!unresolved.isEmpty())
        {
            List<String> names = new ArrayList<>();
            for (Item item : unresolved)
            {
                names.add(item.fqn);
            }
            sb.append("**Unresolved stored commands** (the section stores settings for commands that no " //$NON-NLS-1$
                + "longer resolve): ").append(MarkdownUtils.escapeMarkdown(String.join(", ", names))) //$NON-NLS-1$
                .append("\n\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    private static void appendGroup(CommandInterfaceSection section, StringBuilder sb, Group group, List<Item> unresolved, boolean extensionView)
    {
        sb.append("### ").append(group.displayName()).append(" - ").append(group.panel.label()); //$NON-NLS-1$ //$NON-NLS-2$
        if (group.custom)
        {
            sb.append(", command group"); //$NON-NLS-1$
        }
        sb.append(", order: ").append(group.orderCustomized ? "custom" : "automatic").append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        List<Item> resolvedItems = new ArrayList<>();
        for (Item item : group.items)
        {
            if (item.resolved)
            {
                resolvedItems.add(item);
            }
            else
            {
                unresolved.add(item);
            }
        }
        if (resolvedItems.isEmpty())
        {
            sb.append("_(empty)_\n\n"); //$NON-NLS-1$
            return;
        }
        appendItems(section, sb, resolvedItems, extensionView);
    }

    private static void appendItems(CommandInterfaceSection section, StringBuilder sb, List<Item> resolvedItems, boolean extensionView)
    {
        sb.append(extensionView
            ? MarkdownUtils.tableHeader("#", "Command", "Origin", "Visible", "Role overrides", "Customized") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            : MarkdownUtils.tableHeader("#", "Command", "Visible", "Role overrides", "Customized")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        int n = 1;
        for (Item item : resolvedItems)
        {
            String visible = item.visibility.common ? "yes" : "no"; //$NON-NLS-1$ //$NON-NLS-2$
            String origin = item.own ? "extension" : "base"; //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(extensionView
                ? MarkdownUtils.tableRow(String.valueOf(n++), item.fqn, origin,
                    visible, roleCell(item.visibility), customizedCell(section, item))
                : MarkdownUtils.tableRow(String.valueOf(n++), item.fqn, visible, roleCell(item.visibility),
                    customizedCell(section, item)));
        }
        sb.append('\n');
    }

    private static String roleCell(Visibility visibility)
    {
        if (visibility.roles.isEmpty())
        {
            return "-"; //$NON-NLS-1$
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : visibility.roles.entrySet())
        {
            parts.add(e.getKey() + ": " + (Boolean.TRUE.equals(e.getValue()) ? "yes" : "no")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return String.join(", ", parts); //$NON-NLS-1$
    }

    private static String customizedCell(CommandInterfaceSection section, Item item)
    {
        List<String> parts = new ArrayList<>();
        if (section.mainSectionPlacements.contains(item))
        {
            parts.add("main-section placement"); //$NON-NLS-1$
        }
        if (item.groupCustomized)
        {
            parts.add("placement"); //$NON-NLS-1$
        }
        if (item.visibilityCustomized)
        {
            parts.add("visibility"); //$NON-NLS-1$
        }
        return parts.isEmpty() ? "-" : String.join(", ", parts); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
