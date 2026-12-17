/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandModelNames.COMMAND_GROUP_PREFIX;
import static com.ditrix.edt.mcp.server.utils.CommandModelNames.commandNames;
import static com.ditrix.edt.mcp.server.utils.CommandSnapshots.ownedByExtension;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.cmi.model.deriveddata.ActionPanel;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandContainer;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItem;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItemGroup;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CustomCommandItemGroup;
import com._1c.g5.v8.dt.cmi.model.deriveddata.NavigationPanel;
import com._1c.g5.v8.dt.cmi.model.deriveddata.UnresolvedCommand;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;

/** Builds the panel groups and command items in EDT display order. */
final class CommandPanels
{
    private CommandPanels() { }

    static CommandInterfaceSection buildSection(CommandContainer container, CommandInterfaceAddress address)
    {
        List<Group> groups = new ArrayList<>();
        NavigationPanel navigation = container.getNavigationPanel();
        if (navigation != null)
        {
            addStandard(groups, navigation.getImportantGroup(), "NavigationPanelImportant", Panel.NAVIGATION); //$NON-NLS-1$
            addStandard(groups, navigation.getOrdinaryGroup(), "NavigationPanelOrdinary", Panel.NAVIGATION); //$NON-NLS-1$
            addStandard(groups, navigation.getSeeAlsoGroup(), "NavigationPanelSeeAlso", Panel.NAVIGATION); //$NON-NLS-1$
            addCustom(groups, navigation.getCustomGroups(), Panel.NAVIGATION);
        }
        ActionPanel actions = container.getActionPanel();
        if (actions != null)
        {
            addStandard(groups, actions.getCreateGroup(), "ActionsPanelCreate", Panel.ACTIONS); //$NON-NLS-1$
            addStandard(groups, actions.getReportsGroup(), "ActionsPanelReports", Panel.ACTIONS); //$NON-NLS-1$
            addStandard(groups, actions.getToolsGroup(), "ActionsPanelTools", Panel.ACTIONS); //$NON-NLS-1$
            addCustom(groups, actions.getCustomGroups(), Panel.ACTIONS);
        }
        return new CommandInterfaceSection(address.ownerFqn(), address.canonicalFqn(), groups);
    }

    private static void addStandard(List<Group> groups, CommandItemGroup itemGroup, String id, Panel panel)
    {
        if (itemGroup == null || itemGroup.getCommandGroup() == null)
        {
            return;
        }
        CommandGroup commandGroup = itemGroup.getCommandGroup();
        String russian = commandGroup instanceof StandardCommandGroup && !commandGroup.eIsProxy()
            ? ((StandardCommandGroup)commandGroup).getNameRu() : null;
        Group group = new Group(id, russian, panel, false, commandGroup, itemGroup.isItemsOrderCustomized());
        group.derived = itemGroup;
        addItems(group, itemGroup);
        groups.add(group);
    }

    private static void addCustom(List<Group> groups, List<CustomCommandItemGroup> customGroups, Panel panel)
    {
        for (CustomCommandItemGroup itemGroup : customGroups)
        {
            CommandGroup commandGroup = itemGroup.getCommandGroup();
            // An unresolved group is not a target anyone can address.
            if (!(commandGroup instanceof com._1c.g5.v8.dt.metadata.mdclass.CommandGroup) || commandGroup.eIsProxy())
            {
                continue;
            }
            Group group = new Group(COMMAND_GROUP_PREFIX + ((MdObject)commandGroup).getName(), null, panel, true,
                commandGroup, itemGroup.isItemsOrderCustomized());
            group.derived = itemGroup;
            addItems(group, itemGroup);
            groups.add(group);
        }
    }

    private static void addItems(Group group, CommandItemGroup itemGroup)
    {
        for (CommandItem commandItem : itemGroup.getItems())
        {
            Command command = commandItem.getCommand();
            if (command == null)
            {
                continue;
            }
            Visibility visibility = visibilityOf(commandItem.getVisibility());
            if (command instanceof UnresolvedCommand)
            {
                // The stored proxy, as the editor hands it to the tasks, never the derived stand-in.
                UnresolvedCommand unresolved = (UnresolvedCommand)command;
                Item item = new Item(String.valueOf(unresolved.getProxyName()), null,
                    unresolved.getProxyCommand(), visibility, commandItem.isVisibilityCustomized(),
                    commandItem.isGroupCustomized(), false, false);
                item.derived = commandItem;
                group.items.add(item);
            }
            else
            {
                String[] names = commandNames(command);
                if (names != null)
                {
                    Item item = new Item(names[0], names[1], command, visibility,
                        commandItem.isVisibilityCustomized(), commandItem.isGroupCustomized(), true,
                        ownedByExtension(command));
                    item.derived = commandItem;
                    group.items.add(item);
                }
            }
        }
    }

    static Visibility visibilityOf(AdjustableBoolean value)
    {
        return new Visibility(value != null && value.isCommon(), AdjustableBooleanSupport.roleValues(value));
    }
}
