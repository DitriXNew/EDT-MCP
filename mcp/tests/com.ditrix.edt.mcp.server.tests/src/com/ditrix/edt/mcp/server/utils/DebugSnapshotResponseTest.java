/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.junit.Test;

/**
 * How a stack frame names its source: the module pair and the project, read from the source URI's spelling alone,
 * and never a filesystem path.
 */
public class DebugSnapshotResponseTest
{
    @Test
    public void aWorkspaceModuleIsNamedByItsPairAndProject()
    {
        Map<String, Object> common = DebugSnapshotResponse.sourceLocation(
            URI.createPlatformResourceURI("/Tests/src/CommonModules/Расчет/Module.bsl", true)); //$NON-NLS-1$
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("project", "Tests"); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put("fqn", "CommonModule.Расчет"); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put("moduleType", "Module"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(expected, common);

        Map<String, Object> form = DebugSnapshotResponse.sourceLocation(URI.createPlatformResourceURI(
            "/Конфигурация/src/Catalogs/Товары/Forms/ФормаЭлемента/Module.bsl", true)); //$NON-NLS-1$
        assertEquals("Конфигурация", form.get("project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog.Товары.Form.ФормаЭлемента", form.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Module", form.get("moduleType")); //$NON-NLS-1$ //$NON-NLS-2$

        Map<String, Object> external = DebugSnapshotResponse.sourceLocation(URI.createPlatformResourceURI(
            "/Ext/src/ExternalDataProcessors/Обработка/ObjectModule.bsl", true)); //$NON-NLS-1$
        assertEquals("ExternalDataProcessor.Обработка", external.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ObjectModule", external.get("moduleType")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aFileOffTheMetadataTreeIsFlaggedByItsProjectRelativeName()
    {
        Map<String, Object> baseForm = DebugSnapshotResponse.sourceLocation(URI.createPlatformResourceURI(
            "/Ext/src/Catalogs/Товары/Forms/Ф/BaseForm/Module.bsl", true)); //$NON-NLS-1$
        assertEquals("Ext", baseForm.get("project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("src/Catalogs/Товары/Forms/Ф/BaseForm/Module.bsl", baseForm.get("file")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, baseForm.get("outsideMetadata")); //$NON-NLS-1$
        assertFalse(baseForm.containsKey("fqn")); //$NON-NLS-1$
    }

    @Test
    public void aSourceOutsideTheWorkspaceIsFlaggedWithoutItsLocation()
    {
        Map<String, Object> fromDisk = DebugSnapshotResponse.sourceLocation(
            URI.createFileURI("C:/Users/someone/Desktop/Обработка/ObjectModule.bsl")); //$NON-NLS-1$
        assertEquals(Map.of("outsideMetadata", Boolean.TRUE), fromDisk); //$NON-NLS-1$
        for (Object value : fromDisk.values())
        {
            assertFalse(String.valueOf(value).contains("someone")); //$NON-NLS-1$
        }
        assertEquals(Map.of("outsideMetadata", Boolean.TRUE), //$NON-NLS-1$
            DebugSnapshotResponse.sourceLocation(URI.createPlatformResourceURI("/OnlyProject", true))); //$NON-NLS-1$
        assertTrue(DebugSnapshotResponse.sourceLocation(null).isEmpty());
    }
}
