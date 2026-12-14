/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.host;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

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
     * Makes an action on a value run at most once, on the first value it is given, whoever calls it and however
     * often. A later call returns at once, without waiting for the first call's action to end; an action that
     * failed is not run again.
     *
     * @param <T> the type of the value
     * @param action the action
     * @return the same action, guarded
     */
    public static <T> Consumer<T> once(Consumer<T> action)
    {
        AtomicBoolean done = new AtomicBoolean();
        return value -> {
            if (done.compareAndSet(false, true))
            {
                action.accept(value);
            }
        };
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
