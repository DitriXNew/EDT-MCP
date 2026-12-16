/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandEntryValues.applyVisibility;
import static com.ditrix.edt.mcp.server.utils.CommandEntryValues.stringValue;
import static com.ditrix.edt.mcp.server.utils.CommandEntryValues.validateReferences;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_AFTER;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_BEFORE;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_COMMAND;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_GROUP;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_MAIN_SECTION;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_ROLES;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.KEY_VISIBLE;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.validateMainSectionEntry;
import static com.ditrix.edt.mcp.server.utils.CommandNames.normalizeCommandFqn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Policy;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;

/** Simulates one ordered batch without mutating the stored section. */
final class CommandSimulation
{
    private static final Set<String> ENTRY_KEYS = new LinkedHashSet<>(
        java.util.Arrays.asList(KEY_COMMAND, KEY_VISIBLE, KEY_ROLES, KEY_GROUP, KEY_AFTER, KEY_BEFORE,
            KEY_MAIN_SECTION));

    private final CommandInterfaceSection section;
    private final UnaryOperator<String> roleResolver;
    private final Policy policy;
    private final List<Item> planningOrder = new ArrayList<>();
    private final Map<Item, Group> groupOf = new IdentityHashMap<>();
    private final Map<Group, List<Item>> orderOf = new IdentityHashMap<>();
    private final Map<Item, Visibility> visibilityOf = new IdentityHashMap<>();
    private final Set<Item> membershipAsked = new LinkedHashSet<>();
    private final Set<Item> membershipPending = new LinkedHashSet<>();
    private final Map<Group, Item> pendingOrderGroups = new IdentityHashMap<>();
    private final Set<Item> placements;
    private final Set<Item> removed = new LinkedHashSet<>();
    private final Set<Group> ordered = new LinkedHashSet<>();
    private final Set<Item> touched = new LinkedHashSet<>();
    private final Set<Item> visibilityAsked = new LinkedHashSet<>();
    private final Set<Item> layoutAsked = new LinkedHashSet<>();
    private final Map<Item, Group> initialGroups;

    CommandSimulation(CommandInterfaceSection section, UnaryOperator<String> roleResolver, Policy policy)
    {
        this.section = section;
        this.roleResolver = roleResolver;
        this.policy = policy;
        placements = new LinkedHashSet<>(section.mainSectionPlacements);
        for (Group group : section.groups())
        {
            orderOf.put(group, new ArrayList<>(group.items));
            for (Item item : group.items)
            {
                groupOf.put(item, group);
                planningOrder.add(item);
                visibilityOf.put(item, item.visibility);
            }
        }
        initialGroups = new IdentityHashMap<>(groupOf);
        for (Item candidate : section.mainSectionCandidates.keySet())
        {
            planningOrder.add(candidate);
            visibilityOf.put(candidate, candidate.visibility);
        }
    }

    PlanResult plan(List<JsonObject> entries)
    {
        for (int i = 0; i < entries.size(); i++)
        {
            String err = applyEntry(i, entries.get(i));
            if (err != null)
            {
                return PlanResult.failed(err);
            }
        }

        for (Group group : ordered)
        {
            Item pending = pendingOrderGroups.get(group);
            if (pending != null)
            {
                return PlanResult.failed(CommandSectionErrors.membershipPendingError("Ordering group '" + group.id + "'", //$NON-NLS-1$ //$NON-NLS-2$
                    pending));
            }
        }

        Plan plan = new Plan();
        plan.section = section;
        plan.mainSectionAsked.addAll(membershipAsked);
        for (Item item : planningOrder)
        {
            if (!touched.contains(item))
            {
                continue;
            }
            recordItem(plan, item);
        }
        recordOrder(plan);
        recordRequests(plan);
        return new PlanResult(plan, null);
    }

