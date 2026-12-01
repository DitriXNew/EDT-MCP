/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.concurrent.CountDownLatch;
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
        until(what, TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS), condition);
    }

    /**
     * As {@link #until(String, BooleanSupplier)}, within a bound of the caller's: shorter, where something
     * slower than it would mean the behaviour under test is broken; longer, where the end state takes that long.
     *
     * @param what what is waited for, for the failure message
     * @param timeoutMillis how long to wait
     * @param condition the end state
     * @throws AssertionError when it does not hold in time
     */
    static void until(String what, long timeoutMillis, BooleanSupplier condition) throws InterruptedException
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
            {
                throw new AssertionError("timed out waiting: " + what); //$NON-NLS-1$
            }
            Thread.sleep(POLL_MILLIS);
        }
    }

    /**
     * Waits until no notification to these backends runs or waits. A cancellation or a {@code DELETE} is queued for
     * its backend before the request that caused it is answered, and its sending ends with the backend's answer; so
     * once this returns, every one the proxy was going to send has reached its backend - the end state that proves
     * one was NOT sent.
     *
     * @param backends the backends
     */
    static void notificationsDone(Iterable<Backend> backends) throws InterruptedException
    {
        for (Backend backend : backends)
        {
            until("every notification to backend :" + backend.getPort() + " has run", //$NON-NLS-1$ //$NON-NLS-2$
                () -> backend.notificationsUnderWay() == 0);
        }
    }

    /**
     * Waits for a latch where an {@link InterruptedException} cannot be thrown on - a lambda, a fake server's handler -
     * and keeps the interrupt for the thread's owner.
     *
     * @param latch the latch
     * @param timeoutMillis how long to wait
     * @return whether the latch opened in time; {@code false} too when the thread was interrupted
     */
    static boolean quietly(CountDownLatch latch, long timeoutMillis)
    {
        try
        {
            return latch.await(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
