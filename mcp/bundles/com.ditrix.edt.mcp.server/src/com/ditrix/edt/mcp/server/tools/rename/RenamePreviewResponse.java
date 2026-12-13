/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** Renders a preview job snapshot or explains why a preview cannot start. */
final class RenamePreviewResponse
{
    private RenamePreviewResponse()
    {
    }

    static String previewLimitRefusal(int orphaned)
    {
        String text = RenamePreviewJobs.MAX_RUNNING_PREVIEWS + " other rename previews are already running, the limit " //$NON-NLS-1$
            + "for rename previews. "; //$NON-NLS-1$
        if (orphaned == 0)
        {
            return text + "Poll them with get_job_status and retry when one finishes."; //$NON-NLS-1$
        }
        return text + orphaned + " of them already ended (a timeout or cancel_job), but EDT's own " //$NON-NLS-1$
            + "refactoring pass for " + (orphaned == 1 ? "it" : "them") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " is still running in the background: our part stopped, EDT's pass cannot be " //$NON-NLS-1$
            + "interrupted, so such a place is freed only when that pass returns. Nothing was " //$NON-NLS-1$
            + "renamed. Retry shortly; get_job_status shows the state of the others."; //$NON-NLS-1$
    }

    static String orphanedPreviewRefusal(String objectFqn, String newName, String jobId)
    {
        return "A previous preview of '" + objectFqn + "' -> '" + newName + "' (job '" + jobId //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "') already ended (a timeout or cancel_job), but EDT's own refactoring pass for it " //$NON-NLS-1$
            + "is still running in the background: our part stopped, EDT's pass cannot be " //$NON-NLS-1$
            + "interrupted. A new preview of the same rename is not started beside it, whatever its " //$NON-NLS-1$
            + "timeout. Nothing was renamed. Retry shortly; this refusal stops once that pass " //$NON-NLS-1$
            + "returns."; //$NON-NLS-1$
    }

    static String renderSnapshot(JobSnapshot job, String objectFqn, String newName)
    {
        switch (job.getStatus())
        {
        case DONE:
            return (String)job.getResult();
        case FAILED:
            return ToolResult.error(job.getErrorMessage()).toJson();
        case RUNNING:
            return "**Pending:** the preview of '" + objectFqn + "' -> '" + newName //$NON-NLS-1$ //$NON-NLS-2$
                + "' continues in background job `" + job.getId() //$NON-NLS-1$
                + "`. Nothing was or will be renamed by it. Poll `get_job_status` with " //$NON-NLS-1$
                + "`jobId=\"" + job.getId() + "\"`; its Result is the preview - take contentHash " //$NON-NLS-1$ //$NON-NLS-2$
                + "and the '#' indices from there, then call rename_metadata_object again with " //$NON-NLS-1$
                + "confirm=true (a synchronous call bounded by timeout).\n\n" //$NON-NLS-1$
                + BackgroundJobRenderer.render(job);
        default:
            return BackgroundJobRenderer.render(job);
        }
    }
}
