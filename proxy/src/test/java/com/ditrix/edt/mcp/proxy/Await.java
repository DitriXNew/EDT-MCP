/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The tests' one way to wait for something another thread does: poll for an END STATE, for a bounded time. A
 * boundary inside a lifecycle - "the handshake is under way", "the call is held at the backend" - is not polled
 * for but latched (see {@code FakeBackend.RequestGate}).
 */
final class Await
{
    private static final long TIMEOUT_SECONDS = 10;
    private static final long POLL_MILLIS = 10;

    private Await()
    {
        // Utility class
    }

    /**
     * Waits until {@code condition} holds.
     *
     * @param what what is waited for, for the failure message
     * @param condition the end state
     * @throws AssertionError when it does not hold within {@value #TIMEOUT_SECONDS} s
     */
    static void until(String what, BooleanSupplier condition) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                throw new AssertionError("timed out waiting: " + what); //$NON-NLS-1$
            }
            Thread.sleep(POLL_MILLIS);
        }
    }
}
