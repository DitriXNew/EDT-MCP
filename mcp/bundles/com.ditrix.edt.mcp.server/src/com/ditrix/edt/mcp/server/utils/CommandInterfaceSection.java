/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * A model-free snapshot of one section's command interface - its panel groups in display order,
 * each with its commands in effective order and their visibility - plus the planner that turns a
 * {@code commands} payload into the platform changes that produce the requested END state.
 *
 * <p>The snapshot is taken from EDT's computed command interface (see
 * {@link CommandInterfaceSupport}); the {@code handle} fields carry the model objects the platform
 * tasks need and are opaque here, so this class stays testable without a model.</p>
 */
public final class CommandInterfaceSection
{
    /** The two panels of a section; form panels never appear in a section. */
    public enum Panel
    {
        NAVIGATION("navigation panel"), //$NON-NLS-1$
        ACTIONS("actions panel"); //$NON-NLS-1$

        private final String label;

        Panel(String label)
        {
            this.label = label;
        }

        /** @return the human-readable panel name */
        public String label()
        {
            return label;
        }
    }

    /** A panel group of the section. Identity-compared. */
    public static final class Group
    {
        final String id;
        final String russianId;
        final Panel panel;
        final boolean custom;
        final Object handle;
        final boolean orderCustomized;
        final List<Item> items = new ArrayList<>();
        /** EDT's computed group this was read from, or {@code null}. */
        Object derived;

        /**
         * @param id canonical id: a standard group name ({@code NavigationPanelImportant}) or
         *     {@code CommandGroup.<Name>}
         * @param russianId the Russian identifier of a standard group, or {@code null}
         * @param panel the panel the group belongs to
         * @param custom whether it is a configuration command group
         * @param handle the model command group handed to the platform tasks
         * @param orderCustomized whether the section stores an explicit order for the group
         */
        public Group(String id, String russianId, Panel panel, boolean custom, Object handle,
            boolean orderCustomized)
        {
            this.id = id;
            this.russianId = russianId;
            this.panel = panel;
            this.custom = custom;
            this.handle = handle;
            this.orderCustomized = orderCustomized;
        }

        /** @return the canonical id */
        public String id()
        {
            return id;
        }

        /** @return the model command group */
        public Object handle()
        {
            return handle;
        }

        /** @return the commands in effective order (read-only) */
        public List<Item> items()
        {
            return Collections.unmodifiableList(items);
        }

