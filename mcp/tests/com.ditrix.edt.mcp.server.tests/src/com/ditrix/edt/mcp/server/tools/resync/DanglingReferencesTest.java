/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import com.ditrix.edt.mcp.server.tools.impl.ResyncToDiskTool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.model.EditingMode;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Commit evidence and vendor support guards for dangling metadata cleanup. */
public class DanglingReferencesTest
{
    // ---------------------------------------------------------------------------------------------
    // runRemovalWriteTask: commit-honest dangling-removal reporting. The removedFromModel claim
    // ("Removed N") may only be made AFTER BmTransactions.write returned, i.e. after the
    // transaction committed; a throwing write task must surface as a warning with NO removal
    // claim. A genuinely dangling Configuration reference cannot be fabricated headless via
    // public tools, so this outcome contract is pinned here instead of in the E2E suite.
    // ---------------------------------------------------------------------------------------------

    @Test
    public void testThrowingRemovalTaskReportsNoRemovals()
    {
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        result.found = 3; // the scan had observed entries before the commit failed
        boolean committed = DanglingReferences.runRemovalWriteTask(result, () -> {
            throw new IllegalStateException("commit failed"); //$NON-NLS-1$
        });
        assertFalse("a throwing write task must not count as committed", committed); //$NON-NLS-1$
        assertFalse("a failed commit must NOT claim the removal happened", //$NON-NLS-1$
            result.removedFromModel);
        assertEquals("removedCount must stay 0 when the write task threw", //$NON-NLS-1$
            0, result.removedCount());
        assertNotNull("the failure must surface through the warning plumbing", result.warning); //$NON-NLS-1$
        assertTrue("the warning must carry the failure message", //$NON-NLS-1$
            result.warning.contains("commit failed")); //$NON-NLS-1$
    }

    @Test
    public void testSuccessfulRemovalTaskClaimsRemovalOnlyAfterReturn()
    {
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        result.found = 2;
        boolean committed = DanglingReferences.runRemovalWriteTask(result, () -> Boolean.TRUE);
        assertTrue("a returning write task means the transaction committed", committed); //$NON-NLS-1$
        assertTrue("a committed removal must be claimed", result.removedFromModel); //$NON-NLS-1$
        assertEquals("removedCount reports the committed removals", 2, result.removedCount()); //$NON-NLS-1$
        assertNull("a clean run must not set a warning", result.warning); //$NON-NLS-1$
    }

    @Test
    public void testReportOnlyTaskClaimsNoRemoval()
    {
        // The task committed but removed nothing (report-only scan): found entries are
        // reported, the removal claim stays off and removedCount stays 0.
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        result.found = 2;
        boolean committed = DanglingReferences.runRemovalWriteTask(result, () -> Boolean.FALSE);
        assertTrue(committed);
        assertFalse("a report-only scan must not claim a removal", result.removedFromModel); //$NON-NLS-1$
        assertEquals(0, result.removedCount());
        assertNull(result.warning);
    }

    @Test
    public void testFreshDanglingResultIsAnEmptyCleanReport()
    {
        // A just-constructed result (the clean-project / scan-skipped baseline) must report
        // nothing found, nothing removed, no warning - so an in-sync run shows danglingFound 0.
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        assertEquals("a fresh result must have found nothing", 0, result.found); //$NON-NLS-1$
        assertFalse("a fresh result must claim no removal", result.removedFromModel); //$NON-NLS-1$
        assertEquals("a fresh result must report 0 removed", 0, result.removedCount()); //$NON-NLS-1$
        assertNotNull("details must be a live (empty) list, never null", result.details); //$NON-NLS-1$
        assertTrue(result.details.isEmpty());
        assertNull("a fresh result must carry no warning", result.warning); //$NON-NLS-1$
    }

    @Test
    public void testRemovedCountIsZeroWhenFoundButNotCommitted()
    {
        // removedCount() gates on the COMMIT flag, not on `found`: entries were observed
        // (found > 0) but the removal was not committed, so the reported count stays 0 -
        // a report-only scan never over-claims a removal.
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        result.found = 5;
        // removedFromModel left at its default false (no committed write).
        assertEquals("found entries that were not committed must report 0 removed", //$NON-NLS-1$
            0, result.removedCount());
    }

