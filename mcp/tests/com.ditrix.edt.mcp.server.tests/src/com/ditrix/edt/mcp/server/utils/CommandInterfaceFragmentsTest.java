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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;
import org.eclipse.emf.ecore.EcoreFactory;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.core.BmObject;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;

/** Regression coverage for stored effective fragments, shared writes and the details renderer's marker. */
public class CommandInterfaceFragmentsTest
{
    private final CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();
    private final CommandGroup tools = group("Tools"); //$NON-NLS-1$
    private final CommandGroup other = group("Other"); //$NON-NLS-1$
    private final CommonCommand a = command("A"); //$NON-NLS-1$
    private final CommonCommand b = command("B"); //$NON-NLS-1$
    private final Group sectionGroup = new Group("CommandGroup.Tools", null, //$NON-NLS-1$
        Panel.ACTIONS, true, tools, true);
    private final Item item = new Item("CommonCommand.A", null, a, //$NON-NLS-1$
        new Visibility(true, Collections.emptyMap()), false, false, true);

    public CommandInterfaceFragmentsTest() throws Exception
    {
        // Native setters compare BM ids; detached objects otherwise share -1.
        ClassLoader loader = IBmTransaction.class.getClassLoader();
        Class<?> secrets = loader.loadClass("com._1c.g5.v8.bm.core.internal.BmSecrets"); //$NON-NLS-1$
        Class<?> type = loader.loadClass("com._1c.g5.v8.bm.core.internal.IBmObjectAccess"); //$NON-NLS-1$
        Object access = secrets.getMethod("getBmObjectAccess").invoke(null); //$NON-NLS-1$
        type.getMethod("bmSetId", BmObject.class, long.class).invoke(access, a, 101L); //$NON-NLS-1$
        type.getMethod("bmSetId", BmObject.class, long.class).invoke(access, b, 102L); //$NON-NLS-1$
    }

    @Test
    public void testStoredOrderReadsOnlyTheLastFragmentWithoutMutatingStorage()
    {
        order(tools, a, b);
        order(other, a);
        order(tools, b, a);
        assertEquals("[\"CommonCommand.B\",\"CommonCommand.A\"]", //$NON-NLS-1$
            stored().getAsJsonObject("order").get("CommandGroup.Tools").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, ci.getCommandsOrder().getOrderFragments().size());
    }

    @Test
    public void testOrderWriteCollapsesFragmentsAndReadsBackOnce()
    {
        order(tools, a, b);
        CommandsOrderFragment keep = order(other, a);
        CommandsOrderFragment last = order(tools, b);
        placement(tools, b);
        CommandsPlacementFragment lastPlacement = placement(tools, a);
        visible(a, true);
        CommandsVisibilityFragment lastVisibility = visible(a, false);
        Plan plan = plan();
        plan.order.put(sectionGroup, Arrays.asList(item, new Item("CommonCommand.B", null, b, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()), false, false, true)));

        CommandInterfaceSupport.applyCustomizations(transaction(), null,
            MdClassFactory.eINSTANCE.createConfiguration(), ci, plan);

