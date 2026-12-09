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
    public void anAddressTheLookupCannotJudgeIsAccepted()
    {
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(fqn -> null);
        assertNull(state.modify(0, "Catalog.X.Form.F.Item.I", true));
        assertNull(state.delete(1, "Catalog.X.Form.F.Item.I"));
    }
}