        String displayName()
        {
            return russianId == null || russianId.isEmpty() ? id : id + " (" + russianId + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A command of the section. Identity-compared. */
    public static final class Item
    {
        final String fqn;
        final String russianFqn;
        final Object handle;
        final Visibility visibility;
        final boolean visibilityCustomized;
        final boolean groupCustomized;
        final boolean resolved;
        /** Whether the project owning the section owns the command (always {@code true} in a configuration). */
        final boolean own;
        /** EDT's computed command item this was read from, or {@code null}. */
        Object derived;

        /**
         * @param fqn canonical English FQN, e.g. {@code Report.Sales.StandardCommand.Open}
         * @param russianFqn the same address with the standard command's Russian name, or {@code null}
         * @param handle the model command handed to the platform tasks
         * @param visibility the effective visibility
         * @param visibilityCustomized whether the section stores a visibility for it
         * @param groupCustomized whether the section stores a placement for it
         * @param resolved {@code false} for a stored command that no longer resolves
         */
        public Item(String fqn, String russianFqn, Object handle, Visibility visibility, // NOSONAR value holder
            boolean visibilityCustomized, boolean groupCustomized, boolean resolved)
        {
            this(fqn, russianFqn, handle, visibility, visibilityCustomized, groupCustomized, resolved, true);
        }

        /**
         * @param fqn canonical English FQN
         * @param russianFqn the same address with the standard command's Russian name, or {@code null}
         * @param handle the model command handed to the platform tasks
         * @param visibility the effective visibility
         * @param visibilityCustomized whether the section stores a visibility for it
         * @param groupCustomized whether the section stores a placement for it
         * @param resolved {@code false} for a stored command that no longer resolves
         * @param own whether the project that owns the section also owns the command
         */
        public Item(String fqn, String russianFqn, Object handle, Visibility visibility, // NOSONAR value holder
            boolean visibilityCustomized, boolean groupCustomized, boolean resolved, boolean own)
        {
            this.own = own;
            this.fqn = fqn;
            this.russianFqn = russianFqn;
            this.handle = handle;
            this.visibility = visibility;
            this.visibilityCustomized = visibilityCustomized;
            this.groupCustomized = groupCustomized;
            this.resolved = resolved;
        }

        /** @return the canonical English FQN */
        public String fqn()
        {
            return fqn;
        }

        /** @return the model command */
        public Object handle()
        {
            return handle;
        }
    }

    /**
     * What a batch may change in a section. A configuration's section is unrestricted; an adopted section
     * of a configuration extension holds only the extension's own changes, so the extension changes only
     * its own commands there, and never an order that the platform merges with the base's.
     */
    public static final class Policy
    {
        /** Everything the {@code commands} payload offers: the configuration's own sections. */
        public static final Policy UNRESTRICTED = new Policy(true, true, null, null);

        final boolean orderAllowed;
        final boolean foreignCommandsAllowed;
        final String sectionFqn;
        final String unknownCommandHint;

        private Policy(boolean orderAllowed, boolean foreignCommandsAllowed, String sectionFqn,
            String unknownCommandHint)
        {
            this.orderAllowed = orderAllowed;
            this.foreignCommandsAllowed = foreignCommandsAllowed;
            this.sectionFqn = sectionFqn;
            this.unknownCommandHint = unknownCommandHint;
        }

        /**
         * @param sectionFqn the adopted section's FQN, named in the refusals
         * @param unknownCommandHint what to add to the "not in the section" error, or {@code null}
         * @return the policy of an adopted section of a configuration extension
         */
        public static Policy extensionChanges(String sectionFqn, String unknownCommandHint)
        {
            return new Policy(false, false, sectionFqn, unknownCommandHint);
        }
    }

    /** A command visibility: the common value and per-role overrides keyed by {@code Role.<Name>}. */
    public static final class Visibility
    {
        final boolean common;
        final Map<String, Boolean> roles;

        /**
         * @param common the common visibility
         * @param roles per-role overrides in stored order, keyed by {@code Role.<Name>}
         */
        public Visibility(boolean common, Map<String, Boolean> roles)
        {
            this.common = common;
            this.roles = Collections.unmodifiableMap(new LinkedHashMap<>(roles));
        }

        /** @return the common visibility */
        public boolean common()
        {
            return common;
        }

        /** @return the per-role overrides keyed by {@code Role.<Name>} */
        public Map<String, Boolean> roles()
        {
            return roles;
        }

        @Override
        public boolean equals(Object o)
        {
            if (!(o instanceof Visibility))
            {
                return false;
            }
            Visibility other = (Visibility)o;
            return common == other.common && roles.equals(other.roles);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(common, roles);
        }
    }

    /** The changes a payload needs, computed from the simulated END state. */
    public static final class Plan
    {
        final Map<Item, Visibility> visibility = new LinkedHashMap<>();
        final Map<Item, Boolean> mainSection = new LinkedHashMap<>();
        final Set<Item> removed = new LinkedHashSet<>();
        final Set<Item> mainSectionAsked = new LinkedHashSet<>();
        final Map<Item, Group> placement = new LinkedHashMap<>();
        final Map<Group, List<Item>> order = new LinkedHashMap<>();
        final List<String> unchanged = new ArrayList<>();
        final List<String> touched = new ArrayList<>();
        /** Commands an entry set visible/roles for. */
        final Set<Item> visibilityAsked = new LinkedHashSet<>();
        /** Commands an entry set group/after/before for, with the group they end in. */
        final Map<Item, Group> layoutAsked = new LinkedHashMap<>();
        /** The section this plan was computed from. */
        CommandInterfaceSection section;

        /** @return command -&gt; add (true) or remove (false) stored main-section placement */
        public Map<Item, Boolean> mainSection()
        {
            return Collections.unmodifiableMap(mainSection);
        }

        /** @return whether any entry requested main-section membership, including an unchanged add */
        public boolean hasMainSectionRequests()
        {
            return !mainSectionAsked.isEmpty();
        }

        /** @return command -&gt; final visibility, for commands whose visibility changes */
        public Map<Item, Visibility> visibility()
        {
            return Collections.unmodifiableMap(visibility);
        }

        /** @return command -&gt; destination group, for commands that change group */
        public Map<Item, Group> placement()
        {
            return Collections.unmodifiableMap(placement);
        }

        /** @return group -&gt; its complete final order, for groups an entry ordered explicitly */
        public Map<Group, List<Item>> order()
        {
            return Collections.unmodifiableMap(order);
        }

        /** @return the commands of entries that changed nothing */
        public List<String> unchanged()
        {
            return Collections.unmodifiableList(unchanged);
        }

        /** @return every command an entry named, in the order first named */
        public List<String> touched()
        {
            return Collections.unmodifiableList(touched);
        }

        /** @return whether the plan changes nothing */
        public boolean isEmpty()
        {
            return mainSection.isEmpty() && visibility.isEmpty() && placement.isEmpty() && order.isEmpty();
        }
    }

    /** A plan or an actionable error; exactly one is non-null. */
    public static final class PlanResult
    {
        /** The plan, or {@code null} on error. */
        public final Plan plan;
        /** The actionable error, or {@code null} on success. */
        public final String error;
        /**
         * Whether the section is an adopted one of a configuration extension whose owner's command interface
         * is Extended already, or is switched to it by the write. The answer to such a plan reports that
         * state whatever the plan changes, also when it changes nothing; {@code false} for a section of the
         * project's own.
         */
        public final boolean adopted;
        /**
         * Whether the write is still needed with an empty plan: the adopted owner's command interface is
         * not yet Extended, so the platform ignores what the section stores until the write marks it.
         */
        public final boolean stateWrite;

        private PlanResult(Plan plan, String error)
        {
            this(plan, error, false, false);
        }

        private PlanResult(Plan plan, String error, boolean adopted, boolean stateWrite)
        {
            this.plan = plan;
            this.error = error;
            this.adopted = adopted;
            this.stateWrite = stateWrite;
        }

        /**
         * @param ownerExtended whether the owner's command interface is Extended already; when it is not, a
         *     plan that changes nothing in the section is flagged as still needing the state write
         * @return this plan as the plan of an adopted section
         */
        PlanResult forAdoptedSection(boolean ownerExtended)
        {
            return new PlanResult(plan, error, true, !ownerExtended && plan != null && plan.isEmpty());
        }

        /**
         * @return whether the write has something to do: the plan changes the section, or the owner's state
         *     still has to be switched. Without an error only.
         */
        boolean needsWrite()
        {
            return !plan.isEmpty() || stateWrite;
        }
    }

    static final String KEY_COMMAND = "command"; //$NON-NLS-1$
    static final String KEY_VISIBLE = "visible"; //$NON-NLS-1$
    static final String KEY_ROLES = "roles"; //$NON-NLS-1$
    static final String KEY_ROLE = "role"; //$NON-NLS-1$
    static final String KEY_GROUP = "group"; //$NON-NLS-1$
    static final String KEY_AFTER = "after"; //$NON-NLS-1$
    static final String KEY_MAIN_SECTION = "mainSection"; //$NON-NLS-1$
    static final String KEY_BEFORE = "before"; //$NON-NLS-1$

    private static final Set<String> ENTRY_KEYS = new LinkedHashSet<>(
        java.util.Arrays.asList(KEY_COMMAND, KEY_VISIBLE, KEY_ROLES, KEY_GROUP, KEY_AFTER, KEY_BEFORE,
            KEY_MAIN_SECTION));

    /** How many section commands an unknown-command error lists. */
    private static final int LISTED_COMMANDS = 40;

    private static final String STANDARD_COMMAND_TOKEN = "StandardCommand"; //$NON-NLS-1$

    private static final Set<String> STANDARD_COMMAND_TOKENS = new LinkedHashSet<>(java.util.Arrays.asList(
        "standardcommand", "standardcommands", //$NON-NLS-1$ //$NON-NLS-2$
        MetadataLanguageUtils.cp(0x0441, 0x0442, 0x0430, 0x043d, 0x0434, 0x0430, 0x0440, 0x0442, 0x043d, 0x0430,
            0x044f, 0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430),
        MetadataLanguageUtils.cp(0x0441, 0x0442, 0x0430, 0x043d, 0x0434, 0x0430, 0x0440, 0x0442, 0x043d, 0x044b,
            0x0435, 0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x044b)));

    private final String ownerFqn;
    private final String addressFqn;
    private final List<Group> groups;
    final Map<Item, Group> mainSectionCandidates = new LinkedHashMap<>();
    final Map<Item, Group> defaultGroups = new LinkedHashMap<>();
    final Map<Item, Visibility> defaultVisibility = new LinkedHashMap<>();
    final Set<Item> mainSectionPlacements = new LinkedHashSet<>();
    boolean managedMainSection = true;

    /**
     * @param ownerFqn the section owner, e.g. {@code Subsystem.Sales} or {@code Configuration}
     * @param addressFqn the command interface FQN, e.g. {@code Subsystem.Sales.CommandInterface}
     * @param groups the panel groups in display order, each already holding its items
     */
    public CommandInterfaceSection(String ownerFqn, String addressFqn, List<Group> groups)
    {
        this.ownerFqn = ownerFqn;
        this.addressFqn = addressFqn;
        this.groups = new ArrayList<>(groups);
    }

    /** @return the section owner FQN */
    public String ownerFqn()
    {
        return ownerFqn;
    }

    /** @return the groups in display order (read-only) */
    public List<Group> groups()
    {
        return Collections.unmodifiableList(groups);
    }

    void addCandidateGroup(Group group)
    {
        groups.add(group);
    }

    // ===== lookup ===================================================================================

    /**
     * Finds a resolved command of the section by FQN. The type, the kind tokens and a standard
     * command's name may be English or Russian; object Names are programmatic Names.
     *
     * @param commandFqn the requested command FQN
     * @return the command, or {@code null} when the section does not show it
     */
    public Item findItem(String commandFqn)
    {
        String wanted = normalizeCommandFqn(commandFqn);
        if (wanted == null)
        {
            return null;
        }
        for (Group group : groups)
        {
            for (Item item : group.items)
            {
                if (item.resolved && (wanted.equalsIgnoreCase(item.fqn)
                    || (item.russianFqn != null && wanted.equalsIgnoreCase(item.russianFqn))))
                {
                    return item;
                }
            }
        }
        return null;
    }

    /**
     * Finds a panel group by a standard group identifier (English or Russian) or by a
     * {@code CommandGroup.<Name>} FQN (the type token may be Russian).
     *
     * @param groupRef the requested group
     * @return the group, or {@code null} when the section has no such group
     */
    public Group findGroup(String groupRef)
    {
        if (groupRef == null || groupRef.trim().isEmpty())
        {
            return null;
        }
        String ref = groupRef.trim();
        String normalized = MetadataTypeUtils.normalizeFqn(ref);
        for (Group group : groups)
        {
            if (group.id.equalsIgnoreCase(normalized)
                || (group.russianId != null && group.russianId.equalsIgnoreCase(ref)))
            {
                return group;
            }
        }
        return null;
    }

    /**
     * Canonicalizes a command FQN: the leading type token to its English singular, a
     * {@code StandardCommand} token and a nested kind token (e.g. {@code Command}) to English. Names
     * are kept verbatim.
     *
     * @param fqn the requested command FQN
     * @return the canonical form, or {@code null} for a blank / single-segment value
     */
    static String normalizeCommandFqn(String fqn)
    {
        if (fqn == null)
        {
            return null;
        }
        String[] parts = fqn.trim().split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++)
        {
            String part = parts[i].trim();
            if (i == 0)
            {
                String english = MetadataTypeUtils.toEnglishSingular(part);
                part = english != null ? english : part;
            }
            else if (i % 2 == 0)
            {
                part = canonicalKindToken(part);
            }
            if (i > 0)
            {
                sb.append('.');
            }
            sb.append(part);
        }
        return sb.toString();
    }

