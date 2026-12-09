// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState.Problem;

/** The model a batch leaves behind after each step, checked before anything is written (#582). */
public class MetadataBatchVirtualStateTest
{
    private static MetadataBatchVirtualState state(String... inModel)
    {
        Set<String> present = Set.of(inModel);
        return new MetadataBatchVirtualState(fqn -> Boolean.valueOf(present.contains(fqn)));
    }

    @Test
    public void createThenModifyChainAccepted()
    {
        MetadataBatchVirtualState state = state();
        assertNull(state.create(0, "Catalog.Goods", true));
        assertNull(state.modify(1, "Catalog.Goods", true));
    }

    @Test
    public void createMemberOfObjectCreatedEarlierAccepted()
    {
        MetadataBatchVirtualState state = state();
        assertNull(state.create(0, "Catalog.Goods", true));
        assertNull(state.create(1, "Catalog.Goods.Attribute.Weight", true));
        assertNull(state.modify(2, "Catalog.Goods.Attribute.Weight", true));
        assertEquals(Integer.valueOf(0), state.createdByStep("Catalog.Goods"));
    }

    @Test
    public void modifyAfterDeleteIsDependsOnPriorOperation()
    {
        MetadataBatchVirtualState state = state("Catalog.Goods");
        assertNull(state.delete(0, "Catalog.Goods"));
        Problem problem = state.modify(1, "Catalog.Goods", true);
        assertEquals(MetadataBatchVirtualState.DEPENDS_ON_PRIOR, problem.reason());
        assertTrue(problem.message(), problem.message().contains("deleted by step 0"));
    }

    @Test
    public void deleteParentThenMemberRefused()
    {
        MetadataBatchVirtualState state = state("Catalog.Goods", "Catalog.Goods.Attribute.Weight");
        assertNull(state.delete(0, "Catalog.Goods"));
        Problem problem = state.delete(1, "Catalog.Goods.Attribute.Weight");
        assertEquals(MetadataBatchVirtualState.DEPENDS_ON_PRIOR, problem.reason());
        assertEquals(MetadataBatchVirtualState.DEPENDS_ON_PRIOR,
            state.create(2, "Catalog.Goods.Attribute.Other", true).reason());
    }

    @Test
    public void createExistingIsInvalidNowWithPreviousRunHint()
    {
        Problem problem = state("Catalog.Goods").create(0, "Catalog.Goods", true);
        assertEquals(MetadataBatchVirtualState.INVALID_NOW, problem.reason());
        assertTrue(problem.message(), problem.message().contains("get_job_status"));
    }

    @Test
    public void absentTargetsAreInvalidNow()
    {
        MetadataBatchVirtualState state = state();
        assertEquals(MetadataBatchVirtualState.INVALID_NOW, state.modify(0, "Catalog.Nope", true).reason());
        assertEquals(MetadataBatchVirtualState.INVALID_NOW, state.delete(1, "Catalog.Nope").reason());
        assertEquals(MetadataBatchVirtualState.INVALID_NOW, state.create(2, "Catalog.Nope.Attribute.A", true).reason());
    }

    @Test
    public void caseAndYoAreFoldedWhenTheStepNormalises()
    {
        MetadataBatchVirtualState state = state();
        assertNull(state.create(0, "Catalog.Ёлка", true));
        assertNull("yo folds to ye and case is ignored", state.modify(1, "catalog.елка", true));
    }

    @Test
    public void normalizeYoFalseKeepsYo()
    {
        MetadataBatchVirtualState state = state();
        assertNull(state.create(0, "Catalog.Ёлка", false));
        assertNotNull("the yo spelling is the object; the ye spelling is another one",
            state.modify(1, "Catalog.Елка", false));
    }

    @Test
    public void pathBeneathAnOwnerCreatedEarlierIsLeftToTheStepsTool()
    {
        MetadataBatchVirtualState state = state();
        assertNull(state.create(0, "Catalog.New", true));
        assertNull(state.create(1, "Catalog.New.Form.F", true));
        assertNull("the form's generated attribute is not modelled here; the tool decides",
            state.modify(2, "Catalog.New.Form.F.Attribute.Object", true));
        assertNull(state.delete(3, "Catalog.New.Form.F.Attribute.Object"));
    }

    @Test
    public void pathBeneathAnOwnerTheBatchNeverCreatedIsStillRefused()
    {
        assertEquals(MetadataBatchVirtualState.INVALID_NOW,
            state().modify(0, "Catalog.Missing.Form.F.Attribute.Object", true).reason());
    }

