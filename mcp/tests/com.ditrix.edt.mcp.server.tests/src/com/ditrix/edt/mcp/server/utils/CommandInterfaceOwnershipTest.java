/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com._1c.g5.v8.dt.cmi.model.deriveddata.UnresolvedCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionOwnership;

/**
 * Pins who owns a command-interface section of a configuration extension and who owns a command in it
 * (issue #1049): an ADOPTED section is written through the extension's own commands only, everything else
 * is stored like a configuration's own - including the extension's own subsystem under an adopted parent.
 */
public class CommandInterfaceOwnershipTest
{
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

    private static SectionOwnership classify(String fqn, ObjectBelonging rootBelonging, Subsystem subsystem)
    {
        return CommandInterfaceSupport.classify(CommandInterfaceAddress.parse(fqn), root(rootBelonging), subsystem);
    }

    @Test
    public void testOwnSubsystemOfAnExtensionIsOwn()
    {
        assertEquals(SectionOwnership.OWN, classify("Subsystem.Own.CommandInterface", ObjectBelonging.ADOPTED, //$NON-NLS-1$
            subsystem(ObjectBelonging.NATIVE, null)));
    }

    @Test
    public void testOwnNestedSubsystemUnderOwnParentIsOwn()
    {
        Subsystem parent = subsystem(ObjectBelonging.NATIVE, null);
        assertEquals(SectionOwnership.OWN, classify("Subsystem.P.Subsystem.C.CommandInterface", //$NON-NLS-1$
            ObjectBelonging.ADOPTED, subsystem(ObjectBelonging.NATIVE, parent)));
    }

    @Test
    public void testAdoptedSubsystemIsAdopted()
    {
        assertEquals(SectionOwnership.ADOPTED, classify("Subsystem.Base.CommandInterface", //$NON-NLS-1$
            ObjectBelonging.ADOPTED, subsystem(ObjectBelonging.ADOPTED, null)));
    }

    @Test
    public void testOwnChildUnderAdoptedParentWorksLikeAnOrdinarySection()
    {
        Subsystem parent = subsystem(ObjectBelonging.ADOPTED, null);
        assertEquals(SectionOwnership.OWN, classify("Subsystem.P.Subsystem.C.CommandInterface", //$NON-NLS-1$
            ObjectBelonging.ADOPTED, subsystem(ObjectBelonging.NATIVE, parent)));
    }

    @Test
    public void testConfigurationProjectIsAlwaysOwn()
    {
        assertEquals(SectionOwnership.OWN, classify("Subsystem.S.CommandInterface", ObjectBelonging.NATIVE, //$NON-NLS-1$
            subsystem(ObjectBelonging.NATIVE, null)));
        assertEquals(SectionOwnership.OWN, classify("Configuration.MainSectionCommandInterface", //$NON-NLS-1$
            ObjectBelonging.NATIVE, null));
    }

    @Test
    public void testMainSectionOfAnExtensionIsAdopted()
    {
        assertEquals(SectionOwnership.ADOPTED, classify("Configuration.MainSectionCommandInterface", //$NON-NLS-1$
            ObjectBelonging.ADOPTED, null));
    }

    @Test
    public void testCommonCommandOwnership()
    {
        CommonCommand own = MdClassFactory.eINSTANCE.createCommonCommand();
        own.setObjectBelonging(ObjectBelonging.NATIVE);
        CommonCommand adopted = MdClassFactory.eINSTANCE.createCommonCommand();
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        assertTrue(CommandInterfaceSupport.ownedByExtension(own));
        assertFalse(CommandInterfaceSupport.ownedByExtension(adopted));
    }

    @Test
    public void testStandardCommandFollowsItsOwner()
    {
        Catalog nativeCatalog = MdClassFactory.eINSTANCE.createCatalog();
        nativeCatalog.setObjectBelonging(ObjectBelonging.NATIVE);
        Catalog adoptedCatalog = MdClassFactory.eINSTANCE.createCatalog();
        adoptedCatalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        StandardCommand ofNative = mock(StandardCommand.class);
        when(ofNative.eContainer()).thenReturn(nativeCatalog);
        StandardCommand ofAdopted = mock(StandardCommand.class);
        when(ofAdopted.eContainer()).thenReturn(adoptedCatalog);
        assertTrue(CommandInterfaceSupport.ownedByExtension(ofNative));
        assertFalse(CommandInterfaceSupport.ownedByExtension(ofAdopted));
    }

