/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;

import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Real exported EMF model; no internal EDT services or derived manager. */
public class CommandInterfaceMainSectionAdditionTest
{
    private final CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();
    private final CommandGroup tools = group("Tools"); //$NON-NLS-1$
    private final CommandGroup other = group("Other"); //$NON-NLS-1$
    private final CommonCommand a = command("A", tools); //$NON-NLS-1$
    private final CommonCommand b = command("B", tools); //$NON-NLS-1$

    @Test
    public void testAddAndRepeatHaveOnePlacement()
    {
        CommandInterfaceMainSectionAddition.add(ci, a);
        CommandInterfaceMainSectionAddition.add(ci, a);
        assertEquals(1, ci.getCommandsPlacement().getPlacementFragments().size());
        assertSame(tools, ci.getCommandsPlacement().getPlacementFragments().get(0).getGroup());
        assertEquals(Collections.singletonList(a),
            ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
    }

    @Test
    public void testAddMovesToOwnGroupAndUpdatesOnlyItsOrder()
    {
        a.setGroup(other);
        CommandInterfaceMainSectionAddition.add(ci, a);
        order(other, a, b);
        order(tools, b);
        a.setGroup(tools);
        CommandInterfaceMainSectionAddition.add(ci, a);
        assertEquals(1, ci.getCommandsPlacement().getPlacementFragments().size());
        assertSame(tools, ci.getCommandsPlacement().getPlacementFragments().get(0).getGroup());
        assertEquals(Collections.singletonList(b), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertEquals(Arrays.asList(b, a), ci.getCommandsOrder().getOrderFragments().get(1).getCommands());
    }

    @Test
    public void testRemoveCleansContainersAndPreservesOtherCommands()
    {
        CommandInterfaceMainSectionAddition.add(ci, a);
        CommandInterfaceMainSectionAddition.add(ci, b);
        order(tools, b, a);
        visible(a);
        visible(b);
        CommandsVisibilityFragment keep = ci.getCommandsVisibility().getVisibilityFragments().get(1);
        CommandInterfaceMainSectionAddition.remove(ci, a);
        assertEquals(Collections.singletonList(b),
            ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
        assertEquals(Collections.singletonList(b), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertSame(keep, ci.getCommandsVisibility().getVisibilityFragments().get(0));
        assertEquals(1, ci.getCommandsVisibility().getVisibilityFragments().size());
        CommandInterfaceMainSectionAddition.remove(ci, b);
        assertNull(ci.getCommandsPlacement());
        assertNull(ci.getCommandsOrder());
        assertNull(ci.getCommandsVisibility());
    }

    @Test
    public void testAddClearsEveryPlacementEvenWithDefaultGroupFirst()
    {
        CommandsPlacementFragment target = placement(tools, a, b);
        CommandsPlacementFragment keep = placement(other, b, a);
        placement(other, a);
        order(tools, a, b);
        order(tools, b, a);
        order(other, a, b);
        order(other, a);
        CommandGroup third = group("Third"); //$NON-NLS-1$
        order(third, a, b); // An orphan order must not restore the moved command either.
        visible(a);
        CommandsVisibilityFragment visibility = ci.getCommandsVisibility().getVisibilityFragments().get(0);

        CommandInterfaceMainSectionAddition.add(ci, a);
        CommandInterfaceMainSectionAddition.add(ci, a);

        assertEquals(Arrays.asList(target, keep), ci.getCommandsPlacement().getPlacementFragments());
        assertEquals(Arrays.asList(b, a), target.getCommands());
        assertEquals(Collections.singletonList(b), keep.getCommands());
        assertEquals(4, ci.getCommandsOrder().getOrderFragments().size());
        for (CommandsOrderFragment fragment : ci.getCommandsOrder().getOrderFragments())
        {
            assertEquals(fragment.getGroup() == tools ? Arrays.asList(b, a) : Collections.singletonList(b),
                fragment.getCommands());
        }
        assertEquals(Collections.singletonList(visibility), ci.getCommandsVisibility().getVisibilityFragments());
    }

    @Test
    public void testAddClearsOrphanOrdersAndAppendsToEveryTargetOrder()
    {
        order(other, a, b);
        order(tools, b);
        order(tools, b);

        CommandInterfaceMainSectionAddition.add(ci, a);

        assertEquals(Collections.singletonList(b), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertEquals(Arrays.asList(b, a), ci.getCommandsOrder().getOrderFragments().get(1).getCommands());
        assertEquals(Arrays.asList(b, a), ci.getCommandsOrder().getOrderFragments().get(2).getCommands());
    }

    @Test
    public void testRemoveClearsEveryFragmentIncludingOrphanOrders()
    {
        placement(tools, a, b);
        placement(other, a);
        order(tools, a, b);
        order(tools, a);
        order(other, a);
        order(other, a, b);
        order(group("Third"), a, b); //$NON-NLS-1$
        visible(a);
        visible(b);
        visible(a);

        CommandInterfaceMainSectionAddition.remove(ci, a);

        assertEquals(1, ci.getCommandsPlacement().getPlacementFragments().size());
        assertEquals(Collections.singletonList(b),
            ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
        assertEquals(3, ci.getCommandsOrder().getOrderFragments().size());
        for (CommandsOrderFragment fragment : ci.getCommandsOrder().getOrderFragments())
        {
            assertEquals(Collections.singletonList(b), fragment.getCommands());
        }
        assertEquals(1, ci.getCommandsVisibility().getVisibilityFragments().size());
        assertSame(b, ci.getCommandsVisibility().getVisibilityFragments().get(0).getCommand());

        CommandInterfaceMainSectionAddition.remove(ci, b);
        assertNull(ci.getCommandsPlacement());
        assertNull(ci.getCommandsOrder());
        assertNull(ci.getCommandsVisibility());
    }

    @Test
    public void testRemoveClearsOrdersEvenWithoutPlacement()
    {
        order(tools, a);
        order(other, a);
        CommandInterfaceMainSectionAddition.remove(ci, a);
        assertNull(ci.getCommandsPlacement());
        assertNull(ci.getCommandsOrder());
    }

    @Test
    public void testProductionOrderReplacesEveryFragmentOfTheGroup()
    {
        order(tools, a, b);
        order(tools, a, b);
        order(other, a, b);
        Group group = new Group("CommandGroup.Tools", null, Panel.ACTIONS, true, tools, true); //$NON-NLS-1$
        group.items.add(new Item("CommonCommand.A", null, a, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()), false, false, true));
        group.items.add(new Item("CommonCommand.B", null, b, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()), false, false, true));
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", //$NON-NLS-1$
            "Configuration.MainSectionCommandInterface", Collections.singletonList(group)); //$NON-NLS-1$
        PlanResult planned = section.plan(entries(
            "[{command:'CommonCommand.A',after:'CommonCommand.B'}]"), //$NON-NLS-1$
            ref -> null);
        assertNull(planned.error, planned.error);
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.toTransactionObject(any())).thenAnswer(inv -> inv.getArgument(0));

        CommandInterfaceSupport.applyCustomizations(tx, null, MdClassFactory.eINSTANCE.createConfiguration(),
            ci, planned.plan);

        assertEquals(3, ci.getCommandsOrder().getOrderFragments().size());
        assertEquals(Arrays.asList(b, a), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertEquals(Arrays.asList(b, a), ci.getCommandsOrder().getOrderFragments().get(1).getCommands());
        assertEquals(Arrays.asList(a, b), ci.getCommandsOrder().getOrderFragments().get(2).getCommands());
    }

    @Test
    public void testDefaultGroupPlacementIsRecordedEvenWhenDerivedCallsItUncustomized()
    {
        CommandInterfaceMainSectionAddition.add(ci, a);
        Group group = new Group("CommandGroup.Tools", null, Panel.ACTIONS, true, tools, false); //$NON-NLS-1$
        Item item = new Item("CommonCommand.A", null, a, new Visibility(true, Collections.emptyMap()), //$NON-NLS-1$
            false, false, true);
        group.items.add(item);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", //$NON-NLS-1$
            "Configuration.MainSectionCommandInterface", Collections.singletonList(group)); //$NON-NLS-1$
        CommandInterfaceSupport.prepareMainSection(section, MdClassFactory.eINSTANCE.createConfiguration(), ci);
        assertTrue(section.mainSectionPlacements.contains(item));
        assertFalse(item.groupCustomized);
    }

    @Test
    public void testProductionAppliesMembershipBeforeVisibilityAndOrder()
    {
        // Add appends to an existing order. Running it after the setter would reverse the requested order.
        order(tools, b);
        Group group = new Group("CommandGroup.Tools", null, Panel.ACTIONS, true, tools, true); //$NON-NLS-1$
        Item before = new Item("CommonCommand.B", null, b, new Visibility(true, Collections.emptyMap()), //$NON-NLS-1$
            false, false, true);
        group.items.add(before);
        Item candidate = new Item("CommonCommand.A", null, a, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()),
            false, false, true);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", //$NON-NLS-1$
            "Configuration.MainSectionCommandInterface", Collections.singletonList(group)); //$NON-NLS-1$
        section.mainSectionCandidates.put(candidate, group);
        section.defaultGroups.put(candidate, group);
        PlanResult planned = section.plan(entries("[{command:'CommonCommand.A', mainSection:'add', " //$NON-NLS-1$
            + "visible:false, before:'CommonCommand.B'}]"), ref -> null); //$NON-NLS-1$
        assertNull(planned.error, planned.error);
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.toTransactionObject(any())).thenAnswer(inv -> inv.getArgument(0));
        CommandInterfaceSupport.applyCustomizations(tx, null, config, ci, planned.plan);
        assertEquals(Arrays.asList(a, b), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertFalse(ci.getCommandsVisibility().getVisibilityFragments().get(0).getVisible().isCommon());
        assertSame(a, ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands().get(0));
    }

