/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Composes the actions that give something back - a lease, a permit, a hold - and are reached from more than one
 * path.
 */
public final class Runnables
{
    private Runnables()
    {
        // Utility class
    }

    /**
     * Makes an action run at most once, whoever calls it and however often.
     *
     * @param action the action
     * @return the same action, guarded
     */
    public static Runnable once(Runnable action)
    {
        AtomicBoolean done = new AtomicBoolean();
        return () -> {
            if (done.compareAndSet(false, true))
            {
                action.run();
            }
        };
    }

    /**
     * Like {@link #once}, for an action two threads may reach: a caller that promises the action has run by the time
     * it returns can wait, bounded, for a run another thread started.
     *
     * @param action the action
     * @return the guarded action
     */
    public static Once onceAwaitable(Runnable action)
    {
        return new Once(action);
    }

    /** An action run at most once, whose run can be awaited. */
    public static final class Once implements Runnable
    {
        private final Runnable action;
        private final AtomicBoolean claimed = new AtomicBoolean();
        private final CountDownLatch finished = new CountDownLatch(1);

        private Once(Runnable action)
        {
            this.action = action;
        }

        @Override
        public void run()
        {
            if (claimed.compareAndSet(false, true))
            {
                try
                {
                    action.run();
                }
                finally
                {
                    finished.countDown();
                }
            }
        }

        /**
         * Runs the action unless it already ran or is running, then waits up to {@code timeoutMs} for that run to
         * end. The wait is bounded, so an action that waits for this caller cannot deadlock it.
         *
         * @param timeoutMs the most to wait; {@code 0} or less does not wait
         * @return whether the run has ended
         */
        public boolean runAndAwait(long timeoutMs)
        {
            run();
            try
            {
                return finished.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return finished.getCount() == 0L;
            }
        }
    }

    /**
     * Gives two things back in turn: the second even when giving back the first fails, so a lease that fails to
     * close does not keep what is given back after it.
     *
     * @param first gives back the first
     * @param then gives back the second
     * @return both, in that order
     */
    public static Runnable inOrder(Runnable first, Runnable then)
    {
        return () -> {
            try
            {
                first.run();
            }
            finally
            {
                then.run();
            }
        };
    }
}
