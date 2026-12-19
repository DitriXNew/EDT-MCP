/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Path;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BslModuleAddress.Kind;
import com.google.gson.JsonObject;

/** Answers name a module by the pair a caller pastes back, and anything else by its file name, flagged. */
public class ModuleAddressAnswerTest
{
    @Test
    public void aModulePathAnswersItsPair()
    {
        ModuleAddressAnswer object = ModuleAddressAnswer.ofPath("src/Catalogs/Товары/ObjectModule.bsl"); //$NON-NLS-1$
        assertFalse(object.outsideMetadata());
        assertEquals("Catalog.Товары", object.fqn()); //$NON-NLS-1$
        assertEquals("ObjectModule", object.moduleType()); //$NON-NLS-1$
        assertNull(object.file());
        assertEquals("Catalog.Товары ObjectModule", object.label()); //$NON-NLS-1$

        assertPair("src/Catalogs/Товары/Forms/ФормаЭлемента/Module.bsl", "Catalog.Товары.Form.ФормаЭлемента", "Module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPair("src\\CommonModules\\Расчет\\Module.bsl", "CommonModule.Расчет", "Module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPair("src/Configuration/SessionModule.bsl", "Configuration", "SessionModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPair("src/Documents/D/Commands/Fill/CommandModule.bsl", "Document.D.Command.Fill", "CommandModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPair("src/ExternalDataProcessors/P/ObjectModule.bsl", "ExternalDataProcessor.P", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aResourceOutsideTheMetadataTreeAnswersItsFileFlagged()
    {
        for (String path : new String[] { ".project", "DT-INF/PROJECT.PMF", "src/stray.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "src/CommonModules/X/Notes.bsl" }) //$NON-NLS-1$
        {
            ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(path);
            assertTrue(path, answer.outsideMetadata());
            assertNull(answer.address());
            assertNull(answer.fqn());
            assertNull(answer.moduleType());
            assertEquals(path, answer.file());
            assertEquals(path + " (outsideMetadata)", answer.label()); //$NON-NLS-1$
        }
        assertEquals("DT-INF/PROJECT.PMF", ModuleAddressAnswer.ofPath("DT-INF\\PROJECT.PMF").file()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theStructuredFormHoldsOnlyTheFieldsOfItsCase()
    {
        Map<String, Object> module = new LinkedHashMap<>();
        module.put("fqn", "Catalog.X"); //$NON-NLS-1$ //$NON-NLS-2$
        module.put("moduleType", "ManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(module, ModuleAddressAnswer.ofPath("src/Catalogs/X/ManagerModule.bsl").toMap()); //$NON-NLS-1$
        Map<String, Object> outside = new LinkedHashMap<>();
        outside.put("file", ".project"); //$NON-NLS-1$ //$NON-NLS-2$
        outside.put("outsideMetadata", Boolean.TRUE); //$NON-NLS-1$
        assertEquals(outside, ModuleAddressAnswer.ofPath(".project").toMap()); //$NON-NLS-1$

        JsonObject row = ModuleAddressAnswer.ofPath("src/Catalogs/X/ManagerModule.bsl").addTo(new JsonObject()); //$NON-NLS-1$
        assertEquals("{\"fqn\":\"Catalog.X\",\"moduleType\":\"ManagerModule\"}", row.toString()); //$NON-NLS-1$
        assertEquals("{\"file\":\".project\",\"outsideMetadata\":true}", //$NON-NLS-1$
            ModuleAddressAnswer.ofPath(".project").addTo(new JsonObject()).toString()); //$NON-NLS-1$
    }

    @Test
    public void theTableCellsAreThePairAndAreEscapedByTheSharedBuilder()
    {
        assertArrayEquals(new String[] { "fqn", "moduleType" }, ModuleAddressAnswer.markdownHeaders()); //$NON-NLS-1$ //$NON-NLS-2$
        ModuleAddressAnswer module = ModuleAddressAnswer.ofPath("src/Catalogs/X/ObjectModule.bsl"); //$NON-NLS-1$
        assertEquals("| Catalog.X | ObjectModule |\n", MarkdownUtils.tableRow(module.markdownCells())); //$NON-NLS-1$
        ModuleAddressAnswer odd = ModuleAddressAnswer.ofPath("src/a|b.txt"); //$NON-NLS-1$
        assertEquals("| src/a\\|b.txt | outsideMetadata |\n", MarkdownUtils.tableRow(odd.markdownCells())); //$NON-NLS-1$
    }

    /** The path is project-relative: a module-shaped file outside src is a stray file, its src twin a module. */
    @Test
    public void aModuleShapedFileOutsideSrcIsOutsideMetadata()
    {
        for (String stray : new String[] { "CommonModules/Calc/Module.bsl", "CommonModules\\Calc\\Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "Configuration/SessionModule.bsl", "Catalogs/Товары/Forms/Ф/Module.bsl", "source/CommonModules/Calc/Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(stray);
            assertTrue(stray, answer.outsideMetadata());
            assertNull(stray, answer.fqn());
            assertEquals(stray.replace('\\', '/'), answer.file());
        }
        assertPair("src/CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPair("src/Configuration/SessionModule.bsl", "Configuration", "SessionModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        IFile strayFile = mock(IFile.class);
        when(strayFile.getProjectRelativePath()).thenReturn(new Path("CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertTrue(ModuleAddressAnswer.ofFile(strayFile).outsideMetadata());
        assertEquals("CommonModules/Calc/Module.bsl", ModuleAddressAnswer.ofFile(strayFile).file()); //$NON-NLS-1$
        IFile module = mock(IFile.class);
        when(module.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertEquals("CommonModule.Calc Module", ModuleAddressAnswer.ofFile(module).label()); //$NON-NLS-1$
    }

    /** What an answer prints is exactly what the reader accepts: paste the cells back as fqn + moduleType. */
    @Test
    public void everyAnsweredPairParsesBackToTheSameAddress()
    {
        for (String path : List.of("src/Catalogs/Товары/ObjectModule.bsl", "src/Constants/K/ValueManagerModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/CalculationRegisters/R/Recalculations/Q/RecordSetModule.bsl", "src/Configuration/ManagedApplicationModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/CommonForms/F/Module.bsl")) //$NON-NLS-1$
        {
            ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(path);
            String[] cells = answer.markdownCells();
            assertEquals(path, answer.address(), BslModuleAddress.parse(cells[0], cells[1]));
            assertEquals(answer, ModuleAddressAnswer.of(BslModuleAddress.parse(cells[0], cells[1])));
        }
        assertEquals(Kind.MODULE, ModuleAddressAnswer.of(BslModuleAddress.parse("CommonModule.C", null)).address().kind()); //$NON-NLS-1$
    }

    private static void assertPair(String path, String fqn, String moduleType)
    {
        ModuleAddressAnswer answer = ModuleAddressAnswer.ofPath(path);
        assertFalse(path, answer.outsideMetadata());
        assertEquals(path, fqn, answer.fqn());
        assertEquals(path, moduleType, answer.moduleType());
        assertArrayEquals(new String[] { fqn, moduleType }, answer.markdownCells());
    }
}
