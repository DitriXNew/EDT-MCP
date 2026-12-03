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
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EcoreFactory;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;

/** The 90 placement-matrix rows, through the real planner, model helpers and EDT setters. */
@RunWith(Parameterized.class)
public class CommandInterfacePlacementMatrixTest
{
    private static final String MAIN = "Configuration.MainSectionCommandInterface"; //$NON-NLS-1$
    private static final String A = "CommonCommand.A"; //$NON-NLS-1$
    private static final String D = "CommandGroup.Default"; //$NON-NLS-1$
    private static final String X = "CommandGroup.Other"; //$NON-NLS-1$
    private static final String BEFORE = "before"; //$NON-NLS-1$
    private static final String AFTER = "after"; //$NON-NLS-1$

    enum Operation
    {
        ADD, ADD_DEFAULT, ADD_OTHER, REMOVE, DEFAULT, OTHER, VISIBLE, ROLES,
        BEFORE, AFTER, DEFAULT_BEFORE, OTHER_BEFORE, ADD_BEFORE, ADD_AFTER, REMOVE_VISIBLE
    }

    enum State
    {
        M0(true, '-'), MD(true, 'D'), MX(true, 'X'),
        U0(false, '-'), UD(false, 'D'), UX(false, 'X');

        final boolean managed;
        final char placement;

        State(boolean managed, char placement)
        {
            this.managed = managed;
            this.placement = placement;
        }
    }

    /** Cells match placement-matrix.md: placement + exact order effect; ! alone is atomic refusal. */
    @Parameters(name = "{0}/{1} -> {2}")
    public static Collection<Object[]> rows()
    {
        List<Object[]> rows = new ArrayList<>();
        row(rows, Operation.ADD, "D+ D= X= -= D= X="); //$NON-NLS-1$
        row(rows, Operation.ADD_DEFAULT, "D+ D= D+ -= -+ -+"); //$NON-NLS-1$
        row(rows, Operation.ADD_OTHER, "X+ X+ X= X+ X+ X="); //$NON-NLS-1$
        row(rows, Operation.REMOVE, "! -! -! ! -! -!"); //$NON-NLS-1$
        row(rows, Operation.DEFAULT, "! D= D+ -= -+ -+"); //$NON-NLS-1$
        row(rows, Operation.OTHER, "! X+ X= X+ X+ X="); //$NON-NLS-1$
        row(rows, Operation.VISIBLE, "! D= X= -= D= X="); //$NON-NLS-1$
        row(rows, Operation.ROLES, "! D= X= -= D= X="); //$NON-NLS-1$
        row(rows, Operation.BEFORE, "! D^ X^ -^ D^ X^"); //$NON-NLS-1$
        row(rows, Operation.AFTER, "! D$ X$ -$ D$ X$"); //$NON-NLS-1$
        row(rows, Operation.DEFAULT_BEFORE, "! D^ D^ -^ ! !"); //$NON-NLS-1$
        row(rows, Operation.OTHER_BEFORE, "! X^ X^ X^ X^ X^"); //$NON-NLS-1$
        row(rows, Operation.ADD_BEFORE, "D^ D^ X^ -^ D^ X^"); //$NON-NLS-1$
        row(rows, Operation.ADD_AFTER, "D$ D$ X$ -$ D$ X$"); //$NON-NLS-1$
        row(rows, Operation.REMOVE_VISIBLE, "! ! ! ! ! !"); //$NON-NLS-1$
        return rows;
    }

    private static void row(List<Object[]> rows, Operation operation, String cells)
    {
        String[] outcomes = cells.split(" "); //$NON-NLS-1$
        assertEquals(State.values().length, outcomes.length);
        for (State state : State.values())
        {
            rows.add(new Object[] {operation, state, outcomes[state.ordinal()]});
        }
    }

    private final Operation operation;
    private final State state;
    private final String expected;
    private final Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
    private final CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();
    private final CommandGroup natural = MdClassFactory.eINSTANCE.createCommandGroup();
    private final CommandGroup other = MdClassFactory.eINSTANCE.createCommandGroup();
    private final CommonCommand a = MdClassFactory.eINSTANCE.createCommonCommand();
    private final CommonCommand b = MdClassFactory.eINSTANCE.createCommonCommand();
    private final CommonCommand c = MdClassFactory.eINSTANCE.createCommonCommand();
    private final Role manager = MdClassFactory.eINSTANCE.createRole();
    private final IBmTransaction tx = mock(IBmTransaction.class);

