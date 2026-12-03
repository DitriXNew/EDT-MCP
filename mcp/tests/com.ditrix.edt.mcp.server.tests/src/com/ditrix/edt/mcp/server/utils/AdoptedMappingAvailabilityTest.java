// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;

/** Exercises real EMF snapshots for every single-state offer set, stored state and UUID shape. */
@RunWith(Parameterized.class)
public class AdoptedMappingAvailabilityTest
{
    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111"); //$NON-NLS-1$
    private static final UUID OTHER = UUID.fromString("22222222-2222-2222-2222-222222222222"); //$NON-NLS-1$
    private static final String FQN = "Catalog.Target"; //$NON-NLS-1$

    private record Offers(List<MdPropertyType> types, boolean checked)
    {
    }

    @Parameters(name = "{index}: types={0}, state={1}, UUID={2}") //$NON-NLS-1$
    public static Collection<Object[]> cases()
    {
        // All non-None state sets representable by EDT's single-state property types.
        List<Offers> offers = List.of(new Offers(null, false), new Offers(List.of(), false),
            new Offers(List.of(MdPropertyType.NORMAL), false),
            new Offers(List.of(MdPropertyType.EXTENSIBLE), false),
            new Offers(List.of(MdPropertyType.CHECKABLE), true),
            new Offers(List.of(MdPropertyType.CHECKABLE_OR_EXTENSIBLE), true),
            new Offers(List.of(MdPropertyType.CHECKABLE_OR_NOTIFY), true),
            new Offers(List.of(MdPropertyType.EXTENSIBLE, MdPropertyType.CHECKABLE_OR_NOTIFY), true));
        List<Object[]> cases = new ArrayList<>();
        for (Offers offer : offers)
        {
            for (MdPropertyState state : MdPropertyState.values())
            {
                for (UUID link : Arrays.asList(null, ID, OTHER))
                {
                    cases.add(new Object[] {offer, state, link});
                }
            }
        }
        return cases;
    }

    private final Offers offer;
    private final MdPropertyState state;
    private final UUID link;

    public AdoptedMappingAvailabilityTest(Offers offer, MdPropertyState state, UUID link)
    {
        this.offer = offer;
        this.state = state;
        this.link = link;
    }

    @Test
    public void snapshotKeepsDisableIndependentOfOfferedCheckedAndRelinkRequiresIt()
    {
        var root = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Target"); //$NON-NLS-1$
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        catalog.setExtendedConfigurationObject(link);
        var block = MdClassExtensionFactory.eINSTANCE.createCatalogExtension();
        block.setExtendedConfigurationObject(state);
        catalog.setExtension(block);
        root.getCatalogs().add(catalog);
        IMdPropertyTypeProvider provider = mock(IMdPropertyTypeProvider.class);
        var types = offer.types();
        when(provider.getPropertyTypes(any(), any(), any())).thenReturn(types);
        var snapshot = AdoptedMappingModel.snapshot(root, List.of(FQN), provider, Version.V8_3_27,
            object -> FQN);
        assertEquals(1, snapshot.refs().size());
        var ref = snapshot.refs().get(0);
        assertTrue(ref.stateAvailable());
        assertEquals(offer.checked(), ref.checkedOffered());
        assertEquals(state.getLiteral(), ref.state());
        assertEquals(link, ref.rawLink());

        var disable = AdoptedMappingPlan.build(AdoptedMappingPlan.DISABLE,
            AdoptedMappingPlanTest.context(false), snapshot.refs(), Map.of()).rows().get(0);
        assertEquals(state == MdPropertyState.NONE ? "unchanged" : "change", //$NON-NLS-1$ //$NON-NLS-2$
            disable.result());
        assertEquals(AdoptedMappingPlan.NONE, disable.to());
        assertNull(disable.reason());

        var relink = AdoptedMappingPlan.build(AdoptedMappingPlan.RELINK,
            AdoptedMappingPlanTest.context(true), snapshot.refs(), Map.of(FQN, ID)).rows().get(0);
        String expected = !offer.checked() ? "skip" //$NON-NLS-1$
            : state == MdPropertyState.CHECKED && ID.equals(link) ? "unchanged" : "change"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(expected, relink.result());
        assertEquals(AdoptedMappingPlan.CHECKED, relink.to());
        assertEquals(offer.checked() ? null : "stateNotOffered", relink.reason()); //$NON-NLS-1$

        var missing = AdoptedMappingPlan.build(AdoptedMappingPlan.RELINK,
            AdoptedMappingPlanTest.context(true), snapshot.refs(), Map.of()).rows().get(0);
        assertEquals("skip", missing.result()); //$NON-NLS-1$
        assertEquals(offer.checked() ? "missingInBase" : "stateNotOffered", //$NON-NLS-1$ //$NON-NLS-2$
            missing.reason());

        // Losing the control feature must still block both operations, even if Checked is offered.
        catalog.setExtension(null);
        var noBlock = AdoptedMappingModel.snapshot(root, List.of(), provider, Version.V8_3_27,
            object -> FQN);
        assertEquals(1, noBlock.refs().size());
        assertFalse(noBlock.refs().get(0).stateAvailable());
        for (String operation : List.of(AdoptedMappingPlan.DISABLE, AdoptedMappingPlan.RELINK))
        {
            var skipped = AdoptedMappingPlan.build(operation, AdoptedMappingPlanTest.context(true),
                noBlock.refs(), Map.of(FQN, ID)).rows().get(0);
            assertEquals("skip", skipped.result()); //$NON-NLS-1$
            assertEquals("stateNotOffered", skipped.reason()); //$NON-NLS-1$
        }
    }
}
