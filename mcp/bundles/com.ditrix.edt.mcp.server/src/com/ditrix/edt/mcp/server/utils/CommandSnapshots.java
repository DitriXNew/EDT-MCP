/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.CONFIGURATION_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ROOT_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.sectionsPanelRefusal;
import static com.ditrix.edt.mcp.server.utils.CommandPanels.buildSection;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.featureOf;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.storedInTx;
import static com.ditrix.edt.mcp.server.utils.MainSectionCommands.prepareMainSection;

import java.util.Objects;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionOwnership;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Snapshot;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandContainer;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandInterfaceRoot;
import com._1c.g5.v8.dt.cmi.model.deriveddata.SubsystemCommandInterface;
import com._1c.g5.v8.dt.cmi.model.deriveddata.UnresolvedCommand;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/** Collects the computed section and its ownership inside the current transaction. */
final class CommandSnapshots
{
    private CommandSnapshots() { }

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
        if (address.kind() == CommandInterfaceAddress.Kind.SUBSYSTEM)
        {
            return subsystemSnapshot(tx, address, config, root);
        }
        CommandContainer container = root instanceof CommandInterfaceRoot
            ? ((CommandInterfaceRoot)root).getMainSectionCommandInterface() : null;
        return snapshotForContainer(tx, address, config, container, null);
    }

    private static Snapshot subsystemSnapshot(IBmTransaction tx, CommandInterfaceAddress address,
        Configuration config, IBmObject root)
    {
        String[] chain = Objects.requireNonNull(address.subsystemChain());
        Subsystem subsystem = SubsystemUtils.resolveByPath(config, chain, chain.length);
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
        CommandContainer container = root instanceof CommandInterfaceRoot
            ? findSubsystemContainer((CommandInterfaceRoot)root, subsystem) : null;
        return snapshotForContainer(tx, address, config, container, subsystem);
    }

    private static Snapshot snapshotForContainer(IBmTransaction tx, CommandInterfaceAddress address, Configuration config,
        CommandContainer container, Subsystem subsystem)
    {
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
}
