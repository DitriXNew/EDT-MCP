/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo;

/** Which collected references a delete reports as incoming BSL callers (#1371). */
public class BslDeleteReferencesTest
{
    private static ReferenceInfo bsl(String path, int line)
    {
        return new ReferenceInfo("BSL modules", path, line, "/TestConfiguration/src/" + path); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<String> callers(BslDeleteReferences.Scan scan)
    {
        return scan.rows.stream().map(row -> row.get("referencingObject") + ":" + row.get("line")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .collect(Collectors.toList());
    }

    @Test
    public void callersInOtherModulesAreKeptAndTheDeletedObjectsOwnModulesAreNot()
    {
        List<ReferenceInfo> refs = List.of(
            bsl("CommonModules/CalcUser/Module.bsl", 2), //$NON-NLS-1$
            bsl("CommonModules/Calc/Module.bsl", 5), //$NON-NLS-1$
            bsl("CommonModules/CalcExtra/Module.bsl", 3), //$NON-NLS-1$
            new ReferenceInfo("BSL modules", "TestConfiguration.tests/CommonModules/Calc/Module.bsl", 9, //$NON-NLS-1$ //$NON-NLS-2$
                "/TestConfiguration.tests/src/CommonModules/Calc/Module.bsl"), //$NON-NLS-1$
            new ReferenceInfo("Common modules", "Configuration", "commonModules", mock(IBmObject.class))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        for (String fqn : List.of("CommonModule.Calc", "ОбщийМодуль.Calc")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            BslDeleteReferences.Scan scan = BslDeleteReferences.keepIncomingBsl(refs, true, fqn);

            assertEquals(fqn, List.of("CommonModules/CalcUser/Module.bsl:2", //$NON-NLS-1$
                "CommonModules/CalcExtra/Module.bsl:3", //$NON-NLS-1$
                "TestConfiguration.tests/CommonModules/Calc/Module.bsl:9"), callers(scan)); //$NON-NLS-1$
            assertTrue(scan.complete);
        }
    }

    @Test
    public void aRowCarriesTheEdtReferenceShapeWithTheLine()
    {
        BslDeleteReferences.Scan scan = BslDeleteReferences.keepIncomingBsl(
            List.of(bsl("Catalogs/Goods/ObjectModule.bsl", 12)), false, "Справочник.Units"); //$NON-NLS-1$ //$NON-NLS-2$

        Map<String, Object> row = scan.rows.get(0);
        assertEquals("BSL modules", row.get("problemType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/Goods/ObjectModule.bsl", row.get("referencingObject")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("BSL code", row.get("reference")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(12, row.get("line")); //$NON-NLS-1$
        assertEquals("Catalog.Units", row.get("targetObject")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an incomplete code scan is carried, not dropped", scan.complete); //$NON-NLS-1$
    }

    @Test
    public void aNestedTargetKeepsCallersInItsOwnersModules()
    {
        BslDeleteReferences.Scan scan = BslDeleteReferences.keepIncomingBsl(
            List.of(bsl("Catalogs/Goods/ObjectModule.bsl", 4)), true, "Catalog.Goods.Attribute.Weight"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("Catalogs/Goods/ObjectModule.bsl:4"), callers(scan)); //$NON-NLS-1$
    }

    @Test
    public void aNestedTargetExcludesItsOwnModulesAndKeepsItsSiblings()
    {
        List<ReferenceInfo> table = List.of(
            bsl("ExternalDataSources/Shop/Tables/Goods/Forms/List/Module.bsl", 3), //$NON-NLS-1$
            bsl("ExternalDataSources/Shop/Tables/GoodsArchive/Forms/List/Module.bsl", 4), //$NON-NLS-1$
            bsl("ExternalDataSources/Shop/Tables/Prices/Forms/List/Module.bsl", 5)); //$NON-NLS-1$
        for (String fqn : List.of("ExternalDataSource.Shop.Table.Goods", //$NON-NLS-1$
            "ВнешнийИсточникДанных.Shop.Таблица.Goods")) //$NON-NLS-1$
        {
            assertEquals(fqn, List.of("ExternalDataSources/Shop/Tables/GoodsArchive/Forms/List/Module.bsl:4", //$NON-NLS-1$
                "ExternalDataSources/Shop/Tables/Prices/Forms/List/Module.bsl:5"), //$NON-NLS-1$
                callers(BslDeleteReferences.keepIncomingBsl(table, true, fqn)));
        }

        List<ReferenceInfo> register = List.of(
            bsl("CalculationRegisters/Pay/Recalculations/Fix/RecordSetModule.bsl", 2), //$NON-NLS-1$
            bsl("CalculationRegisters/Pay/RecordSetModule.bsl", 6)); //$NON-NLS-1$
        assertEquals(List.of("CalculationRegisters/Pay/RecordSetModule.bsl:6"), callers( //$NON-NLS-1$
            BslDeleteReferences.keepIncomingBsl(register, true, "CalculationRegister.Pay.Recalculation.Fix"))); //$NON-NLS-1$
    }

    @Test
    public void theOwnedFolderOfEachDeleteTargetShape()
    {
        assertEquals("CommonModules/Calc", BslDeleteReferences.ownedFolder("CommonModule.Calc")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/Goods/Commands/Print", //$NON-NLS-1$
            BslDeleteReferences.ownedFolder("Catalog.Goods.Command.Print")); //$NON-NLS-1$
        assertEquals("ExternalDataSources/Shop/Cubes/Sales/DimensionTables/Regions", //$NON-NLS-1$
            BslDeleteReferences.ownedFolder("ExternalDataSource.Shop.Cube.Sales.DimensionTable.Regions")); //$NON-NLS-1$
        assertEquals(null, BslDeleteReferences.ownedFolder("Catalog.Goods.Attribute")); //$NON-NLS-1$
    }

    @Test
    public void addingTheScanMakesTheDeleteBlockAndFlagsAnIncompleteOne()
    {
        DeleteProblems.RefactoringProblems problems = new DeleteProblems.RefactoringProblems();
        BslDeleteReferences.keepIncomingBsl(List.of(bsl("CommonModules/CalcUser/Module.bsl", 2)), true, //$NON-NLS-1$
            "CommonModule.Calc").addTo(problems); //$NON-NLS-1$
        assertTrue(problems.blocksDelete());
        assertFalse(problems.bslScanIncomplete);

        DeleteProblems.RefactoringProblems unverified = new DeleteProblems.RefactoringProblems();
        new BslDeleteReferences.Scan(List.of(), false).addTo(unverified);
        assertFalse("an unverified scan is disclosed, not a block", unverified.blocksDelete()); //$NON-NLS-1$
        assertTrue(unverified.bslScanIncomplete);
    }
}
