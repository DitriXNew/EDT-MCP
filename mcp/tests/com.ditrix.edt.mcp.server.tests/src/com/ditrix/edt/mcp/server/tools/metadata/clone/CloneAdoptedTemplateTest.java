/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/** The refusals of an adopted-template clone, decided before anything is adopted. */
public class CloneAdoptedTemplateTest
{
    private static final String ADDRESS = "Catalog.Catalog.Template.Invoice"; //$NON-NLS-1$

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

    /** The apply warning speaks of the adoption only when the call has an adopted template. */
    @Test
    public void theWarningNamesTheAdoptionOnlyWhenThereIsOne()
    {
        String adopted = CloneTemplateSet.warning("ExtB", false, true); //$NON-NLS-1$
        assertTrue(adopted, adopted.contains("base sheet") && !adopted.contains("own template")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(CloneTemplateSet.warning("ExtB", true, false).contains("adopted")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
