/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Tests for {@link RemoveBreakpointTool}.
 * <p>
 * Covers tool metadata, the input schema, and the one argument-validation
 * branches that return before any live workspace/debug access: missing coordinates and the module address
 * refused or accepted by its shape before the project is looked up. Actual marker/
 * breakpoint removal needs a live workspace and is covered by the E2E suite.
 */
public class RemoveBreakpointToolTest
{
    @Test
    public void testName()
    {
        assertEquals("remove_breakpoint", new RemoveBreakpointTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(RemoveBreakpointTool.NAME, new RemoveBreakpointTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new RemoveBreakpointTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new RemoveBreakpointTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new RemoveBreakpointTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"breakpointId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"module\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"lineNumber\"")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workspace needed) ====================

    @Test
    public void testMissingAllCoordinates()
    {
        // no breakpointId (defaults to -1), no module/lineNumber coordinates
        Map<String, String> params = new HashMap<>();
        String result = new RemoveBreakpointTool().execute(params);
        assertTrue(result, result.contains("Provide either breakpointId or fqn (with moduleType) and lineNumber.")); //$NON-NLS-1$
    }

    @Test
    public void testAnFqnWithoutLineOrProjectIsRefused()
    {
        Map<String, String> noLine = new HashMap<>();
        noLine.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
        noLine.put("fqn", "CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(new RemoveBreakpointTool().execute(noLine).contains("Provide either breakpointId")); //$NON-NLS-1$

        Map<String, String> noProject = new HashMap<>();
        noProject.put("fqn", "CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        noProject.put("lineNumber", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new RemoveBreakpointTool().execute(noProject);
        assertTrue(result, result.contains("projectName is required with fqn and lineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testEnglishAndRussianTokensPassTheShapeCheckAndAForeignKindIsRefused()
    {
        String english = removeAt("Catalog.Goods", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
        String russian = removeAt("Справочник.Товары", "МодульОбъекта"); //$NON-NLS-1$ //$NON-NLS-2$
        String single = removeAt("ОбщийМодуль.Расчет", null); //$NON-NLS-1$
        String notFound = ProjectContext.notFoundMessage(NO_PROJECT);
        assertTrue(english, english.contains(notFound));
        assertTrue(russian, russian.contains(notFound));
        assertTrue(single, single.contains(notFound));

        String several = removeAt("Справочник.Товары", null); //$NON-NLS-1$
        assertTrue(several, several.contains("'Catalog.Товары' has several modules: ObjectModule, ManagerModule.")); //$NON-NLS-1$
        String foreign = removeAt("CommonModule.Calc", "RecordSetModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(foreign, foreign.contains("'CommonModule.Calc' has no RecordSetModule; its modules: Module.")); //$NON-NLS-1$
        String unknownType = removeAt("Catalogg.Goods", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(unknownType, unknownType.contains("Unknown metadata type 'Catalogg'")); //$NON-NLS-1$
    }

    private static final String NO_PROJECT = "ZzNoSuchBreakpointProject"; //$NON-NLS-1$

    private static String removeAt(String fqn, String moduleType)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", NO_PROJECT); //$NON-NLS-1$
        params.put("fqn", fqn); //$NON-NLS-1$
        if (moduleType != null)
        {
            params.put("moduleType", moduleType); //$NON-NLS-1$
        }
        params.put("lineNumber", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        return new RemoveBreakpointTool().execute(params);
    }
}
