/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;

/** The one-line gate hint appended to refusals: only while a service operation waits or runs. */
public class BmActivityGateHintTest
{
    @After
    public void restoreProductionPlatform()
    {
        BmActivityReader.overrideHintPlatformForTests(null);
    }

    private static GateCounters gate(Integer active, Boolean running, Integer waiting)
    {
        return new GateCounters(active, running, waiting, 0, "RUNNING", null, null); //$NON-NLS-1$
    }

    @Test
    public void aWaitingServiceOperationIsNamedWithTheTransactionsAndTheTool()
    {
        assertEquals("BM platform: 1 active transaction, 1 service operation waiting - call get_bm_activity to see the owner.", //$NON-NLS-1$
            BmActivity.gateHint(gate(1, false, 1)));
        assertEquals("BM platform: 3 active transactions, 2 service operations waiting - call get_bm_activity to see the owner.", //$NON-NLS-1$
            BmActivity.gateHint(gate(3, false, 2)));
    }

    @Test
    public void aRunningServiceOperationIsNamed()
    {
        String hint = BmActivity.gateHint(gate(0, true, 0));
        assertTrue(hint, hint.contains("a service operation running")); //$NON-NLS-1$
        assertFalse(hint, hint.contains("waiting")); //$NON-NLS-1$
    }

    @Test
    public void aQuietOrUnknownGateGivesNoHint()
    {
        assertNull(BmActivity.gateHint(gate(2, false, 0)));
        assertNull(BmActivity.gateHint(gate(0, false, 0)));
        assertNull(BmActivity.gateHint(GateCounters.UNKNOWN));
        assertNull(BmActivity.gateHint(null));
        assertEquals("text", BmActivity.withGateHint("text", gate(1, false, 0))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theReaderAppendsTheHintOnlyForAWaitingGate()
    {
        BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 1));
        String text = BmActivityReader.withGateHint("Refused."); //$NON-NLS-1$
        assertTrue(text, text.startsWith("Refused. BM platform: 1 active transaction, 1 service operation waiting")); //$NON-NLS-1$

        BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 0));
        assertEquals("Refused.", BmActivityReader.withGateHint("Refused.")); //$NON-NLS-1$ //$NON-NLS-2$

        BmActivityReader.overrideHintPlatformForTests(() -> null);
        assertEquals("Refused.", BmActivityReader.withGateHint("Refused.")); //$NON-NLS-1$ //$NON-NLS-2$

        BmActivityReader.overrideHintPlatformForTests(() ->
        {
            throw new IllegalStateException("EDT is not up"); //$NON-NLS-1$
        });
        assertEquals("Refused.", BmActivityReader.withGateHint("Refused.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theWritersRefusalCarriesTheHintForAStartingProjectAndNotForAStartedOne()
    {
        BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 1));
        ProjectLifecycle.Snapshot starting = new ProjectLifecycle.Snapshot(true, Boolean.TRUE, Boolean.FALSE,
            Boolean.FALSE, Boolean.TRUE);
        String refusal = starting.writeRefusalOrNull("P", "delete_metadata"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.endsWith("call get_bm_activity to see the owner.")); //$NON-NLS-1$
        ProjectLifecycle.Snapshot restarting = new ProjectLifecycle.Snapshot(true, Boolean.TRUE, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE);
        assertTrue(restarting.writeRefusalOrNull("P", "delete_metadata").contains("BM platform: 1 active")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ProjectLifecycle.Snapshot started = new ProjectLifecycle.Snapshot(true, Boolean.TRUE, Boolean.TRUE,
            Boolean.FALSE, Boolean.TRUE);
        assertNull(started.writeRefusalOrNull("P", "delete_metadata")); //$NON-NLS-1$ //$NON-NLS-2$

        BmActivityReader.overrideHintPlatformForTests(() -> FakeBmGate.platform(1, false, 0));
        assertFalse(starting.writeRefusalOrNull("P", "delete_metadata").contains("BM platform")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnreadableTransactionCountIsLeftOutAndARunningOperationPointsAtTheRunner()
    {
        String unknownCount = BmActivity.gateHint(new GateCounters(null, false, 1, 0, "RUNNING", null, null)); //$NON-NLS-1$
        assertEquals("BM platform: 1 service operation waiting - call get_bm_activity to see the owner.", //$NON-NLS-1$
            unknownCount);
        String running = BmActivity.gateHint(gate(0, true, 0));
        assertTrue(running, running.endsWith("call get_bm_activity to see the runner.")); //$NON-NLS-1$
    }
}
