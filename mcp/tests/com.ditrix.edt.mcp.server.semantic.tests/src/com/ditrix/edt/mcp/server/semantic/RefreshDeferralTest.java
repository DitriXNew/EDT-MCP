// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;

import org.junit.Test;

public class RefreshDeferralTest
{
    @Test public void idleRunsAtOnce()
    {
        var deferral = new RefreshDeferral();
        assertEquals(0, deferral.next(1_000, false));
        assertFalse(deferral.deferring());
    }

    @Test public void busyWaitsInRechecksAndNeverPastTheBound()
    {
        var deferral = new RefreshDeferral();
        assertEquals(RefreshDeferral.RECHECK_MS, deferral.next(0, true));
        assertTrue(deferral.deferring());
        long now = RefreshDeferral.MAX_MS - 1_000;
        assertEquals("The last wait is cut to the bound", 1_000, deferral.next(now, true));
        assertEquals("At the bound it runs although still busy", 0, deferral.next(RefreshDeferral.MAX_MS, true));
        assertFalse(deferral.deferring());
    }

    @Test public void idleCheckEndsTheWaitAndANewBusySpellStartsAFreshBound()
    {
        var deferral = new RefreshDeferral();
        deferral.next(0, true);
        assertEquals(0, deferral.next(60_000, false));
        long start = RefreshDeferral.MAX_MS;
        assertEquals(RefreshDeferral.RECHECK_MS, deferral.next(start, true));
        assertEquals(RefreshDeferral.RECHECK_MS, deferral.next(start + RefreshDeferral.MAX_MS - 10_000, true));
    }
}
