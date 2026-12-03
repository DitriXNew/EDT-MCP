/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.util.function.UnaryOperator;

import org.junit.Test;

/**
 * Tests the translation of a module path across a rename ({@link RenamedModulePaths}): the folder of a renamed
 * object, form or command moves, everything else stays.
 */
public class RenamedModulePathsTest
{
    @Test
    public void testTopObject()
    {
        UnaryOperator<String> map = RenamedModulePaths.forRename("Catalog.Old", "New"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/New/ObjectModule.bsl", map.apply("Catalogs/Old/ObjectModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/New/Forms/F/Module.bsl", map.apply("Catalogs/Old/Forms/F/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCommonModule()
    {
        UnaryOperator<String> map = RenamedModulePaths.forRename("CommonModule.Error", "ErrorMoved"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommonModules/ErrorMoved/Module.bsl", map.apply("CommonModules/Error/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFormAndCommand()
    {
        assertEquals("Catalogs/C/Forms/New/Module.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Catalog.C.Form.Old", "New").apply("Catalogs/C/Forms/Old/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("Catalogs/C/Commands/New/CommandModule.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Catalog.C.Command.Old", "New") //$NON-NLS-1$ //$NON-NLS-2$
                .apply("Catalogs/C/Commands/Old/CommandModule.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testRussianTokens()
    {
        assertEquals("Catalogs/Нов/ObjectModule.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Справочник.Стар", //$NON-NLS-1$
                "Нов").apply("Catalogs/Стар/ObjectModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommonModules/X2/Module.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("ОбщийМодуль.X", "X2") //$NON-NLS-1$ //$NON-NLS-2$
                .apply("CommonModules/X/Module.bsl")); //$NON-NLS-1$
        assertEquals("Catalogs/C/Forms/New/Module.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Catalog.C.Форма.F", "New") //$NON-NLS-1$ //$NON-NLS-2$
                .apply("Catalogs/C/Forms/F/Module.bsl")); //$NON-NLS-1$
        assertEquals("Catalogs/C/Commands/New/CommandModule.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Catalog.C.Команда.C", "New") //$NON-NLS-1$ //$NON-NLS-2$
                .apply("Catalogs/C/Commands/C/CommandModule.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testNameCaseDiffersFromPath()
    {
        assertEquals("Catalogs/New/ObjectModule.bsl", //$NON-NLS-1$
            RenamedModulePaths.forRename("Catalog.OLD", "New").apply("catalogs/old/ObjectModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testIdentityForMembers()
    {
        String path = "Catalogs/Old/ObjectModule.bsl"; //$NON-NLS-1$
        assertEquals(path, RenamedModulePaths.forRename("Catalog.Old.Attribute.A", "B").apply(path)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(path, RenamedModulePaths.forRename("Catalog.Old.TabularSection.T", "B").apply(path)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(path, RenamedModulePaths.forRename("Catalog.Old.Predefined.P", "B").apply(path)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(path, RenamedModulePaths.forRename("Catalog.Old.Form.F.Field.X", "B").apply(path)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(path, RenamedModulePaths.forRename(null, "B").apply(path)); //$NON-NLS-1$
    }

    @Test
    public void testPathAfterTheRenameIsKept()
    {
        // The map is applied to the closing snapshot too, where a module may already be on its new path.
        UnaryOperator<String> map = RenamedModulePaths.forRename("Catalog.Old", "New"); //$NON-NLS-1$ //$NON-NLS-2$
        String moved = map.apply("Catalogs/Old/Forms/F/Module.bsl"); //$NON-NLS-1$
        assertEquals(moved, map.apply(moved));
        UnaryOperator<String> form = RenamedModulePaths.forRename("Catalog.C.Form.Old", "New"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/C/Forms/New/Module.bsl", form.apply("Catalogs/C/Forms/New/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        // A rename that changes only the case: the new path matches the old prefix and maps to itself.
        UnaryOperator<String> caseOnly = RenamedModulePaths.forRename("Catalog.Old", "OLD"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/OLD/ObjectModule.bsl", caseOnly.apply("Catalogs/Old/ObjectModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/OLD/ObjectModule.bsl", caseOnly.apply("Catalogs/OLD/ObjectModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testNeighbourWithSamePrefixUntouched()
    {
        String path = "Catalogs/OldX/ObjectModule.bsl"; //$NON-NLS-1$
        assertEquals(path, RenamedModulePaths.forRename("Catalog.Old", "New").apply(path)); //$NON-NLS-1$ //$NON-NLS-2$
        String other = "Catalogs/Other/Forms/Old/Module.bsl"; //$NON-NLS-1$
        assertEquals(other, RenamedModulePaths.forRename("Catalog.Old", "New").apply(other)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