    public CommandInterfacePlacementMatrixTest(Operation operation, State state, String expected) throws Exception
    {
        this.operation = operation;
        this.state = state;
        this.expected = expected;
        natural.setName("Default"); //$NON-NLS-1$
        other.setName("Other"); //$NON-NLS-1$
        a.setName("A"); //$NON-NLS-1$
        b.setName("B"); //$NON-NLS-1$
        c.setName("C"); //$NON-NLS-1$
        a.setGroup(natural);
        b.setGroup(natural);
        c.setGroup(other);
        // Non-BM containment gives detached real objects addressable FQNs without starting a BM store.
        EcoreFactory.eINSTANCE.createEAnnotation().getContents().addAll(Arrays.asList(natural, other, a, b, c));
        manager.setName("Manager"); //$NON-NLS-1$
        config.getRoles().add(manager);
        config.setMainSectionCommandInterface(ci);
        if (state.managed)
        {
            Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
            subsystem.setIncludeInCommandInterface(true);
            config.getSubsystems().add(subsystem);
        }
        long id = 1;
        for (Object object : Arrays.asList(natural, other, a, b, c))
        {
            CommandInterfaceMainSectionVisibilityTest.setBmId(object, id++);
        }
        CommandInterfaceMainSectionAddition.add(ci, b);
        CommandInterfaceMainSectionAddition.add(ci, c);
        if (state.placement != '-')
        {
            CommandsPlacementFragment fragment = ci.getCommandsPlacement().getPlacementFragments()
                .get(state.placement == 'D' ? 0 : 1);
            fragment.getCommands().add(a);
        }
        CommandInterfaceMainSectionAddition.setOrder(ci, natural, initialOrder(natural));
        CommandInterfaceMainSectionAddition.setOrder(ci, other, initialOrder(other));
        if (initiallyVisible())
        {
            ci.setCommandsVisibility(CmiFactory.eINSTANCE.createCommandsVisibility());
            CommandsVisibilityFragment fragment = CmiFactory.eINSTANCE.createCommandsVisibilityFragment();
            fragment.setCommand(a);
            fragment.setVisible(MdClassFactory.eINSTANCE.createAdjustableBoolean());
            ci.getCommandsVisibility().getVisibilityFragments().add(fragment);
        }
        when(tx.toTransactionObject(any())).thenAnswer(inv -> inv.getArgument(0));
        when(tx.getTopObjectByFqn(MAIN)).thenReturn((IBmObject)ci);
    }

    @Test
    public void testStoredResultOfEveryOperation() throws Exception
    {
        applyRow();
    }

    @Test
    public void testBeforeAndAfterInSeparateCallsAfterEveryOperation() throws Exception
    {
        applyRow();
        char placement = refused() ? state.placement : expected.charAt(0);
        boolean visible = !state.managed || placement != '-';
        CommandGroup target = placement == 'X' ? other : natural;
        Group computed = snapshot().findGroup(target == natural ? D : X);
        List<String> keys = !computed.items().isEmpty() && computed.items().get(0).handle() == a
            ? Arrays.asList(AFTER, BEFORE) : Arrays.asList(BEFORE, AFTER);
        for (String key : keys)
        {
            CommandInterfaceSection fresh = snapshot();
            PlanResult result = fresh.plan(Collections.singletonList(orderEntry(key, target)), ref -> null);
            if (!visible)
            {
                assertNull(result.plan);
                assertTrue(result.error, result.error.contains(A));
                continue;
            }
            assertNull(result.error, result.error);
            apply(result.plan);
            List<Command> sequence = "before".equals(key) //$NON-NLS-1$
                ? Arrays.asList(a, peer(target)) : Arrays.asList(peer(target), a);
            assertEquals(sequence, order(target));
            assertPlacement(placement);
            assertVisibility();
            assertSame(peer(target == natural ? other : natural), order(target == natural ? other : natural).get(0));
            JsonObject stored = CommandInterfaceSupport.storedState(tx, MAIN, result.plan);
            assertEquals(2, stored.getAsJsonObject("order") //$NON-NLS-1$
                .getAsJsonArray(target == natural ? D : X).size());
        }
    }

    @Test
    public void testOrderingInTheSameBatchAfterEveryOperation() throws Exception
    {
        char destination = refused() ? state.placement : expected.charAt(0);
        JsonObject order = orderEntry("before", destination == 'X' ? other : natural); //$NON-NLS-1$
        PlanResult result = snapshot().plan(Arrays.asList(entry(), order),
            ref -> "Role.Manager"); //$NON-NLS-1$
        boolean pending = operation == Operation.REMOVE || !state.managed && state.placement != '-'
            && (operation == Operation.DEFAULT || operation == Operation.ADD_DEFAULT);
        if (refused() || pending)
        {
            assertNull(result.plan);
            assertTrue(result.error, result.error.contains(A) || result.error.contains("mainSection")); //$NON-NLS-1$
            if (pending && !refused())
            {
                assertTrue(result.error, result.error.contains("separate call")); //$NON-NLS-1$
            }
            assertInitialStorage();
            return;
        }
        assertNull(result.error, result.error);
        apply(result.plan);
        assertPlacement(destination);
        CommandGroup target = destination == 'X' ? other : natural;
        assertEquals(Arrays.asList(a, peer(target)), order(target));
        assertEquals(Collections.singletonList(peer(target == natural ? other : natural)),
            order(target == natural ? other : natural));
        assertVisibility();
    }