    private void recordItem(Plan plan, Item item)
    {
        Group initial = initialGroups.get(item);
        Group destination = groupOf.get(item);
        boolean wasPlaced = section.mainSectionPlacements.contains(item);
        boolean isPlaced = placements.contains(item);
        if (removed.contains(item) && (wasPlaced || item.visibilityCustomized))
        {
            plan.removed.add(item);
            plan.mainSection.put(item, false);
        }
        if (destination != null && isPlaced && (initial == null || plan.removed.contains(item)))
        {
            plan.mainSection.put(item, true);
        }
        if (destination == null)
        {
            return;
        }
        recordPlacement(plan, item, initial, destination, wasPlaced, isPlaced);
    }

    private void recordPlacement(Plan plan, Item item, Group initial, Group destination,
        boolean wasPlaced, boolean isPlaced)
    {
        boolean reset = plan.removed.contains(item);
        if (!visibilityOf.get(item).equals(reset ? naturalVisibility(item) : item.visibility))
        {
            plan.visibility.put(item, visibilityOf.get(item));
        }
        Group baseline = initial == null || reset ? section.defaultGroups.get(item) : initial;
        // A stored default-group placement still needs clearing when the displayed group is unchanged.
        boolean restoreAutomatic = wasPlaced && !isPlaced && !reset;
        if (destination != baseline || restoreAutomatic)
        {
            plan.placement.put(item, destination);
        }
    }

    private void recordOrder(Plan plan)
    {
        for (Group group : ordered)
        {
            List<Item> finalOrder = orderOf.get(group);
            if (!finalOrder.equals(group.items) || plan.placement.containsValue(group))
            {
                plan.order.put(group, new ArrayList<>(finalOrder));
            }
        }
        if (!policy.orderAllowed)
        {
            // The order of such a section is not written: a moved command only changes its group.
            plan.order.clear();
        }
    }

    private void recordRequests(Plan plan)
    {
        plan.visibilityAsked.addAll(visibilityAsked);
        for (Item item : layoutAsked)
        {
            if (groupOf.get(item) != null)
            {
                plan.layoutAsked.put(item, groupOf.get(item));
            }
        }
        for (Item item : touched)
        {
            plan.touched.add(item.fqn);
            if (!plan.mainSection.containsKey(item) && !plan.visibility.containsKey(item)
                && !plan.placement.containsKey(item)
                && !orderedGroupMoved(plan, item, groupOf))
            {
                plan.unchanged.add(item.fqn);
            }
        }
    }

    private Visibility naturalVisibility(Item item)
    {
        return section.defaultVisibility.getOrDefault(item, new Visibility(true, Collections.emptyMap()));
    }

    private static boolean orderedGroupMoved(Plan plan, Item item, Map<Item, Group> groupOf)
    {
        List<Item> order = plan.order.get(groupOf.get(item));
        return order != null;
    }

    private String applyEntry(int index, JsonObject entry)
    {
        String at = "commands[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        String error = validateKeys(at, entry);
        if (error != null) return error;
        String commandRef = stringValue(entry, KEY_COMMAND);
        String membership = stringValue(entry, KEY_MAIN_SECTION);
        Item item = command(commandRef, section.mainSectionCandidates.keySet(), true);
        if (item != null && membershipPending.contains(item))
        {
            return CommandSectionErrors.membershipPendingError(at, item);
        }
        if (item == null || membership == null && !groupOf.containsKey(item))
        {
            return CommandSectionErrors.unknownCommandError(section, at + ".command", commandRef, policy); //$NON-NLS-1$
        }
        if (!policy.foreignCommandsAllowed && !item.own)
        {
            return CommandSectionErrors.foreignCommandError(section, at, item, policy);
        }
        return new EntryEdit(at, entry, item, membership).apply();
    }

    private Item command(String commandRef, Set<Item> candidates, boolean requireResolved)
    {
        Item item = section.findItem(commandRef);
        if (item != null) return item;
        String wanted = normalizeCommandFqn(commandRef);
        for (Item candidate : candidates)
        {
            if (requireResolved && !candidate.resolved) continue;
            if (candidate.fqn.equalsIgnoreCase(wanted)
                || candidate.russianFqn != null && candidate.russianFqn.equalsIgnoreCase(wanted))
            {
                return candidate;
            }
        }
        return null;
    }

