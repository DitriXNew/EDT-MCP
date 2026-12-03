/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.ExtensionWrite;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.SectionChangedException;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.StateStep;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the state step of a write into an adopted command interface (issue #1049): the refusals made
 * before anything is written, and the switch to Extended inside the write.
 */
public class CommandInterfaceExtensionStateTest
{
    private static final String SECTION = "Subsystem.Base.CommandInterface"; //$NON-NLS-1$

    private static final EReference FEATURE = MdClassPackage.Literals.SUBSYSTEM__COMMAND_INTERFACE;

    private IMdAdoptedPropertyAccess access;
    private IMdPropertyTypeProvider types;
    private ExtensionWrite ext;
    private Subsystem owner;

    @Before
    public void setUp()
    {
        access = mock(IMdAdoptedPropertyAccess.class);
        types = mock(IMdPropertyTypeProvider.class);
        Collection<MdPropertyType> extensible = Collections.singletonList(MdPropertyType.EXTENSIBLE);
        when(types.getPropertyTypes(any(EObject.class), any(), any(Version.class))).thenReturn(extensible);
        ext = new ExtensionWrite(Version.V8_3_24, access, types);
        owner = MdClassFactory.eINSTANCE.createSubsystem();
        owner.setObjectBelonging(ObjectBelonging.ADOPTED);
        owner.setExtension(MdClassExtensionFactory.eINSTANCE.createSubsystemExtension());
    }

    private void state(MdPropertyState state)
    {
        for (MdPropertyState candidate : MdPropertyState.values())
        {
            when(access.hasPropertyState(owner, FEATURE, candidate)).thenReturn(candidate == state);
        }
    }

    private IBmTransaction txOf(EObject object)
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.toTransactionObject(object)).thenReturn(object);
        return tx;
    }

    @Test
    public void testServiceMissingIsRefused()
    {
        String refusal = CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE,
            new ExtensionWrite(Version.V8_3_24, null, types), SECTION);
        assertTrue(refusal, refusal.contains("adopted-property service is not available")); //$NON-NLS-1$
        assertTrue(CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE, null, SECTION)
            .contains("not available")); //$NON-NLS-1$
    }

    @Test
    public void testNotExtensibleIsRefusedWithoutAskingTheState()
    {
        Collection<MdPropertyType> none = Collections.emptyList();
        IMdPropertyTypeProvider noTypes = mock(IMdPropertyTypeProvider.class);
        when(noTypes.getPropertyTypes(any(EObject.class), any(), any(Version.class))).thenReturn(none);
        String refusal = CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE,
            new ExtensionWrite(Version.V8_3_24, access, noTypes), SECTION);
        assertEquals(SECTION + ": the extension's compatibility mode " + Version.V8_3_24 //$NON-NLS-1$
            + " does not let an extension change this command interface.", refusal); //$NON-NLS-1$
        verifyZeroInteractions(access);
    }

    @Test
    public void testNoneAndExtendedAllowTheWrite()
    {
        state(MdPropertyState.NONE);
        assertNull(CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE, ext, SECTION));
        state(MdPropertyState.EXTENDED);
        assertNull(CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE, ext, SECTION));
        verify(access, never()).setPropertyState(any(), any(), any());
    }

    @Test
    public void testCheckedIsRefusedNamingTheState()
    {
        state(MdPropertyState.CHECKED);
        String refusal = CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE, ext, SECTION);
        assertTrue(refusal, refusal.contains("is marked Checked in the extension, not Extended")); //$NON-NLS-1$
        verify(access, never()).setPropertyState(any(), any(), any());
    }

    @Test
    public void testMissingExtensionBlockIsRefusedForASubsystemAndTheRoot()
    {
        owner.setExtension(null);
        state(MdPropertyState.NONE);
        String refusal = CommandInterfaceSupport.extensionStateRefusal(owner, FEATURE, ext, SECTION);
        assertTrue(refusal, refusal.contains("no extension block")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("version control")); //$NON-NLS-1$

        Configuration root = MdClassFactory.eINSTANCE.createConfiguration();
        root.setObjectBelonging(ObjectBelonging.ADOPTED);
        EReference main = MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE;
        String rootRefusal = CommandInterfaceSupport.extensionStateRefusal(root, main, ext, SECTION);
        assertTrue(rootRefusal, rootRefusal.contains("create_project")); //$NON-NLS-1$
    }

    @Test
    public void testNoneIsSwitchedToExtendedOnce()
    {
        state(MdPropertyState.NONE);
        StateStep step = CommandInterfaceSupport.ensureExtendedInTx(txOf(owner), owner, FEATURE, ext, SECTION);
        assertTrue(step.switched);
        verify(access, times(1)).setPropertyState(owner, FEATURE, MdPropertyState.EXTENDED);
    }

    @Test
    public void testExtendedIsLeftAlone()
    {
        state(MdPropertyState.EXTENDED);
        StateStep step = CommandInterfaceSupport.ensureExtendedInTx(txOf(owner), owner, FEATURE, ext, SECTION);
        assertFalse(step.switched);
        verify(access, never()).setPropertyState(any(), any(), any());
    }

    @Test
    public void testAStateThatChangedUnderTheWriteRollsItBack()
    {
        state(MdPropertyState.NOTIFY);
        try
        {
            CommandInterfaceSupport.ensureExtendedInTx(txOf(owner), owner, FEATURE, ext, SECTION);
            fail("a Notify state must roll the write back"); //$NON-NLS-1$
        }
        catch (SectionChangedException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("Notify")); //$NON-NLS-1$
        }
        verify(access, never()).setPropertyState(any(), eq(FEATURE), eq(MdPropertyState.EXTENDED));
    }

    @Test
    public void testTopFqnOfAModelWithoutBmIsNull()
    {
        assertNull(CommandInterfaceSupport.topFqnOf(owner));
    }

    private static PlanResult planOf(String json)
    {
        List<JsonObject> entries = new ArrayList<>();
        JsonParser.parseString(json).getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        PlanResult result = CommandInterfaceTestSections.salesSection().plan(entries, ref -> null);
        assertNull(result.error, result.error);
        return result;
    }

    private static final String NO_OP = "[{command:'CommonCommand.Print', visible:true}]"; //$NON-NLS-1$

    @Test
    public void testANoOpPlanIsRefusedForCheckedAndNotify()
    {
        for (MdPropertyState other : new MdPropertyState[] { MdPropertyState.CHECKED, MdPropertyState.NOTIFY })
        {
            state(other);
            PlanResult result = CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, ext,
                SECTION);
            assertTrue(result.error, result.error.contains("not Extended")); //$NON-NLS-1$
        }
        verify(access, never()).setPropertyState(any(), any(), any());
    }

    @Test
    public void testANoOpPlanIsRefusedWithoutTheBlockOrInAnIncompatibleMode()
    {
        state(MdPropertyState.NONE);
        owner.setExtension(null);
        assertTrue(CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, ext, SECTION).error
            .contains("no extension block")); //$NON-NLS-1$
        owner.setExtension(MdClassExtensionFactory.eINSTANCE.createSubsystemExtension());
        IMdPropertyTypeProvider noTypes = mock(IMdPropertyTypeProvider.class);
        Collection<MdPropertyType> none = Collections.emptyList();
        when(noTypes.getPropertyTypes(any(EObject.class), any(), any(Version.class))).thenReturn(none);
        assertTrue(CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE,
            new ExtensionWrite(Version.V8_3_24, access, noTypes), SECTION).error
                .contains("compatibility mode")); //$NON-NLS-1$
        assertTrue(CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, null, SECTION).error
            .contains("not available")); //$NON-NLS-1$
    }

    @Test
    public void testANoOpPlanOfAnOwnerInNoneStillNeedsTheStateWrite()
    {
        state(MdPropertyState.NONE);
        PlanResult result = CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, ext, SECTION);

        assertNull(result.error, result.error);
        assertTrue(result.plan.isEmpty());
        assertTrue(result.stateWrite);
        assertTrue(result.adopted);
        assertTrue("the write is opened for the state alone", result.needsWrite()); //$NON-NLS-1$
        // Read-only: the switch itself happens inside the write.
        verify(access, never()).setPropertyState(any(), any(), any());
    }

    @Test
    public void testANoOpPlanOfAnExtendedOwnerStaysANoOp()
    {
        state(MdPropertyState.EXTENDED);
        PlanResult result = CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, ext, SECTION);

        assertNull(result.error, result.error);
        assertTrue(result.plan.isEmpty());
        assertFalse(result.stateWrite);
        assertFalse("nothing to write, so no write is opened", result.needsWrite()); //$NON-NLS-1$
        // PR #1087: the answer to this no-op takes "adopted, already Extended" from here, as nothing is applied.
        assertTrue(result.adopted);
    }

    @Test
    public void testAChangingPlanIsNotFlaggedAsStateOnly()
    {
        state(MdPropertyState.NONE);
        PlanResult result = CommandInterfaceSupport.adoptedPlanResult(
            planOf("[{command:'CommonCommand.Print', visible:false}]"), owner, FEATURE, ext, SECTION); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertFalse(result.plan.isEmpty());
        assertFalse(result.stateWrite);
        assertTrue(result.adopted);
        assertTrue(result.needsWrite());
    }

    @Test
    public void testAChangingPlanOfAnExtendedOwnerIsAnAdoptedSectionsToo()
    {
        state(MdPropertyState.EXTENDED);
        PlanResult result = CommandInterfaceSupport.adoptedPlanResult(
            planOf("[{command:'CommonCommand.Print', visible:false}]"), owner, FEATURE, ext, SECTION); //$NON-NLS-1$

        assertNull(result.error, result.error);
        assertTrue(result.adopted);
        assertFalse(result.stateWrite);
        assertTrue(result.needsWrite());
    }

    @Test
    public void testAPlanOfASectionOfTheProjectsOwnCarriesNoState()
    {
        PlanResult plain = planOf(NO_OP);
        assertFalse(plain.adopted);
        assertFalse(plain.stateWrite);
        assertFalse(plain.needsWrite());

        // An owner the state decision does not take for an adopted one has no state to switch or to report.
        owner.setObjectBelonging(ObjectBelonging.NATIVE);
        PlanResult result = CommandInterfaceSupport.adoptedPlanResult(planOf(NO_OP), owner, FEATURE, ext, SECTION);
        assertNull(result.error, result.error);
        assertFalse(result.adopted);
        assertFalse(result.stateWrite);
        verifyZeroInteractions(access);
    }
    @Test
    public void testMainSectionAdditionUsesTheRootStateGate()
    {
        Configuration root = MdClassFactory.eINSTANCE.createConfiguration();
        root.setObjectBelonging(ObjectBelonging.ADOPTED);
        root.setExtension(MdClassExtensionFactory.eINSTANCE.createConfigurationExtension());
        EReference feature = MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE;
        String main = "Configuration.MainSectionCommandInterface"; //$NON-NLS-1$
        CommandInterfaceSection.Group group = new CommandInterfaceSection.Group("ActionsPanelTools", null, //$NON-NLS-1$
            CommandInterfaceSection.Panel.ACTIONS, false, new Object(), false);
        CommandInterfaceSection.Item candidate = new CommandInterfaceSection.Item(
            "CommonCommand.Mine", null, //$NON-NLS-1$
            new Object(), new CommandInterfaceSection.Visibility(true, Collections.emptyMap()), false, false, true);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", main, //$NON-NLS-1$
            Collections.singletonList(group));
        section.mainSectionCandidates.put(candidate, group);
        section.defaultGroups.put(candidate, group);
        JsonObject entry = JsonParser.parseString(
            "{command:'CommonCommand.Mine', mainSection:'add'}").getAsJsonObject(); //$NON-NLS-1$
        PlanResult plan = section.plan(Collections.singletonList(entry), ref -> null);
        assertNull(plan.error, plan.error);
        when(access.hasPropertyState(root, feature, MdPropertyState.NONE)).thenReturn(true);
        assertEquals(AdoptedModuleState.Verdict.Kind.SWITCH,
            AdoptedModuleState.decide(root, feature, access).kind);
        assertTrue(CommandInterfaceSupport.adoptedPlanResult(plan, root, feature, ext, main).needsWrite());
        when(access.hasPropertyState(root, feature, MdPropertyState.NONE)).thenReturn(false);
        when(access.hasPropertyState(root, feature, MdPropertyState.CHECKED)).thenReturn(true);
        PlanResult refused = CommandInterfaceSupport.adoptedPlanResult(plan, root, feature, ext, main);
        assertTrue(refused.error, refused.error.contains("Checked")); //$NON-NLS-1$
        assertNull(refused.plan);
        verify(access, never()).setPropertyState(any(), any(), any());
    }

}
