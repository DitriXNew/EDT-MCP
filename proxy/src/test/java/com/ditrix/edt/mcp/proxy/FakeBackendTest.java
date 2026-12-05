/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

/** The fake EDT's own support: {@link FakeBackend#startAdjacent}, and the timeouts its holds are measured against. */
public class FakeBackendTest
{
    /**
     * A port of a run that is taken makes another run: what that run bound is stopped, and the EDTs come back started
     * on adjacent ports. The taken port is made certain: the second EDT of the first run asks for the first one's. A
     * port the next run wants may be taken too, by anything else on the machine, so that run is not always the last.
     */
    @Test
    public void aTakenPortMakesAnotherRunAndStopsWhatThatRunBound() throws Exception
    {
        List<FakeBackend> firsts = new ArrayList<>();
        int[] secondRuns = { 0 };
        List<FakeBackend> started = FakeBackend.startAdjacent(port -> {
            FakeBackend first = new FakeBackend(port, "A"); //$NON-NLS-1$
            firsts.add(first);
            return first;
        }, port -> new FakeBackend(secondRuns[0]++ == 0 ? firsts.get(0).getPort() : port, "B")); //$NON-NLS-1$
        try
        {
            assertTrue("the taken port made another run: " + firsts.size(), firsts.size() >= 2); //$NON-NLS-1$
            assertEquals(2, started.size());
            assertSame(firsts.get(firsts.size() - 1), started.get(0));
            assertEquals(started.get(0).getPort() + 1, started.get(1).getPort());
            // Stopped, the first EDT of a run no longer knows a port: it asked the OS for one.
            for (FakeBackend stopped : firsts.subList(0, firsts.size() - 1))
            {
                assertThrows(IllegalStateException.class, stopped::getPort);
            }
        }
        finally
        {
            started.forEach(FakeBackend::stop);
        }
    }

    /**
     * A test that holds an EDT's listing waits for {@link FakeBackend#GATED_DISCOVERY_TIMEOUT_SECONDS} to give up on it,
     * while another EDT answers its own: that timeout ends before any hold does - a gate's, and a listing queue's.
     */
    @Test
    public void theDiscoveryTimeoutOfATestThatHoldsAListingEndsBeforeAnyHold()
    {
        long timeoutMs = TimeUnit.SECONDS.toMillis(FakeBackend.GATED_DISCOVERY_TIMEOUT_SECONDS);
        assertTrue("before a gate lets the listing go", //$NON-NLS-1$
            timeoutMs < TimeUnit.SECONDS.toMillis(FakeBackend.RequestGate.MAX_HOLD_SECONDS));
        assertTrue("before a queued listing is answered", timeoutMs < Poller.PATIENCE_MS); //$NON-NLS-1$
    }
}