    private String validateKeys(String at, JsonObject entry)
    {
        if (entry == null)
        {
            return at + " is not an object: pass {command, visible?, roles?, group?, after?, before?}."; //$NON-NLS-1$
        }
        for (String key : entry.keySet())
        {
            if (!ENTRY_KEYS.contains(key))
            {
                return at + " has an unknown key '" + key + "'. Accepted keys: " //$NON-NLS-1$ //$NON-NLS-2$
                    + String.join(", ", ENTRY_KEYS) + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        String commandRef = stringValue(entry, KEY_COMMAND);
        if (commandRef == null || commandRef.isEmpty())
        {
            return at + ".command is required: the command FQN, e.g. 'Report.Sales.StandardCommand.Open' " //$NON-NLS-1$
                + "or 'CommonCommand.Print'."; //$NON-NLS-1$
        }
        if (entry.has(KEY_MAIN_SECTION))
        {
            if (!"Configuration.MainSectionCommandInterface".equals(section.addressFqn)) //$NON-NLS-1$
            {
                return at + ".mainSection requires Configuration.MainSectionCommandInterface, not " //$NON-NLS-1$
                    + section.addressFqn + "; omit mainSection for this address."; //$NON-NLS-1$
            }
            String invalid = validateMainSectionEntry(entry, at);
            if (invalid != null)
            {
                return invalid;
            }
        }
        return null;
    }

    private final class EntryEdit
    {
        private final String at;
        private final JsonObject entry;
        private final Item item;
        private final String membership;
        private final boolean hasVisible;
        private final boolean hasRoles;
        private final String groupRef;
        private final String after;
        private final String before;

        EntryEdit(String at, JsonObject entry, Item item, String membership)
        {
            this.at = at;
            this.entry = entry;
            this.item = item;
            this.membership = membership;
            hasVisible = entry.has(KEY_VISIBLE);
            hasRoles = entry.has(KEY_ROLES);
            groupRef = stringValue(entry, KEY_GROUP);
            after = stringValue(entry, KEY_AFTER);
            before = stringValue(entry, KEY_BEFORE);
        }

        String apply()
        {
            String invalid = validateReferences(at, entry);
            if (invalid != null) return invalid;
            invalid = validateChanges();
            if (invalid != null) return invalid;
            invalid = updateMembership();
            if (invalid != null) return invalid;
            recordRequests();
            if (hasVisible || hasRoles)
            {
                invalid = applyVisibility(at, entry, item, hasVisible, hasRoles, roleResolver, visibilityOf);
                if (invalid != null) return invalid;
            }
            if (groupRef != null)
            {
                invalid = move();
                if (invalid != null) return invalid;
            }
            return order();
        }

        private boolean empty()
        {
            return membership == null && !hasVisible && !hasRoles
                && groupRef == null && after == null && before == null;
        }

        private String validateChanges()
        {
            if (empty())
            {
                return at + " ('" + stringValue(entry, KEY_COMMAND) + "') changes nothing: set 'visible', 'roles', 'group', " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'after' or 'before'."; //$NON-NLS-1$
            }
            if (!policy.orderAllowed && (after != null || before != null))
            {
                return at + " sets '" + (after != null ? KEY_AFTER : KEY_BEFORE) + "': the order of an adopted " //$NON-NLS-1$ //$NON-NLS-2$
                    + "section (" + policy.sectionFqn + ") is merged with the base configuration's order by the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "platform, which this tool does not write. Use 'visible', 'roles' or 'group' only."; //$NON-NLS-1$
            }
            if (after != null && before != null)
            {
                return at + " sets both 'after' and 'before': pass only one anchor command."; //$NON-NLS-1$
            }
            return null;
        }

        private String updateMembership()
        {
            if (membership != null)
            {
                membershipAsked.add(item);
            }
            if ("remove".equals(membership)) //$NON-NLS-1$
            {
                return remove();
            }
            else if ("add".equals(membership) && !groupOf.containsKey(item)) //$NON-NLS-1$
            {
                Group natural = section.defaultGroups.get(item);
                if (natural == null)
                {
                    return at + ".command '" + item.fqn + "' has no section group; " //$NON-NLS-1$ //$NON-NLS-2$
                        + "choose a navigation/actions command with get_metadata_details."; //$NON-NLS-1$
                }
                groupOf.put(item, natural);
                orderOf.get(natural).add(item);
                placements.add(item);
            }
            return null;
        }

        private String remove()
        {
            if (!placements.remove(item))
            {
                return at + ".mainSection:'remove': '" + item.fqn //$NON-NLS-1$
                    + "' has no stored main-section placement; " //$NON-NLS-1$
                    + "use visible:false to hide an automatically listed command."; //$NON-NLS-1$
            }
            removed.add(item);
            membershipPending.add(item);
            Group current = groupOf.remove(item);
            if (current != null)
            {
                orderOf.get(current).remove(item);
            }
            if (!section.managedMainSection)
            {
                Group natural = section.defaultGroups.get(item);
                pendingOrderGroups.put(current, item);
                if (natural != null)
                {
                    groupOf.put(item, natural);
                    // Membership is known, but its automatic position requires EDT recomputation.
                    pendingOrderGroups.put(natural, item);
                }
            }
            visibilityOf.put(item, naturalVisibility(item));
            return null;
        }

        private void recordRequests()
        {
            touched.add(item);
            if (hasVisible || hasRoles)
            {
                visibilityAsked.add(item);
            }
            if (groupRef != null || after != null || before != null)
            {
                layoutAsked.add(item);
            }
        }

        private String move()
        {
            Group target = section.findGroup(groupRef);
            if (target == null)
            {
                return CommandSectionErrors.unknownGroupError(section, at + ".group", groupRef); //$NON-NLS-1$
            }
            Group current = groupOf.get(item);
            adjustPlacement(current, target);
            if (current != target)
            {
                orderOf.get(current).remove(item);
                if (!membershipPending.contains(item))
                {
                    orderOf.get(target).add(item);
                }
                groupOf.put(item, target);
            }
            return null;
        }

        private void adjustPlacement(Group current, Group target)
        {
            if (section.defaultGroups.containsKey(item))
            {
                if (section.managedMainSection || target != section.defaultGroups.get(item))
                {
                    placements.add(item);
                }
                else
                {
                    if (placements.remove(item))
                    {
                        membershipPending.add(item);
                        pendingOrderGroups.put(current, item);
                        pendingOrderGroups.put(target, item);
                    }
                }
            }
        }

        private String order()
        {
            String anchorRef = after != null ? after : before;
            if (anchorRef == null) return null;
            String key = after != null ? KEY_AFTER : KEY_BEFORE;
            Item anchor = command(anchorRef, groupOf.keySet(), false);
            return placeAtAnchor(key, anchorRef, anchor);
        }

        private String placeAtAnchor(String key, String anchorRef, Item anchor)
        {
            if (anchor != null && membershipPending.contains(anchor))
            {
                return CommandSectionErrors.membershipPendingError(at + "." + key, anchor); //$NON-NLS-1$
            }
            if (anchor == null || !groupOf.containsKey(anchor))
            {
                return CommandSectionErrors.unknownCommandError(section, at + "." + key, anchorRef, policy); //$NON-NLS-1$
            }
            if (anchor == item)
            {
                return at + "." + key + " names the command itself ('" + anchorRef //$NON-NLS-1$ //$NON-NLS-2$
                    + "'): anchor it to another command of the group."; //$NON-NLS-1$
            }
            Group target = groupOf.get(item);
            Group anchorGroup = groupOf.get(anchor);
            if (anchorGroup != target)
            {
                return at + "." + key + " anchor '" + anchor.fqn + "' is in group " + anchorGroup.id //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ", but '" + item.fqn + "' is in group " + target.id + " at that point. Add " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "group:'" + anchorGroup.id + "' to the same entry to move it there, or anchor it to " //$NON-NLS-1$ //$NON-NLS-2$
                    + "a command of " + target.id + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            List<Item> order = orderOf.get(target);
            order.remove(item);
            int anchorIndex = order.indexOf(anchor);
            order.add(after != null ? anchorIndex + 1 : anchorIndex, item);
            ordered.add(target);
            return null;
        }
    }
}
