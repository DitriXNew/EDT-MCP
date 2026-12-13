/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.CONFIGURATION_FQN;

import java.util.Objects;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** Finds the stored command interface or attaches a new top object in the transaction. */
final class CommandStorage
{
    private CommandStorage() { }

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
    static Target commandInterfaceInTx(IBmTransaction tx, Configuration config,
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
    static CommandInterface storedInTx(IBmTransaction tx, CommandInterfaceAddress address)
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

    static EObject ownerInTx(Configuration config, CommandInterfaceAddress address)
    {
        if (config == null || address.kind() != CommandInterfaceAddress.Kind.SUBSYSTEM)
        {
            return config;
        }
        String[] chain = Objects.requireNonNull(address.subsystemChain());
        return SubsystemUtils.resolveByPath(config, chain, chain.length);
    }

    static EReference featureOf(CommandInterfaceAddress address)
    {
        return address.kind() == CommandInterfaceAddress.Kind.SUBSYSTEM
            ? MdClassPackage.Literals.SUBSYSTEM__COMMAND_INTERFACE
            : MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE;
    }

    // ===== computed view vs stored section ==========================================================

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

    private static String externalPropertyFqn(EObject owner, EReference feature, Object proxy)
    {
        ITopObjectFqnGenerator generator = EdtAccess.projects().getTopObjectFqnGenerator();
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
}
