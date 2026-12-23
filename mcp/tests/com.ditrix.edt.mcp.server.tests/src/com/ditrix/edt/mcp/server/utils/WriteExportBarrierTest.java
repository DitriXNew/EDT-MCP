/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;

/** The export wait behind a committed write. */
public class WriteExportBarrierTest
{
    @Test
    public void anInterruptPendingFromBeforeDoesNotSkipTheExportOfACommittedWrite()
    {
        WriteScope scope = new WriteScope();
        scope.wrote("P"); //$NON-NLS-1$
        AtomicReference<Boolean> interruptedInTheWait = new AtomicReference<>();
        Thread.currentThread().interrupt();
        try
        {
            WriteExportBarrier.Outcome outcome = WriteExportBarrier.await(scope, 60_000L, (project, timeoutMs) -> {
                interruptedInTheWait.set(Thread.currentThread().isInterrupted());
                return DiskExportState.DRAINED;
            });

            assertTrue(outcome.drained());
            assertEquals("the wait starts without the interrupt", Boolean.FALSE, interruptedInTheWait.get()); //$NON-NLS-1$
            assertTrue("the caller keeps it", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
    }
}
