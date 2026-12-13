/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandExtensionState.extensionStateRefusal;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.CONFIGURATION_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandSnapshots.snapshotInTx;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.featureOf;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.ownerInTx;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.storedInTx;
import static com.ditrix.edt.mcp.server.utils.MainSectionCommands.addMainSectionCandidates;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ExtensionWrite;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionOwnership;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Snapshot;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Policy;
import com.google.gson.JsonObject;

/** Determines the requested section changes and checks extension ownership. */
final class CommandPlanning
{
    private CommandPlanning() { }

    private static final String ROLE_PREFIX = AdjustableBooleanSupport.ROLE_PREFIX;

    static PlanResult planInTx(IBmTransaction tx, CommandInterfaceAddress address, List<JsonObject> entries,
        ExtensionWrite ext)
    {
        Snapshot snapshot = snapshotInTx(tx, address);
        if (snapshot.error != null)
        {
            return PlanResult.failed(snapshot.error);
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
            return PlanResult.failed(refusal);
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

    /** Maps a requested role FQN to {@code Role.<Name>}, or {@code null} when the configuration has none. */
    static String canonicalRole(Configuration config, String ref)
    {
        Role role = AdjustableBooleanSupport.resolveRole(config, ref, false);
        return role == null ? null : ROLE_PREFIX + role.getName();
    }
}
