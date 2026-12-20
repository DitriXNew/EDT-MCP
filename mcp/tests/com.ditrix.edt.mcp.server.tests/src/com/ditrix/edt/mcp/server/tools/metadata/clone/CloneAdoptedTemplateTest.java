/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/** The refusals of an adopted-template clone, decided before anything is adopted. */
public class CloneAdoptedTemplateTest
{
    private static final String ADDRESS = "Catalog.Catalog.Template.Invoice"; //$NON-NLS-1$
    private static final String BASE_NS = "base"; //$NON-NLS-1$

    /** Another extension of the same base is the only destination that can adopt the same base template. */
    @Test
    public void anotherExtensionOfTheSameBaseIsAccepted()
    {
        assertNull(CloneAdoptedTemplate.baseRefusal(ADDRESS, "ExtA", "Base", "ExtB", true, "Base")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** An extension of another base names both bases and the parameter to change. */
    @Test
    public void anExtensionOfAnotherBaseIsRefused()
    {
        String refusal = CloneAdoptedTemplate.baseRefusal(ADDRESS, "ExtA", "Base", "ExtB", true, "Other"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(refusal, refusal.contains(ADDRESS) && refusal.contains("'Base'") //$NON-NLS-1$
            && refusal.contains("extends 'Other'") && refusal.contains("targetProjectName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The base configuration itself cannot hold an adopted template. */
    @Test
    public void aConfigurationIsRefused()
    {
        String refusal = CloneAdoptedTemplate.baseRefusal(ADDRESS, "ExtA", "Base", "Base", false, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(refusal, refusal.contains("is not an extension") && refusal.contains("adopt_metadata_object")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Without the source's base loaded the two bases cannot be compared. */
    @Test
    public void anUnloadedSourceBaseIsRefused()
    {
        String refusal = CloneAdoptedTemplate.baseRefusal(ADDRESS, "ExtA", null, "ExtB", true, "Base"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(refusal, refusal.contains("'ExtA'") && refusal.contains("list_projects")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Only a SpreadsheetDocument content is replaced; every other type names the tools that handle it. */
    @Test
    public void onlyASpreadsheetDocumentIsCarried()
    {
        assertNull(CloneAdoptedTemplate.typeRefusal(ADDRESS, TemplateType.SPREADSHEET_DOCUMENT, "ExtB")); //$NON-NLS-1$
        for (TemplateType type : TemplateType.values())
        {
            if (type != TemplateType.SPREADSHEET_DOCUMENT)
            {
                String refusal = CloneAdoptedTemplate.typeRefusal(ADDRESS, type, "ExtB"); //$NON-NLS-1$
                assertTrue(refusal, refusal.contains(type.getName()) && refusal.contains("template_content")); //$NON-NLS-1$
            }
        }
    }

    /** A template the destination already has is never overwritten; the refusal names the way out. */
    @Test
    public void aTemplateTheDestinationHasIsNotOverwritten()
    {
        String refusal = CloneAdoptedTemplate.presentRefusal(ADDRESS, "ExtB"); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("never overwrites") && refusal.contains("delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Without the owner in the destination, only what the base owner's adoption brings is exempt from the preview's
     * missing references: the owner and what it holds directly. A member reference, of a base member or of one only
     * the source extension has, stays missing, because EDT adopts the owner without its members. Both name languages.
     */
    @Test
    public void onlyWhatTheBaseOwnerAdoptionSuppliesIsExempt()
    {
        for (String name : List.of("Products", "\u0422\u043e\u0432\u0430\u0440\u044b")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String owner = "Catalog." + name; //$NON-NLS-1$
            Catalog base = MdClassFactory.eINSTANCE.createCatalog();
            base.setName(name);
            base.setUuid(UUID.randomUUID());
            CatalogTabularSection section = MdClassFactory.eINSTANCE.createCatalogTabularSection();
            section.setName("Rows"); //$NON-NLS-1$
            section.setUuid(UUID.randomUUID());
            base.getTabularSections().add(section);
            EObject ownType = mock(EObject.class);
            when(ownType.eContainer()).thenReturn(base);
            EObject rowType = mock(EObject.class);
            when(rowType.eContainer()).thenReturn(section);
            Map<URI, EObject> model = Map.of(
                BmUriUtil.createContainedBmObjectUri(BASE_NS, owner, "/producedTypes/refType/type"), ownType, //$NON-NLS-1$
                BmUriUtil.createContainedBmObjectUri(BASE_NS, owner, "/tabularSections:Rows/producedTypes/rowType/type"), //$NON-NLS-1$
                rowType);
            Function<URI, EObject> resolve = model::get;

            assertTrue(CloneAdoptedTemplate.suppliedByAdoption(owner, owner, base, BASE_NS, resolve));
            assertTrue(CloneAdoptedTemplate.suppliedByAdoption(owner + "#/producedTypes/refType/type", owner, base, //$NON-NLS-1$
                BASE_NS, resolve));
            assertFalse("a base member is not adopted with its owner", CloneAdoptedTemplate.suppliedByAdoption( //$NON-NLS-1$
                owner + "#/tabularSections:Rows/producedTypes/rowType/type", owner, base, BASE_NS, resolve)); //$NON-NLS-1$
            assertFalse("a member only the source extension has", CloneAdoptedTemplate.suppliedByAdoption( //$NON-NLS-1$
                owner + "#/tabularSections:Extra/producedTypes/rowType/type", owner, base, BASE_NS, resolve)); //$NON-NLS-1$
            assertFalse("another top object", CloneAdoptedTemplate.suppliedByAdoption( //$NON-NLS-1$
                "Catalog.Other#/producedTypes/refType/type", owner, base, BASE_NS, resolve)); //$NON-NLS-1$
        }
    }

    /** The apply warning speaks of the adoption only when the call has an adopted template. */
    @Test
    public void theWarningNamesTheAdoptionOnlyWhenThereIsOne()
    {
        String adopted = CloneTemplateSet.warning("ExtB", false, true); //$NON-NLS-1$
        assertTrue(adopted, adopted.contains("base sheet") && !adopted.contains("own template")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(CloneTemplateSet.warning("ExtB", true, false).contains("adopted")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
