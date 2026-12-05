/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.reference;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.tools.reference.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.tools.reference.MetadataReferenceService.ReferenceInfo;
import com.ditrix.edt.mcp.server.utils.BslReferenceTargets;

/** Reporting tests for the known target hole and the unverified semantic-index coverage. */
public class MetadataReferenceServiceTargetCoverageTest
{
    @Test
    public void unavailableOriginalTypesRetainRowsAndFailClosedForStrictCallers() throws Exception
    {
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        new ResourceImpl(URI.createURI("bm:/base")).getContents().add(catalog); //$NON-NLS-1$
        ReferenceCollector collector = new ReferenceCollector(null, mock(IBmModel.class), (IBmObject)catalog, 100);
        var add = ReferenceCollector.class.getDeclaredMethod("addReference", ReferenceInfo.class); //$NON-NLS-1$
        add.setAccessible(true);
        add.invoke(collector, new ReferenceInfo("Metadata", "Configuration - Catalogs", //$NON-NLS-1$ //$NON-NLS-2$
            "catalogs", null)); //$NON-NLS-1$
        collector.recordBaseTargetsOutcome(BslReferenceTargets.resolve((IBmObject)catalog));
        assertFalse(collector.isBslScanComplete());
        String report = MetadataReferenceService.formatOutput("Catalog.Products", collector); //$NON-NLS-1$
        assertTrue(report, report.contains("**Scan incomplete:** BSL targets for Catalog.Products")); //$NON-NLS-1$
        assertTrue(report, report.contains("produced types are unavailable")); //$NON-NLS-1$
        assertTrue(report, report.contains("Configuration - Catalogs")); //$NON-NLS-1$
    }

    @Test
    public void successfulIndexWalkDoesNotClaimSemanticCompletenessEvenForZeroResults()
    {
        var target = MdClassFactory.eINSTANCE.createCommonModule();
        ReferenceCollector collector = new ReferenceCollector(null, mock(IBmModel.class), (IBmObject)target, 100);
        String report = MetadataReferenceService.formatOutput("CommonModule.Probe", collector); //$NON-NLS-1$
        assertFalse(report, report.contains("**Scan incomplete:**")); //$NON-NLS-1$
        assertTrue(report, report.contains("does not prove that every usage was indexed")); //$NON-NLS-1$
        assertTrue(report, report.contains("not a guarantee of completeness")); //$NON-NLS-1$
        assertTrue(report, report.contains("Verify known call sites before relying on absence")); //$NON-NLS-1$
    }
}