    private static String canonicalKindToken(String token)
    {
        if (STANDARD_COMMAND_TOKENS.contains(token.toLowerCase(Locale.ROOT)))
        {
            return STANDARD_COMMAND_TOKEN;
        }
        MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(token);
        return kind != null ? kind.getEnglish() : token;
    }

    // ===== planning =================================================================================

    /**
     * Validates a {@code commands} payload against this section and computes the changes that
     * produce its END state. Entries apply in order: each one is checked against the state the
     * previous ones left, and a later write of the same command wins.
     *
     * @param entries the payload entries
     * @param roleResolver maps a requested role FQN to its canonical {@code Role.<Name>}, or
     *     returns {@code null} when the configuration has no such role
     * @return the plan, or an actionable error naming the entry and the bad value
     */
    public PlanResult plan(List<JsonObject> entries, UnaryOperator<String> roleResolver)
    {
        return plan(entries, roleResolver, Policy.UNRESTRICTED);
    }

    /**
     * {@link #plan(List, UnaryOperator)} under a {@link Policy}: a batch the policy refuses is refused
     * whole, before any change is simulated further.
     *
     * @param entries the payload entries
     * @param roleResolver maps a requested role FQN to its canonical {@code Role.<Name>}, or {@code null}
     * @param policy what the batch may change
     * @return the plan, or an actionable error naming the entry and the bad value
     */
    public PlanResult plan(List<JsonObject> entries, UnaryOperator<String> roleResolver, Policy policy)
    {
        if (entries == null || entries.isEmpty())
        {
            return error("'commands' is empty: pass at least one {command, visible?, roles?, group?, " //$NON-NLS-1$
                + "after?, before?} entry."); //$NON-NLS-1$
        }
        List<Item> planningOrder = new ArrayList<>();
        Map<Item, Group> groupOf = new IdentityHashMap<>();
        Map<Group, List<Item>> orderOf = new IdentityHashMap<>();
        Map<Item, Visibility> visibilityOf = new IdentityHashMap<>();
        for (Group group : groups)
        {
            orderOf.put(group, new ArrayList<>(group.items));
            for (Item item : group.items)
            {
                groupOf.put(item, group);
                planningOrder.add(item);
                visibilityOf.put(item, item.visibility);
            }
        }
        Map<Item, Group> initialGroups = new IdentityHashMap<>(groupOf);
        for (Item candidate : mainSectionCandidates.keySet())
        {
            planningOrder.add(candidate);
            visibilityOf.put(candidate, candidate.visibility);
        }
        Set<Item> membershipAsked = new LinkedHashSet<>();
        Set<Item> membershipPending = new LinkedHashSet<>();
        Map<Group, Item> pendingOrderGroups = new IdentityHashMap<>();
        Set<Item> placements = new LinkedHashSet<>(mainSectionPlacements);
        Set<Item> removed = new LinkedHashSet<>();
        Set<Group> ordered = new LinkedHashSet<>();
        Set<Item> touched = new LinkedHashSet<>();
        Set<Item> visibilityAsked = new LinkedHashSet<>();
        Set<Item> layoutAsked = new LinkedHashSet<>();

        for (int i = 0; i < entries.size(); i++)
        {
            String err = applyEntry(i, entries.get(i), roleResolver, policy, groupOf, orderOf, visibilityOf, ordered,
                touched, visibilityAsked, layoutAsked, placements, removed, membershipAsked,
                membershipPending, pendingOrderGroups);
            if (err != null)
            {
                return error(err);
            }
        }

        for (Group group : ordered)
        {
            Item pending = pendingOrderGroups.get(group);
            if (pending != null)
            {
                return error(membershipPendingError("Ordering group '" + group.id + "'", //$NON-NLS-1$ //$NON-NLS-2$
                    pending));
            }
        }

        Plan plan = new Plan();
        plan.section = this;
        plan.mainSectionAsked.addAll(membershipAsked);
        for (Item item : planningOrder)
        {
            if (!touched.contains(item))
            {
                continue;
            }
            Group initial = initialGroups.get(item);
            Group destination = groupOf.get(item);
            boolean wasPlaced = mainSectionPlacements.contains(item);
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
                continue;
            }
            boolean reset = plan.removed.contains(item);
            if (!visibilityOf.get(item).equals(reset ? naturalVisibility(item) : item.visibility))
            {
                plan.visibility.put(item, visibilityOf.get(item));
            }
            Group baseline = initial == null || reset ? defaultGroups.get(item) : initial;
            // A stored default-group placement still needs clearing when the displayed group is unchanged.
            boolean restoreAutomatic = wasPlaced && !isPlaced && !reset;
            if (destination != baseline || restoreAutomatic)
            {
                plan.placement.put(item, destination);
            }
        }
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
        return new PlanResult(plan, null);
    }

