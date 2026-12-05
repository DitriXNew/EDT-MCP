/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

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
