/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.CONFIGURATION_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandStorage.registeredOrAttached;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EReference;

import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.Ensured;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** Initializes external command interfaces of a new configuration in the write transaction. */
final class CommandInitialization
{
    private CommandInitialization() { }

    /**
     * The two command interfaces EDT's new-configuration and new-extension wizards attach to a new root, in
     * the order they attach them ({@code CmiModelUtil.createConfigurationCommandInterface} /
     * {@code createMainSectionCommandInterface}): {@code CommandInterface.cmi} and
     * {@code MainSectionCommandInterface.cmi}.
     */
    private static final List<EReference> CONFIGURATION_COMMAND_INTERFACES = List.of(
        MdClassPackage.Literals.CONFIGURATION__COMMAND_INTERFACE,
        MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE);

    /** {@link CommandInterfaceSupport#ensureConfigurationCommandInterfaces(IBmTransaction)} with the FQN generator given; for tests. */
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
}
