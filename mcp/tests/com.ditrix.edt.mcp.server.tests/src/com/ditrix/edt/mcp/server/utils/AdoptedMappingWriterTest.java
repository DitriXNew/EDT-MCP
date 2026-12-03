// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Ref;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Row;

public class AdoptedMappingWriterTest
{
    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111"); //$NON-NLS-1$

    private static final class Fake implements AdoptedMappingWriter.Environment
    {
        List<Ref> refs = new ArrayList<>(List.of(
            AdoptedMappingPlanTest.ref("Language.A", "Checked", ID), //$NON-NLS-1$ //$NON-NLS-2$
            AdoptedMappingPlanTest.ref("Language.B", "Checked", ID))); //$NON-NLS-1$ //$NON-NLS-2$
        int transactions;
        int attempts;
        int failAt;
        boolean inTransaction;

        AdoptedMappingPlan plan()
        {
            return AdoptedMappingPlan.build("disable", AdoptedMappingPlanTest.context(true), refs, //$NON-NLS-1$
                Map.of());
        }

        @Override
        public void write(Runnable work)
        {
            transactions++;
            List<Ref> before = new ArrayList<>(refs);
            inTransaction = true;
            try
            {
                work.run();
            }
            catch (RuntimeException | Error failure)
            {
                refs = before;
                throw failure;
            }
            finally
            {
                inTransaction = false;
            }
        }

        @Override
        public AdoptedMappingPlan replan()
        {
            assertTrue(inTransaction);
            return plan();
        }

        @Override
        public void apply(Row row)
        {
            assertTrue(inTransaction);
            attempts++;
            if (attempts == failAt)
            {
                throw new AssertionError("transaction failed"); //$NON-NLS-1$
            }
            int index = refs.indexOf(row.ref());
            refs.set(index, new Ref(row.ref().fqn(), row.ref().owner(), row.to(), ID,
                row.ref().stateAvailable(), row.ref().checkedOffered()));
        }
    }

    @Test
    public void oneTransactionAppliesEntirePlanAndReadbackChecksStates()
    {
        Fake fake = new Fake();
        AdoptedMappingPlan plan = fake.plan();
        AdoptedMappingWriter.apply(fake, plan);
        assertEquals(1, fake.transactions);
        assertEquals(2, fake.attempts);
        AdoptedMappingWriter.verify(plan, fake::plan);
        assertEquals(0, fake.plan().changedCount());
    }

    @Test
    public void disableWritesAndVerifiesWithoutOfferedChecked()
    {
        Fake fake = new Fake();
        fake.refs.replaceAll(ref -> new Ref(ref.fqn(), ref.owner(), ref.state(), ref.rawLink(), true, false));
        AdoptedMappingPlan plan = fake.plan();
        assertEquals(2, plan.changedCount());
        AdoptedMappingWriter.apply(fake, plan);
        assertEquals(2, fake.attempts);
        AdoptedMappingWriter.verify(plan, fake::plan);
        assertEquals(0, fake.plan().changedCount());
        assertTrue(fake.refs.stream().noneMatch(Ref::checkedOffered));
    }

    @Test
    public void losingControlFeatureOrCheckedOfferInvalidatesPreviewBeforeAnyWrite()
    {
        for (boolean loseFeature : List.of(false, true))
        {
            Fake fake = new Fake();
            AdoptedMappingPlan plan = fake.plan();
            Ref last = fake.refs.get(1);
            fake.refs.set(1, new Ref(last.fqn(), last.owner(), last.state(), last.rawLink(),
                !loseFeature, loseFeature));
            assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.apply(fake, plan));
            assertEquals(0, fake.attempts);
        }
    }

    @Test
    public void driftInLastRowRefusesBeforeFirstWrite()
    {
        Fake fake = new Fake();
        AdoptedMappingPlan plan = fake.plan();
        fake.refs.set(1, AdoptedMappingPlanTest.ref("Language.B", "None", ID)); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.apply(fake, plan));
        assertEquals(0, fake.attempts);
        assertEquals("Checked", fake.refs.get(0).state()); //$NON-NLS-1$
    }

    @Test
    public void failureAfterFirstAppliedRowRollsBackEntireBatchIncludingError()
    {
        Fake fake = new Fake();
        AdoptedMappingPlan plan = fake.plan();
        fake.failAt = 2;
        assertThrows(AssertionError.class, () -> AdoptedMappingWriter.apply(fake, plan));
        assertEquals(plan.contentHash(), fake.plan().contentHash());
        assertEquals(2, fake.attempts);
    }

    @Test
    public void missingUnreadableAndMismatchingReadbackAreNotSuccess()
    {
        Fake fake = new Fake();
        AdoptedMappingPlan plan = fake.plan();
        assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.verify(plan, () -> null));
        assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.verify(plan, fake::plan));
        AdoptedMappingWriter.apply(fake, plan);
        fake.refs.remove(1);
        assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.verify(plan, fake::plan));
        assertThrows(AssertionError.class, () -> AdoptedMappingWriter.verify(plan, () -> {
            throw new AssertionError("unreadable"); //$NON-NLS-1$
        }));
    }

    @Test
    public void relinkReadbackChecksUuidEvenWhenStateIsChecked()
    {
        Ref before = AdoptedMappingPlanTest.ref("Language.A", "None", null); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, UUID> base = Map.of(before.fqn(), ID);
        var plan = AdoptedMappingPlan.build("relink", AdoptedMappingPlanTest.context(true), //$NON-NLS-1$
            List.of(before), base);
        Ref wrong = AdoptedMappingPlanTest.ref(before.fqn(), "Checked", UUID.randomUUID()); //$NON-NLS-1$
        var observed = AdoptedMappingPlan.build("relink", plan.context(), List.of(wrong), base); //$NON-NLS-1$
        assertThrows(IllegalStateException.class, () -> AdoptedMappingWriter.verify(plan, () -> observed));
        Ref correct = AdoptedMappingPlanTest.ref(before.fqn(), "Checked", ID); //$NON-NLS-1$
        var verified = AdoptedMappingPlan.build("relink", plan.context(), List.of(correct), base); //$NON-NLS-1$
        AdoptedMappingWriter.verify(plan, () -> verified);
    }
}
