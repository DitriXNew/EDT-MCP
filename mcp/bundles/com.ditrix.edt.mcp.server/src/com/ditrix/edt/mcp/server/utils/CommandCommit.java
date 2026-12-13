/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandCustomization.applyCustomizations;
import static com.ditrix.edt.mcp.server.utils.CommandExtensionState.ensureExtendedInTx;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.CONFIGURATION_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.commandInterfaceInTx;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.featureOf;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.ownerInTx;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Applied;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ExtensionWrite;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.StateStep;
import com.ditrix.edt.mcp.server.utils.CommandStorage.Target;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;

/** Applies a section plan and verifies all export addresses before committing. */
final class CommandCommit
{
    private CommandCommit() { }

    static Applied applyInTx(IBmTransaction tx, IProgressMonitor pm, CommandInterfaceAddress address,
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
}