    private CommandsPlacementFragment placement(CommandGroup group, CommonCommand... commands)
    {
        if (ci.getCommandsPlacement() == null)
        {
            ci.setCommandsPlacement(CmiFactory.eINSTANCE.createCommandsPlacement());
        }
        CommandsPlacementFragment fragment = CmiFactory.eINSTANCE.createCommandsPlacementFragment();
        fragment.setGroup(group);
        fragment.getCommands().addAll(Arrays.asList(commands));
        ci.getCommandsPlacement().getPlacementFragments().add(fragment);
        return fragment;
    }

    private void order(CommandGroup group, CommonCommand... commands)
    {
        if (ci.getCommandsOrder() == null)
        {
            ci.setCommandsOrder(CmiFactory.eINSTANCE.createCommandsOrder());
        }
        CommandsOrderFragment fragment = CmiFactory.eINSTANCE.createCommandsOrderFragment();
        fragment.setGroup(group);
        fragment.getCommands().addAll(Arrays.asList(commands));
        ci.getCommandsOrder().getOrderFragments().add(fragment);
    }

    private void visible(CommonCommand command)
    {
        if (ci.getCommandsVisibility() == null)
        {
            ci.setCommandsVisibility(CmiFactory.eINSTANCE.createCommandsVisibility());
        }
        CommandsVisibilityFragment fragment = CmiFactory.eINSTANCE.createCommandsVisibilityFragment();
        fragment.setCommand(command);
        fragment.setVisible(MdClassFactory.eINSTANCE.createAdjustableBoolean());
        ci.getCommandsVisibility().getVisibilityFragments().add(fragment);
    }

    private static CommandGroup group(String name)
    {
        CommandGroup group = MdClassFactory.eINSTANCE.createCommandGroup();
        group.setName(name);
        return group;
    }

    private static CommonCommand command(String name, CommandGroup group)
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName(name);
        command.setGroup(group);
        return command;
    }

    private static List<JsonObject> entries(String json)
    {
        List<JsonObject> entries = new ArrayList<>();
        JsonParser.parseString(json).getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        return entries;
    }
}