        assertEquals(Arrays.asList(keep, last), ci.getCommandsOrder().getOrderFragments());
        assertEquals(Collections.singletonList(a), keep.getCommands());
        assertEquals(Arrays.asList(a, b), last.getCommands());
        assertEquals(Collections.singletonList(lastPlacement), ci.getCommandsPlacement().getPlacementFragments());
        assertEquals(Collections.singletonList(lastVisibility), ci.getCommandsVisibility().getVisibilityFragments());
        assertEquals("[\"CommonCommand.A\",\"CommonCommand.B\"]", //$NON-NLS-1$
            stored().getAsJsonObject("order").get("CommandGroup.Tools").toString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPlacementReadAndDetailsMarkerIgnoreTheOverwrittenFragment()
    {
        placement(tools, a);
        placement(tools, b);
        assertEquals("default", stored().getAsJsonObject("commands") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("CommonCommand.A").get("group").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        sectionGroup.items.add(item);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", //$NON-NLS-1$
            "Configuration.MainSectionCommandInterface", Collections.singletonList(sectionGroup)); //$NON-NLS-1$
        CommandInterfaceSupport.prepareMainSection(section, MdClassFactory.eINSTANCE.createConfiguration(), ci);
        assertFalse(section.mainSectionPlacements.contains(item));
        assertFalse(section.render(null, false).contains("main-section placement")); //$NON-NLS-1$
        assertEquals(2, ci.getCommandsPlacement().getPlacementFragments().size());
    }

    @Test
    public void testAddKeepsOnlyLastGroupContentsAndDoesNotReviveObsoletePlacement()
    {
        placement(tools, b);
        placement(other, a);
        CommandsPlacementFragment last = placement(tools);
        CommandsOrderFragment lastOrder = order(tools, b);
        order(other, b);
        order(other);

        CommandInterfaceMainSectionAddition.add(ci, a);

        assertEquals(Collections.singletonList(last), ci.getCommandsPlacement().getPlacementFragments());
        assertEquals(Collections.singletonList(a), last.getCommands());
        assertSame(lastOrder, ci.getCommandsOrder().getOrderFragments().get(0));
        assertEquals(Arrays.asList(b, a), lastOrder.getCommands());
        assertEquals(2, ci.getCommandsOrder().getOrderFragments().size());
        assertTrue(ci.getCommandsOrder().getOrderFragments().get(1).getCommands().isEmpty());
    }

    @Test
    public void testRemoveCannotExposeAnEarlierOrderOrPlacement()
    {
        placement(tools, b);
        placement(tools, a);
        order(tools, b);
        order(tools, a);

        CommandInterfaceMainSectionAddition.remove(ci, a);

        assertNull(ci.getCommandsPlacement());
        assertNull(ci.getCommandsOrder());
    }

    @Test
    public void testVisibilityReadAndNativeWriteUseTheLastFragment()
    {
        visible(a, false);
        CommandsVisibilityFragment keep = visible(b, false);
        CommandsVisibilityFragment last = visible(a, true);
        assertTrue(stored().getAsJsonObject("commands").getAsJsonObject("CommonCommand.A") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("visible").get("common").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        Plan plan = plan();
        plan.order.clear();
        plan.visibility.put(item, new Visibility(false, Collections.emptyMap()));

        CommandInterfaceSupport.applyCustomizations(transaction(), null,
            MdClassFactory.eINSTANCE.createConfiguration(), ci, plan);

        assertEquals(Arrays.asList(keep, last), ci.getCommandsVisibility().getVisibilityFragments());
        assertFalse(last.getVisible().isCommon());
        assertFalse(keep.getVisible().isCommon());
    }

    private Plan plan()
    {
        Plan plan = new Plan();
        plan.touched.add(item.fqn());
        plan.order.put(sectionGroup, Collections.singletonList(item));
        return plan;
    }

    private JsonObject stored()
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getTopObjectByFqn("cmi")).thenReturn((com._1c.g5.v8.bm.core.IBmObject)ci); //$NON-NLS-1$
        return CommandInterfaceSupport.storedState(tx, "cmi", plan()); //$NON-NLS-1$
    }

    private IBmTransaction transaction()
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.toTransactionObject(any())).thenAnswer(inv -> inv.getArgument(0));
        return tx;
    }

    private CommandsPlacementFragment placement(CommandGroup group, CommonCommand... commands)
    {
        if (ci.getCommandsPlacement() == null)
        {
            ci.setCommandsPlacement(CmiFactory.eINSTANCE.createCommandsPlacement());
        }
        CommandsPlacementFragment fragment = CmiFactory.eINSTANCE.createCommandsPlacementFragment();
        fragment.setGroup(group);
        ci.getCommandsPlacement().getPlacementFragments().add(fragment);
        fragment.getCommands().addAll(Arrays.asList(commands));
        return fragment;
    }

    private CommandsOrderFragment order(CommandGroup group, CommonCommand... commands)
    {
        if (ci.getCommandsOrder() == null)
        {
            ci.setCommandsOrder(CmiFactory.eINSTANCE.createCommandsOrder());
        }
        CommandsOrderFragment fragment = CmiFactory.eINSTANCE.createCommandsOrderFragment();
        fragment.setGroup(group);
        ci.getCommandsOrder().getOrderFragments().add(fragment);
        fragment.getCommands().addAll(Arrays.asList(commands));
        return fragment;
    }

    private CommandsVisibilityFragment visible(CommonCommand command, boolean common)
    {
        if (ci.getCommandsVisibility() == null)
        {
            ci.setCommandsVisibility(CmiFactory.eINSTANCE.createCommandsVisibility());
        }
        CommandsVisibilityFragment fragment = CmiFactory.eINSTANCE.createCommandsVisibilityFragment();
        fragment.setCommand(command);
        fragment.setVisible(MdClassFactory.eINSTANCE.createAdjustableBoolean());
        fragment.getVisible().setCommon(common);
        ci.getCommandsVisibility().getVisibilityFragments().add(fragment);
        return fragment;
    }

    private static CommandGroup group(String name)
    {
        CommandGroup group = MdClassFactory.eINSTANCE.createCommandGroup();
        group.setName(name);
        return group;
    }

    private CommonCommand command(String name)
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName(name);
        command.setGroup(tools);
        // Transient containment gives real model objects addressable Names without mocking BM FQNs.
        EcoreFactory.eINSTANCE.createEAnnotation().getContents().add(command);
        return command;
    }
}
