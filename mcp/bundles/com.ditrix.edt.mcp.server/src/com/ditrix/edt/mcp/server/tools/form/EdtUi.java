// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Short steps on the UI thread of a windowed EDT; the caller keeps the waiting off it. */
final class EdtUi
{
    private EdtUi()
    {
    }

    static <T> T call(Callable<T> step) throws Exception // NOSONAR rethrows the step's own failure
    {
        FutureTask<T> task = new FutureTask<>(step);
        if (!ReadToolExecution.dispatchRendering(task))
        {
            throw Refusals.state("Display is not available"); //$NON-NLS-1$
        }
        try
        {
            return task.get();
        }
        catch (ExecutionException e)
        {
            throw e.getCause() instanceof Exception failure ? failure : e;
        }
    }

    static void run(Runnable step) throws Exception // NOSONAR rethrows the step's own failure
    {
        call(() -> {
            step.run();
            return null;
        });
    }
}
