/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;

/** The objects / objectFqns matcher over a location, a module answer and a file path. */
public class ObjectScopeFilterTest
{
    @Test
    public void looseFragmentsMatchBySubstringInBothLanguages()
    {
        Set<String> loose = ObjectScopeFilter.variants(List.of("Catalog.Prod"), false);
        assertTrue(ObjectScopeFilter.matches(loose, "Catalog.Products.Form.ItemForm.Form", false)); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matches(loose, "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Products", false)); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matches(loose, "Document.Products", false)); //$NON-NLS-1$

        Set<String> russian = ObjectScopeFilter.variants(
            List.of("\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.\u0422\u043e\u0432\u0430\u0440\u044b"), false); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matches(russian, "Catalog.\u0422\u043e\u0432\u0430\u0440\u044b.ObjectModule", false)); //$NON-NLS-1$
    }

    @Test
    public void exactAddressesMatchAtASegmentBoundaryOnly()
    {
        Set<String> exact = ObjectScopeFilter.variants(List.of("CommonModule.Calc"), true);
        assertTrue(ObjectScopeFilter.matches(exact, "CommonModule.Calc", true)); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matches(exact, "CommonModule.Calc.Module", true)); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matches(exact, "CommonModule.Calculator.Module", true)); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matches(exact, "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.Calc.\u041c\u043e\u0434\u0443\u043b\u044c", true)); //$NON-NLS-1$
    }

    @Test
    public void aModuleIsLocatedByItsPairAndAFileOutsideMetadataOnlyPassesNoFilter()
    {
        Set<String> exact = ObjectScopeFilter.variants(List.of("Catalog.Goods"), true);
        assertTrue(ObjectScopeFilter.matchesPath(exact, "src/Catalogs/Goods/ObjectModule.bsl", true)); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matchesPath(exact, "src/Catalogs/Goods/Forms/Item/Module.bsl", true)); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matchesPath(exact, "src/Catalogs/GoodsKinds/ObjectModule.bsl", true)); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matchesPath(exact, "DT-INF/PROJECT.PMF", true)); //$NON-NLS-1$
        assertTrue(ObjectScopeFilter.matchesPath(Set.of(), "DT-INF/PROJECT.PMF", true)); //$NON-NLS-1$

        Set<String> kind = ObjectScopeFilter.variants(List.of("ManagerModule"), false);
        assertTrue(ObjectScopeFilter.matches(kind, ModuleAddressAnswer.ofPath("src/Catalogs/Goods/ManagerModule.bsl"), false)); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matches(kind, ModuleAddressAnswer.ofPath("src/Catalogs/Goods/ObjectModule.bsl"), false)); //$NON-NLS-1$
    }

    @Test
    public void anUnresolvedMarkerIsExcludedAndCountedOnlyUnderAFilter()
    {
        int[] filteredOut = { 0 };
        assertFalse(ObjectScopeFilter.excludes(Set.of(), false, null, filteredOut, false));
        assertEquals(0, filteredOut[0]);
        assertTrue(ObjectScopeFilter.excludes(Set.of("catalog.x"), false, null, filteredOut, false)); //$NON-NLS-1$
        assertEquals(1, filteredOut[0]);
        assertTrue(ObjectScopeFilter.excludes(Set.of("catalog.x"), true, "", filteredOut, false)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, filteredOut[0]);
    }
}
