// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import java.util.List;
import java.util.function.BiConsumer;

import com.ditrix.edt.mcp.server.utils.Log;
import com.ditrix.edt.mcp.server.utils.RestartEvidenceSource;

/** Generalizes the restart source's closeAfter guarantee to all independently owned resources. */
final class LifecycleCleanup
{
    /** A named cleanup action; the existing lifecycle step contract also permits checked failures. */
    record Step(String name, RestartEvidenceSource.Step<? extends Exception> action) { }

    private final BiConsumer<String, Throwable> logger;
    private Throwable failure;

    LifecycleCleanup()
    {
        this(Log::warning);
    }

    /** Logger seam: cleanup must still complete when the logging backend itself fails. */
    LifecycleCleanup(BiConsumer<String, Throwable> logger)
    {
        this.logger = logger;
    }

    void run(List<Step> steps)
    {
        for (Step step : steps)
        {
            run(step.name(), step.action());
        }
    }

    void run(String name, RestartEvidenceSource.Step<? extends Exception> action)
    {
        try
        {
            action.run();
        }
        catch (Throwable error) // NOSONAR every resource must be visited even after an Error
        {
            retain(error);
            try
            {
                logger.accept("Plugin teardown step failed: " + name, error); //$NON-NLS-1$
            }
            catch (Throwable loggingError) // NOSONAR logging cannot skip teardown or replace its failure
            {
                retain(loggingError);
            }
        }
    }

    private void retain(Throwable error)
    {
        if (failure == null) { failure = error; }
        // Two steps can throw the same instance; Throwable rejects self-suppression.
        else if (failure != error) { failure.addSuppressed(error); }
    }

    void rethrow() throws Exception
    {
        if (failure != null) { LifecycleCleanup.<Exception>throwUnchanged(failure); }
    }

    /** Preserve the exact first Throwable, including an Error or one thrown through a generic seam. */
    @SuppressWarnings("unchecked") //$NON-NLS-1$
    private static <E extends Throwable> void throwUnchanged(Throwable error) throws E
    {
        throw (E) error;
    }
}
