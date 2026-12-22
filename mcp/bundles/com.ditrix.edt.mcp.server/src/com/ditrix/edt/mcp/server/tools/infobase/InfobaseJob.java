// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;

/**
 * The background job of one infobase call: its registry, its wait and what its answers say.
 *
 * @param jobs the registry
 * @param waitSeconds the validated per-call wait
 * @param call what the answers say about the job
 * @param secrets the argument values the job's record must not keep
 */
record InfobaseJob(BackgroundJobs jobs, int waitSeconds, OperationJob.Call call, Set<String> secrets)
{
    /**
     * Runs the work as the job, with EDT's access dialog suppressed as for the call itself.
     *
     * @param work the work
     * @return the call's answer
     */
    String run(OperationJob.Work work)
    {
        // The registry keeps the argument values of the call that starts a job; a credential must not be among them.
        List<String> kept = LocationScrubber.callerValues().stream().filter(value -> !secrets.contains(value)).toList();
        try (var caller = LocationScrubber.asCaller(kept)) // NOSONAR a scope: it is only closed
        {
            return OperationJob.run(jobs, call, waitSeconds, steps -> withoutAccessDialogs(work, steps));
        }
    }

    private static String withoutAccessDialogs(OperationJob.Work work, OperationJob.Steps steps)
    {
        InfobaseAuthDialogSuppressor.markActivityStart();
        try
        {
            return steps.markUnproven(work.run(steps));
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
        }
    }
}
