/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

/**
 * Runs what must run although its thread was interrupted: the follow-up of a committed change, a rollback, a release.
 * A bounded wait of an interrupted thread ends at once ({@link BoundedJob.Outcome#INTERRUPTED}).
 */
public final class PendingInterrupt
{
    private PendingInterrupt()
    {
        // Utility class
    }

    /**
     * Takes the interrupt pending now, runs the work and sets it again. An interrupt that arrives during the work
     * still ends the wait it meets.
     *
     * @param work the work
     * @return what the work returned
     */
    public static <T> T setAside(Supplier<T> work)
    {
        boolean interrupted = Thread.interrupted();
        try
        {
            return work.get();
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }
}
