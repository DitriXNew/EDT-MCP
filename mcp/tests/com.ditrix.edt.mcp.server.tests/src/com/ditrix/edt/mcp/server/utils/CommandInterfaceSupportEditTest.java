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
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ForRoleType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the transaction flow of {@link CommandInterfaceSupport#edit}: the batch is validated in a
 * read, and the write applies a plan rebuilt from its OWN transaction, so a section that changed in
 * between is never written from the stale read. Also pins the FQN a written command interface reports.
 */
public class CommandInterfaceSupportEditTest
{
    private static final String OWNER = "Subsystem.Sales"; //$NON-NLS-1$
    private static final String SECTION_FQN = OWNER + ".CommandInterface"; //$NON-NLS-1$
    private static final String ORDINARY = "NavigationPanelOrdinary"; //$NON-NLS-1$
    private static final String PRINT = "CommonCommand.Print"; //$NON-NLS-1$
    private static final String EXPORT = "CommonCommand.Export"; //$NON-NLS-1$
    private static final String ARCHIVE = "CommonCommand.Archive"; //$NON-NLS-1$

    private final IBmTransaction readTx = mock(IBmTransaction.class);
    private final IBmTransaction writeTx = mock(IBmTransaction.class);
    private final IBmModel model = mock(IBmModel.class);
    private final List<Plan> applied = new ArrayList<>();
    /** Every top object whose export the edit submitted, in order. */
    private final List<String> exported = new ArrayList<>();
    /** What the write's staleness check reports; {@code null} means the computed view agrees. */
    private String stale;

    public CommandInterfaceSupportEditTest()
    {
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            return task.execute(readTx, null);
        });
        when(model.execute(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            return task.execute(writeTx, null);
        });
    }

    @Test
    public void testARefusedBatchNeverOpensAWrite()
    {
        WriteScope scope = new WriteScope();
        CommandInterfaceSupport.EditResult[] result = new CommandInterfaceSupport.EditResult[1];
        WriteScope.runWithScope(scope, () -> result[0] = edit(section(EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]")); //$NON-NLS-1$

        assertTrue(result[0].error, result[0].error.contains("'CommonCommand.Print' is not in the command interface")); //$NON-NLS-1$
        verify(model, never()).execute(any());
        assertTrue(applied.isEmpty());
        assertTrue("a refusal exports nothing", exported.isEmpty()); //$NON-NLS-1$
        assertFalse("a refusal must not be reported as a committed write", scope.hasRecordedWrite()); //$NON-NLS-1$
    }

    @Test
    public void testMainSectionFieldRefusalNeverOpensAWrite()
    {
        CommandInterfaceSupport.EditResult result = edit(section(PRINT), section(PRINT),
            "[{command:'CommonCommand.Print', mainSection:'add'}]"); //$NON-NLS-1$
        assertTrue(result.error, result.error.contains("mainSection")); //$NON-NLS-1$
        verify(model, never()).execute(any());
        assertTrue(applied.isEmpty());
        assertTrue(exported.isEmpty());
    }

    @Test
    public void testABatchTheWriteNoLongerValidatesRollsBackAndSaysSo()
    {
        WriteScope scope = new WriteScope();
        CommandInterfaceSupport.EditResult[] result = new CommandInterfaceSupport.EditResult[1];
        // Valid when read; by the time the write runs, Print has left the section.
        WriteScope.runWithScope(scope, () -> result[0] = edit(section(PRINT, EXPORT), section(EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]")); //$NON-NLS-1$

        String error = result[0].error;
        assertTrue(error, error.startsWith("The command interface of Subsystem.Sales changed while this call " //$NON-NLS-1$
            + "was writing it, and the batch no longer applies: commands[0].command 'CommonCommand.Print' is " //$NON-NLS-1$
            + "not in the command interface")); //$NON-NLS-1$
        assertTrue(error, error.endsWith(" Nothing was changed; read it again with get_metadata_details and retry.")); //$NON-NLS-1$
        assertNull(result[0].plan);
        assertNull(result[0].writtenFqn);
        verify(model, times(1)).execute(any());
        assertTrue("nothing may be applied from the stale read", applied.isEmpty()); //$NON-NLS-1$
        assertTrue("a rolled-back write exports nothing", exported.isEmpty()); //$NON-NLS-1$
        assertFalse(result[0].persisted);
        assertFalse("the write threw, so it did not commit", scope.hasRecordedWrite()); //$NON-NLS-1$
    }

    @Test
    public void testTheWriteAppliesThePlanRebuiltFromItsOwnTransaction()
    {
        CommandInterfaceSection read = section(PRINT, EXPORT);
        CommandInterfaceSection written = section(PRINT, EXPORT, ARCHIVE);
        CommandInterfaceSupport.EditResult result = edit(read, written,
            "[{command:'CommonCommand.Print', after:'CommonCommand.Export'}]"); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertEquals(1, applied.size());
        Plan plan = applied.get(0);
        assertSame("the reported plan is the applied one", plan, result.plan); //$NON-NLS-1$
        Group group = plan.order().keySet().iterator().next();
        assertSame("the group handle comes from the write transaction", //$NON-NLS-1$
            written.findGroup(ORDINARY).handle(), group.handle());
        List<String> order = new ArrayList<>();
        for (Item item : plan.order().get(group))
        {
            order.add(item.fqn());
            assertSame("every command handle comes from the write transaction", //$NON-NLS-1$
                written.findItem(item.fqn()).handle(), item.handle());
        }
        // The read's order would have dropped Archive, which joined the group in between.
        assertEquals(Arrays.asList(EXPORT, PRINT, ARCHIVE), order);
        assertEquals(SECTION_FQN, result.writtenFqn);
        assertEquals("the section's own file is exported, and nothing else", //$NON-NLS-1$
            Collections.singletonList(SECTION_FQN), exported);
        assertTrue(result.persisted);
        assertNull(result.readBackError);
    }

    @Test
    public void testAComputedViewThatLagsTheStoredSectionRollsBackAndSaysSo()
    {
        stale = "EDT has not yet recomputed its view of this section after another change to the order of " //$NON-NLS-1$
            + ORDINARY + ", so this batch was checked against an outdated state."; //$NON-NLS-1$
        WriteScope scope = new WriteScope();
        CommandInterfaceSupport.EditResult[] result = new CommandInterfaceSupport.EditResult[1];
        WriteScope.runWithScope(scope, () -> result[0] = edit(section(PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', after:'CommonCommand.Export'}]")); //$NON-NLS-1$

        assertEquals("The command interface of Subsystem.Sales changed while this call was writing it, and the " //$NON-NLS-1$
            + "batch no longer applies: " + stale + " Nothing was changed; read it again with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and retry.", result[0].error); //$NON-NLS-1$
        assertNull(result[0].plan);
        assertNull(result[0].writtenFqn);
        assertTrue("nothing may be applied from a lagging view", applied.isEmpty()); //$NON-NLS-1$
        assertFalse("the write threw, so it did not commit", scope.hasRecordedWrite()); //$NON-NLS-1$
    }

    @Test
    public void testANoOpTheStoredSectionContradictsIsRefusedWithoutAWrite()
    {
        stale = "EDT has not yet recomputed its view of this section after another change to the visibility of " //$NON-NLS-1$
            + PRINT + ", so this batch was checked against an outdated state."; //$NON-NLS-1$
        // The view already shows Print hidden, so the batch plans nothing; the stored section says otherwise.
        CommandInterfaceSupport.EditResult result = edit(sectionHiding(PRINT, PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$

        assertEquals(CommandInterfaceSupport.sectionChangedError(OWNER, stale), result.error);
        assertNull(result.plan);
        verify(model, never()).execute(any());
        assertTrue(applied.isEmpty());
    }

    @Test
    public void testAWriteThatFindsNothingToDoIsStillCheckedForStaleness()
    {
        stale = "the stored section disagrees"; //$NON-NLS-1$
        CommandInterfaceSupport.EditResult result = edit(section(PRINT, EXPORT), sectionHiding(PRINT, PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$

        assertEquals(CommandInterfaceSupport.sectionChangedError(OWNER, stale), result.error);
        assertNull(result.plan);
        assertTrue(applied.isEmpty());
    }

    @Test
    public void testAWriteThatFindsTheChangeAlreadyMadeWritesNothing()
    {
        CommandInterfaceSection written = sectionHiding(PRINT, PRINT, EXPORT);
        CommandInterfaceSupport.EditResult result = edit(section(PRINT, EXPORT), written,
            "[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertTrue(applied.isEmpty());
        assertNull(result.writtenFqn);
        assertTrue(result.plan.isEmpty());
        assertEquals(Collections.singletonList(PRINT), result.plan.unchanged());
        assertTrue("a write that changed nothing exports nothing", exported.isEmpty()); //$NON-NLS-1$
        assertFalse(result.persisted);
        assertNull("a section of the project's own has no state to report", result.extensionState); //$NON-NLS-1$
        assertFalse(result.stateSwitched);
    }

    @Test
    public void testAStateOnlyNoOpOpensTheWriteAndAppliesThroughIt()
    {
        CommandInterfaceSupport.EditResult result = editStateOnly(section(PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:true}]"); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertTrue(result.plan.isEmpty());
        verify(model, times(1)).execute(any());
        assertEquals("the applier ran once, for the state step", 1, applied.size()); //$NON-NLS-1$
        assertNull("no section file was written", result.writtenFqn); //$NON-NLS-1$
        assertTrue(result.stateSwitched);
        assertEquals("Extended", result.extensionState); //$NON-NLS-1$
        assertEquals("a state-only write exports the owner alone", Collections.singletonList(OWNER), exported); //$NON-NLS-1$
        assertTrue(result.persisted);
        assertNull("nothing of the section was written, so nothing is read back", result.stored); //$NON-NLS-1$
    }

    @Test
    public void testAStateOnlyNoOpThatTheWriteNoLongerNeedsAppliesNothing()
    {
        // The read said "state write needed"; by the write the owner is Extended, so the planner says no-op.
        CommandInterfaceSupport.EditResult result = editAdopted(section(PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:true}]", false, true); //$NON-NLS-1$

        assertNull(result.error, result.error);
        verify(model, times(1)).execute(any());
        assertTrue(applied.isEmpty());
        assertTrue(result.plan.isEmpty());
        assertEquals("the write's own plan saw the owner Extended, and the answer says so", //$NON-NLS-1$
            "Extended", result.extensionState); //$NON-NLS-1$
        assertFalse("somebody else switched it, not this call", result.stateSwitched); //$NON-NLS-1$
        assertNull(result.ownerFqn);
        assertNull(result.writtenFqn);
        assertTrue("a write that changed nothing exports nothing", exported.isEmpty()); //$NON-NLS-1$
        assertFalse(result.persisted);
        assertNull(result.stored);
    }

    @Test
    public void testANoOpOfAnAdoptedSectionReportsItsStateWithoutOpeningAWrite()
    {
        // PR #1087: the owner is Extended already and every entry asks for what the section has.
        CommandInterfaceSupport.EditResult result = editAdopted(section(PRINT, EXPORT), section(EXPORT),
            "[{command:'CommonCommand.Print', visible:true}]", true, true); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertTrue(result.plan.isEmpty());
        assertEquals(Collections.singletonList(PRINT), result.plan.unchanged());
        verify(model, never()).execute(any());
        assertTrue(applied.isEmpty());
        assertEquals("the plan saw the owner Extended, and the answer says so", //$NON-NLS-1$
            "Extended", result.extensionState); //$NON-NLS-1$
        assertFalse("nothing was switched", result.stateSwitched); //$NON-NLS-1$
        assertNull(result.ownerFqn);
        assertNull(result.writtenFqn);
        assertTrue(exported.isEmpty());
        assertFalse(result.persisted);
        assertNull(result.stored);
    }

    @Test
    public void testAnAdoptedWriteThatFindsTheChangeAlreadyMadeStillReportsTheState()
    {
        // The read planned a change; by the write the section has it, and the owner is Extended.
        CommandInterfaceSupport.EditResult result = editAdopted(section(PRINT, EXPORT),
            sectionHiding(PRINT, PRINT, EXPORT), "[{command:'CommonCommand.Print', visible:false}]", true, true); //$NON-NLS-1$

        assertNull(result.error, result.error);
        verify(model, times(1)).execute(any());
        assertTrue(applied.isEmpty());
        assertTrue(result.plan.isEmpty());
        assertEquals(Collections.singletonList(PRINT), result.plan.unchanged());
        assertEquals("Extended", result.extensionState); //$NON-NLS-1$
        assertFalse(result.stateSwitched);
        assertNull(result.ownerFqn);
        assertTrue(exported.isEmpty());
        assertFalse(result.persisted);
    }

    @Test
    public void testAnAdoptedWriteIntoAnOwnerAlreadyExtendedReportsTheStateUnswitched()
    {
        CommandInterfaceSupport.EditResult result = editAdopted(section(PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]", true, true); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertEquals(1, applied.size());
        assertEquals("Extended", result.extensionState); //$NON-NLS-1$
        assertFalse(result.stateSwitched);
        assertNull("an owner that was not switched is not exported", result.ownerFqn); //$NON-NLS-1$
        assertEquals(Collections.singletonList(SECTION_FQN), exported);
        assertTrue(result.persisted);
    }

    @Test
    public void testAnAdoptedWriteIntoAnOwnerStillInNoneSwitchesItAndExportsBoth()
    {
        CommandInterfaceSupport.EditResult result = editAdopted(section(PRINT, EXPORT), section(PRINT, EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]", false, false); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertEquals(1, applied.size());
        assertEquals("Extended", result.extensionState); //$NON-NLS-1$
        assertTrue(result.stateSwitched);
        assertEquals(OWNER, result.ownerFqn);
        assertEquals(Arrays.asList(SECTION_FQN, OWNER), exported);
        assertTrue(result.persisted);
    }

    @Test
    public void testARefusedAdoptedBatchReportsNoState()
    {
        // Print is not in the section: refused in the read, whatever the owner's state.
        CommandInterfaceSupport.EditResult result = editAdopted(section(EXPORT), section(EXPORT),
            "[{command:'CommonCommand.Print', visible:false}]", true, true); //$NON-NLS-1$

        assertTrue(result.error, result.error.contains("'CommonCommand.Print' is not in the command interface")); //$NON-NLS-1$
        verify(model, never()).execute(any());
        assertNull(result.extensionState);
        assertFalse(result.stateSwitched);
        assertNull(result.plan);
    }

    @Test
    public void testANoOpBatchNeverOpensAWrite()
    {
        CommandInterfaceSupport.EditResult result = edit(section(PRINT, EXPORT), section(EXPORT),
            "[{command:'CommonCommand.Print', visible:true}]"); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertTrue(result.plan.isEmpty());
        verify(model, never()).execute(any());
        assertTrue(exported.isEmpty());
        assertFalse(result.persisted);
        assertNull("a section of the project's own has no state to report", result.extensionState); //$NON-NLS-1$
        assertFalse(result.stateSwitched);
    }

    @Test
    public void testTheReadBackCoversEveryNamedCommandNotOnlyTheChangedOnes()
    {
        // Archive is only reordered; Export asks for what it has, in the group Archive's entry reorders.
        List<JsonObject> entries = entries("[{command:'CommonCommand.Archive', before:'CommonCommand.Print'}, " //$NON-NLS-1$
            + "{command:'CommonCommand.Export', visible:true}]"); //$NON-NLS-1$
        Plan plan = section(PRINT, EXPORT, ARCHIVE).plan(entries, ref -> null).plan;
        assertTrue(plan.visibility().isEmpty());
        assertTrue(plan.placement().isEmpty());
        assertTrue(plan.unchanged().isEmpty());
        assertEquals(Arrays.asList(ARCHIVE, EXPORT), plan.touched());

        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getTopObjectByFqn(SECTION_FQN)).thenReturn((IBmObject)CmiFactory.eINSTANCE.createCommandInterface());
        JsonObject stored = CommandInterfaceSupport.storedState(tx, SECTION_FQN, plan);

        assertEquals(JsonParser.parseString("{'CommonCommand.Archive':{visible:'default',group:'default'}," //$NON-NLS-1$
            + "'CommonCommand.Export':{visible:'default',group:'default'}}"), stored.get("commands")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(stored.getAsJsonObject("order").has(ORDINARY)); //$NON-NLS-1$
    }

    @Test
    public void testTheReadBackReportsTheLastPlacementFragmentListingACommand()
    {
        CommonCommand print = mock(CommonCommand.class, withSettings().extraInterfaces(IBmObject.class));
        when(print.eClass()).thenReturn(MdClassPackage.Literals.COMMON_COMMAND);
        when(((IBmObject)print).bmIsTop()).thenReturn(true);
        when(((IBmObject)print).bmGetFqn()).thenReturn(PRINT);
        CommandInterface stored = CmiFactory.eINSTANCE.createCommandInterface();
        stored.setCommandsPlacement(CmiFactory.eINSTANCE.createCommandsPlacement());
        for (String name : new String[] { "Tools", "Other" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            CommandGroup group = MdClassFactory.eINSTANCE.createCommandGroup();
            group.setName(name);
            CommandsPlacementFragment fragment = CmiFactory.eINSTANCE.createCommandsPlacementFragment();
            fragment.setGroup(group);
            fragment.getCommands().add(print);
            stored.getCommandsPlacement().getPlacementFragments().add(fragment);
        }
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getTopObjectByFqn(SECTION_FQN)).thenReturn((IBmObject)stored);
        Plan plan = section(PRINT, EXPORT).plan(entries("[{command:'CommonCommand.Print', visible:false}]"), //$NON-NLS-1$
            ref -> null).plan;

        JsonObject readBack = CommandInterfaceSupport.storedState(tx, SECTION_FQN, plan);

        assertEquals("CommandGroup.Other", //$NON-NLS-1$
            readBack.getAsJsonObject("commands").getAsJsonObject(PRINT).get("group").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAVisibilityWriteKeepsStoredOverridesOfUnresolvedRoles()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Role manager = MdClassFactory.eINSTANCE.createRole();
        manager.setName("Manager"); //$NON-NLS-1$
        config.getRoles().add(manager);
        Role missing = MdClassFactory.eINSTANCE.createRole();
        ((InternalEObject)missing).eSetProxyURI(URI.createURI("bm://TestConfiguration/Role.Missing")); //$NON-NLS-1$
        AdjustableBoolean stored = MdClassFactory.eINSTANCE.createAdjustableBoolean();
        stored.setCommon(true);
        stored.getFor().add(forRole(manager, false));
        stored.getFor().add(forRole(missing, true));

        AdjustableBoolean written = CommandInterfaceSupport.toAdjustableBoolean(config,
            new Visibility(false, Collections.singletonMap("Role.Manager", true)), stored); //$NON-NLS-1$

        assertFalse(written.isCommon());
        assertEquals(2, written.getFor().size());
        assertSame(manager, written.getFor().get(0).getRole());
        assertTrue(written.getFor().get(0).isValue());
        assertSame("the unresolved override is carried over as stored", missing, written.getFor().get(1).getRole()); //$NON-NLS-1$
        assertTrue(written.getFor().get(1).isValue());
        assertTrue(CommandInterfaceSupport.toAdjustableBoolean(config,
            new Visibility(false, Collections.emptyMap()), null).getFor().isEmpty());
    }

    @Test
    public void testTheCarryOverMatchesTheEditorForNullRolesAndSameNamedProxies()
    {
        // EDT's editor copies every stored override (copyVisibility) and adds a named role next to a proxy
        // it cannot match (isSameBmObject is false for a proxy against a resolved role): the same here.
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Role manager = MdClassFactory.eINSTANCE.createRole();
        manager.setName("Manager"); //$NON-NLS-1$
        config.getRoles().add(manager);
        Role oldManager = MdClassFactory.eINSTANCE.createRole();
        ((InternalEObject)oldManager).eSetProxyURI(URI.createURI("bm://TestConfiguration/Role.Manager")); //$NON-NLS-1$
        AdjustableBoolean stored = MdClassFactory.eINSTANCE.createAdjustableBoolean();
        stored.getFor().add(forRole(null, true));
        stored.getFor().add(forRole(oldManager, false));

        AdjustableBoolean written = CommandInterfaceSupport.toAdjustableBoolean(config,
            new Visibility(false, Collections.singletonMap("Role.Manager", true)), stored); //$NON-NLS-1$

        assertEquals(3, written.getFor().size());
        assertSame(manager, written.getFor().get(0).getRole());
        assertTrue(written.getFor().get(0).isValue());
        assertNull(written.getFor().get(1).getRole());
        assertTrue(written.getFor().get(1).isValue());
        assertSame(oldManager, written.getFor().get(2).getRole());
        assertFalse(written.getFor().get(2).isValue());
    }

    private static ForRoleType forRole(Role role, boolean value)
    {
        ForRoleType forRole = MdClassFactory.eINSTANCE.createForRoleType();
        forRole.setRole(role);
        forRole.setValue(value);
        return forRole;
    }

    @Test
    public void testANewCommandInterfaceReportsTheFqnItWasAttachedUnder()
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        CommandInterfaceSupport.Target target = CommandInterfaceSupport.registeredOrAttached(tx, SECTION_FQN);

        ArgumentCaptor<IBmObject> attached = ArgumentCaptor.forClass(IBmObject.class);
        verify(tx).attachTopObject(attached.capture(), eq(SECTION_FQN));
        assertSame(attached.getValue(), target.commandInterface);
        assertEquals(SECTION_FQN, target.fqn);
    }

    @Test
    public void testARegisteredCommandInterfaceIsReusedAndNotAttachedAgain()
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        CommandInterface stored = CmiFactory.eINSTANCE.createCommandInterface();
        when(tx.getTopObjectByFqn(SECTION_FQN)).thenReturn((IBmObject)stored);
        CommandInterfaceSupport.Target target = CommandInterfaceSupport.registeredOrAttached(tx, SECTION_FQN);

        assertSame(stored, target.commandInterface);
        assertEquals(SECTION_FQN, target.fqn);
        verify(tx, never()).attachTopObject(any(), any());
    }

    private CommandInterfaceSupport.EditResult edit(CommandInterfaceSection read, CommandInterfaceSection written,
        String json)
    {
        List<JsonObject> entries = entries(json);
        CommandInterfaceSupport.Planner planner = (tx, e) -> {
            if (tx == readTx)
            {
                return read.plan(e, ref -> null);
            }
            if (tx == writeTx)
            {
                return written.plan(e, ref -> null);
            }
            fail("planned outside the edit's own transactions"); //$NON-NLS-1$
            return null;
        };
        CommandInterfaceSupport.Verifier verifier = (tx, plan) -> {
            assertTrue("verified inside the edit's own transactions", tx == readTx || tx == writeTx); //$NON-NLS-1$
            return stale;
        };
        CommandInterfaceSupport.Applier applier = (tx, pm, plan) -> {
            assertSame("applied inside the write transaction", writeTx, tx); //$NON-NLS-1$
            applied.add(plan);
            return new CommandInterfaceSupport.Applied(SECTION_FQN, null);
        };
        return CommandInterfaceSupport.edit(model, entries, planner, verifier, applier,
            (tx, fqn, plan) -> new JsonObject(), exported::add, OWNER);
    }

    /** The read's plan is flagged as needing the state write; the write's own planning is not. */
    private CommandInterfaceSupport.EditResult editStateOnly(CommandInterfaceSection read,
        CommandInterfaceSection written, String json)
    {
        List<JsonObject> entries = entries(json);
        CommandInterfaceSupport.Planner planner =
            (tx, e) -> (tx == readTx ? read : written).plan(e, ref -> null).forAdoptedSection(false);
        CommandInterfaceSupport.Verifier verifier = (tx, plan) -> null;
        CommandInterfaceSupport.Applier applier = (tx, pm, plan) -> {
            assertSame("applied inside the write transaction", writeTx, tx); //$NON-NLS-1$
            applied.add(plan);
            return new CommandInterfaceSupport.Applied(null, new CommandInterfaceSupport.StateStep(true, OWNER));
        };
        return CommandInterfaceSupport.edit(model, entries, planner, verifier, applier, (tx, fqn, plan) -> {
            fail("a write that left the section's own file alone has nothing to read back"); //$NON-NLS-1$
            return null;
        }, exported::add, OWNER);
    }

    /**
     * An edit of an adopted section whose owner's command interface is Extended, or still None, when the read
     * plans the batch and when the write plans it again. A write that applies switches a None state.
     */
    private CommandInterfaceSupport.EditResult editAdopted(CommandInterfaceSection read,
        CommandInterfaceSection written, String json, boolean extendedAtRead, boolean extendedAtWrite)
    {
        List<JsonObject> entries = entries(json);
        CommandInterfaceSupport.Planner planner = (tx, e) -> {
            CommandInterfaceSection.PlanResult planned = (tx == readTx ? read : written).plan(e, ref -> null);
            // A refusal stays one: the owner's state is checked only for a batch that validates.
            return planned.error != null ? planned
                : planned.forAdoptedSection(tx == readTx ? extendedAtRead : extendedAtWrite);
        };
        CommandInterfaceSupport.Verifier verifier = (tx, plan) -> null;
        CommandInterfaceSupport.Applier applier = (tx, pm, plan) -> {
            assertSame("applied inside the write transaction", writeTx, tx); //$NON-NLS-1$
            applied.add(plan);
            return new CommandInterfaceSupport.Applied(plan.isEmpty() ? null : SECTION_FQN,
                new CommandInterfaceSupport.StateStep(!extendedAtWrite, OWNER));
        };
        return CommandInterfaceSupport.edit(model, entries, planner, verifier, applier,
            (tx, fqn, plan) -> new JsonObject(), exported::add, OWNER);
    }

    private static List<JsonObject> entries(String json)
    {
        List<JsonObject> entries = new ArrayList<>();
        JsonParser.parseString(json).getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        return entries;
    }

    /** A section whose NavigationPanelOrdinary lists {@code commands} in order, each with its own handle. */
    private static CommandInterfaceSection section(String... commands)
    {
        return sectionHiding(null, commands);
    }

    private static CommandInterfaceSection sectionHiding(String hidden, String... commands)
    {
        Group important = new Group("NavigationPanelImportant", null, Panel.NAVIGATION, false, new Object(), //$NON-NLS-1$
            false);
        Group ordinary = new Group(ORDINARY, null, Panel.NAVIGATION, false, new Object(), false);
        for (String command : commands)
        {
            ordinary.items.add(new Item(command, null, new Object(),
                new Visibility(!command.equals(hidden), Collections.emptyMap()),
                false, false, true));
        }
        return new CommandInterfaceSection(OWNER, SECTION_FQN, Arrays.asList(important, ordinary));
    }
}
