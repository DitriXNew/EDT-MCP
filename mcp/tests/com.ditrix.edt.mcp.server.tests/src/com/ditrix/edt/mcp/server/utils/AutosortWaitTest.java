/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.AutosortWait.SortedList;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.QuietClock;

/** The wait for autosort after a rename: when it waits, for what, and what it says when it could not. */
public class AutosortWaitTest
{
    private static final String NOTE = "Autosort's order of `Configuration.catalogs` is not confirmed on disk yet: "
        + "`Configuration.mdo` may still change.";

    private final MdClassFactory factory = MdClassFactory.eINSTANCE;
    private final Configuration root = factory.createConfiguration();

    /** Time that passes only in {@link #sleep}. */
    private static final class StepClock implements QuietClock
    {
        long nowMs;

        @Override
        public long nanoTime()
        {
            return nowMs * 1_000_000L;
        }

        @Override
        public void sleep(long ms)
        {
            nowMs += ms;
        }
    }

    /** Autosort that reorders the list at {@code sortedAtMs}. */
    private static final class Edt implements AutosortWait.Environment
    {
        final StepClock clock = new StepClock();
        final List<String> calls = new ArrayList<>();
        List<SortedList> disturbed = List.of(new SortedList("P", "Configuration", Literals.CONFIGURATION__CATALOGS));
        long sortedAtMs;
        long readMs;
        long exportMs;
        boolean accepted = true;
        long drainMs;
        DiskExportState exportState = DiskExportState.DRAINED;

        @Override
        public List<SortedList> disturbed(String projectName, String fqn, String newName)
        {
            if (disturbed == null)
            {
                throw new IllegalStateException("policy unreadable");
            }
            return disturbed;
        }

        @Override
        public boolean inOrder(SortedList list)
        {
            calls.add("read");
            clock.nowMs += readMs;
            return clock.nowMs >= sortedAtMs;
        }

        @Override
        public boolean export(SortedList list)
        {
            calls.add("export " + list.ownerFqn());
            WriteScope.recordWrite(list.projectName());
            clock.nowMs += exportMs;
            return accepted;
        }

        @Override
        public WriteExportBarrier.Environment exports()
        {
            return (project, timeoutMs) -> {
                calls.add("drain " + project);
                drainMs = timeoutMs;
                return exportState;
            };
        }

        String noteAfterWait(BooleanSupplier abort)
        {
            AutosortWait wait = AutosortWait.beforeRename(this, "P", "Catalog.B", "Z", clock);
            wait.await(5_000L, abort);
            return wait.note();
        }
    }

    @Test
    public void waitsForTheOrderThenForTheExportOfTheOwner()
    {
        Edt edt = new Edt();
        edt.sortedAtMs = 500L;
        assertNull(edt.noteAfterWait(() -> false));
        assertEquals(500L, edt.clock.nowMs);
        assertEquals(List.of("export Configuration", "drain P"),
            edt.calls.stream().filter(call -> !call.equals("read")).toList());
        assertTrue("the drain gets what is left: " + edt.drainMs, edt.drainMs > 1_000L && edt.drainMs <= 4_500L);
        assertEquals("the export follows the last read", 6, edt.calls.indexOf("export Configuration"));
    }

    @Test
    public void nothingToSortCostsNoReadNoTimeAndNoExport()
    {
        Edt edt = new Edt();
        edt.disturbed = List.of();
        edt.sortedAtMs = Long.MAX_VALUE;
        assertNull(edt.noteAfterWait(() -> false));
        assertEquals(List.of(), edt.calls);
        assertEquals(0L, edt.clock.nowMs);
        assertNull("no wait asked for", AutosortWait.beforeRename(edt, "P", "x", "y", edt.clock).note());
    }

    @Test
    public void anUnreadablePolicyNeitherFailsNorDelaysTheRename()
    {
        Edt edt = new Edt();
        edt.disturbed = null;
        assertNull(edt.noteAfterWait(() -> false));
        assertEquals(List.of(), edt.calls);
    }

    @Test
    public void anOrderThatDoesNotComeEndsAtTheBudgetWithTheNote()
    {
        Edt edt = new Edt();
        edt.sortedAtMs = Long.MAX_VALUE;
        assertEquals(NOTE, edt.noteAfterWait(() -> false));
        assertEquals(5_000L, edt.clock.nowMs);
        assertTrue(edt.calls.stream().allMatch("read"::equals));
    }

    @Test
    public void anExportThatIsRefusedOrStillPendingLeavesTheNote()
    {
        Edt pending = new Edt();
        pending.exportState = DiskExportState.PENDING;
        assertEquals(NOTE, pending.noteAfterWait(() -> false));
        Edt refused = new Edt();
        refused.accepted = false;
        assertEquals(NOTE, refused.noteAfterWait(() -> false));
    }

    @Test
    public void queuingTheExportsIsTakenOffTheDrain()
    {
        Edt edt = new Edt();
        edt.sortedAtMs = 500L;
        edt.exportMs = 1_500L;
        assertNull(edt.noteAfterWait(() -> false));
        assertTrue("500 ms for the order and 1500 ms for the queuing are spent: " + edt.drainMs,
            edt.drainMs > 1_000L && edt.drainMs <= 3_000L);
    }

    @Test
    public void queuingThatUsesUpTheBudgetLeavesTheNoteAndNoDrain()
    {
        for (long exportMs : new long[] {5_000L, 60_000L})
        {
            Edt edt = new Edt();
            edt.exportMs = exportMs;
            assertEquals(NOTE, edt.noteAfterWait(() -> false));
            assertEquals(List.of("read", "export Configuration"), edt.calls);
        }
    }