    private void applyRow() throws Exception
    {
        PlanResult result = snapshot().plan(Collections.singletonList(entry()), ref -> "Role.Manager"); //$NON-NLS-1$
        if (refused())
        {
            assertNull(result.plan);
            assertTrue(result.error, result.error.contains(A) || result.error.contains("mainSection")); //$NON-NLS-1$
            assertInitialStorage();
            return;
        }
        assertNull(result.error, result.error);
        if (!state.managed && state.placement != '-' && expected.charAt(0) == '-'
            && operation != Operation.REMOVE)
        {
            assertEquals(1, result.plan.placement().size());
            assertTrue(result.plan.mainSection().isEmpty());
            assertTrue(result.plan.removed.isEmpty());
            assertFalse(result.plan.isEmpty());
        }
        apply(result.plan);
        assertPlacement(expected.charAt(0));
        for (CommandGroup group : Arrays.asList(natural, other))
        {
            List<Command> sequence = initialOrder(group);
            if (expected.charAt(1) != '=')
            {
                sequence.remove(a);
                CommandGroup target = expected.charAt(0) == 'X' ? other : natural;
                if (expected.charAt(1) != '!' && group == target)
                {
                    sequence.add(expected.charAt(1) == '^' ? 0 : sequence.size(), a);
                }
            }
            assertEquals(sequence, order(group));
        }
        assertVisibility();
        JsonObject stored = CommandInterfaceSupport.storedState(tx, MAIN, result.plan);
        assertEquals(expected.charAt(0) == '-' ? "default" : expected.charAt(0) == 'D' ? D : X, //$NON-NLS-1$
            stored.getAsJsonObject("commands").getAsJsonObject(A) //$NON-NLS-1$
                .get("group").getAsString()); //$NON-NLS-1$
    }

    private void apply(Plan plan) throws Exception
    {
        try (AutoCloseable service = CommandInterfaceMainSectionVisibilityTest.configurationService(config))
        {
            if (!plan.isEmpty())
            {
                CommandInterfaceSupport.applyCustomizations(tx, null, config, ci, plan);
            }
        }
    }

