/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/** Work that must run for an interrupted caller sees no interrupt, and the caller leaves with it. */
public class PendingInterruptTest
{
    @After
    public void clearTheInterrupt()
    {
        Thread.interrupted();
    }

    @Test
    public void theWorkRunsWithoutTheInterruptAndTheCallerKeepsIt()
    {
        Thread.currentThread().interrupt();

        assertEquals(Boolean.FALSE, PendingInterrupt.setAside(() -> Thread.currentThread().isInterrupted()));

        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void theCallerKeepsTheInterruptWhenTheWorkFails()
    {
        IllegalStateException failure = new IllegalStateException("failed"); //$NON-NLS-1$
        Thread.currentThread().interrupt();

        assertSame(failure, assertThrows(IllegalStateException.class, () -> PendingInterrupt.setAside(() -> {
            throw failure;
        })));

        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void anInterruptThatArrivesDuringTheWorkStays()
    {
        PendingInterrupt.setAside(() -> {
            Thread.currentThread().interrupt();
            return null;
        });

        assertTrue(Thread.currentThread().isInterrupted());
    }

    @Test
    public void aCallerThatWasNotInterruptedLeavesWithoutAnInterrupt()
    {
        PendingInterrupt.setAside(() -> null);

        assertFalse(Thread.currentThread().isInterrupted());
    }
}