    @Test
    public void nothingMoreIsQueuedOnceTheBudgetIsUsedUp()
    {
        Edt slowRead = new Edt();
        slowRead.readMs = 6_000L;
        assertEquals(NOTE, slowRead.noteAfterWait(() -> false));
        assertEquals(List.of("read"), slowRead.calls);

        Edt slowExport = new Edt();
        slowExport.disturbed = List.of(new SortedList("P", "Catalog.A", Literals.CATALOG__ATTRIBUTES),
            new SortedList("Ext", "Catalog.B", Literals.CATALOG__ATTRIBUTES));
        slowExport.exportMs = 5_000L;
        slowExport.noteAfterWait(() -> false);
        assertEquals(List.of("read", "read", "export Catalog.A"), slowExport.calls);
    }

    @Test
    public void aCancelledCallStopsWaitingAtOnce()
    {
        Edt edt = new Edt();
        edt.sortedAtMs = Long.MAX_VALUE;
        assertEquals(NOTE, edt.noteAfterWait(() -> edt.clock.nowMs >= 300L));
        assertEquals(300L, edt.clock.nowMs);
    }

    @Test
    public void severalListsAreNamedInOneSentence()
    {
        Edt edt = new Edt();
        edt.disturbed = List.of(new SortedList("P", "Catalog.Owner", Literals.CATALOG__ATTRIBUTES),
            new SortedList("Ext", "Catalog.Owner", Literals.CATALOG__ATTRIBUTES));
        assertEquals("Autosort's order of `Catalog.Owner.attributes` is not confirmed on disk yet: `Owner.mdo` may "
            + "still change.", AutosortWait.beforeRename(edt, "P", "x", "y", edt.clock).note());
    }

    private <T extends MdObject> T named(T object, String name)
    {
        object.setName(name);
        return object;
    }

    private SortedList disturbed(String fqn, String newName, boolean editable, EReference... governed)
    {
        return AutosortWait.disturbedList("P", root, fqn, newName,
            ref -> new MetadataAutoSort.Policy(List.of(governed).contains(ref), true, true, "topObjects"),
            (EObject owner) -> editable);
    }

    private void threeCatalogs()
    {
        for (String name : List.of("A", "\u0411", "\u0412"))
        {
            root.getCatalogs().add(named(factory.createCatalog(), name));
        }
    }

    @Test
    public void aTopObjectThatLeavesItsPlaceDisturbsTheConfigurationList()
    {
        threeCatalogs();
        SortedList expected = new SortedList("P", "Configuration", Literals.CONFIGURATION__CATALOGS);
        for (String type : List.of("Catalog", "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a"))
        {
            assertEquals(expected, disturbed(type + ".\u0411", "\u042f", true, Literals.CONFIGURATION__CATALOGS));
        }
        assertEquals("the rename itself is not made here", "\u0411", root.getCatalogs().get(1).getName());
    }

    @Test
    public void aKeptPlaceAnUngovernedListAndALockedOwnerExpectNothing()
    {
        threeCatalogs();
        assertNull(disturbed("Catalog.\u0411", "\u0411\u0411", true, Literals.CONFIGURATION__CATALOGS));
        assertNull(disturbed("Catalog.\u0411", "\u042f", true, Literals.CONFIGURATION__DOCUMENTS));
        assertNull(disturbed("Catalog.\u0411", "\u042f", false, Literals.CONFIGURATION__CATALOGS));
        assertNull(disturbed("Catalog.Missing", "\u042f", true, Literals.CONFIGURATION__CATALOGS));
    }

    @Test
    public void aMemberDisturbsTheListOfItsTopObjectOnly()
    {
        Catalog owner = named(factory.createCatalog(), "Owner");
        root.getCatalogs().add(owner);
        owner.getAttributes().add(named(factory.createCatalogAttribute(), "A"));
        owner.getAttributes().add(named(factory.createCatalogAttribute(), "B"));
        var section = named(factory.createCatalogTabularSection(), "Rows");
        owner.getTabularSections().add(section);
        section.getAttributes().add(named(factory.createTabularSectionAttribute(), "A"));
        section.getAttributes().add(named(factory.createTabularSectionAttribute(), "B"));
        assertEquals(new SortedList("P", "Catalog.Owner", Literals.CATALOG__ATTRIBUTES),
            disturbed("Catalog.Owner.Attribute.A", "Z", true, Literals.CATALOG__ATTRIBUTES));
        assertNull("the plugin leaves the lists of a tabular section alone",
            disturbed("Catalog.Owner.TabularSection.Rows.Attribute.A", "Z", true,
                Literals.DB_OBJECT_TABULAR_SECTION__ATTRIBUTES));
    }

    @Test
    public void aNestedSubsystemNeverDisturbsItsParentList()
    {
        Subsystem parent = named(factory.createSubsystem(), "Parent");
        root.getSubsystems().add(parent);
        for (String name : List.of("A", "B"))
        {
            Subsystem child = named(factory.createSubsystem(), name);
            child.setParentSubsystem(parent);
            parent.getSubsystems().add(child);
        }
        EReference[] governed = {Literals.CONFIGURATION__SUBSYSTEMS, Literals.SUBSYSTEM__SUBSYSTEMS};
        assertNull(disturbed("Subsystem.Parent.Subsystem.A", "Z", true, governed));
        root.getSubsystems().add(named(factory.createSubsystem(), "Alpha"));
        assertEquals("the plugin sorts the configuration's own list for any subsystem",
            new SortedList("P", "Configuration", Literals.CONFIGURATION__SUBSYSTEMS),
            disturbed("Subsystem.Parent.Subsystem.A", "Z", true, governed));
    }
}
