/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** Tools that do not support forms of external data source Table / Cube / DimensionTable yet refuse them (#1149). */
public class FormAddressGuardsTest
{
    @Test
    public void unsupportedToolsRefuseNestedFormsWithTheSharedText()
    {
        String expected = FormAddress.notSupportedYet("template_content"); //$NON-NLS-1$
        assertTrue(expected, expected.endsWith("yet; nothing was changed.")); //$NON-NLS-1$
        try
        {
            SpreadsheetContentTarget.resolve(new ExternalDataSourceFixtures().scope(),
                TABLE + ".Form.F.Attribute.Sheet"); //$NON-NLS-1$
            fail("a nested form attribute must be refused"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertEquals(expected, e.getMessage());
        }
        DcsAddress.ParseResult parsed = DcsAddress.parse(TABLE + ".Form.F.Attribute.List"); //$NON-NLS-1$
        assertTrue("the DCS address grammar must parse a nested form attribute", parsed.isSuccess()); //$NON-NLS-1$
        DcsTargetResolver.RootClassification classified = DcsTargetResolver.classifyRoot(parsed.address());
        assertFalse(classified.isSuccess());
        assertTrue(classified.failure.message(), classified.failure.message().contains("not supported by")); //$NON-NLS-1$
        assertTrue(FormAddress.isNestedForm(TABLE + ".Form.F.Attribute.A")); //$NON-NLS-1$
        assertTrue(FormAddress.isNestedForm(DIMENSION_TABLE + ".forms.F")); //$NON-NLS-1$
        assertFalse(FormAddress.isNestedForm("Catalog.X.Form.F.Attribute.A")); //$NON-NLS-1$
        assertFalse(FormAddress.isNestedForm("CommonForm.F")); //$NON-NLS-1$
    }
}
