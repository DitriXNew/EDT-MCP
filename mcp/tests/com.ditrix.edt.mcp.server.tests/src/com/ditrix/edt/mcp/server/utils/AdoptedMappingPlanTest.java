// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Context;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Ref;

public class AdoptedMappingPlanTest
{
    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111"); //$NON-NLS-1$
    private static final UUID OTHER = UUID.fromString("22222222-2222-2222-2222-222222222222"); //$NON-NLS-1$

    static Context context(boolean available)
    {
        return new Context("E", ID, "B", "B", available ? ID : null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            available, true);
    }

    static Ref ref(String name, String state, UUID link)
    {
        return new Ref(name, "Configuration", state, link, true, true); //$NON-NLS-1$
    }

    @Test
    public void classifiesEveryLinkAndResult()
    {
        List<Ref> refs = List.of(ref("Language.A", "Checked", ID), //$NON-NLS-1$ //$NON-NLS-2$
            ref("Language.B", "Checked", OTHER), //$NON-NLS-1$ //$NON-NLS-2$
            ref("Language.C", "None", ID), ref("Language.D", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Checked", ID)); //$NON-NLS-1$
        var plan = AdoptedMappingPlan.build("relink", context(true), refs, //$NON-NLS-1$
            Map.of("Language.A", ID, "Language.B", ID, "Language.C", ID)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(List.of("linked", "uuidDiffers", "matchedByName", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "missing"), //$NON-NLS-1$
            plan.rows().stream().map(AdoptedMappingPlan.Row::link).toList());
        assertEquals(List.of("unchanged", "change", "change", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "skip"), //$NON-NLS-1$
            plan.rows().stream().map(AdoptedMappingPlan.Row::result).toList());
        assertEquals(Map.of("missingInBase", 1L), plan.skipped()); //$NON-NLS-1$
    }

    @Test
    public void noneIgnoresStaleUuidAndDisableIsIdempotent()
    {
        var plan = AdoptedMappingPlan.build("disable", context(true), //$NON-NLS-1$
            List.of(ref("Language.A", "None", OTHER)), //$NON-NLS-1$ //$NON-NLS-2$
            Map.of("Language.A", ID)); //$NON-NLS-1$
        assertEquals("matchedByName", plan.rows().get(0).link()); //$NON-NLS-1$
        assertEquals(0, plan.changedCount());
    }

    @Test
    public void disableWorksWithoutBaseAndSkipsUnofferedState()
    {
        var plan = AdoptedMappingPlan.build("disable", context(false), //$NON-NLS-1$
            List.of(ref("Language.A", "Checked", ID), new Ref("Configuration", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Configuration", "None", null, false, false)), //$NON-NLS-1$ //$NON-NLS-2$
            Map.of());
        assertEquals("baseUnavailable", plan.rows().get(0).link()); //$NON-NLS-1$
        assertEquals(1, plan.changedCount());
        assertEquals(Map.of("stateNotOffered", 1L), plan.skipped()); //$NON-NLS-1$
        assertEquals(List.of("Configuration"), plan.fileOwners()); //$NON-NLS-1$
    }

    @Test(expected = IllegalArgumentException.class)
    public void relinkRequiresBase()
    {
        AdoptedMappingPlan.build("relink", context(false), List.of(), Map.of()); //$NON-NLS-1$
    }

    @Test
    public void canonicalOrderPutsMembersAfterOwnerAndHashCoversWholePlan()
    {
        List<Ref> refs = new ArrayList<>(List.of(ref("Language.A", "Checked", ID), //$NON-NLS-1$ //$NON-NLS-2$
            ref("Catalog.X.Form.F", "Checked", ID), ref("Configuration", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "None", null), //$NON-NLS-1$
            ref("Catalog.X", "Checked", ID))); //$NON-NLS-1$ //$NON-NLS-2$
        var first = AdoptedMappingPlan.build("disable", context(true), refs, Map.of()); //$NON-NLS-1$
        Collections.reverse(refs);
        var reverse = AdoptedMappingPlan.build("disable", context(true), refs, Map.of()); //$NON-NLS-1$
        assertEquals(first.contentHash(), reverse.contentHash());
        assertEquals(List.of("Configuration", "Catalog.X", "Catalog.X.Form.F", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Language.A"), //$NON-NLS-1$
            first.rows().stream().map(row -> row.ref().fqn()).toList());
        assertEquals(first.rows().get(1), first.page(1, 1).get(0));
        assertTrue(first.page(Integer.MAX_VALUE, 1).isEmpty());
        assertEquals(first.rows(), first.page(0, 500));
        assertNotEquals(first.contentHash(),
            AdoptedMappingPlan.build("disable", context(false), refs, Map.of()).contentHash()); //$NON-NLS-1$
        refs.set(0, ref("Language.A", "None", ID)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotEquals(first.contentHash(),
            AdoptedMappingPlan.build("disable", context(true), refs, Map.of()).contentHash()); //$NON-NLS-1$
    }

    @Test
    public void hashCoversOperationBaseSettingsOwnersStatesAndRawUuids()
    {
        var ref = ref("Language.A", "Checked", ID); //$NON-NLS-1$ //$NON-NLS-2$
        var plan = AdoptedMappingPlan.build("disable", context(true), List.of(ref), //$NON-NLS-1$
            Map.of("Language.A", ID)); //$NON-NLS-1$
        assertNotEquals(plan.contentHash(), AdoptedMappingPlan.build("relink", context(true), //$NON-NLS-1$
            List.of(ref), Map.of("Language.A", ID)).contentHash()); //$NON-NLS-1$
        assertNotEquals(plan.contentHash(), AdoptedMappingPlan.build("disable", context(true), //$NON-NLS-1$
            List.of(ref), Map.of("Language.A", OTHER)).contentHash()); //$NON-NLS-1$
        Context changed = new Context("E", ID, "B", "B", ID, true, false); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotEquals(plan.contentHash(), AdoptedMappingPlan.build("disable", changed, //$NON-NLS-1$
            List.of(ref), Map.of("Language.A", ID)).contentHash()); //$NON-NLS-1$
        for (Ref other : List.of(new Ref(ref.fqn(), "Catalog.X", ref.state(), ID, true, true), //$NON-NLS-1$
            ref(ref.fqn(), "None", ID), ref(ref.fqn(), ref.state(), OTHER), //$NON-NLS-1$
            new Ref(ref.fqn(), ref.owner(), ref.state(), ID, false, true),
            new Ref(ref.fqn(), ref.owner(), ref.state(), ID, true, false)))
        {
            assertNotEquals(plan.contentHash(), AdoptedMappingPlan.build("disable", context(true), //$NON-NLS-1$
                List.of(other), Map.of("Language.A", ID)).contentHash()); //$NON-NLS-1$
        }
    }

    @Test
    public void operationAvailabilityDependsOnTargetStateAndControlFeature()
    {
        for (boolean stateAvailable : List.of(false, true))
        {
            for (boolean checkedOffered : List.of(false, true))
            {
                for (String current : List.of("None", "Checked", //$NON-NLS-1$ //$NON-NLS-2$
                    "Extended", "Notify")) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    Ref ref = new Ref("Language.A", "Configuration", current, ID, //$NON-NLS-1$ //$NON-NLS-2$
                        stateAvailable, checkedOffered);
                    var disable = AdoptedMappingPlan.build(AdoptedMappingPlan.DISABLE, context(false),
                        List.of(ref), Map.of()).rows().get(0);
                    String disabled = !stateAvailable ? "skip" : AdoptedMappingPlan.NONE.equals(current) //$NON-NLS-1$
                        ? "unchanged" : "change"; //$NON-NLS-1$ //$NON-NLS-2$
                    assertEquals(disabled, disable.result());
                    assertEquals(stateAvailable ? null : "stateNotOffered", disable.reason()); //$NON-NLS-1$
                    var relink = AdoptedMappingPlan.build(AdoptedMappingPlan.RELINK, context(true),
                        List.of(ref), Map.of(ref.fqn(), ID)).rows().get(0);
                    String relinked = !stateAvailable || !checkedOffered ? "skip" //$NON-NLS-1$
                        : AdoptedMappingPlan.CHECKED.equals(current) ? "unchanged" //$NON-NLS-1$
                            : "change"; //$NON-NLS-1$
                    assertEquals(relinked, relink.result());
                    assertEquals(stateAvailable && checkedOffered ? null : "stateNotOffered", //$NON-NLS-1$
                        relink.reason());
                }
            }
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void limitIsCheckedBeforeWriting()
    {
        List<Ref> refs = new ArrayList<>();
        for (int i = 0; i <= AdoptedMappingPlan.CHANGE_LIMIT; i++)
        {
            refs.add(ref("Language.L" + i, "Checked", ID)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        AdoptedMappingPlan.build("disable", context(true), refs, Map.of()); //$NON-NLS-1$
    }

    @Test(expected = IllegalArgumentException.class)
    public void pageRejectsInvalidLimit()
    {
        AdoptedMappingPlan.build("disable", context(true), List.of(), Map.of()).page(0, 501); //$NON-NLS-1$
    }

    @Test
    public void emptyPlanHasStableHashAndEmptyPage()
    {
        var plan = AdoptedMappingPlan.build("disable", context(true), List.of(), Map.of()); //$NON-NLS-1$
        assertEquals(0, plan.changedCount());
        assertTrue(plan.page(0, 100).isEmpty());
        assertFalse(plan.contentHash().isBlank());
    }
}
