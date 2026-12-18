/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalReport;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;

/** The expected roots of an external-objects export come from the model and are proven file by file. */
public class ExportRootTest
{
    /** A Russian programmatic name: ОбработкаЗаказов. */
    private static final String RUSSIAN_NAME =
        "\u041E\u0431\u0440\u0430\u0431\u043E\u0442\u043A\u0430\u0417\u0430\u043A\u0430\u0437\u043E\u0432"; //$NON-NLS-1$

    @Test
    public void testExternalRootsFollowThePlatformFolderAndProgrammaticName()
    {
        ExternalDataProcessor processor = MdClassFactory.eINSTANCE.createExternalDataProcessor();
        processor.setName("ExtProc"); //$NON-NLS-1$
        ExternalReport report = MdClassFactory.eINSTANCE.createExternalReport();
        report.setName(RUSSIAN_NAME);
        Catalog notARoot = MdClassFactory.eINSTANCE.createCatalog();
        notARoot.setName("Goods"); //$NON-NLS-1$
        ExternalDataProcessor unnamed = MdClassFactory.eINSTANCE.createExternalDataProcessor();
        List<MdObject> objects = List.of(report, notARoot, processor, unnamed);

        assertEquals(List.of("ExternalDataProcessors/ExtProc.xml", "ExternalReports/" + RUSSIAN_NAME + ".xml"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            ExportRoot.externalRoots(objects));
        assertEquals(List.of(), ExportRoot.externalRoots(Collections.emptyList()));
    }

    @Test
    public void testInspectTellsMissingPartialAndProvenApart() throws IOException
    {
        Path staging = Files.createTempDirectory("export-root-"); //$NON-NLS-1$
        try
        {
            List<String> roots = List.of("ExternalDataProcessors/ExtProc.xml", "ExternalReports/ExtReport.xml"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(ExportRoot.MISSING, ExportRoot.inspect(staging, roots));
            // An unrelated root in the right folder proves nothing.
            write(staging.resolve("ExternalDataProcessors/Other.xml")); //$NON-NLS-1$
            assertEquals(ExportRoot.MISSING, ExportRoot.inspect(staging, roots));
            write(staging.resolve("ExternalDataProcessors/ExtProc.xml")); //$NON-NLS-1$
            assertEquals(ExportRoot.PARTIAL, ExportRoot.inspect(staging, roots));
            assertEquals(List.of("ExternalReports/ExtReport.xml"), ExportRoot.missing(staging, roots)); //$NON-NLS-1$
            write(staging.resolve("ExternalReports/ExtReport.xml")); //$NON-NLS-1$
            assertEquals(ExportRoot.PROVEN, ExportRoot.inspect(staging, roots));
            // External roots never stand in for Configuration.xml, and the reverse.
            assertEquals(ExportRoot.MISSING, ExportRoot.inspect(staging, null));
            write(staging.resolve("Configuration.xml")); //$NON-NLS-1$
            assertEquals(ExportRoot.PROVEN, ExportRoot.inspect(staging, null));
            assertEquals(ExportRoot.PROVEN, ExportRoot.inspect(staging, roots));
        }
        finally
        {
            BinaryToXmlConverter.deleteQuietly(staging);
        }
    }

    @Test
    public void testDirectoryInPlaceOfARootIsInvalid() throws IOException
    {
        Path staging = Files.createTempDirectory("export-root-"); //$NON-NLS-1$
        try
        {
            Files.createDirectories(staging.resolve("ExternalReports/ExtReport.xml")); //$NON-NLS-1$
            assertEquals(ExportRoot.INVALID, ExportRoot.inspect(staging, List.of("ExternalReports/ExtReport.xml"))); //$NON-NLS-1$
            Files.writeString(staging.resolve("ExternalDataProcessors"), "not a folder"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(ExportRoot.INVALID, ExportRoot.inspect(staging, List.of("ExternalDataProcessors/ExtProc.xml"))); //$NON-NLS-1$
        }
        finally
        {
            BinaryToXmlConverter.deleteQuietly(staging);
        }
    }

    @Test
    public void testListIsCapped()
    {
        List<String> roots = new ArrayList<>();
        for (int i = 0; i < 25; i++)
        {
            roots.add("ExternalReports/R" + i + ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String listed = ExportRoot.list(roots);
        assertEquals(true, listed.endsWith("ExternalReports/R19.xml and 5 more")); //$NON-NLS-1$
    }

    private static void write(Path file) throws IOException
    {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<MetaDataObject/>"); //$NON-NLS-1$
    }
}
