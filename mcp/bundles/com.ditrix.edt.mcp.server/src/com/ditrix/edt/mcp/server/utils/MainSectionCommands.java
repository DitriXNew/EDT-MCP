/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.effectivePlacement;
import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.storedVisible;
import static com.ditrix.edt.mcp.server.utils.CommandModelNames.commandNames;
import static com.ditrix.edt.mcp.server.utils.CommandModelNames.groupName;
import static com.ditrix.edt.mcp.server.utils.CommandPanels.visibilityOf;
import static com.ditrix.edt.mcp.server.utils.CommandSnapshots.ownedByExtension;

import java.util.List;

import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.cmi.model.util.CommandInterfaceUtil;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.CommandGroupCategory;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommandSource;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.MetadataNode;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;

/** Adds requested project commands to the main section and records their defaults. */
final class MainSectionCommands
{
    private MainSectionCommands() { }

    static final String STANDARD_COMMAND_INFIX = ".StandardCommand."; //$NON-NLS-1$

    /** Captures stored placement independently of derived's group-customized flag. In the caller's read/write. */
    static void prepareMainSection(CommandInterfaceSection section, Configuration config, CommandInterface stored)
    {
        section.managedMainSection = config.getSubsystems().stream().anyMatch(Subsystem::isIncludeInCommandInterface);
        for (Group group : section.groups())
        {
            for (Item item : group.items())
            {
                if (!item.resolved)
                {
                    continue;
                }
                Command command = (Command)item.handle();
                section.defaultGroups.put(item, section.findGroup(groupName(defaultGroup(command))));
                section.defaultVisibility.put(item, visibilityOf(CmiModelUtil.getDefaultCommandVisible(command)));
                if (effectivePlacement(stored, command) != null)
                {
                    section.mainSectionPlacements.add(item);
                }
            }
        }
    }

    /** Resolves only requested missing candidates through this project's metadata, never through another project. */
    static void addMainSectionCandidates(CommandInterfaceSection section, Configuration config,
        List<JsonObject> entries)
    {
        addMainSectionCandidates(section, config, entries, null);
    }

    static void addMainSectionCandidates(CommandInterfaceSection section, Configuration config,
        List<JsonObject> entries, CommandInterface stored)
    {
        if (entries == null)
        {
            return;
        }
        for (JsonObject entry : entries)
        {
            if (entry == null || !entry.has(CommandInterfaceSection.KEY_MAIN_SECTION))
            {
                continue;
            }
            String ref = CommandEntryValues.stringValue(entry, CommandInterfaceSection.KEY_COMMAND);
            if (section.findItem(ref) != null)
            {
                continue;
            }
            Command command = resolveMainSectionCommand(config, ref);
            addCandidate(section, stored, command);
        }
    }

    private static void addCandidate(CommandInterfaceSection section, CommandInterface stored, Command command)
    {
        String[] names = command instanceof MdObject
            ? new String[] { MetadataNodeResolver.resolvableAddressOf((MdObject)command), null }
            : commandNames(command);
        if (names == null || names[0] == null
            || section.mainSectionCandidates.keySet().stream().anyMatch(i -> i.fqn.equals(names[0])))
        {
            return;
        }
        Group group = candidateGroup(section, command);
        if (group == null) return;
        AdjustableBoolean visible = storedVisible(stored, command);
        Visibility natural = visibilityOf(CmiModelUtil.getDefaultCommandVisible(command));
        Item item = new Item(names[0], names[1], command,
            visible == null ? natural : visibilityOf(visible), visible != null, false, true,
            ownedByExtension(command));
        if (effectivePlacement(stored, command) != null)
        {
            section.mainSectionPlacements.add(item);
        }
        section.mainSectionCandidates.put(item, group);
        section.defaultGroups.put(item, group);
        section.defaultVisibility.put(item, natural);
    }

    private static Group candidateGroup(CommandInterfaceSection section, Command command)
    {
        CommandGroup modelGroup = defaultGroup(command);
        CommandGroupCategory category = CmiModelUtil.getCommandGroupCategory(modelGroup);
        if (modelGroup == null || modelGroup.eIsProxy()
            || category != CommandGroupCategory.NAVIGATION_PANEL && category != CommandGroupCategory.ACTIONS_PANEL)
        {
            return null; // form-panel commands and unresolved groups are not section candidates
        }
        Group group = section.findGroup(groupName(modelGroup));
        if (group == null)
        {
            boolean custom = modelGroup instanceof com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
            group = new Group(groupName(modelGroup), null,
                category == CommandGroupCategory.NAVIGATION_PANEL ? Panel.NAVIGATION : Panel.ACTIONS,
                custom, modelGroup, false);
            section.addCandidateGroup(group);
        }
        return group;
    }

    static Command resolveMainSectionCommand(Configuration config, String ref)
    {
        String canonical = CommandNames.normalizeCommandFqn(ref);
        if (canonical == null)
        {
            return null;
        }
        int standard = canonical.lastIndexOf(STANDARD_COMMAND_INFIX);
        if (standard > 0)
        {
            return findSectionCommand(config, canonical, standard);
        }
        MetadataNode node = MetadataNodeResolver.resolveExisting(config, canonical);
        return resolvedCommand(node);
    }

    private static Command resolvedCommand(MetadataNode node)
    {
        return node != null && node.object instanceof Command && !node.object.eIsProxy()
            ? (Command)node.object : null;
    }

    private static Command findSectionCommand(Configuration config, String canonical, int standard)
    {
        MetadataNode node = MetadataNodeResolver.resolveExisting(config, canonical.substring(0, standard));
        if (node != null && node.object instanceof StandardCommandSource)
        {
            String name = canonical.substring(standard + STANDARD_COMMAND_INFIX.length());
            for (StandardCommand command : ((StandardCommandSource)node.object).getStandardCommands())
            {
                if (name.equalsIgnoreCase(command.getName()) || name.equalsIgnoreCase(command.getNameRu()))
                {
                    return command.eIsProxy() ? null : command;
                }
            }
        }
        return null;
    }

    private static CommandGroup defaultGroup(Command command)
    {
        return CommandInterfaceUtil.getRealCommandGroup(CmiModelUtil.getDefaultCommandGroup(command));
    }
}