    @Test
    public void createDuplicateCheckUsesTheNormalizedLeaf()
    {
        // Catalog.Ёлка exists, Catalog.Елка does not: the direct create names the object Елка, so it is accepted.
        MetadataBatchVirtualState state = state("Catalog.\u0401\u043b\u043a\u0430");
        assertNull(state.create(0, "Catalog.\u0401\u043b\u043a\u0430", true));
        // With no normalization the exact spelling is the new name: it exists.
        assertEquals(MetadataBatchVirtualState.INVALID_NOW,
            state("Catalog.\u0401\u043b\u043a\u0430").create(0, "Catalog.\u0401\u043b\u043a\u0430", false)
                .reason());
        // And the folded spelling existing refuses the yo spelling.
        assertEquals(MetadataBatchVirtualState.INVALID_NOW,
            state("Catalog.\u0415\u043b\u043a\u0430").create(0, "Catalog.\u0401\u043b\u043a\u0430", true)
                .reason());
    }

    @Test
    public void anAddressTheLookupCannotJudgeIsAccepted()
    {
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(fqn -> null);
        assertNull(state.modify(0, "Catalog.X.Form.F.Item.I", true));
        assertNull(state.delete(1, "Catalog.X.Form.F.Item.I"));
    }

    @Test
    public void createdDeletedAndLookBackUseOneKeyRule()
    {
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(fqn -> Boolean.FALSE);
        assertNull(state.create(0, "Catalog.\u0401\u043b\u043a\u0430", true)); // Ёлка, stored as Елка
        org.junit.Assert.assertEquals("the delete look-back finds it by the yo spelling", Integer.valueOf(0),
            state.createdByStep("Catalog.\u0401\u043b\u043a\u0430"));
        org.junit.Assert.assertEquals(Integer.valueOf(0), state.createdByStep("Catalog.\u0415\u043b\u043a\u0430"));
        assertNull(state.delete(1, "Catalog.\u0401\u043b\u043a\u0430", true));
        MetadataBatchVirtualState.Problem problem = state.modify(2, "Catalog.\u0415\u043b\u043a\u0430", false);
        org.junit.Assert.assertEquals(MetadataBatchVirtualState.DEPENDS_ON_PRIOR, problem.reason());
    }

    @Test
    public void theModelIsAskedWithTheStepsYoReading()
    {
        String yo = "Catalog.\u0401\u043b\u043a\u0430";
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(
            (MetadataBatchVirtualState.ModelLookup)(fqn, normalizeYo) -> Boolean.valueOf(normalizeYo));
        assertNull("the yo-reading step finds the ye-stored object", state.modify(0, yo, true));
        org.junit.Assert.assertEquals("the exact-reading step does not",
            MetadataBatchVirtualState.INVALID_NOW, state.modify(1, yo, false).reason());
    }

    @Test
    public void recreatingAnOwnerAfterDeleteAcceptsAFreshMemberCreate()
    {
        MetadataBatchVirtualState state = state("Catalog.A");
        assertNull(state.create(0, "Catalog.A.Attribute.X", true));
        assertNull(state.delete(1, "Catalog.A"));
        assertNull(state.create(2, "Catalog.A", true));
        assertNull("the earlier X went with its owner", state.create(3, "Catalog.A.Attribute.X", true));
        assertNull(state.modify(4, "Catalog.A.Attribute.X", true));
    }

    @Test
    public void modifyOfAMemberCreatedBeforeItsOwnerWasDeletedIsRefused()
    {
        MetadataBatchVirtualState state = state("Catalog.A");
        assertNull(state.create(0, "Catalog.A.Attribute.X", true));
        assertNull(state.delete(1, "Catalog.A"));
        Problem problem = state.modify(2, "Catalog.A.Attribute.X", true);
        assertEquals(MetadataBatchVirtualState.DEPENDS_ON_PRIOR, problem.reason());
        assertNull(state.createdByStep("Catalog.A.Attribute.X"));
    }

    @Test
    public void aMemberCreatedUnderAYoOwnerIsFoundWithoutYoFolding()
    {
        MetadataBatchVirtualState state = state("Catalog.\u0401\u043b\u043a\u0430");
        assertNull(state.create(0, "Catalog.\u0401\u043b\u043a\u0430.Attribute.X", true));
        assertNull(state.modify(1, "Catalog.\u0401\u043b\u043a\u0430.Attribute.X", false));
    }
}