    @Test
    public void testRemovedCountEqualsFoundOnlyWhenCommitted()
    {
        DanglingReferences.DanglingResult result = new DanglingReferences.DanglingResult();
        result.found = 4;
        result.removedFromModel = true;
        assertEquals("a committed removal reports exactly the found count", //$NON-NLS-1$
            4, result.removedCount());
    }

    // ---------------------------------------------------------------------------------------------
    // cleanDanglingReferences and vendor support: a locked configuration keeps its dangling entries.
    // They are scanned in a read and reported with a warning; the write transaction is never entered.
    // ---------------------------------------------------------------------------------------------

    /** A configuration holding one dangling (unresolvable proxy) catalog entry. */
    private static Configuration configurationWithADanglingCatalog()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Vendor"); //$NON-NLS-1$
        Catalog lost = MdClassFactory.eINSTANCE.createCatalog();
        ((InternalEObject)lost).eSetProxyURI(URI.createURI("platform:/resource/Vendor/src/Catalogs/Lost/Lost.mdo#/")); //$NON-NLS-1$
        config.getCatalogs().add(lost);
        return config;
    }

    /** A model whose read and write tasks run against a transaction that answers {@code config}. */
    private static IBmModel modelOver(Configuration config)
    {
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getObjectById(anyLong())).thenReturn((IBmObject)config);
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> ((IBmTask<?>)inv.getArgument(0)).execute(tx, null));
        // The write path is only observed: removing and re-exporting needs a live BM.
        when(model.execute(any())).thenAnswer(inv -> Boolean.FALSE);
        return model;
    }

    @Test
    public void testALockedConfigurationKeepsItsDanglingEntriesAndSaysWhy()
    {
        Configuration config = configurationWithADanglingCatalog();
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenReturn(true);
        when(support.canEdit(config, EditingMode.DIRECT)).thenReturn(false);
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            IBmModel model = modelOver(config);

            DanglingReferences.DanglingResult result = ResyncToDiskTool.cleanDanglingReferences(config, model, null, true);

            verify(model, never()).execute(any());
            assertEquals("the dangling entry is still reported", 1, result.found); //$NON-NLS-1$
            assertEquals("Catalog.Lost is still registered", 1, config.getCatalogs().size()); //$NON-NLS-1$
            assertFalse(result.removedFromModel);
            assertEquals(0, result.removedCount());
            assertEquals(DanglingReferences.LOCKED_DANGLING_WARNING, result.warning);
            assertTrue(result.warning, result.warning.startsWith("The dangling references were not removed: the " //$NON-NLS-1$
                + "configuration is under vendor support")); //$NON-NLS-1$
            assertTrue(result.warning, result.warning.contains("Support settings")); //$NON-NLS-1$
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    @Test
    public void testAnUnanswerableSupportCheckAlsoKeepsTheEntries()
    {
        Configuration config = configurationWithADanglingCatalog();
        VendorSupportGuard.setServiceForTests(() -> null);
        try
        {
            IBmModel model = modelOver(config);

            DanglingReferences.DanglingResult result = ResyncToDiskTool.cleanDanglingReferences(config, model, null, true);

            verify(model, never()).execute(any());
            assertEquals(1, result.found);
            assertEquals("fail closed", DanglingReferences.LOCKED_DANGLING_WARNING, result.warning); //$NON-NLS-1$
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    @Test
    public void testAnEditableConfigurationEntersTheRemovalWrite()
    {
        Configuration config = configurationWithADanglingCatalog();
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenReturn(true);
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            IBmModel model = modelOver(config);

            DanglingReferences.DanglingResult result = ResyncToDiskTool.cleanDanglingReferences(config, model, null, true);

            verify(model).execute(any());
            assertNull(result.warning);
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    @Test
    public void testAReportOnlyRunNeverAsksVendorSupport()
    {
        Configuration config = configurationWithADanglingCatalog();
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            ResyncToDiskTool.cleanDanglingReferences(config, modelOver(config), null, false);

            verifyNoMoreInteractions(support);
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }
}