    private Visibility naturalVisibility(Item item)
    {
        return defaultVisibility.getOrDefault(item, new Visibility(true, Collections.emptyMap()));
    }

    private static boolean orderedGroupMoved(Plan plan, Item item, Map<Item, Group> groupOf)
    {
        List<Item> order = plan.order.get(groupOf.get(item));
        return order != null;
    }

    private String applyEntry(int index, JsonObject entry, UnaryOperator<String> roleResolver, // NOSONAR one simulation step
        Policy policy, Map<Item, Group> groupOf, Map<Group, List<Item>> orderOf, Map<Item, Visibility> visibilityOf,
        Set<Group> ordered, Set<Item> touched, Set<Item> visibilityAsked, Set<Item> layoutAsked,
        Set<Item> placements, Set<Item> removed, Set<Item> membershipAsked,
        Set<Item> membershipPending, Map<Group, Item> pendingOrderGroups)
    {
        String at = "commands[" + index + "]"; //$NON-NLS-1$ //$NON-NLS-2$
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
        String membership = stringValue(entry, KEY_MAIN_SECTION);
        if (entry.has(KEY_MAIN_SECTION))
        {
            if (!"Configuration.MainSectionCommandInterface".equals(addressFqn)) //$NON-NLS-1$
            {
                return at + ".mainSection requires Configuration.MainSectionCommandInterface, not " //$NON-NLS-1$
                    + addressFqn + "; omit mainSection for this address."; //$NON-NLS-1$
            }
            String invalid = validateMainSectionEntry(entry, at);
            if (invalid != null)
            {
                return invalid;
            }
        }
        Item item = findItem(commandRef);
        if (item == null)
        {
            String wanted = normalizeCommandFqn(commandRef);
            for (Item candidate : mainSectionCandidates.keySet())
            {
                if (candidate.resolved && (candidate.fqn.equalsIgnoreCase(wanted)
                    || candidate.russianFqn != null && candidate.russianFqn.equalsIgnoreCase(wanted)))
                {
                    item = candidate;
                    break;
                }
            }
        }
        if (item != null && membershipPending.contains(item))
        {
            return membershipPendingError(at, item);
        }
        if (item == null || membership == null && !groupOf.containsKey(item))
        {
            return unknownCommandError(at + ".command", commandRef, policy); //$NON-NLS-1$
        }
        if (!policy.foreignCommandsAllowed && !item.own)
        {
            return foreignCommandError(at, item, policy);
        }
        for (String key : new String[] { KEY_GROUP, KEY_AFTER, KEY_BEFORE })
        {
            JsonElement value = entry.get(key);
            if (value != null && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().trim().isEmpty()))
            {
                return at + "." + key + " must be a non-empty string (" //$NON-NLS-1$ //$NON-NLS-2$
                    + (KEY_GROUP.equals(key) ? "a group id, e.g. 'NavigationPanelOrdinary'" : "a command FQN") //$NON-NLS-1$ //$NON-NLS-2$
                    + "), got " + value + "; omit the key to leave it unchanged."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        boolean hasVisible = entry.has(KEY_VISIBLE);
        boolean hasRoles = entry.has(KEY_ROLES);
        String groupRef = stringValue(entry, KEY_GROUP);
        String after = stringValue(entry, KEY_AFTER);
        String before = stringValue(entry, KEY_BEFORE);
        if (membership == null && !hasVisible && !hasRoles && groupRef == null && after == null && before == null)
        {
            return at + " ('" + commandRef + "') changes nothing: set 'visible', 'roles', 'group', " //$NON-NLS-1$ //$NON-NLS-2$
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
        if (membership != null)
        {
            membershipAsked.add(item);
        }
        if ("remove".equals(membership)) //$NON-NLS-1$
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
            if (!managedMainSection)
            {
                Group natural = defaultGroups.get(item);
                pendingOrderGroups.put(current, item);
                if (natural != null)
                {
                    groupOf.put(item, natural);
                    // Membership is known, but its automatic position requires EDT recomputation.
                    pendingOrderGroups.put(natural, item);
                }
            }
            visibilityOf.put(item, naturalVisibility(item));
        }
        else if ("add".equals(membership) && !groupOf.containsKey(item)) //$NON-NLS-1$
        {
            Group natural = defaultGroups.get(item);
            if (natural == null)
            {
                return at + ".command '" + item.fqn + "' has no section group; " //$NON-NLS-1$ //$NON-NLS-2$
                    + "choose a navigation/actions command with get_metadata_details."; //$NON-NLS-1$
            }
            groupOf.put(item, natural);
            orderOf.get(natural).add(item);
            placements.add(item);
        }
        touched.add(item);
        if (hasVisible || hasRoles)
        {
            visibilityAsked.add(item);
        }
        if (groupRef != null || after != null || before != null)
        {
            layoutAsked.add(item);
        }

        if (hasVisible || hasRoles)
        {
            String err = applyVisibility(at, entry, item, hasVisible, hasRoles, roleResolver, visibilityOf);
            if (err != null)
            {
                return err;
            }
        }
        if (groupRef != null)
        {
            Group target = findGroup(groupRef);
            if (target == null)
            {
                return unknownGroupError(at + ".group", groupRef); //$NON-NLS-1$
            }
            Group current = groupOf.get(item);
            if (defaultGroups.containsKey(item))
            {
                if (managedMainSection || target != defaultGroups.get(item))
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
            if (current != target)
            {
                orderOf.get(current).remove(item);
                if (!membershipPending.contains(item))
                {
                    orderOf.get(target).add(item);
                }
                groupOf.put(item, target);
            }
        }
        String anchorRef = after != null ? after : before;
        if (anchorRef != null)
        {
            String key = after != null ? KEY_AFTER : KEY_BEFORE;
            Item anchor = findItem(anchorRef);
            if (anchor == null)
            {
                for (Item candidate : groupOf.keySet())
                {
                    if (candidate.fqn.equalsIgnoreCase(normalizeCommandFqn(anchorRef))
                        || candidate.russianFqn != null
                            && candidate.russianFqn.equalsIgnoreCase(normalizeCommandFqn(anchorRef)))
                    {
                        anchor = candidate;
                        break;
                    }
                }
            }
            if (anchor != null && membershipPending.contains(anchor))
            {
                return membershipPendingError(at + "." + key, anchor); //$NON-NLS-1$
            }
            if (anchor == null || !groupOf.containsKey(anchor))
            {
                return unknownCommandError(at + "." + key, anchorRef, policy); //$NON-NLS-1$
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
        }
        return null;
    }

    private static String membershipPendingError(String at, Item item)
    {
        return at + " depends on '" + item.fqn //$NON-NLS-1$
            + "' after its stored placement was removed in this batch. " //$NON-NLS-1$
            + "Submit the removal separately, then read the recomputed section with get_metadata_details " //$NON-NLS-1$
            + "and apply dependent edits in a separate call."; //$NON-NLS-1$
    }

    private static String applyVisibility(String at, JsonObject entry, Item item, boolean hasVisible,
        boolean hasRoles, UnaryOperator<String> roleResolver, Map<Item, Visibility> visibilityOf)
    {
        Visibility current = visibilityOf.get(item);
        boolean common = current.common;
        if (hasVisible)
        {
            Boolean value = booleanValue(entry.get(KEY_VISIBLE));
            if (value == null)
            {
                return at + ".visible must be true or false, got " + entry.get(KEY_VISIBLE) + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            common = value;
        }
        Map<String, Boolean> roles = new LinkedHashMap<>(current.roles);
        if (hasRoles)
        {
            JsonElement rolesEl = entry.get(KEY_ROLES);
            if (!rolesEl.isJsonArray())
            {
                return at + ".roles must be an array of {role, visible}, e.g. [{role:'Role.Manager', " //$NON-NLS-1$
                    + "visible:false}]."; //$NON-NLS-1$
            }
            JsonArray array = rolesEl.getAsJsonArray();
            for (int r = 0; r < array.size(); r++)
            {
                String roleAt = at + ".roles[" + r + "]"; //$NON-NLS-1$ //$NON-NLS-2$
                JsonElement roleEl = array.get(r);
                if (!roleEl.isJsonObject())
                {
                    return roleAt + " must be {role, visible}."; //$NON-NLS-1$
                }
                JsonObject roleObj = roleEl.getAsJsonObject();
                String roleRef = stringValue(roleObj, KEY_ROLE);
                if (roleRef == null || roleRef.isEmpty())
                {
                    return roleAt + ".role is required: a role FQN, e.g. 'Role.Manager'."; //$NON-NLS-1$
                }
                String role = roleResolver.apply(roleRef);
                if (role == null)
                {
                    return roleAt + ".role '" + roleRef + "' is not a role of the configuration. Address it " //$NON-NLS-1$ //$NON-NLS-2$
                        + "as 'Role.<Name>' by its programmatic Name; get_metadata_objects with " //$NON-NLS-1$
                        + "metadataType 'Role' lists them."; //$NON-NLS-1$
                }
                // 'default' rather than null: the transport drops null members before they get here.
                JsonElement valueEl = roleObj.get(KEY_VISIBLE);
                if (valueEl == null)
                {
                    return roleAt + ".visible is required: true, false, or 'default' to drop the role's " //$NON-NLS-1$
                        + "override so it follows the common visibility."; //$NON-NLS-1$
                }
                if (valueEl.isJsonNull() || isDefaultToken(valueEl))
                {
                    roles.remove(role);
                    continue;
                }
                Boolean value = booleanValue(valueEl);
                if (value == null)
                {
                    return roleAt + ".visible must be true, false or 'default', got " + valueEl + "."; //$NON-NLS-1$ //$NON-NLS-2$
                }
                roles.put(role, value);
            }
        }
        visibilityOf.put(item, new Visibility(common, roles));
        return null;
    }

    private String foreignCommandError(String at, Item item, Policy policy)
    {
        List<String> own = new ArrayList<>();
        for (Group group : groups)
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

    private String unknownCommandError(String at, String commandRef, Policy policy)
    {
        if ("Configuration.MainSectionCommandInterface".equals(addressFqn)) //$NON-NLS-1$
        {
            return at + " '" + MetadataTypeUtils.toCanonicalEnglishFqn(commandRef) //$NON-NLS-1$
                + "' is not in the command interface of Configuration. With included subsystems, the " //$NON-NLS-1$
                + "main section lists stored placements. Use mainSection:'add' with a resolved " //$NON-NLS-1$
                + "command of this project (only an extension's own commands in an extension)."; //$NON-NLS-1$
        }
        List<String> listed = new ArrayList<>();
        int total = 0;
        for (Group group : groups)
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
        StringBuilder sb = new StringBuilder();
        sb.append(at).append(" '").append(commandRef).append("' is not in the command interface of ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(ownerFqn).append(". A section shows the commands of its content objects and the " //$NON-NLS-1$
                + "common commands in its content; address a command as 'Report.<Name>.StandardCommand.Open', " //$NON-NLS-1$
                + "'<Type>.<Name>.Command.<Name>' or 'CommonCommand.<Name>'. If the object is not in the " //$NON-NLS-1$
                + "content yet, add it first with modify_metadata(fqn='").append(ownerFqn) //$NON-NLS-1$
            .append("', content=[{op:'add', metadata:'<Type>.<Name>'}]) - the section is recomputed a " //$NON-NLS-1$
                + "moment later. "); //$NON-NLS-1$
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
                    .append(" more; get_metadata_details on '").append(addressFqn).append("' lists all)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append('.');
        }
        if (policy.unknownCommandHint != null)
        {
            sb.append(' ').append(policy.unknownCommandHint);
        }
        return sb.toString();
    }

    private String unknownGroupError(String at, String groupRef)
    {
        List<String> names = new ArrayList<>();
        for (Group group : groups)
        {
            names.add(group.displayName());
        }
        return at + " '" + groupRef + "' is not a panel group of " + ownerFqn + ". Use one of: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join(", ", names) + ". A configuration command group is addressed as " //$NON-NLS-1$ //$NON-NLS-2$
            + "'CommandGroup.<Name>' and must belong to the navigation or actions panel."; //$NON-NLS-1$
    }

    private static PlanResult error(String message)
    {
        return new PlanResult(null, message);
    }

    /**
     * @param message the actionable error
     * @return a failed plan result carrying {@code message}
     */
    static PlanResult failed(String message)
    {
        return error(message);
    }

    /** Validates membership syntax before project access; address/ownership are checked by the planner. */
    public static String validateMainSectionEntry(JsonObject entry, String at)
    {
        if (!entry.has(KEY_MAIN_SECTION))
        {
            return null;
        }
        String membership = stringValue(entry, KEY_MAIN_SECTION);
        if (!"add".equals(membership) && !"remove".equals(membership)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return at + ".mainSection must be 'add' or 'remove', got " + entry.get(KEY_MAIN_SECTION) //$NON-NLS-1$
                + "; use one of those values or omit mainSection."; //$NON-NLS-1$
        }
        if ("remove".equals(membership) && entry.size() != 2) //$NON-NLS-1$
        {
            return at + ".mainSection:'remove' rejects other fields; pass only command " //$NON-NLS-1$
                + "and mainSection, then edit other settings in a separate call."; //$NON-NLS-1$
        }
        return null;
    }

    static String stringValue(JsonObject obj, String key)
    {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive())
        {
            return null;
        }
        String value = el.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    private static boolean isDefaultToken(JsonElement el)
    {
        return AdjustableBooleanSupport.isDefaultToken(el);
    }

    private static Boolean booleanValue(JsonElement el)
    {
        return AdjustableBooleanSupport.booleanValue(el);
    }

    // ===== rendering ================================================================================

    /**
     * Renders the section as Markdown: one table per panel group, commands in effective order.
     *
     * @param note an optional line rendered under the heading (e.g. a staleness note), may be {@code null}
     * @return the Markdown block
     */
    public String render(String note)
    {
        return render(note, false);
    }

    /**
     * Renders the section as Markdown; in a configuration extension each command also shows who owns it.
     *
     * @param note an optional line rendered under the heading, may be {@code null}
     * @param extensionView whether to add the {@code Origin} column ({@code extension} or {@code base})
     * @return the Markdown block
     */
    public String render(String note, boolean extensionView)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Command interface: ").append(ownerFqn).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("Commands by panel group in display order. 'Visible' is the common visibility; role " //$NON-NLS-1$
            + "overrides follow it. Edit with modify_metadata(fqn='").append(addressFqn) //$NON-NLS-1$
            .append("', commands=[...]).\n\n"); //$NON-NLS-1$
        if (note != null && !note.isEmpty())
        {
            sb.append("> ").append(note).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!mainSectionPlacements.isEmpty())
        {
            sb.append("Stored main-section placement can be removed with mainSection:'remove'; this also " //$NON-NLS-1$
                + "clears that command's visibility/order overrides. Without included subsystems, an " //$NON-NLS-1$
                + "automatically listed command remains in the section.\n\n"); //$NON-NLS-1$
        }
        List<Item> unresolved = new ArrayList<>();
        for (Group group : groups)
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
                continue;
            }
            sb.append(extensionView
                ? MarkdownUtils.tableHeader("#", "Command", "Origin", "Visible", "Role overrides", "Customized") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                : MarkdownUtils.tableHeader("#", "Command", "Visible", "Role overrides", "Customized")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            int n = 1;
            for (Item item : resolvedItems)
            {
                String visible = item.visibility.common ? "yes" : "no"; //$NON-NLS-1$ //$NON-NLS-2$
                sb.append(extensionView
                    ? MarkdownUtils.tableRow(String.valueOf(n++), item.fqn, item.own ? "extension" : "base", //$NON-NLS-1$ //$NON-NLS-2$
                        visible, roleCell(item.visibility), customizedCell(item))
                    : MarkdownUtils.tableRow(String.valueOf(n++), item.fqn, visible, roleCell(item.visibility),
                        customizedCell(item)));
            }
            sb.append('\n');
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

    private String customizedCell(Item item)
    {
        List<String> parts = new ArrayList<>();
        if (mainSectionPlacements.contains(item))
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
