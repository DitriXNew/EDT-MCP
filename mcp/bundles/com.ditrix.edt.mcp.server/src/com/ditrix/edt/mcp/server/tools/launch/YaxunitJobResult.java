/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;

/** Result rendering for YAXUnit background jobs. */
final class YaxunitJobResult
{
    private YaxunitJobResult() { }

    static String renderStartResult(JobSnapshot job)
    {
        if (job.getStatus() == BackgroundJobs.Status.DONE)
        {
            return renderStoredResult(job.getResult());
        }
        if (job.getStatus() == BackgroundJobs.Status.FAILED)
        {
            return ToolResult.error("YAXUnit background job '" + job.getId() + "' failed: " //$NON-NLS-1$ //$NON-NLS-2$
                + job.getErrorMessage() + ". Inspect its progress with get_job_status, fix the " //$NON-NLS-1$
                + "reported cause, and start " + job.getOwningTool() + " again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (job.getStatus() == BackgroundJobs.Status.CANCELLED)
        {
            return LocationScrubber.scrubAnswer(BackgroundJobRenderer.render(job));
        }
        return LocationScrubber.scrubAnswer("**Pending:** YAXUnit work continues in background job `" + job.getId() //$NON-NLS-1$
            + "`. Nothing was cancelled.\n\nPoll it with `get_job_status` using " //$NON-NLS-1$
            + "`jobId=\"" + job.getId() + "\"`; do not repeat the original arguments to " //$NON-NLS-1$ //$NON-NLS-2$
            + "address this run.\n\n" + BackgroundJobRenderer.render(job)); //$NON-NLS-1$
    }

    /** The finished run's answer; its report folder lies under the temp folder and is named by its token. */
    static String renderStoredResult(Object result)
    {
        return LocationScrubber.scrubAnswer(result instanceof String ? (String)result : GsonProvider.toJson(result));
    }

    static boolean isPendingResult(String result)
    {
        return result != null && result.startsWith("**Pending:**"); //$NON-NLS-1$
    }
}
