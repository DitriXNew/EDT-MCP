/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Shares deadline checks and cancellation tokens between conversation and tool calls. */
final class WorkmateCancellation
{
    private WorkmateCancellation()
    {
    }

    static final String CANCELLATION_TOKEN = "com.e1c.edt.ai.ICancellationToken"; //$NON-NLS-1$
    /**
     * Whether a budget is spent.
     *
     * <p>The ONE place this question is answered, and it is answered in nanoseconds:
     * {@link #remainingMillis} truncates, so a remainder under a millisecond reads as zero and
     * a caller asking "<= 0" would declare the budget gone up to a millisecond early - early
     * enough to refuse a dispatch, or cancel a tool, that still had time. Milliseconds are for
     * how LONG to wait; nanoseconds decide WHETHER there is still time.
     *
     * @param deadlineNanos the {@link System#nanoTime()} value the budget expires at
     * @return {@code true} once the deadline has been reached
     */
    static boolean budgetSpent(long deadlineNanos)
    {
        return System.nanoTime() - deadlineNanos >= 0;
    }

    /**
     * Milliseconds left of a total budget, never negative.
     *
     * @param deadlineNanos the {@link System#nanoTime()} value the budget expires at
     * @return remaining whole milliseconds
     */
    static long remainingMillis(long deadlineNanos)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    static Object createCancellationToken(Class<?> tokenClass, AtomicBoolean cancelled)
    {
        return createCancellationToken(tokenClass, cancelled, () -> false);
    }

    /**
     * A cancellation token that is ALSO cancelled once {@code expired} says the budget is gone.
     *
     * <p>A check placed before the dispatch can only ever be check-then-act: the thread may be
     * preempted between the two, and no placement fixes that. What does is making the token
     * itself deadline-aware - Workmate polls it inside its own loop, so a tool entered late,
     * or still running when the budget ends, sees the cancellation at its next check instead of
     * depending on this side of the call at all.
     *
     * @param tokenClass Workmate's cancellation-token interface
     * @param cancelled set when this side gives up waiting
     * @param expired reports whether the caller's budget is spent
     * @return the proxy to hand to Workmate
     */
    static Object createCancellationToken(Class<?> tokenClass, AtomicBoolean cancelled,
        BooleanSupplier expired)
    {
        return Proxy.newProxyInstance(tokenClass.getClassLoader(), new Class<?>[] {tokenClass},
            (proxy, method, args) -> {
                if ("isCanceled".equals(method.getName())) //$NON-NLS-1$
                {
                    return cancelled.get() || expired.getAsBoolean();
                }
                if ("toString".equals(method.getName())) //$NON-NLS-1$
                {
                    return "EDT-MCP Workmate cancellation token"; //$NON-NLS-1$
                }
                if ("hashCode".equals(method.getName())) //$NON-NLS-1$
                {
                    return System.identityHashCode(proxy);
                }
                if ("equals".equals(method.getName())) //$NON-NLS-1$
                {
                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                }
                return null;
            });
    }
}
