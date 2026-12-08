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

/** Form modules of external data source Table / Cube / DimensionTable forms (#1149). */
public class EdsNestedFormModuleTest
{
    @Test
    public void writeModuleSourceBuildsTheNestedFormModulePath()
    {
        assertEquals("ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl", //$NON-NLS-1$
            WriteModuleSourceTool.resolveNestedFormModulePath("ExternalDataSource.E.Table.T", "FormModule", "TF")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("ExternalDataSources/E/Cubes/C/Forms/CF/Module.bsl", //$NON-NLS-1$
            WriteModuleSourceTool.resolveNestedFormModulePath("ExternalDataSource.E.Cube.C", "FormModule", "CF")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("ExternalDataSources/E/Cubes/C/DimensionTables/DT/Forms/DF/Module.bsl", //$NON-NLS-1$
            WriteModuleSourceTool.resolveNestedFormModulePath(
                "ExternalDataSource.E.Cube.C.DimensionTable.DT", "FormModule", "DF")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // Russian kind tokens resolve to the English directories.
        assertEquals("ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl", //$NON-NLS-1$
            WriteModuleSourceTool.resolveNestedFormModulePath("ВнешнийИсточникДанных.E.Таблица.T", "FormModule", "TF")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void writeModuleSourceRefusesOtherModuleTypesAndMissingFormName()
    {
        String type = WriteModuleSourceTool.resolveNestedFormModulePath("ExternalDataSource.E.Table.T", //$NON-NLS-1$
            "ObjectModule", "TF"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(type, type.startsWith("{") && type.contains("only moduleType=FormModule") //$NON-NLS-1$ //$NON-NLS-2$
            && type.contains("modulePath")); //$NON-NLS-1$
        String name = WriteModuleSourceTool.resolveNestedFormModulePath("ExternalDataSource.E.Table.T", //$NON-NLS-1$
            "FormModule", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(name, name.contains("formName is required")); //$NON-NLS-1$
    }

    @Test
    public void listModulesLabelsANestedFormModuleWithItsFullFormAddress()
    {
        assertEquals("ExternalDataSource.E.Table.T.Form.TF", //$NON-NLS-1$
            ListModulesTool.nestedFormAddress("ExternalDataSources/E/Tables/T/Forms/TF/Module.bsl")); //$NON-NLS-1$
        assertEquals("ExternalDataSource.E.Cube.C.Form.CF", //$NON-NLS-1$
            ListModulesTool.nestedFormAddress("ExternalDataSources/E/Cubes/C/Forms/CF/Module.bsl")); //$NON-NLS-1$
        assertEquals("ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.DF", //$NON-NLS-1$
            ListModulesTool.nestedFormAddress(
                "ExternalDataSources/E/Cubes/C/DimensionTables/DT/Forms/DF/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void listModulesLeavesOtherModulesAlone()
    {
        assertNull(ListModulesTool.nestedFormAddress("ExternalDataSources/E/Module.bsl")); //$NON-NLS-1$
        assertNull(ListModulesTool.nestedFormAddress("Catalogs/X/Forms/F/Module.bsl")); //$NON-NLS-1$
        assertNull(ListModulesTool.nestedFormAddress("ExternalDataSources/E/Tables/T/Forms/TF/Other.bsl")); //$NON-NLS-1$
        assertNull(ListModulesTool.nestedFormAddress("ExternalDataSources/E/Tables/T/Forms/TF/Form.form")); //$NON-NLS-1$
    }
}
