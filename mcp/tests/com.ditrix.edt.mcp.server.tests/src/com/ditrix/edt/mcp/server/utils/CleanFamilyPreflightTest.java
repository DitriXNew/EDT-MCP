/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.CleanFamilyPreflight.Refusal;
import com.ditrix.edt.mcp.server.utils.CleanFamilyPreflight.Target;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;

/**
 * #1106 PR-B: the clean admission over the configuration family (stand/work/1106/MODEL.md section 12, F1-F4).
 * Workspace: Base with extensions A and B; Other with extension C.
 */
public class CleanFamilyPreflightTest
{
    private static Target target(FamilyStand stand, String name)
    {
        return new Target(name, stand.node(name).project, true);
    }

    private static Refusal clean(FamilyStand stand, String... names)
    {
        List<Target> targets = new ArrayList<>();
        for (String name : names)
        {
            targets.add(target(stand, name));
        }
        return CleanFamilyPreflight.check(targets, stand);
    }

    @Test public void anIdleWorkspaceAdmitsTheClean()
    {
        assertNull(clean(FamilyStand.twoConfigurations(), "A"));
    }

    @Test public void aBuildingSiblingExtensionRefusesAndIsNamedWithItsStage()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building();
        Refusal refusal = clean(stand, "A");
        assertNotNull(refusal);
        assertEquals(List.of("B"), refusal.busyProjects());
        assertTrue(refusal.why(), refusal.why().contains("'B' (configuration 'Base')"));
        assertTrue(refusal.why(), refusal.why().contains("stage NORMAL"));
        assertTrue(refusal.why(), refusal.why().contains("model sync active"));
    }

    @Test public void aSiblingWithModelSyncOverIncompleteDerivedDataRefusesToo()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").working = "Project build in progress (derived data not complete, model sync active)";
        assertEquals(List.of("B"), clean(stand, "A").busyProjects());
    }

    @Test public void idleWithIncompleteDerivedDataAndNoModelSyncIsAdmitted()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").idleIncomplete();
        stand.node("A").idleIncomplete();
        assertNull("a stuck-incomplete member must not block the clean that recovers it", clean(stand, "A"));
        assertNull(clean(stand, "Base", "A", "B", "Other", "C"));
    }

    @Test public void aBuildingProjectOfAnotherConfigurationNeitherRefusesNorIsNamedAsTheSibling()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("C").building();
        stand.node("Other").building();
        assertNull("unrelated C/Other must not block a clean of A", clean(stand, "A"));

        stand.node("B").building();
        Refusal refusal = clean(stand, "A");
        assertEquals("only the sibling is named, never the unrelated C", List.of("B"), refusal.busyProjects());
        assertFalse(refusal.why(), refusal.why().contains("'C'"));
    }

    @Test public void theBaseAndTheTargetItselfAreFamily()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("Base").building();
        assertEquals(List.of("Base"), clean(stand, "A").busyProjects());

        stand.node("Base").ready();
        stand.node("A").building();
        assertEquals(List.of("A"), clean(stand, "Base").busyProjects());
        Refusal self = clean(stand, "A");
        assertTrue(self.why(), self.why().contains("'A' (a project to clean)"));
    }

    @Test public void aSiblingTheGraphHasNotWiredYetIsFoundByItsManifest()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building().parent = null; // restarting: registered, parent not wired
        assertEquals(List.of("B"), clean(stand, "A").busyProjects());

        stand.node("A").parent = null; // and the target too
        assertEquals(List.of("B"), clean(stand, "A").busyProjects());
    }

    @Test public void aBusyProjectWhoseConfigurationIsUnreadableRefusesAsUnknown()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building().parent = null;
        stand.node("B").declared = new DeclaredBase(DeclaredBaseProject.UNREADABLE, null);
        Refusal refusal = clean(stand, "A");
        assertEquals(List.of("B"), refusal.busyProjects());
        assertTrue(refusal.why(), refusal.why().contains("unknown whether these busy projects belong"));
        assertTrue(refusal.why(), refusal.why().contains("PROJECT.PMF"));

        // The same unreadable manifest on an unrelated busy C is the accepted rare false refusal (F2).
        stand.node("B").ready();
        stand.node("C").building().parent = null;
        stand.node("C").declared = new DeclaredBase(DeclaredBaseProject.UNREADABLE, null);
        assertEquals(List.of("C"), clean(stand, "A").busyProjects());

        stand.node("C").parentThrows = true;
        stand.node("C").parent = "Other";
        assertEquals("an unreadable graph is not 'no parent'", List.of("C"), clean(stand, "A").busyProjects());
    }

    @Test public void anUnreadableIdleProjectDoesNotMatter()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").parent = null;
        stand.node("B").declared = new DeclaredBase(DeclaredBaseProject.UNREADABLE, null);
        stand.node("A").parentThrows = true;
        assertNull("F1: nothing busy means nothing of the family is busy", clean(stand, "A"));
    }

    @Test public void anUnreadableTargetConfigurationRefusesWhileAnythingIsBusy()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("A").parentThrows = true;
        stand.node("C").building();
        Refusal refusal = clean(stand, "A");
        assertEquals(List.of("C"), refusal.busyProjects());
        assertTrue(refusal.why(), refusal.why().contains("the configuration of 'A' could not be read"));
    }

    @Test public void aStoppedContextNeverRefusesItsOwnRecovery()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building().started = Boolean.FALSE;
        assertNull("a stopped context computes nothing; clean is how it is recovered", clean(stand, "A"));
        stand.node("A").building().started = Boolean.FALSE;
        assertNull(clean(stand, "A"));

        stand.node("B").started = null;
        assertEquals("unknown started state is not stopped", List.of("B"), clean(stand, "A").busyProjects());
    }

    @Test public void aProjectEdtDoesNotHoldIsNeverBusy()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").building().registered = false;
        stand.node("C").open = false;
        stand.node("C").building();
        assertNull(clean(stand, "A"));
    }

    @Test public void anUnreadableStateOrRegistryRefusesAsUnknown()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("B").stateThrows = true;
        Refusal refusal = clean(stand, "A");
        assertEquals(List.of("B"), refusal.busyProjects());
        assertTrue(refusal.why(), refusal.why().contains("derived-data state could not be read"));

        stand.node("B").started = Boolean.FALSE;
        assertNull("an unreadable state of a definitely stopped context is not a refusal", clean(stand, "A"));

        FamilyStand noRegistry = FamilyStand.twoConfigurations();
        noRegistry.nodes.values().forEach(node -> node.registrationThrows = true);
        Refusal missing = clean(noRegistry, "A");
        assertNotNull("a missing project registry is unknown, never 'all free'", missing);
        assertTrue(missing.why(), missing.why().contains("registry unavailable"));
    }

    @Test public void anUnlistableWorkspaceRefusesAsUnknown()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.listNull = true;
        assertTrue(clean(stand, "A").why().contains("could not be listed"));
        stand.listNull = false;
        stand.listThrows = true;
        assertTrue(clean(stand, "A").why().contains("could not be listed"));
    }

    @Test public void cleanAllChecksEveryTargetAndIgnoresAPlainOne()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.add("Plain").nature = Boolean.FALSE;
        stand.node("Plain").registered = false;
        List<Target> all = new ArrayList<>();
        for (String name : List.of("Base", "A", "B", "Other", "C"))
        {
            all.add(target(stand, name));
        }
        all.add(new Target("Plain", stand.node("Plain").project, false));
        assertNull(CleanFamilyPreflight.check(all, stand));

        stand.node("C").building();
        Refusal refusal = CleanFamilyPreflight.check(all, stand);
        assertEquals("the last target of a clean-all is checked before the first one is cleaned", List.of("C"),
            refusal.busyProjects());
    }

    @Test public void aDependencyChangeIsReadAnewOnEveryCheck()
    {
        FamilyStand stand = FamilyStand.twoConfigurations();
        stand.node("C").building();
        assertNull("snapshot: C belongs to Other", clean(stand, "A"));
        stand.node("C").extensionOf("Base");
        assertEquals("start: C was rebased onto Base meanwhile", List.of("C"), clean(stand, "A").busyProjects());
    }
}
