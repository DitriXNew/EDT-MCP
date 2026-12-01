/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.fail;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The one poller of the test fragment, for an end state that another thread reaches in its own time. A step
 * inside a life cycle is forced with a latch or a hook instead: polling cannot tell "not yet" from "never".
 */
public final class Poller
{
    private static final long PATIENCE_MS = 10_000L;

    private static final long STEP_MS = 10L;

    private Poller()
    {
        // Utility class
    }

    /**
     * Waits until the condition holds, and fails the test when it does not within 10 s.
     *
     * @param what what is waited for, for the failure message
     * @param condition the end state
     */
    public static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException
    {
        if (!sees(condition, PATIENCE_MS))
        {
            fail("timed out waiting: " + what); //$NON-NLS-1$
        }
    }

    /**
     * Waits until the condition holds, for a given time at most.
     *
     * @param condition the end state
     * @param millis how long to wait for it
     * @return whether it held in time
     */
    public static boolean sees(BooleanSupplier condition, long millis) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                return false;
            }
            Thread.sleep(STEP_MS);
        }
        return true;
    }
}
