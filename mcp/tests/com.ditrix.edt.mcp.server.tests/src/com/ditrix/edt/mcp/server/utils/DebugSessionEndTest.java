/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import org.eclipse.debug.core.model.IThread;
import org.junit.After;
import org.junit.Test;

/**
 * Tests for {@link DebugSessionEnd}: a wait on a session that ends stops as terminated without
 * waiting out its window, and the registry's ended mark is dropped when the id suspends again.
 */
public class DebugSessionEndTest
{
    @After
    public void clearRegistry()
    {
        DebugSessionRegistry.get().clear();
    }

    @Test
    public void anEndedSessionStopsTheWaitAsTerminated() throws InterruptedException
    {
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        long started = System.currentTimeMillis();
        DebugSessionEnd.Outcome outcome = DebugSessionEnd.await(registry, "launch:EndsCfg", 20_000L, () -> true); //$NON-NLS-1$
        long elapsed = System.currentTimeMillis() - started;

        assertEquals(DebugSessionEnd.State.TERMINATED, outcome.state);
        assertTrue("the wait must stop after one slice, took " + elapsed + " ms", //$NON-NLS-1$ //$NON-NLS-2$
            elapsed < DebugSessionEnd.CHECK_INTERVAL_MS * 4);
    }

    @Test
    public void aRunningSessionWaitsOutItsWindowAsTimeout() throws InterruptedException
    {
        DebugSessionEnd.Outcome outcome =
            DebugSessionEnd.await(DebugSessionRegistry.get(), "launch:RunsCfg", 50L, () -> false); //$NON-NLS-1$

        assertEquals(DebugSessionEnd.State.TIMEOUT, outcome.state);
    }

    @Test
    public void aSuspendIsReturnedEvenWhenTheSessionLooksEnded() throws InterruptedException
    {
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.injectSuspend("launch:StopsCfg", mock(IThread.class)); //$NON-NLS-1$

        DebugSessionEnd.Outcome outcome = DebugSessionEnd.await(registry, "launch:StopsCfg", 1_000L, () -> true); //$NON-NLS-1$

        assertEquals(DebugSessionEnd.State.SUSPENDED, outcome.state);
        assertNotNull(outcome.snapshot);
    }

    @Test
    public void theEndedMarkIsDroppedWhenTheIdSuspendsAgain()
    {
        DebugSessionRegistry registry = DebugSessionRegistry.get();
        registry.markEnded("launch:AgainCfg"); //$NON-NLS-1$
        assertTrue(registry.hasEnded("launch:AgainCfg")); //$NON-NLS-1$

        registry.injectSuspend("launch:AgainCfg", mock(IThread.class)); //$NON-NLS-1$

        assertFalse(registry.hasEnded("launch:AgainCfg")); //$NON-NLS-1$
    }
}
