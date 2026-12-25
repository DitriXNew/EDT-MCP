/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/** The lists EDT adds to in one adoption end in autosort's order; the lists it left alone keep theirs. */
public class AutosortedAdditionsTest
{
    private final MdClassFactory factory = MdClassFactory.eINSTANCE;
    private final Configuration root = factory.createConfiguration();

    private <T extends MdObject> T named(T object, String name)
    {
        object.setName(name);
        return object;
    }

    private static List<String> names(List<? extends MdObject> objects)
    {
        return objects.stream().map(MdObject::getName).toList();
    }

    private static MetadataAutoSort.Settings governing(EReference... lists)
    {
        return ref -> new MetadataAutoSort.Policy(List.of(lists).contains(ref), true, true, "topObjects");
    }

    @Test
    public void onlyTheConfigurationListsThatGrewAreOrdered()
    {
        root.getCatalogs().add(named(factory.createCatalog(), "Zulu"));
        root.getRoles().add(named(factory.createRole(), "Zulu"));
        root.getRoles().add(named(factory.createRole(), "Alpha"));
        root.getEnums().add(named(factory.createEnum(), "Zulu"));
        var additions = AutosortedAdditions.before(root,
            governing(Literals.CONFIGURATION__CATALOGS, Literals.CONFIGURATION__ROLES));
        Catalog adopted = named(factory.createCatalog(), "Alpha");
        root.getCatalogs().add(adopted);
        root.getEnums().add(named(factory.createEnum(), "Alpha"));
        additions.settle(adopted);
        assertEquals(List.of("Alpha", "Zulu"), names(root.getCatalogs()));
        assertEquals("a list the adoption left alone", List.of("Zulu", "Alpha"), names(root.getRoles()));
        assertEquals("a list autosort does not govern", List.of("Zulu", "Alpha"), names(root.getEnums()));
    }

    @Test
    public void theOwnersOfAnAdoptedMemberAreOrderedUpToTheRoot()
    {
        Catalog owner = named(factory.createCatalog(), "Owner");
        root.getCatalogs().add(owner);
        owner.getTabularSections().add(named(factory.createCatalogTabularSection(), "Zulu"));
        var additions = AutosortedAdditions.before(root, governing(Literals.CATALOG__TABULAR_SECTIONS,
            Literals.DB_OBJECT_TABULAR_SECTION__ATTRIBUTES));
        var section = named(factory.createCatalogTabularSection(), "Alpha");
        owner.getTabularSections().add(section);
        section.getAttributes().add(named(factory.createTabularSectionAttribute(), "Zulu"));
        var attribute = named(factory.createTabularSectionAttribute(), "Alpha");
        section.getAttributes().add(attribute);
        additions.settle(attribute);
        assertEquals(List.of("Alpha", "Zulu"), names(section.getAttributes()));
        assertEquals(List.of("Alpha", "Zulu"), names(owner.getTabularSections()));
    }

    @Test
    public void anAdoptedNestedSubsystemIsOrderedInItsParent()
    {
        Subsystem parent = named(factory.createSubsystem(), "Parent");
        root.getSubsystems().add(parent);
        parent.getSubsystems().add(named(factory.createSubsystem(), "Zulu"));
        var additions = AutosortedAdditions.before(root, governing(Literals.SUBSYSTEM__SUBSYSTEMS));
        Subsystem child = named(factory.createSubsystem(), "Alpha");
        parent.getSubsystems().add(child);
        child.setParentSubsystem(parent);
        additions.settle(child);
        assertEquals(List.of("Alpha", "Zulu"), names(parent.getSubsystems()));
    }

    @Test
    public void withoutAutosortNothingMoves()
    {
        root.getCatalogs().add(named(factory.createCatalog(), "Zulu"));
        var additions = AutosortedAdditions.before(root, MetadataAutoSort.disabled());
        Catalog adopted = named(factory.createCatalog(), "Alpha");
        root.getCatalogs().add(adopted);
        additions.settle(adopted);
        assertEquals(List.of("Zulu", "Alpha"), names(root.getCatalogs()));
    }
}
