/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Form modules of external data source Table / Cube / DimensionTable forms (#1149), addressed by fqn. */
public class EdsNestedFormModuleTest
{
    @Test
    public void aNestedFormAddressNamesTheFormModuleFile()
    {
        assertEquals("ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl", //$NON-NLS-1$
            BslModuleAddress.parse("ExternalDataSource.E.Table.T.Form.TF", null).sourcePath()); //$NON-NLS-1$
        assertEquals("ExternalDataSources/E/Cubes/C/Forms/CF/Module.bsl", //$NON-NLS-1$
            BslModuleAddress.parse("ExternalDataSource.E.Cube.C.Form.CF", "Module").sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ExternalDataSources/E/Cubes/C/DimensionTables/DT/Forms/DF/Module.bsl", //$NON-NLS-1$
            BslModuleAddress.parse("ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.DF", null).sourcePath()); //$NON-NLS-1$
        // Russian type, kind and module tokens resolve to the English directories.
        BslModuleAddress russian =
            BslModuleAddress.parse("ВнешнийИсточникДанных.E.Таблица.T.Форма.TF", "Модуль"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl", russian.sourcePath()); //$NON-NLS-1$
        assertEquals("ExternalDataSource.E.Table.T.Form.TF Module", russian.describe()); //$NON-NLS-1$
    }

    @Test
    public void aNestedFormHasOnlyItsModule()
    {
        String refusal = refusal("ExternalDataSource.E.Table.T.Form.TF", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.contains("has no ObjectModule")); //$NON-NLS-1$
    }

    @Test
    public void aNestedFormModuleIsAnsweredByItsFullFormAddress()
    {
        assertAnswer("ExternalDataSource.E.Table.T.Form.TF", //$NON-NLS-1$
            "src/ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl"); //$NON-NLS-1$
        assertAnswer("ExternalDataSource.E.Cube.C.Form.CF", //$NON-NLS-1$
            "src/ExternalDataSources/E/Cubes/C/Forms/CF/Module.bsl"); //$NON-NLS-1$
        assertAnswer("ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.DF", //$NON-NLS-1$
            "src/ExternalDataSources/E/Cubes/C/DimensionTables/DT/Forms/DF/Module.bsl"); //$NON-NLS-1$
    }

    @Test
    public void filesThatAreNoModuleOfTheFormHaveNoAddress()
    {
        assertNull(BslModuleAddress.ofPath("src/ExternalDataSources/E/Tables/T/Forms/TF/Other.bsl")); //$NON-NLS-1$
        assertNull(BslModuleAddress.ofPath("src/ExternalDataSources/E/Tables/T/Forms/TF/Form.form")); //$NON-NLS-1$
    }

    private static void assertAnswer(String fqn, String projectPath)
    {
        ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(projectPath);
        assertEquals(projectPath, fqn, answer.fqn());
        assertEquals(projectPath, "Module", answer.moduleType()); //$NON-NLS-1$
        // The answer round-trips into the address a write takes.
        assertEquals(projectPath, BslModuleAddress.parse(fqn, null).projectPath());
    }

    private static String refusal(String fqn, String moduleType)
    {
        try
        {
            BslModuleAddress.parse(fqn, moduleType);
        }
        catch (IllegalArgumentException e)
        {
            return Refusals.messageOf(e);
        }
        throw new AssertionError("expected a refusal: " + fqn + ' ' + moduleType); //$NON-NLS-1$
    }
}
