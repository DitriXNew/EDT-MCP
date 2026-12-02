// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs.AdoptedRef;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs.Pair;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs.Snapshot;

public class AdoptedBasePairsTest
{
    private static final UUID U1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID U2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID U3 = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @Test
    public void classifiesEachPairKindAndKeepsTheOrder()
    {
        Snapshot snapshot = new Snapshot(List.of(new AdoptedRef("Configuration", U1),
            new AdoptedRef("CommonModule.Calc", U2), new AdoptedRef("Catalog.Items", null),
            new AdoptedRef("Catalog.Gone", U3), new AdoptedRef("Document.Order", U3)), true);
        Map<String, UUID> base = new LinkedHashMap<>();
        base.put("Configuration", U3);          // link differs from the base root UUID
        base.put("CommonModule.Calc", U2);      // linked
        base.put("Catalog.Items", U1);          // matched by name, no link
        base.put("Document.Order", U3);         // linked
        var report = AdoptedBasePairs.compare(snapshot, base);
        assertEquals(5, report.total());
        assertEquals(2, report.linked());
        assertEquals(1, report.matchedByName());
        assertEquals(1, report.uuidDiffers());
        assertEquals(1, report.missing());
        assertTrue(report.keepMappingByIds());
        assertFalse(report.truncated());
        assertEquals(2, report.rows().size());
        assertEquals("Configuration", report.rows().get(0).fqn());
        assertEquals(Pair.UUID_DIFFERS, report.rows().get(0).pair());
        assertEquals("Catalog.Gone", report.rows().get(1).fqn());
        assertEquals(Pair.MISSING, report.rows().get(1).pair());
    }

    @Test
    public void rowsAreCappedAndTruncationIsReported()
    {
        List<AdoptedRef> refs = new ArrayList<>();
        for (int i = 0; i < AdoptedBasePairs.ROW_CAP + 7; i++)
        {
            refs.add(new AdoptedRef("Catalog.C" + i, U1));
        }
        var report = AdoptedBasePairs.compare(new Snapshot(refs, false), Map.of());
        assertEquals(AdoptedBasePairs.ROW_CAP + 7, report.missing());
        assertEquals(AdoptedBasePairs.ROW_CAP, report.rows().size());
        assertTrue(report.truncated());
        assertEquals("Catalog.C0", report.rows().get(0).fqn());
    }

    @Test
    public void emptySnapshotHasNoRows()
    {
        var report = AdoptedBasePairs.compare(new Snapshot(List.of(), false), Map.of());
        assertEquals(0, report.total());
        assertTrue(report.rows().isEmpty());
        assertFalse(report.truncated());
    }

    @Test
    public void snapshotListsOnlyAdoptedObjectsWithTheRootFirst()
    {
        Configuration extension = MdClassFactory.eINSTANCE.createConfiguration();
        extension.setExtendedConfigurationObject(U1);
        extension.setKeepMappingToExtendedConfigurationObjectsByIDs(true);
        CommonModule adopted = MdClassFactory.eINSTANCE.createCommonModule();
        adopted.setName("Calc");
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        adopted.setExtendedConfigurationObject(U2);
        CommonModule own = MdClassFactory.eINSTANCE.createCommonModule();
        own.setName("OwnModule");
        Catalog adoptedCatalog = MdClassFactory.eINSTANCE.createCatalog();
        adoptedCatalog.setName("Items");
        adoptedCatalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        extension.getCommonModules().add(adopted);
        extension.getCommonModules().add(own);
        extension.getCatalogs().add(adoptedCatalog);

        Snapshot snapshot = AdoptedBasePairs.snapshotAdopted(extension);
        assertTrue(snapshot.keepMappingByIds());
        List<String> fqns = snapshot.refs().stream().map(AdoptedRef::fqn).toList();
        assertEquals("Configuration", fqns.get(0));
        assertEquals(3, fqns.size());
        assertTrue(fqns.toString(), fqns.contains("CommonModule.Calc"));
        assertTrue(fqns.toString(), fqns.contains("Catalog.Items"));
        assertFalse(fqns.toString(), fqns.contains("CommonModule.OwnModule"));
        assertEquals(U1, snapshot.refs().get(0).link());
    }

    @Test
    public void baseIndexFindsByNameIgnoringCaseAndOmitsAbsentObjects()
    {
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        base.setUuid(U3);
        CommonModule calc = MdClassFactory.eINSTANCE.createCommonModule();
        calc.setName("Calc");
        calc.setUuid(U2);
        base.getCommonModules().add(calc);
        var index = AdoptedBasePairs.indexBase(base,
            List.of("Configuration", "CommonModule.calc", "Catalog.Items", "Broken", "CommonModule."));
        assertEquals(U3, index.get("Configuration"));
        assertEquals(U2, index.get("CommonModule.calc"));
        assertFalse(index.containsKey("Catalog.Items"));
        assertFalse(index.containsKey("Broken"));
        assertFalse(index.containsKey("CommonModule."));
    }
}