    private CommandInterfaceSection snapshot()
    {
        Group d = new Group(D, null, Panel.ACTIONS, true, natural, true);
        Group x = new Group(X, null, Panel.ACTIONS, true, other, true);
        CommandGroup placed = placement();
        boolean present = !state.managed || placed != null;
        CommandGroup current = placed == null ? natural : placed;
        AdjustableBoolean stored = visibility();
        Item item = new Item(A, null, a, stored == null ? new Visibility(true, Collections.emptyMap())
            : CommandInterfaceSupport.visibilityOf(stored), stored != null, current != natural, true);
        for (Group group : Arrays.asList(d, x))
        {
            List<Command> commands = order((CommandGroup)group.handle());
            if (present && group.handle() == current && !commands.contains(a))
            {
                // A fresh derived fixture deliberately need not put the automatic command last.
                commands.add(0, a);
            }
            for (Command command : commands)
            {
                if (command == a)
                {
                    if (present && group.handle() == current)
                    {
                        group.items.add(item);
                    }
                }
                else
                {
                    group.items.add(new Item("CommonCommand." + ((CommonCommand)command).getName(), //$NON-NLS-1$
                        null, command, new Visibility(true, Collections.emptyMap()), false, false, true));
                }
            }
        }
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", MAIN, //$NON-NLS-1$
            Arrays.asList(d, x));
        CommandInterfaceSupport.prepareMainSection(section, config, ci);
        if (!present)
        {
            section.mainSectionCandidates.put(item, d);
            section.defaultGroups.put(item, d);
        }
        return section;
    }

    private JsonObject entry()
    {
        JsonObject entry = new JsonObject();
        entry.addProperty("command", A); //$NON-NLS-1$
        switch (operation)
        {
        case ADD, ADD_DEFAULT, ADD_OTHER, ADD_BEFORE, ADD_AFTER:
            entry.addProperty("mainSection", "add"); //$NON-NLS-1$ //$NON-NLS-2$
            break;
        case REMOVE, REMOVE_VISIBLE:
            entry.addProperty("mainSection", "remove"); //$NON-NLS-1$ //$NON-NLS-2$
            break;
        default:
            break;
        }
        switch (operation)
        {
        case DEFAULT, ADD_DEFAULT, DEFAULT_BEFORE:
            entry.addProperty("group", D); //$NON-NLS-1$
            break;
        case OTHER, ADD_OTHER, OTHER_BEFORE:
            entry.addProperty("group", X); //$NON-NLS-1$
            break;
        case VISIBLE, REMOVE_VISIBLE:
            entry.addProperty("visible", true); //$NON-NLS-1$
            break;
        case ROLES:
            JsonObject role = new JsonObject();
            role.addProperty("role", "Role.Manager"); //$NON-NLS-1$ //$NON-NLS-2$
            role.addProperty("visible", true); //$NON-NLS-1$
            com.google.gson.JsonArray roles = new com.google.gson.JsonArray();
            roles.add(role);
            entry.add("roles", roles); //$NON-NLS-1$
            break;
        default:
            break;
        }
        if (Arrays.asList(Operation.BEFORE, Operation.AFTER, Operation.DEFAULT_BEFORE, Operation.OTHER_BEFORE,
            Operation.ADD_BEFORE, Operation.ADD_AFTER).contains(operation))
        {
            CommandGroup target = operation == Operation.DEFAULT_BEFORE ? natural
                : operation == Operation.OTHER_BEFORE || state.placement == 'X' ? other : natural;
            String key = operation == Operation.AFTER || operation == Operation.ADD_AFTER
                ? "after" : "before"; //$NON-NLS-1$ //$NON-NLS-2$
            entry.addProperty(key,
                target == natural ? "CommonCommand.B" : "CommonCommand.C"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return entry;
    }

    private JsonObject orderEntry(String key, CommandGroup target)
    {
        JsonObject entry = new JsonObject();
        entry.addProperty("command", A); //$NON-NLS-1$
        entry.addProperty(key, target == natural ? "CommonCommand.B" : "CommonCommand.C"); //$NON-NLS-1$ //$NON-NLS-2$
        return entry;
    }

    private boolean refused()
    {
        return expected.length() == 1;
    }

    private boolean initiallyVisible()
    {
        return !state.managed || state.placement != '-';
    }

    private List<Command> initialOrder(CommandGroup group)
    {
        List<Command> commands = new ArrayList<>();
        commands.add(peer(group));
        if (initiallyVisible() && (state.placement == 'X' ? other : natural) == group)
        {
            commands.add(a);
        }
        return commands;
    }

    private CommonCommand peer(CommandGroup group)
    {
        return group == natural ? b : c;
    }

    private CommandGroup placement()
    {
        List<CommandsPlacementFragment> fragments = ci.getCommandsPlacement().getPlacementFragments().stream()
            .filter(f -> f.getCommands().contains(a)).toList();
        assertTrue(fragments.size() <= 1);
        return fragments.isEmpty() ? null : (CommandGroup)fragments.get(0).getGroup();
    }

    private List<Command> order(CommandGroup group)
    {
        List<CommandsOrderFragment> fragments = ci.getCommandsOrder().getOrderFragments().stream()
            .filter(f -> f.getGroup() == group).toList();
        assertEquals(1, fragments.size());
        return new ArrayList<>(fragments.get(0).getCommands());
    }

    private AdjustableBoolean visibility()
    {
        if (ci.getCommandsVisibility() == null)
        {
            return null;
        }
        List<CommandsVisibilityFragment> fragments = ci.getCommandsVisibility().getVisibilityFragments();
        assertEquals(1, fragments.size());
        assertSame(a, fragments.get(0).getCommand());
        return fragments.get(0).getVisible();
    }

    private void assertPlacement(char expectedPlacement)
    {
        assertSame(expectedPlacement == '-' ? null : expectedPlacement == 'D' ? natural : other, placement());
        assertTrue(ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands().contains(b));
        assertTrue(ci.getCommandsPlacement().getPlacementFragments().get(1).getCommands().contains(c));
    }

    private void assertVisibility()
    {
        AdjustableBoolean value = visibility();
        if (!initiallyVisible() || !refused() && (operation == Operation.REMOVE || operation == Operation.VISIBLE))
        {
            assertNull(value);
            return;
        }
        assertFalse(value.isCommon());
        assertEquals(!refused() && operation == Operation.ROLES ? 1 : 0, value.getFor().size());
        if (!value.getFor().isEmpty())
        {
            assertSame(manager, value.getFor().get(0).getRole());
            assertTrue(value.getFor().get(0).isValue());
        }
    }

    private void assertInitialStorage()
    {
        assertPlacement(state.placement);
        assertEquals(initialOrder(natural), order(natural));
        assertEquals(initialOrder(other), order(other));
        AdjustableBoolean value = visibility();
        if (initiallyVisible())
        {
            assertFalse(value.isCommon());
            assertTrue(value.getFor().isEmpty());
        }
        else
        {
            assertNull(value);
        }
    }
}
