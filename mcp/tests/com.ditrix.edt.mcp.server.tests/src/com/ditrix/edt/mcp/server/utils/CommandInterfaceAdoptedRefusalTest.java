/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/**
 * Pins which sections of a configuration extension the command-interface tool accepts (issue #1049):
 * the extension's OWN subsystems like a configuration's, an ADOPTED section (or one under an adopted
 * parent, or the adopted main section) with the exact reason.
 */
public class CommandInterfaceAdoptedRefusalTest
{
    private static final String SUFFIX = "; editing an adopted section's command interface (stored as " //$NON-NLS-1$
        + "extension changes) is not supported yet"; //$NON-NLS-1$

    private static Subsystem subsystem(ObjectBelonging belonging, Subsystem parent)
    {
        Subsystem s = MdClassFactory.eINSTANCE.createSubsystem();
        s.setObjectBelonging(belonging);
        if (parent != null)
        {
            s.setParentSubsystem(parent);
        }
        return s;
    }

    private static Configuration root(ObjectBelonging belonging)
    {
        Configuration c = MdClassFactory.eINSTANCE.createConfiguration();
        c.setObjectBelonging(belonging);
        return c;
    }

    @Test
    public void testOwnSubsystemOfAnExtensionIsAccepted()
    {
        CommandInterfaceAddress a = CommandInterfaceAddress.parse("Subsystem.Own.CommandInterface"); //$NON-NLS-1$
        assertNull(CommandInterfaceSupport.adoptedRefusal(a, root(ObjectBelonging.ADOPTED),
            subsystem(ObjectBelonging.NATIVE, null)));
    }

    @Test
    public void testOwnNestedSubsystemUnderOwnParentIsAccepted()
    {
        Subsystem parent = subsystem(ObjectBelonging.NATIVE, null);
        Subsystem child = subsystem(ObjectBelonging.NATIVE, parent);
        CommandInterfaceAddress a = CommandInterfaceAddress.parse("Subsystem.P.Subsystem.C.CommandInterface"); //$NON-NLS-1$
        assertNull(CommandInterfaceSupport.adoptedRefusal(a, root(ObjectBelonging.ADOPTED), child));
    }

    @Test
    public void testAdoptedSubsystemIsRefusedWithTheReason()
    {
        CommandInterfaceAddress a = CommandInterfaceAddress.parse("Subsystem.Base.CommandInterface"); //$NON-NLS-1$
        assertEquals("Subsystem.Base is adopted from the base configuration" + SUFFIX, //$NON-NLS-1$
            CommandInterfaceSupport.adoptedRefusal(a, root(ObjectBelonging.ADOPTED),
                subsystem(ObjectBelonging.ADOPTED, null)));
    }

    @Test
    public void testOwnChildUnderAdoptedParentIsRefusedNamingTheParent()
    {
        Subsystem parent = subsystem(ObjectBelonging.ADOPTED, null);
        Subsystem child = subsystem(ObjectBelonging.NATIVE, parent);
        CommandInterfaceAddress a = CommandInterfaceAddress.parse("Subsystem.P.Subsystem.C.CommandInterface"); //$NON-NLS-1$
        String refusal = CommandInterfaceSupport.adoptedRefusal(a, root(ObjectBelonging.ADOPTED), child);
        assertNotNull(refusal);
        assertEquals("Subsystem.P.Subsystem.C is nested under Subsystem.P, which is adopted from the base " //$NON-NLS-1$
            + "configuration" + SUFFIX, refusal); //$NON-NLS-1$
    }

    @Test
    public void testConfigurationProjectIsNeverRefused()
    {
        CommandInterfaceAddress a = CommandInterfaceAddress.parse("Subsystem.S.CommandInterface"); //$NON-NLS-1$
        assertNull(CommandInterfaceSupport.adoptedRefusal(a, root(ObjectBelonging.NATIVE),
            subsystem(ObjectBelonging.NATIVE, null)));
        CommandInterfaceAddress main = CommandInterfaceAddress.parse("Configuration.MainSectionCommandInterface"); //$NON-NLS-1$
        assertNull(CommandInterfaceSupport.adoptedRefusal(main, root(ObjectBelonging.NATIVE), null));
    }

    @Test
    public void testMainSectionOfAnExtensionIsRefused()
    {
        CommandInterfaceAddress main = CommandInterfaceAddress.parse("Configuration.MainSectionCommandInterface"); //$NON-NLS-1$
        String refusal = CommandInterfaceSupport.adoptedRefusal(main, root(ObjectBelonging.ADOPTED), null);
        assertTrue(refusal, refusal.startsWith("Configuration.MainSectionCommandInterface is adopted from the base " //$NON-NLS-1$
            + "configuration")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith(SUFFIX));
    }
}
