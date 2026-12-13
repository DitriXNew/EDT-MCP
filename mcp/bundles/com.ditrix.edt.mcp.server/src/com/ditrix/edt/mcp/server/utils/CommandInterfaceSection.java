/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandEntryValues.stringValue;
import static com.ditrix.edt.mcp.server.utils.CommandNames.normalizeCommandFqn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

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

        PlanResult(Plan plan, String error)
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

        /**
         * @param message the actionable error
         * @return a failed plan result carrying {@code message}
         */
        static PlanResult failed(String message)
        {
            return new PlanResult(null, message);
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

    private final String ownerFqn;
    final String addressFqn;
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
            return PlanResult.failed("'commands' is empty: pass at least one {command, visible?, roles?, group?, " //$NON-NLS-1$
                + "after?, before?} entry."); //$NON-NLS-1$
        }
        return new CommandSimulation(this, roleResolver, policy).plan(entries);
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
        return CommandSectionView.render(this, note, extensionView);
    }
}
