/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.jobs.Job;

/**
 * The tests' one way to interrupt a caller that waits for a job. The body of the job runs before the caller has come
 * back from scheduling it, and an interrupt that arrives there is dropped by the job manager; one that arrives inside
 * the wait always ends it. So the interrupt is sent only when the caller's stack shows the wait.
 */
public final class JobWaitInterrupt
{
    private static final long PATIENCE_MS = 30_000L;

    private static final String BOUNDED_WAIT = "com.ditrix.edt.mcp.server.utils.BoundedJob$Deadline"; //$NON-NLS-1$

    private JobWaitInterrupt()
    {
        // Utility class
    }

    /**
     * Interrupts the caller once it waits for its job.
     *
     * @param caller a started thread that schedules a job and waits for it
     */
    public static void interruptOnceWaiting(Thread caller) throws InterruptedException
    {
        Poller.waitUntil(caller.getName() + " waits for its job", PATIENCE_MS, () -> isWaitingForAJob(caller)); //$NON-NLS-1$
        caller.interrupt();
    }

    /**
     * {@link #interruptOnceWaiting} for a test whose own thread makes the call.
     *
     * @param caller the thread to interrupt
     * @param entered opens when the body of the job runs
     * @return the started thread that sends the interrupt; for the test to join
     */
    public static Thread interruptOnceWaiting(Thread caller, CountDownLatch entered)
    {
        Thread interrupter = new Thread(() -> {
            try
            {
                if (entered.await(PATIENCE_MS, TimeUnit.MILLISECONDS))
                {
                    interruptOnceWaiting(caller);
                }
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }, "test: interrupter"); //$NON-NLS-1$
        interrupter.setDaemon(true);
        interrupter.start();
        return interrupter;
    }

    private static boolean isWaitingForAJob(Thread caller)
    {
        return Arrays.stream(caller.getStackTrace()).anyMatch(
            frame -> BOUNDED_WAIT.equals(frame.getClassName()) && "await".equals(frame.getMethodName()) //$NON-NLS-1$
                || Job.class.getName().equals(frame.getClassName()) && "join".equals(frame.getMethodName())); //$NON-NLS-1$
    }
}
