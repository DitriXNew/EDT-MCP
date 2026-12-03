/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.cmi.model.deriveddata.ActionPanel;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandContainer;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandInterfaceRoot;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItem;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItemGroup;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CustomCommandItemGroup;
import com._1c.g5.v8.dt.cmi.model.deriveddata.NavigationPanel;
import com._1c.g5.v8.dt.cmi.model.deriveddata.SubsystemCommandInterface;
import com._1c.g5.v8.dt.cmi.model.deriveddata.UnresolvedCommand;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.cmi.model.util.CommandInterfaceUtil;
import com._1c.g5.v8.dt.cmi.tasks.SetCommandPlacementTask;
import com._1c.g5.v8.dt.cmi.tasks.SetCommandVisibilityTask;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.CommandGroupCategory;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommandSource;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.MetadataNode;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Policy;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Reads and edits a section's command interface through EDT's own model: the effective state comes
 * from the platform-computed command interface. Customization tasks and exported-model fragment
 * edits run inside one BM write transaction.
 */
public final class CommandInterfaceSupport
{
    /** Top-object FQN of EDT's computed command interface. */
    static final String ROOT_FQN = "command_interface_root"; //$NON-NLS-1$

    /** Derived-data segment that computes {@link #ROOT_FQN}. */
    static final String CMI_SEGMENT = "CMI"; //$NON-NLS-1$

    /** Read-back value for a command the section stores nothing for. */
    static final String DEFAULT = "default"; //$NON-NLS-1$

    private static final String CONFIGURATION_FQN = "Configuration"; //$NON-NLS-1$

    private static final String STANDARD_COMMAND_INFIX = ".StandardCommand."; //$NON-NLS-1$

    private static final String ROLE_PREFIX = AdjustableBooleanSupport.ROLE_PREFIX;

    private static final String COMMAND_GROUP_PREFIX = "CommandGroup."; //$NON-NLS-1$

    private CommandInterfaceSupport()
    {
        // utility class
    }

    /** A section snapshot, or an actionable error; exactly one is non-null. */
    public static final class Snapshot
    {
        /** The section, or {@code null} on error. */
        public final CommandInterfaceSection section;
        /** The actionable error, or {@code null}. */
        public final String error;
        /** Who owns the section, or {@code null} on error. */
        public final SectionOwnership ownership;
        /** For an adopted section: the state of its owner's command interface ({@code Extended}, {@code None}, ...), or {@code null}. */
        public final String extensionState;

        Snapshot(CommandInterfaceSection section, String error)
        {
            this(section, error, null, null);
        }

        Snapshot(CommandInterfaceSection section, String error, SectionOwnership ownership, String extensionState)
        {
            this.section = section;
            this.error = error;
            this.ownership = ownership;
            this.extensionState = extensionState;
        }
    }

    /** The outcome of an edit. */
    public static final class EditResult
    {
        /** The actionable error, or {@code null} on success. */
        public String error;
        /** The validated plan (on success). */
        public Plan plan;
        /** The FQN of the command interface that was written, or {@code null} when nothing was. */
        public String writtenFqn;
        /** Read back after the write: every command an entry named, and the ordered groups. */
        public JsonObject stored;
        /** The top-object FQN of the owner whose command-interface state this write switched, or {@code null}. */
        public String ownerFqn;
        /**
         * {@code "Extended"} for an adopted section of an extension on every path that is not a refusal - the
         * write switched its owner's state, the write found it Extended, or there was nothing to write at all;
         * {@code null} for a section of the project's own. Set by {@link #record} or {@link #recordUnchanged},
         * one of which every such path goes through.
         */
        public String extensionState;
        /** Whether this call changed the owner's state to Extended; {@code false} when it already was. */
        public boolean stateSwitched;
        /**
         * Every top object the committed write changed - the section's command interface, the owner whose state
         * it switched - in the order its export was submitted, with whether EDT accepted the export.
         */
        public final Map<String, Boolean> exports = new LinkedHashMap<>();
        /** Whether the write changed something and EDT accepted the export of every top object it changed. */
        public boolean persisted;
        /**
         * Why the section could not be read back after the write committed, or {@code null}. The change stands
         * and its exports were submitted before the read was tried; {@link #stored} is {@code null}.
         */
        public String readBackError;

        /** Takes over what the write's transaction changed. */
        void record(Applied applied)
        {
            writtenFqn = applied.writtenFqn;
            if (applied.state != null)
            {
                extensionState = MdPropertyState.EXTENDED.getName();
                stateSwitched = applied.state.switched;
                ownerFqn = applied.state.switched ? applied.state.ownerTopFqn : null;
            }
        }

        /**
         * Takes over what a plan that needs no write says about the owner's state. Nothing is applied for
         * such a plan, so there is no {@link Applied} to take it from: a plan of an adopted section needs no
         * write only when its owner's command interface is Extended already
         * ({@link PlanResult#forAdoptedSection}), and this call did not switch it.
         *
         * @param planned the plan that needs no write
         */
        void recordUnchanged(PlanResult planned)
        {
            if (planned.adopted)
            {
                extensionState = MdPropertyState.EXTENDED.getName();
                stateSwitched = false;
                ownerFqn = null;
            }
        }
    }

    /**
     * Queues the export of one top object to disk once the write has committed; outside tests
     * {@code BmTransactions.forceExportToDisk}.
     */
    @FunctionalInterface
    public interface Exporter
    {
        /**
         * @param topObjectFqn the top object whose file to export
         * @return {@code true} when EDT accepted the export
         */
        boolean submit(String topObjectFqn);
    }

    /** Who owns a section, which decides what a batch may change in it. */
    public enum SectionOwnership
    {
        /** The project's own section: a configuration's, or an extension's own subsystem (also under an adopted parent). */
        OWN,
        /** A section adopted from the base configuration: stored as the extension's changes. */
        ADOPTED
    }

    /** What a write into an adopted section needs from EDT: the project's version and two services. */
    public static final class ExtensionWrite
    {
        final Version version;
        final IMdAdoptedPropertyAccess access;
        final IMdPropertyTypeProvider types;

        /**
         * @param version the extension's platform version
         * @param access EDT's adopted-property service, may be {@code null}
         * @param types EDT's property-type service, may be {@code null}
         */
        public ExtensionWrite(Version version, IMdAdoptedPropertyAccess access, IMdPropertyTypeProvider types)
        {
            this.version = version;
            this.access = access;
            this.types = types;
        }
    }

    /** What the state step did, for the response and the second export. */
    static final class StateStep
    {
        final boolean switched;
        final String ownerTopFqn;

        StateStep(boolean switched, String ownerTopFqn)
        {
            this.switched = switched;
            this.ownerTopFqn = ownerTopFqn;
        }
    }

    /**
     * What one write transaction changed, returned from the transaction itself, so a transaction the engine
     * runs again reports only its own, committed, attempt.
     */
    static final class Applied
    {
        /** The FQN of the section's command interface, or {@code null} when the section's own file was not touched. */
        final String writtenFqn;
        /** The state step of an adopted section, or {@code null} for a section of the project's own. */
        final StateStep state;

        Applied(String writtenFqn, StateStep state)
        {
            this.writtenFqn = writtenFqn;
            this.state = state;
        }
    }

    // ===== read =====================================================================================

    /**
     * Reads a section's command interface in one BM read transaction.
     *
     * @param model the project's BM model
     * @param address the parsed address
     * @return the snapshot or an actionable error
     */
    public static Snapshot read(IBmModel model, CommandInterfaceAddress address)
    {
        return BmTransactions.read(model, "Read command interface", //$NON-NLS-1$
            (tx, pm) -> snapshotInTx(tx, address));
    }