    @Test
    public void testOwnCommandInsideAnAdoptedObjectIsOwn()
    {
        com._1c.g5.v8.dt.metadata.mdclass.CatalogCommand command = MdClassFactory.eINSTANCE.createCatalogCommand();
        command.setObjectBelonging(ObjectBelonging.NATIVE);
        Catalog adoptedCatalog = MdClassFactory.eINSTANCE.createCatalog();
        adoptedCatalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        adoptedCatalog.getCommands().add(command);
        assertTrue(CommandInterfaceSupport.ownedByExtension(command));
    }

    @Test
    public void testUnresolvedAndMissingCommandsAreNotOwn()
    {
        assertFalse(CommandInterfaceSupport.ownedByExtension(mock(UnresolvedCommand.class)));
        assertFalse(CommandInterfaceSupport.ownedByExtension(null));
    }
    @Test
    public void testMainSectionCandidatesResolveBilingualNamesButRejectSynonymsAndForeignCommands()
    {
        Configuration config = root(ObjectBelonging.ADOPTED);
        com._1c.g5.v8.dt.metadata.mdclass.CommandGroup group = MdClassFactory.eINSTANCE.createCommandGroup();
        group.setName("Tools"); //$NON-NLS-1$
        group.setCategory(com._1c.g5.v8.dt.mcore.CommandGroupCategory.ACTIONS_PANEL);
        config.getCommandGroups().add(group);
        CommonCommand own = MdClassFactory.eINSTANCE.createCommonCommand();
        own.setName("Печать"); //$NON-NLS-1$
        own.setGroup(group);
        own.setObjectBelonging(ObjectBelonging.NATIVE);
        own.getSynonym().put("en", "Print label"); //$NON-NLS-1$ //$NON-NLS-2$
        config.getCommonCommands().add(own);
        CommonCommand foreign = MdClassFactory.eINSTANCE.createCommonCommand();
        foreign.setName("Base"); //$NON-NLS-1$
        foreign.setGroup(group);
        foreign.setObjectBelonging(ObjectBelonging.ADOPTED);
        config.getCommonCommands().add(foreign);
        org.junit.Assert.assertSame(own,
            CommandInterfaceSupport.resolveMainSectionCommand(config, "CommonCommand.Печать")); //$NON-NLS-1$
        org.junit.Assert.assertSame(own,
            CommandInterfaceSupport.resolveMainSectionCommand(config, "ОбщаяКоманда.Печать")); //$NON-NLS-1$
        org.junit.Assert.assertNull(
            CommandInterfaceSupport.resolveMainSectionCommand(config, "CommonCommand.Print label")); //$NON-NLS-1$
        CommandInterfaceAddress address = CommandInterfaceAddress.parse(
            "Configuration.MainSectionCommandInterface"); //$NON-NLS-1$
        CommandInterfaceSection section = new CommandInterfaceSection(
            "Configuration", address.canonicalFqn(), //$NON-NLS-1$
            java.util.Collections.emptyList());
        java.util.List<com.google.gson.JsonObject> entries = new java.util.ArrayList<>();
        com.google.gson.JsonParser.parseString("[{command:'ОбщаяКоманда.Печать', mainSection:'add'}]") //$NON-NLS-1$
            .getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        CommandInterfaceSupport.addMainSectionCandidates(section, config, entries);
        CommandInterfaceSection.PlanResult ownPlan = section.plan(entries, ref -> null,
            CommandInterfaceSupport.adoptedPolicy(address));
        org.junit.Assert.assertNull(ownPlan.error, ownPlan.error);
        assertEquals(1, ownPlan.plan.mainSection().size());
        entries.clear();
        com.google.gson.JsonParser.parseString("[{command:'CommonCommand.Base', mainSection:'add'}]") //$NON-NLS-1$
            .getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        CommandInterfaceSupport.addMainSectionCandidates(section, config, entries);
        CommandInterfaceSection.PlanResult refused = section.plan(entries, ref -> null,
            CommandInterfaceSupport.adoptedPolicy(address));
        org.junit.Assert.assertNull(refused.plan);
        assertTrue(refused.error, refused.error.contains("CommonCommand.Base")); //$NON-NLS-1$
        assertTrue(refused.error, refused.error.contains("only its own commands")); //$NON-NLS-1$
    }

}
