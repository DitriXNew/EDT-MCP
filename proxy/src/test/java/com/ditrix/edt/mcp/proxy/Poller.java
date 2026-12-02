/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.Poller of the EDT plugin's tests, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The tests' one way to wait for something another thread does: poll for an end state, for a bounded time. A step
 * inside a life cycle is forced with a latch or a hook instead: polling cannot tell "not yet" from "never". The
 * multi-EDT proxy's tests hold a copy of this file, which the proxy's MirroredSourcesTest keeps identical to it, so
 * the tests of both modules wait alike.
 */
public final class Poller
{
    /** How long a test waits for what another thread does, in ms, where the test has no bound of its own. */
    public static final long PATIENCE_MS = 10_000L;

    private static final long STEP_MS = 10L;

    private Poller()
    {
        // Utility class
    }

    /**
     * Waits until the condition holds, and fails the test when it does not within {@link #PATIENCE_MS}.
     *
     * @param what what is waited for, for the failure message
     * @param condition the end state
     */
    public static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException
    {
        waitUntil(what, PATIENCE_MS, condition);
    }

    /**
     * As {@link #waitUntil(String, BooleanSupplier)}, within a bound of the caller's: shorter, where something
     * slower than it would mean the behaviour under test is broken; longer, where the end state takes that long.
     *
     * @param what what is waited for, for the failure message
     * @param millis how long to wait
     * @param condition the end state
     */
    public static void waitUntil(String what, long millis, BooleanSupplier condition) throws InterruptedException
    {
        if (!sees(condition, millis))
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

    /**
     * Waits for a latch where an {@link InterruptedException} cannot be thrown on - a lambda, a fake server's handler,
     * a tool a test holds - and keeps the interrupt for the thread's owner, for {@link #PATIENCE_MS} at most.
     *
     * @param latch the latch
     * @return whether the latch opened in time; {@code false} too when the thread was interrupted
     */
    public static boolean quietly(CountDownLatch latch)
    {
        return quietly(latch, PATIENCE_MS);
    }

    /**
     * As {@link #quietly(CountDownLatch)}, within a bound of the caller's.
     *
     * @param latch the latch
     * @param millis how long to wait
     * @return whether the latch opened in time; {@code false} too when the thread was interrupted
     */
    public static boolean quietly(CountDownLatch latch, long millis)
    {
        try
        {
            return latch.await(millis, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