    /**
     * Whether EDT has finished computing the command interface.
     *
     * @param project the workspace project
     * @return the computed state, or {@code null} when it cannot be asked
     */
    public static Boolean isComputed(IProject project)
    {
        try
        {
            IDtProjectManager dtProjectManager = Activator.getDefault().getDtProjectManager();
            IDerivedDataManagerProvider provider = Activator.getDefault().getDerivedDataManagerProvider();
            IDtProject dtProject = dtProjectManager == null ? null : dtProjectManager.getDtProject(project);
            IDerivedDataManager ddManager = dtProject == null || provider == null ? null : provider.get(dtProject);
            if (ddManager == null)
            {
                return null; // NOSONAR tri-state: null means "cannot be asked"
            }
            return ddManager.isComputed(Collections.singletonList(CMI_SEGMENT));
        }
        catch (RuntimeException e)
        {
            // An EDT that does not register the segment asserts here: the state is unknown, not bad.
            Activator.logError("Cannot probe the command interface computation state", e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null means "cannot be asked"
        }
    }

    /**
     * Waits, bounded, until the command interface has been computed. Never call on the UI thread.
     *
     * @param project the workspace project
     * @param timeoutMs the bound
     * @return {@code false} only when the computation is known to be still running at the deadline
     */
    public static boolean awaitComputed(IProject project, long timeoutMs)
    {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true)
        {
            Boolean computed = isComputed(project);
            if (computed == null || computed.booleanValue())
            {
                return true;
            }
            if (System.currentTimeMillis() >= deadline)
            {
                return false;
            }
            try
            {
                Thread.sleep(200L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return true;
            }
        }
    }

    /** @return the note a read carries while the computed view may lag the model */
    public static String staleNote()
    {
        return "EDT is still recomputing the command interface, so this view may not show the latest " //$NON-NLS-1$
            + "change yet - read it again in a few seconds."; //$NON-NLS-1$
    }

    /**
     * @param state the state of the owner's command interface ({@code Extended}, {@code None}, ...), or {@code null}
     * @return the note a read of an adopted section of an extension carries
     */
    public static String adoptedSectionNote(String state)
    {
        String note = "Adopted section of a configuration extension: only commands of objects in the " //$NON-NLS-1$
            + "extension are listed (the base configuration's own commands are not part of this project). " //$NON-NLS-1$
            + "What is shown is the extension's change set applied over the base section; its " //$NON-NLS-1$
            + "command-interface state is " + (state == null ? "unknown" : state) + ". Commands marked " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'base' are read-only for modify_metadata here."; //$NON-NLS-1$
        if ("None".equals(state)) //$NON-NLS-1$
        {
            note += " The platform ignores these settings until the state is Extended; a modify_metadata " //$NON-NLS-1$
                + "'commands' write sets it."; //$NON-NLS-1$
        }
        return note;
    }

    /** @return the refusal for {@code Configuration.CommandInterface}, which holds sections, not commands */
    public static String sectionsPanelRefusal()
    {
        return "'Configuration.CommandInterface' is the sections panel (the order and visibility of " //$NON-NLS-1$
            + "top-level subsystems), which this tool does not read or edit. Command visibility, " //$NON-NLS-1$
            + "placement and order live in a section: 'Subsystem.<Name>.CommandInterface', or " //$NON-NLS-1$
            + "'Configuration.MainSectionCommandInterface' for the main (desktop) section."; //$NON-NLS-1$
    }

    /**
     * Who owns the section. A section adopted from the base configuration is {@code ADOPTED}; everything
     * else - a configuration's, an extension's own subsystem, also one under an adopted parent - is
     * {@code OWN}: it is stored like a configuration's own.
     *
     * @param address the parsed address
     * @param config the project's root
     * @param subsystem the resolved subsystem for a {@link CommandInterfaceAddress.Kind#SUBSYSTEM} address
     * @return the ownership
     */
    static SectionOwnership classify(CommandInterfaceAddress address, Configuration config, Subsystem subsystem)
    {
        EObject owner = address.kind() == CommandInterfaceAddress.Kind.MAIN_SECTION ? config : subsystem;
        return owner instanceof MdObject && ((MdObject)owner).getObjectBelonging() == ObjectBelonging.ADOPTED
            ? SectionOwnership.ADOPTED : SectionOwnership.OWN;
    }

    /**
     * Whether the extension owns the command: a command of its own object, or one it added to an
     * adopted object. A command of an adopted object, and a stored command that no longer resolves, are
     * the base's.
     *
     * @param command the command, may be {@code null}
     * @return {@code true} for the extension's own command
     */
    static boolean ownedByExtension(Command command)
    {
        if (command == null || command instanceof UnresolvedCommand)
        {
            return false;
        }
        if (command instanceof StandardCommand)
        {
            EObject owner = command.eContainer();
            return owner instanceof MdObject && ((MdObject)owner).getObjectBelonging() == ObjectBelonging.NATIVE;
        }
        return command instanceof MdObject && ((MdObject)command).getObjectBelonging() == ObjectBelonging.NATIVE;
    }

    static Snapshot snapshotInTx(IBmTransaction tx, CommandInterfaceAddress address)
    {
        if (address.kind() == CommandInterfaceAddress.Kind.SECTIONS_PANEL)
        {
            return new Snapshot(null, sectionsPanelRefusal());
        }
        Configuration config = (Configuration)tx.getTopObjectByFqn(CONFIGURATION_FQN);
        if (config == null)
        {
            return new Snapshot(null, "The project has no configuration model loaded yet; retry once " //$NON-NLS-1$
                + "list_projects reports it ready."); //$NON-NLS-1$
        }
        IBmObject root = tx.getTopObjectByFqn(ROOT_FQN);
        CommandContainer container;
        Subsystem subsystem = null;
        if (address.kind() == CommandInterfaceAddress.Kind.SUBSYSTEM)
        {
            String[] chain = Objects.requireNonNull(address.subsystemChain());
            subsystem = SubsystemUtils.resolveByPath(config, chain, chain.length);
            if (subsystem == null)
            {
                return new Snapshot(null, "Subsystem not found: " + address.ownerFqn() + ". Address a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "section as 'Subsystem.<Name>.CommandInterface' or " //$NON-NLS-1$
                    + "'Subsystem.<Parent>.Subsystem.<Child>.CommandInterface' by programmatic Names; " //$NON-NLS-1$
                    + "list_subsystems lists them."); //$NON-NLS-1$
            }
            if (!isIncludedInCommandInterface(subsystem))
            {
                return new Snapshot(null, address.ownerFqn() + " has no section: it, or a parent subsystem, " //$NON-NLS-1$
                    + "is not included in the command interface. Set includeInCommandInterface to true " //$NON-NLS-1$
                    + "with modify_metadata(fqn='" + address.ownerFqn() + "', properties=[{name:" //$NON-NLS-1$ //$NON-NLS-2$
                    + "'includeInCommandInterface', value:true}]) first."); //$NON-NLS-1$
            }
            container = root instanceof CommandInterfaceRoot
                ? findSubsystemContainer((CommandInterfaceRoot)root, subsystem) : null;
        }
        else
        {
            container = root instanceof CommandInterfaceRoot
                ? ((CommandInterfaceRoot)root).getMainSectionCommandInterface() : null;
        }
        if (container == null)
        {
            return new Snapshot(null, "EDT has not computed the command interface of " //$NON-NLS-1$
                + address.ownerFqn() + " yet (it is part of the project's derived data). Retry in a " //$NON-NLS-1$
                + "few seconds, once list_projects reports the project ready."); //$NON-NLS-1$
        }
        SectionOwnership ownership = classify(address, config, subsystem);
        CommandInterfaceSection section = buildSection(container, address);
        if (address.kind() == CommandInterfaceAddress.Kind.MAIN_SECTION)
        {
            prepareMainSection(section, config, storedInTx(tx, address));
        }
        return new Snapshot(section, null, ownership,
            ownership == SectionOwnership.ADOPTED ? stateName(ownerOf(config, subsystem, address), address) : null);
    }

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

    private static void addMainSectionCandidates(CommandInterfaceSection section, Configuration config,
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
            String ref = CommandInterfaceSection.stringValue(entry, CommandInterfaceSection.KEY_COMMAND);
            if (section.findItem(ref) != null)
            {
                continue;
            }
            Command command = resolveMainSectionCommand(config, ref);
            String[] names = command instanceof MdObject
                ? new String[] { MetadataNodeResolver.resolvableAddressOf((MdObject)command), null }
                : commandNames(command);
            if (names == null || names[0] == null
                || section.mainSectionCandidates.keySet().stream().anyMatch(i -> i.fqn.equals(names[0])))
            {
                continue;
            }
            CommandGroup modelGroup = defaultGroup(command);
            CommandGroupCategory category = CmiModelUtil.getCommandGroupCategory(modelGroup);
            if (modelGroup == null || modelGroup.eIsProxy()
                || category != CommandGroupCategory.NAVIGATION_PANEL && category != CommandGroupCategory.ACTIONS_PANEL)
            {
                continue; // form-panel commands and unresolved groups are not section candidates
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
    }

    static Command resolveMainSectionCommand(Configuration config, String ref)
    {
        String canonical = CommandInterfaceSection.normalizeCommandFqn(ref);
        if (canonical == null)
        {
            return null;
        }
        int standard = canonical.lastIndexOf(STANDARD_COMMAND_INFIX);
        if (standard > 0)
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
        MetadataNode node = MetadataNodeResolver.resolveExisting(config, canonical);
        return node != null && node.object instanceof Command && !node.object.eIsProxy()
            ? (Command)node.object : null;
    }

    private static CommandGroup defaultGroup(Command command)
    {
        return CommandInterfaceUtil.getRealCommandGroup(CmiModelUtil.getDefaultCommandGroup(command));
    }

    private static EObject ownerOf(Configuration config, Subsystem subsystem, CommandInterfaceAddress address)
    {
        return address.kind() == CommandInterfaceAddress.Kind.SUBSYSTEM ? subsystem : config;
    }

    /** The state of the owner's command interface for a read note: {@code Extended}, {@code None}, ... or {@code null}. */
    private static String stateName(EObject owner, CommandInterfaceAddress address)
    {
        AdoptedModuleState.Verdict verdict = AdoptedModuleState.decide(owner, featureOf(address),
            ExtensionServices.adoptedPropertyAccess());
        switch (verdict.kind)
        {
        case SWITCH:
            return "None"; //$NON-NLS-1$
        case ALREADY_EXTENDED:
            return "Extended"; //$NON-NLS-1$
        case OTHER_STATE:
            return verdict.detail;
        default:
            return null; // NOSONAR null: the state is unknown
        }
    }

    private static boolean isIncludedInCommandInterface(Subsystem subsystem)
    {
        for (Subsystem s = subsystem; s != null; s = s.getParentSubsystem())
        {
            if (!s.isIncludeInCommandInterface())
            {
                return false;
            }
        }
        return true;
    }

    private static CommandContainer findSubsystemContainer(CommandInterfaceRoot root, Subsystem subsystem)
    {
        long id = ((IBmObject)subsystem).bmGetId();
        for (SubsystemCommandInterface sci : root.getAllSubsystemCommandInterfaces())
        {
            Subsystem candidate = sci.getSubsystem();
            if (candidate == subsystem || (candidate instanceof IBmObject && !candidate.eIsProxy()
                && ((IBmObject)candidate).bmGetId() == id))
            {
                return sci;
            }
        }
        return null;
    }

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
                continue;
            }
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

    static Visibility visibilityOf(AdjustableBoolean value)
    {
        return new Visibility(value != null && value.isCommon(), AdjustableBooleanSupport.roleValues(value));
    }

    /**
     * The canonical English FQN of a command and, for a standard command, the same address with its
     * Russian name.
     *
     * @param command the command
     * @return {fqn, russianFqnOrNull}, or {@code null} for a command this cannot address
     */
    static String[] commandNames(Command command)
    {
        if (command == null || command.eIsProxy())
        {
            return null; // NOSONAR null signals "not addressable"
        }
        if (command instanceof StandardCommand)
        {
            StandardCommand standard = (StandardCommand)command;
            EObject owner = standard.eContainer();
            if (!(owner instanceof MdObject) || standard.getName() == null)
            {
                return null; // NOSONAR null signals "not addressable"
            }
            String prefix = mdObjectFqn((MdObject)owner) + STANDARD_COMMAND_INFIX;
            String russian = standard.getNameRu();
            return new String[] { prefix + standard.getName(),
                russian == null || russian.isEmpty() ? null : prefix + russian };
        }
        if (command instanceof MdObject)
        {
            return new String[] { mdObjectFqn((MdObject)command), null };
        }
        return null; // NOSONAR null signals "not addressable"
    }

    private static String mdObjectFqn(MdObject object)
    {
        if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
        {
            return ((IBmObject)object).bmGetFqn();
        }
        EObject parent = object.eContainer();
        if (parent instanceof MdObject)
        {
            return mdObjectFqn((MdObject)parent) + '.' + kindToken(object) + '.' + object.getName();
        }
        return object.eClass().getName() + '.' + object.getName();
    }

    /** The singular kind token of a nested object, from its containment ({@code commands} -> {@code Command}). */
    private static String kindToken(MdObject object)
    {
        EStructuralFeature feature = object.eContainingFeature();
        String name = feature == null ? object.eClass().getName() : feature.getName();
        if (feature != null && name.length() > 1 && name.endsWith("s")) //$NON-NLS-1$
        {
            name = name.substring(0, name.length() - 1);
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    // ===== edit =====================================================================================

    /**
     * Validates a {@code commands} payload against the section and, when it changes anything (or an adopted
     * owner still needs its state switched), re-plans and applies it in ONE BM write transaction through the
     * platform's customization tasks: in an extension project an adopted section is changed only through the
     * extension's own commands, and its owner's command-interface state is set to Extended in the same
     * transaction, so the platform takes the settings.
     * <p>
     * <b>After the commit the exports come first.</b> The write changes at most two top objects - the section's
     * command interface ({@link EditResult#writtenFqn}) and the owner whose state it switched
     * ({@link EditResult#ownerFqn}) - and the export of each is submitted through {@code exporter} as the first
     * thing after the transaction returns, each on its own, before the section is read back. Nothing that runs
     * later can keep a committed change from being submitted: a read-back that fails is reported in
     * {@link EditResult#readBackError}, never thrown, and a submission that throws counts as refused. The
     * transaction itself refuses a change whose top object it cannot name ({@link #exportFqn}), so there is
     * no committed change without an FQN to submit.
     * <p>
     * What this cannot close, by the platform's design:
     * <ul>
     * <li>A failure thrown out of {@code IBmModel.execute} is taken for a rollback, as everywhere in this
     * plugin ({@link BmTransactions#write} records a commit only once {@code execute} has returned). EDT rolls
     * back a task that throws and rethrows its failure; a failure of EDT's own commit step, which follows the
     * task, does not say whether the commit took place, so nothing is exported after it.</li>
     * <li>An accepted export is queued, not written ({@link BmTransactions#forceExportToDisk(IProject, String)}),
     * and the two files are separate save tasks with no order between them: the base tool waits for the queue
     * to drain, it cannot make the two land together.</li>
     * <li>A refused export is reported ({@link EditResult#persisted} is {@code false}), not retried; a later
     * call that finds the owner already Extended does not export it again.</li>
     * </ul>
     *
     * @param model the project's BM model
     * @param address the parsed address
     * @param entries the payload entries
     * @param ext the services an adopted section needs, or {@code null} outside an extension
     * @param exporter queues the export of one changed top object; never {@code null}
     * @return the outcome
     */
    public static EditResult edit(IBmModel model, CommandInterfaceAddress address, List<JsonObject> entries,
        ExtensionWrite ext, Exporter exporter)
    {
        return edit(model, entries, (tx, e) -> planInTx(tx, address, e, ext),
            (tx, plan) -> staleReason(storedInTx(tx, address), plan),
            (tx, pm, plan) -> applyInTx(tx, pm, address, plan, ext), CommandInterfaceSupport::storedState, exporter,
            address.ownerFqn());
    }

    /** Validates and plans a batch against the section as one transaction sees it. */
    @FunctionalInterface
    interface Planner
    {
        PlanResult plan(IBmTransaction tx, List<JsonObject> entries);
    }

    /** Why the write's plan is built on a computed view that lags the stored section, or {@code null}. */
    @FunctionalInterface
    interface Verifier
    {
        String staleReason(IBmTransaction tx, Plan plan);
    }

    /** Applies a plan inside a write transaction and returns what it changed. */
    @FunctionalInterface
    interface Applier
    {
        Applied apply(IBmTransaction tx, IProgressMonitor pm, Plan plan);
    }

    /** Reads what a written command interface stores, in a read transaction after the write. */
    @FunctionalInterface
    interface ReadBack
    {
        JsonObject read(IBmTransaction tx, String writtenFqn, Plan plan);
    }

    /**
     * The edit over its seams. A refused batch never opens a write; an accepted one is planned again inside
     * the write, verified against the stored section, and that plan is the one applied. Once the write has
     * committed, the exports are submitted ({@link #submitExports}) and only then is the section read back;
     * neither step throws.
     * <p>
     * Every outcome that is not a refusal says what it knows about an adopted owner's state: a plan that is
     * applied through what the transaction did ({@link EditResult#record}), a plan that needs no write - found
     * so in the read, which then opens none, or by the write's own planning - through the plan itself
     * ({@link EditResult#recordUnchanged}).
     */
    static EditResult edit(IBmModel model, List<JsonObject> entries, Planner planner, Verifier verifier, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        Applier applier, ReadBack readBack, Exporter exporter, String ownerFqn)
    {
        // Asked before anything is written: a write that could not submit its exports must not start.
        Objects.requireNonNull(exporter, "exporter"); //$NON-NLS-1$
        EditResult result = new EditResult();
        String[] staleNoOp = new String[1];
        PlanResult planned = BmTransactions.read(model, "Plan command interface edit", (tx, pm) -> { //$NON-NLS-1$
            PlanResult p = planner.plan(tx, entries);
            // A no-op never reaches the write, so it is checked against the stored section here.
            if (p.error == null && p.plan.isEmpty())
            {
                staleNoOp[0] = verifier.staleReason(tx, p.plan);
            }
            return p;
        });
        if (planned.error != null)
        {
            result.error = planned.error;
            return result;
        }
        if (staleNoOp[0] != null)
        {
            result.error = sectionChangedError(ownerFqn, staleNoOp[0]);
            return result;
        }
        result.plan = planned.plan;
        if (!planned.needsWrite())
        {
            // No write is opened, so what the answer says about an adopted owner's state comes from the plan.
            result.recordUnchanged(planned);
            return result;
        }
        EditResult written;
        try
        {
            // The earlier read may be stale by now, and a deadlock retry re-runs this body afresh.
            written = BmTransactions.write(model, "Edit command interface", (tx, pm) -> { //$NON-NLS-1$
                PlanResult fresh = planner.plan(tx, entries);
                if (fresh.error != null)
                {
                    throw new SectionChangedException(fresh.error);
                }
                String stale = verifier.staleReason(tx, fresh.plan);
                if (stale != null)
                {
                    throw new SectionChangedException(stale);
                }
                EditResult applied = new EditResult();
                applied.plan = fresh.plan;
                if (fresh.needsWrite())
                {
                    applied.record(applier.apply(tx, pm, fresh.plan));
                }
                else
                {
                    // Everything the batch asks for, the owner's state too, was done since the read: nothing
                    // is applied, and the answer is the one of the no-op that never opens the write.
                    applied.recordUnchanged(fresh);
                }
                return applied;
            });
        }
        catch (SectionChangedException e)
        {
            result.plan = null;
            result.error = sectionChangedError(ownerFqn, e.getMessage());
            return result;
        }
        // The write committed. Its exports go first: nothing below may run ahead of them or skip them.
        submitExports(written, exporter);
        readBack(model, written, readBack);
        return written;
    }

    /**
     * Submits the export of every top object a committed write changed: the section's own file and the owner
     * whose state the write switched. Each is attempted on its own - a refused export of the section, or one
     * that throws, must not leave a switched owner's {@code .mdo} unqueued. A write that only switched the
     * owner's state has no section file to export; one that changed nothing submits nothing. Never throws.
     * Package-visible for tests.
     *
     * @param written the committed write; gets {@link EditResult#exports} and {@link EditResult#persisted}
     * @param exporter queues one top object's export
     */
    static void submitExports(EditResult written, Exporter exporter)
    {
        for (String fqn : new String[] { written.writtenFqn, written.ownerFqn })
        {
            if (fqn != null && !written.exports.containsKey(fqn))
            {
                written.exports.put(fqn, Boolean.valueOf(submitted(exporter, fqn)));
            }
        }
        written.persisted = !written.exports.isEmpty() && !written.exports.containsValue(Boolean.FALSE);
    }

    private static boolean submitted(Exporter exporter, String fqn)
    {
        try
        {
            return exporter.submit(fqn);
        }
        catch (RuntimeException e) // NOSONAR one export that fails must not skip the next one, nor the answer
        {
            Activator.logError("Cannot submit the export of " + fqn + " after its write committed", e); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
    }

    /**
     * Reads back what the written section stores, after its exports were submitted. A write that left the
     * section's own file alone has nothing to read back. Never throws: the write is committed, so a read that
     * fails is recorded in {@link EditResult#readBackError} for the answer to say so.
     */
    private static void readBack(IBmModel model, EditResult written, ReadBack readBack)
    {
        String writtenFqn = written.writtenFqn;
        if (writtenFqn == null)
        {
            return;
        }
        Plan plan = written.plan;
        try
        {
            written.stored = BmTransactions.read(model, "Read back command interface", //$NON-NLS-1$
                (tx, pm) -> readBack.read(tx, writtenFqn, plan));
        }
        catch (RuntimeException e) // NOSONAR the change is committed and exported: reported, never thrown
        {
            Activator.logError("Cannot read back " + writtenFqn + " after its write committed", e); //$NON-NLS-1$ //$NON-NLS-2$
            written.readBackError = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage()
                : e.getClass().getSimpleName();
        }
    }

    /** The refusal when the section changed between validation and the write. */
    static String sectionChangedError(String ownerFqn, String why)
    {
        return "The command interface of " + ownerFqn + " changed while this call was writing it, and the " //$NON-NLS-1$ //$NON-NLS-2$
            + "batch no longer applies: " + why + " Nothing was changed; read it again with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and retry."; //$NON-NLS-1$
    }

    /** Thrown inside the write to roll it back when the re-planned batch no longer validates. */
    static final class SectionChangedException
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        SectionChangedException(String message)
        {
            super(message);
        }
    }

    private static PlanResult planInTx(IBmTransaction tx, CommandInterfaceAddress address, List<JsonObject> entries,
        ExtensionWrite ext)
    {
        Snapshot snapshot = snapshotInTx(tx, address);
        if (snapshot.error != null)
        {
            return CommandInterfaceSection.failed(snapshot.error);
        }
        Configuration config = (Configuration)tx.getTopObjectByFqn(CONFIGURATION_FQN);
        if (address.kind() == CommandInterfaceAddress.Kind.MAIN_SECTION)
        {
            addMainSectionCandidates(snapshot.section, config, entries, storedInTx(tx, address));
        }
        if (snapshot.ownership != SectionOwnership.ADOPTED)
        {
            return snapshot.section.plan(entries, ref -> canonicalRole(config, ref));
        }
        PlanResult planned = snapshot.section.plan(entries, ref -> canonicalRole(config, ref),
            adoptedPolicy(address));
        if (planned.error != null)
        {
            return planned;
        }
        return adoptedPlanResult(planned, ownerInTx(config, address), featureOf(address), ext,
            address.canonicalFqn());
    }

    /**
     * Checks a plan for an adopted section against its owner's state. Every plan, a no-op too, is refused
     * for a state or a mode the write cannot work in; a no-op whose owner is not yet Extended is flagged
     * as still needing the write, because the settings the section stores are invisible to the platform
     * until the owner is marked Extended. A plan that passes carries the state it was checked against
     * ({@link PlanResult#adopted}), so the answer reports it also when nothing is written.
     *
     * @param planned the plan without an error
     * @param owner the section's owner
     * @param feature the owner's command-interface feature
     * @param ext the services, may be {@code null}
     * @param sectionFqn the section, named in a refusal
     * @return the plan as an adopted section's, flagged when it needs only the state write, or a failure
     */
    static PlanResult adoptedPlanResult(PlanResult planned, EObject owner, EReference feature, ExtensionWrite ext,
        String sectionFqn)
    {
        String refusal = extensionStateRefusal(owner, feature, ext, sectionFqn);
        if (refusal != null)
        {
            return CommandInterfaceSection.failed(refusal);
        }
        // Not refused, so the owner's command interface is None, which the write switches, or Extended.
        AdoptedModuleState.Verdict.Kind state = AdoptedModuleState.decide(owner, feature, ext.access).kind;
        if (state == AdoptedModuleState.Verdict.Kind.SWITCH)
        {
            return planned.forAdoptedSection(false);
        }
        if (state == AdoptedModuleState.Verdict.Kind.ALREADY_EXTENDED)
        {
            return planned.forAdoptedSection(true);
        }
        return planned; // not an adopted owner: it has no state to switch or to report
    }

    /** What a batch may change in an adopted section, with the hint for a command the section does not show. */
    static Policy adoptedPolicy(CommandInterfaceAddress address)
    {
        String hint = address.kind() == CommandInterfaceAddress.Kind.MAIN_SECTION
            ? "In an extension, the main section lists the commands of all the extension's objects only while " //$NON-NLS-1$
                + "the extension has no subsystem included in the command interface; with one, it lists only " //$NON-NLS-1$
                + "commands with stored placement. Use mainSection:'add' to add an own command." //$NON-NLS-1$
            : "In an extension a section lists only the extension's objects: add the object to the section's " //$NON-NLS-1$
                + "content in this project first (modify_metadata content)."; //$NON-NLS-1$
        return Policy.extensionChanges(address.canonicalFqn(), hint);
    }

    /**
     * Why an adopted section cannot be written, or {@code null} when its owner's command interface is, or
     * can be put into, the state Extended. Read-only.
     *
     * @param owner the section's owner: the adopted subsystem or the extension's root
     * @param feature the owner's command-interface feature
     * @param ext the services, may be {@code null}
     * @param sectionFqn the section, named in the refusal
     * @return the refusal, or {@code null}
     */
    static String extensionStateRefusal(EObject owner, EReference feature, ExtensionWrite ext, String sectionFqn)
    {
        if (ext == null || ext.access == null)
        {
            return sectionFqn + ": EDT's adopted-property service is not available (the md.extension bundle " //$NON-NLS-1$
                + "may not be active)."; //$NON-NLS-1$
        }
        if (ext.types == null || ext.version == null)
        {
            return sectionFqn + ": EDT's property-type service or the extension's compatibility mode is not " //$NON-NLS-1$
                + "available, so it cannot be told whether the extension may change this command interface."; //$NON-NLS-1$
        }
        Collection<MdPropertyType> types;
        try
        {
            types = ext.types.getPropertyTypes(owner, feature, ext.version);
        }
        catch (RuntimeException e) // NOSONAR an unanswered question is refused, never guessed
        {
            Activator.logError("Error reading the extension property types of " + feature.getName(), e); //$NON-NLS-1$
            types = null;
        }
        if (types == null || !types.contains(MdPropertyType.EXTENSIBLE))
        {
            return sectionFqn + ": the extension's compatibility mode " + ext.version //$NON-NLS-1$
                + " does not let an extension change this command interface."; //$NON-NLS-1$
        }
        AdoptedModuleState.Verdict verdict = AdoptedModuleState.decide(owner, feature, ext.access);
        return verdictRefusal(verdict, owner, sectionFqn);
    }

    /** The refusal a state verdict calls for, or {@code null} for one that allows the write. */
    private static String verdictRefusal(AdoptedModuleState.Verdict verdict, EObject owner, String sectionFqn)
    {
        switch (verdict.kind)
        {
        case NO_EXTENSION_BLOCK:
            return sectionFqn + ": the adopted owner has no extension block in its .mdo, so the state of its " //$NON-NLS-1$
                + "command interface cannot be recorded. " //$NON-NLS-1$
                + (owner instanceof Configuration
                    ? "Recreate the extension with create_project (an extension root made by an earlier version " //$NON-NLS-1$
                        + "has no block) and add its objects again." //$NON-NLS-1$
                    : "EDT writes that block whenever it adopts an object, so the .mdo was changed outside " //$NON-NLS-1$
                        + "EDT: restore the block, for example from version control, and retry."); //$NON-NLS-1$
        case OTHER_STATE:
            return sectionFqn + ": the command interface of its owner is marked " + verdict.detail //$NON-NLS-1$
                + " in the extension, not Extended; change it to Extended in EDT (the section's properties in " //$NON-NLS-1$
                + "the extension) and retry."; //$NON-NLS-1$
        case FAILED:
            return sectionFqn + ": the state of its owner's command interface cannot be read: " //$NON-NLS-1$
                + (verdict.failure != null ? verdict.failure.getMessage() : verdict.detail) + "."; //$NON-NLS-1$
        default:
            return null;
        }
    }

    /**
     * Puts the owner's command interface into the state Extended inside the write, the way EDT's editor
     * does before its customization tasks: decided again here, because the state may have changed since
     * the plan was made. Nothing is written for a state that is already Extended.
     *
     * @param tx the write transaction
     * @param owner the section's owner
     * @param feature the owner's command-interface feature
     * @param ext the services, may be {@code null}
     * @param sectionFqn the section, named in a refusal
     * @return what was done
     * @throws SectionChangedException when the state no longer allows the write: the transaction rolls back
     */
    static StateStep ensureExtendedInTx(IBmTransaction tx, EObject owner, EReference feature, ExtensionWrite ext,
        String sectionFqn)
    {
        if (ext == null || ext.access == null)
        {
            throw new SectionChangedException(extensionStateRefusal(owner, feature, ext, sectionFqn));
        }
        EObject txOwner = tx.toTransactionObject(owner);
        if (txOwner == null)
        {
            throw new SectionChangedException(sectionFqn + ": its owner disappeared."); //$NON-NLS-1$
        }
        AdoptedModuleState.Verdict verdict = AdoptedModuleState.decide(txOwner, feature, ext.access);
        String refusal = verdictRefusal(verdict, txOwner, sectionFqn);
        if (refusal != null)
        {
            throw new SectionChangedException(refusal);
        }
        boolean switched = verdict.kind == AdoptedModuleState.Verdict.Kind.SWITCH;
        if (switched)
        {
            ext.access.setPropertyState(txOwner, feature, MdPropertyState.EXTENDED);
        }
        return new StateStep(switched, topFqnOf(txOwner));
    }

    /** The FQN of the top object an owner lives in ({@code Configuration} for the root), or {@code null}. */
    static String topFqnOf(EObject owner)
    {
        // A transient (detached) object has no top object, and BM asserts on asking it for one.
        if (owner instanceof IBmObject && !((IBmObject)owner).bmIsTransient())
        {
            IBmObject top = ((IBmObject)owner).bmGetTopObject();
            return top == null ? null : top.bmGetFqn();
        }
        return null;
    }

    /** Maps a requested role FQN to {@code Role.<Name>}, or {@code null} when the configuration has none. */
    static String canonicalRole(Configuration config, String ref)
    {
        Role role = AdjustableBooleanSupport.resolveRole(config, ref, false);
        return role == null ? null : ROLE_PREFIX + role.getName();
    }

    private static Applied applyInTx(IBmTransaction tx, IProgressMonitor pm, CommandInterfaceAddress address,
        Plan plan, ExtensionWrite ext)
    {
        Configuration config = (Configuration)tx.getTopObjectByFqn(CONFIGURATION_FQN);
        EObject owner = ownerInTx(config, address);
        StateStep step = null;
        if (owner instanceof MdObject && ((MdObject)owner).getObjectBelonging() == ObjectBelonging.ADOPTED)
        {
            // The editor's own order: the state first, then the customization tasks.
            step = ensureExtendedInTx(tx, owner, featureOf(address), ext, address.canonicalFqn());
            if (step.switched)
            {
                exportFqn(step.ownerTopFqn, "its owner", address.canonicalFqn()); //$NON-NLS-1$
            }
        }
        if (plan.isEmpty())
        {
            return new Applied(null, step); // only the state was switched: the section's own file is not touched
        }
        Target target = commandInterfaceInTx(tx, config, address);
        String writtenFqn = exportFqn(target.fqn, "its command interface", address.canonicalFqn()); //$NON-NLS-1$
        CommandInterface commandInterface = target.commandInterface;
        applyCustomizations(tx, pm, config, commandInterface, plan);
        return new Applied(writtenFqn, step);
    }

    /** Membership must precede setters; order must follow placement, which edits order fragments itself. */
    static void applyCustomizations(IBmTransaction tx, IProgressMonitor pm, Configuration config,
        CommandInterface commandInterface, Plan plan)
    {
        for (Item item : plan.removed)
        {
            CommandInterfaceMainSectionAddition.remove(commandInterface, (Command)item.handle());
        }
        for (Map.Entry<Item, Boolean> entry : plan.mainSection().entrySet())
        {
            if (entry.getValue())
            {
                CommandInterfaceMainSectionAddition.add(commandInterface, (Command)entry.getKey().handle());
            }
        }
        for (Map.Entry<Item, Visibility> e : plan.visibility().entrySet())
        {
            SetCommandVisibilityTask.create(commandInterface, (Command)e.getKey().handle(),
                toAdjustableBoolean(config, e.getValue(),
                    storedVisible(commandInterface, (Command)e.getKey().handle()))).execute(tx, pm);
        }
        for (Map.Entry<Item, Group> e : plan.placement().entrySet())
        {
            Command command = customizationObject(tx, (Command)e.getKey().handle());
            CommandGroup group = customizationObject(tx, (CommandGroup)e.getValue().handle());
            // The native task only clears the first placement/order, so normalize every old occurrence first.
            CommandInterfaceMainSectionAddition.clearPlacement(commandInterface, command);
            SetCommandPlacementTask.create(commandInterface, command, group).execute(tx, pm);
            CommandInterfaceMainSectionAddition.appendOrder(commandInterface, command, group);
        }
        for (Map.Entry<Group, List<Item>> e : plan.order().entrySet())
        {
            List<Command> commands = new ArrayList<>();
            for (Item item : e.getValue())
            {
                commands.add(customizationObject(tx, (Command)item.handle()));
            }
            CommandInterfaceMainSectionAddition.setOrder(commandInterface,
                customizationObject(tx, (CommandGroup)e.getKey().handle()), commands);
        }
    }

    private static <T extends EObject> T customizationObject(IBmTransaction tx, T object)
    {
        // Match BasicCICustomizationTask: standard groups and transient commands may have no BM namespace.
        return object instanceof IBmObject && ((IBmObject)object).bmGetEngine() != null
            ? tx.toTransactionObject(object) : object;
    }

    /**
     * The FQN a top object changed by the write is exported under. A change whose top object cannot be named
     * could be committed but never submitted for export, so it is refused here, inside the write, which rolls
     * the whole transaction back. Package-visible for tests.
     *
     * @param fqn the top object's FQN as the transaction reports it, may be {@code null}
     * @param what the object, for the refusal: {@code "its owner"}, {@code "its command interface"}
     * @param sectionFqn the section, named in the refusal
     * @return {@code fqn}
     * @throws IllegalStateException when there is no FQN: the transaction rolls back
     */
    static String exportFqn(String fqn, String what, String sectionFqn)
    {
        if (fqn == null || fqn.isEmpty())
        {
            throw new IllegalStateException(sectionFqn + ": " + what + " has no top-object FQN in the model, so " //$NON-NLS-1$ //$NON-NLS-2$
                + "the change could not be exported to disk. Nothing was changed."); //$NON-NLS-1$
        }
        return fqn;
    }

    /** The section's command interface in a write transaction and the FQN it is registered under. */
    static final class Target
    {
        final CommandInterface commandInterface;
        final String fqn;

        Target(CommandInterface commandInterface, String fqn)
        {
            this.commandInterface = commandInterface;
            this.fqn = fqn;
        }
    }

    /**
     * The section's command interface as a transaction object. A section that was never customized
     * has no stored object yet; it is attached under the platform's own external-property FQN, as
     * the editor's tasks do.
     */
    private static Target commandInterfaceInTx(IBmTransaction tx, Configuration config,
        CommandInterfaceAddress address)
    {
        EObject owner = ownerInTx(config, address);
        if (owner == null)
        {
            throw new IllegalStateException(address.ownerFqn() + " disappeared before the write"); //$NON-NLS-1$
        }
        EReference feature = featureOf(address);
        Object value = owner.eGet(feature, true);
        if (value instanceof CommandInterface && !((EObject)value).eIsProxy())
        {
            CommandInterface stored = tx.toTransactionObject((CommandInterface)value);
            return new Target(stored, ((IBmObject)stored).bmGetFqn());
        }
        return registeredOrAttached(tx, externalPropertyFqn(owner, feature, value));
    }

    /** The section's stored command interface in this transaction, or {@code null}; never attaches one. */
    private static CommandInterface storedInTx(IBmTransaction tx, CommandInterfaceAddress address)
    {
        EObject owner = ownerInTx((Configuration)tx.getTopObjectByFqn(CONFIGURATION_FQN), address);
        if (owner == null)
        {
            return null;
        }
        EReference feature = featureOf(address);
        Object value = owner.eGet(feature, true);
        if (value instanceof CommandInterface && !((EObject)value).eIsProxy())
        {
            return tx.toTransactionObject((CommandInterface)value);
        }
        IBmObject registered = tx.getTopObjectByFqn(externalPropertyFqn(owner, feature, value));
        return registered instanceof CommandInterface ? (CommandInterface)registered : null;
    }

    private static EObject ownerInTx(Configuration config, CommandInterfaceAddress address)
    {
        if (config == null || address.kind() != CommandInterfaceAddress.Kind.SUBSYSTEM)
        {
            return config;
        }
        String[] chain = Objects.requireNonNull(address.subsystemChain());
        return SubsystemUtils.resolveByPath(config, chain, chain.length);
    }

    private static EReference featureOf(CommandInterfaceAddress address)
    {
        return address.kind() == CommandInterfaceAddress.Kind.SUBSYSTEM
            ? MdClassPackage.Literals.SUBSYSTEM__COMMAND_INTERFACE
            : MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE;
    }

    // ===== computed view vs stored section ==========================================================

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
                return staleView("the group of " + item.fqn()); //$NON-NLS-1$
            }
        }
        for (Item item : plan.visibility().keySet())
        {
            if (!visibilityAgrees(stored, item.derived))
            {
                return staleView("the visibility of " + item.fqn()); //$NON-NLS-1$
            }
        }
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
                reason = staleView("the group of " + e.getKey().fqn()); //$NON-NLS-1$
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
                return staleView("the group of " + item.fqn()); //$NON-NLS-1$
            }
        }
        // A command the stored section places here must not be shown in another group.
        if (stored != null && stored.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment : stored.getCommandsPlacement().getPlacementFragments())
            {
                if (!sameGroup(fragment.getGroup(), derived.getCommandGroup()))
                {
                    continue;
                }
                for (Command command : fragment.getCommands())
                {
                    if (effectivePlacement(stored, command) != fragment)
                    {
                        continue; // a later fragment places it elsewhere
                    }
                    Item elsewhere = itemOutside(plan.section, group, command);
                    if (elsewhere != null)
                    {
                        return staleView("the group of " + elsewhere.fqn()); //$NON-NLS-1$
                    }
                }
            }
        }
        return null;
    }

    private static String staleView(String what)
    {
        return "EDT has not yet recomputed its view of this section after another change to " + what //$NON-NLS-1$
            + ", so this batch was checked against an outdated state."; //$NON-NLS-1$
    }

    private static Item itemOutside(CommandInterfaceSection section, Group group, Command command)
    {
        if (section == null)
        {
            return null;
        }
        for (Group other : section.groups())
        {
            if (other == group)
            {
                continue;
            }
            for (Item item : other.items)
            {
                if (item.derived instanceof CommandItem && sameObject(storedCommand((CommandItem)item.derived), command))
                {
                    return item;
                }
            }
        }
        return null;
    }

    /**
     * Whether the item's computed group agrees with the stored placement: a placed command sits in its
     * effective fragment's group, an unplaced one is not customized. A fragment naming the group the
     * command already sits in leaves it uncustomized, and the managed main section stores such fragments.
     */
    private static boolean placementAgrees(CommandInterface stored, Object derivedItem)
    {
        if (!(derivedItem instanceof CommandItem))
        {
            return true;
        }
        CommandItem item = (CommandItem)derivedItem;
        CommandsPlacementFragment fragment = effectivePlacement(stored, storedCommand(item));
        if (fragment == null)
        {
            return !item.isGroupCustomized();
        }
        return item.getGroup() != null && sameGroup(fragment.getGroup(), item.getGroup().getCommandGroup());
    }

    /**
     * The fragment that decides where a command sits: EDT applies the fragments in stored order, each
     * moving the command into its group, so the last one listing it wins.
     */
    private static CommandsPlacementFragment effectivePlacement(CommandInterface stored, Command command)
    {
        CommandsPlacementFragment effective = null;
        if (stored != null && stored.getCommandsPlacement() != null)
        {
            for (CommandsPlacementFragment fragment : stored.getCommandsPlacement().getPlacementFragments())
            {
                if (containsObject(fragment.getCommands(), command))
                {
                    effective = fragment;
                }
            }
        }
        return effective;
    }

    /** Whether the item's computed visibility agrees with the stored one: customized exactly when stored, same value. */
    private static boolean visibilityAgrees(CommandInterface stored, Object derivedItem)
    {
        if (!(derivedItem instanceof CommandItem))
        {
            return true;
        }
        CommandItem item = (CommandItem)derivedItem;
        Command command = storedCommand(item);
        if (stored != null && stored.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment : stored.getCommandsVisibility().getVisibilityFragments())
            {
                if (sameObject(fragment.getCommand(), command))
                {
                    return item.isVisibilityCustomized()
                        && visibilityOf(fragment.getVisible()).equals(visibilityOf(item.getVisibility()));
                }
            }
        }
        return !item.isVisibilityCustomized();
    }

    private static CommandsOrderFragment orderFragment(CommandInterface stored, CommandGroup group)
    {
        CommandsOrderFragment effective = null;
        if (stored != null && stored.getCommandsOrder() != null)
        {
            for (CommandsOrderFragment fragment : stored.getCommandsOrder().getOrderFragments())
            {
                if (sameGroup(fragment.getGroup(), group))
                {
                    effective = fragment; // EDT keeps the last processed fragment as the group's order copy.
                }
            }
        }
        return effective;
    }

    private static boolean sameCommands(CommandsOrderFragment a, CommandsOrderFragment b)
    {
        if (a == null || b == null)
        {
            return a == b;
        }
        List<Command> left = a.getCommands();
        List<Command> right = b.getCommands();
        if (left.size() != right.size())
        {
            return false;
        }
        for (int i = 0; i < left.size(); i++)
        {
            if (!sameObject(left.get(i), right.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    /** The command as the stored section references it: an unresolved one by its stored proxy. */
    private static Command storedCommand(CommandItem item)
    {
        Command command = item.getCommand();
        return command instanceof UnresolvedCommand ? ((UnresolvedCommand)command).getProxyCommand() : command;
    }

    private static boolean containsObject(List<? extends EObject> list, EObject object)
    {
        for (EObject candidate : list)
        {
            if (sameObject(candidate, object))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Identity of command interface references: same object, proxy URI, a standard command by owner
     * and name, else BM id.
     */
    static boolean sameObject(EObject a, EObject b)
    {
        if (a == b)
        {
            return true;
        }
        if (a == null || b == null || a.eIsProxy() != b.eIsProxy())
        {
            return false;
        }
        if (a.eIsProxy())
        {
            return EcoreUtil.getURI(a).equals(EcoreUtil.getURI(b));
        }
        if (a instanceof StandardCommand && b instanceof StandardCommand)
        {
            // Transient children of their owner; the .cmi names them by owner and name.
            String name = ((StandardCommand)a).getName();
            return name != null && name.equals(((StandardCommand)b).getName()) && a.eContainer() != null
                && sameObject(a.eContainer(), b.eContainer());
        }
        if (a instanceof IBmObject && b instanceof IBmObject)
        {
            // A detached object has no id yet (-1), so two of them are never the same by id.
            long id = ((IBmObject)a).bmGetId();
            return id != -1L && id == ((IBmObject)b).bmGetId();
        }
        return a.equals(b);
    }

    /** The platform's group identity: a standard group by name, anything else as {@link #sameObject}. */
    static boolean sameGroup(CommandGroup a, CommandGroup b)
    {
        if (a instanceof StandardCommandGroup && b instanceof StandardCommandGroup && !a.eIsProxy() && !b.eIsProxy())
        {
            String name = ((StandardCommandGroup)a).getName();
            return name != null && name.equals(((StandardCommandGroup)b).getName());
        }
        return sameObject(a, b);
    }

    /**
     * The command interface registered under {@code fqn}, or a new one attached there. Either way the
     * FQN reported is {@code fqn} itself, never {@code bmGetFqn()} of an object this transaction attached.
     */
    static Target registeredOrAttached(IBmTransaction tx, String fqn)
    {
        IBmObject existing = tx.getTopObjectByFqn(fqn);
        if (existing instanceof CommandInterface)
        {
            return new Target((CommandInterface)existing, fqn);
        }
        CommandInterface created = CmiFactory.eINSTANCE.createCommandInterface();
        tx.attachTopObject((IBmObject)created, fqn);
        return new Target(created, fqn);
    }

    // ===== a new configuration root's command interfaces ============================================

    /**
     * The two command interfaces EDT's new-configuration and new-extension wizards attach to a new root, in
     * the order they attach them ({@code CmiModelUtil.createConfigurationCommandInterface} /
     * {@code createMainSectionCommandInterface}): {@code CommandInterface.cmi} and
     * {@code MainSectionCommandInterface.cmi}.
     */
    private static final List<EReference> CONFIGURATION_COMMAND_INTERFACES = List.of(
        MdClassPackage.Literals.CONFIGURATION__COMMAND_INTERFACE,
        MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE);

    /** The outcome of {@link #ensureConfigurationCommandInterfaces}. */
    public static final class Ensured
    {
        /** Both command interfaces' FQNs - present before or attached now - for the caller to export. */
        public final List<String> fqns;
        /** Why nothing was ensured, or {@code null}. */
        public final String skipped;

        Ensured(List<String> fqns, String skipped)
        {
            this.fqns = Collections.unmodifiableList(fqns);
            this.skipped = skipped;
        }
    }

    /**
     * Ensures the configuration root of {@code tx}'s model has both command interfaces EDT's wizards create,
     * attaching each one that is not registered yet under the platform's external-property FQN - the same two
     * calls EDT's {@code CmiModelUtil} makes. Idempotent. Run it inside a WRITE transaction; the caller
     * force-exports {@link Ensured#fqns}.
     *
     * @param tx the write transaction
     * @return the outcome; skipped, never thrown, while the root is not in the model yet
     */
    public static Ensured ensureConfigurationCommandInterfaces(IBmTransaction tx)
    {
        return ensureConfigurationCommandInterfaces(tx, Activator.getDefault().getTopObjectFqnGenerator());
    }

    /** {@link #ensureConfigurationCommandInterfaces(IBmTransaction)} with the FQN generator given; for tests. */
    static Ensured ensureConfigurationCommandInterfaces(IBmTransaction tx, ITopObjectFqnGenerator generator)
    {
        IBmObject root = tx.getTopObjectByFqn(CONFIGURATION_FQN);
        if (!(root instanceof Configuration))
        {
            return new Ensured(new ArrayList<>(), "the extension's root was not in its model yet"); //$NON-NLS-1$
        }
        if (generator == null)
        {
            return new Ensured(new ArrayList<>(), "EDT's top-object FQN generator is not available"); //$NON-NLS-1$
        }
        List<String> fqns = new ArrayList<>(CONFIGURATION_COMMAND_INTERFACES.size());
        for (EReference feature : CONFIGURATION_COMMAND_INTERFACES)
        {
            String fqn = generator.generateExternalPropertyFqn((Configuration)root, feature);
            registeredOrAttached(tx, fqn);
            fqns.add(fqn);
        }
        return new Ensured(fqns, null);
    }

    private static String externalPropertyFqn(EObject owner, EReference feature, Object proxy)
    {
        ITopObjectFqnGenerator generator = Activator.getDefault().getTopObjectFqnGenerator();
        if (generator != null)
        {
            return generator.generateExternalPropertyFqn(owner, feature);
        }
        if (proxy instanceof EObject)
        {
            return BmUriUtil.extractTopObjectFqn(EcoreUtil.getURI((EObject)proxy));
        }
        throw new IllegalStateException("Cannot name the command interface of " //$NON-NLS-1$
            + ((IBmObject)owner).bmGetFqn() + ": the FQN generator is unavailable"); //$NON-NLS-1$
    }

    /** The visibility the section stores for a command, or {@code null}. */
    private static AdjustableBoolean storedVisible(CommandInterface commandInterface, Command command)
    {
        if (commandInterface != null && commandInterface.getCommandsVisibility() != null)
        {
            for (CommandsVisibilityFragment fragment : commandInterface.getCommandsVisibility()
                .getVisibilityFragments())
            {
                if (sameObject(fragment.getCommand(), command))
                {
                    return fragment.getVisible();
                }
            }
        }
        return null;
    }

    /**
     * The value to store: the planned common value and resolved role overrides, plus every stored
     * override whose role does not resolve, which the plan cannot name and the editor carries over.
     * Package-visible for tests.
     */
    static AdjustableBoolean toAdjustableBoolean(Configuration config, Visibility visibility,
        AdjustableBoolean stored)
    {
        return AdjustableBooleanSupport.build(config, visibility.common(), visibility.roles(), stored);
    }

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
            for (CommandsVisibilityFragment fragment : commandInterface.getCommandsVisibility()
                .getVisibilityFragments())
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
            for (CommandsPlacementFragment fragment : commandInterface.getCommandsPlacement()
                .getPlacementFragments())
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
            for (CommandsOrderFragment fragment : commandInterface.getCommandsOrder().getOrderFragments())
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

    private static String nameOf(Command command)
    {
        String[] names = commandNames(command);
        if (names != null)
        {
            return names[0];
        }
        return command == null ? "" : String.valueOf(EcoreUtil.getURI(command)); //$NON-NLS-1$
    }

    private static String groupName(CommandGroup group)
    {
        if (group instanceof StandardCommandGroup && !group.eIsProxy())
        {
            return ((StandardCommandGroup)group).getName();
        }
        if (group instanceof com._1c.g5.v8.dt.metadata.mdclass.CommandGroup && !group.eIsProxy())
        {
            return COMMAND_GROUP_PREFIX + ((MdObject)group).getName();
        }
        return group == null ? "" : String.valueOf(EcoreUtil.getURI(group)); //$NON-NLS-1$
    }
}
