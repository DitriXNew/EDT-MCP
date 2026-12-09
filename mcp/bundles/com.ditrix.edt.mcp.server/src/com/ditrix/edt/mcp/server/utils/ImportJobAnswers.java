/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;

/**
 * The answer a project-import tool gives for the job it started, shared by every import that runs
 * as a background job ({@code import_project_from_file}, {@code import_configuration_from_xml}).
 */
public final class ImportJobAnswers
{
    /** The error-contract marker of a failure after the project was created. */
    public static final String MARKER_COMMITTED = "mutationCommitted"; //$NON-NLS-1$

    /** The error-contract marker of a failure after the import was entered, outcome not known. */
    public static final String MARKER_UNKNOWN = "mutationOutcomeUnknown"; //$NON-NLS-1$

    private ImportJobAnswers()
    {
        // Utility class
    }

    /**
     * @param message what is known about the job that was started
     * @return the error answer for a failure after a job exists: the import may have committed
     */
    public static ToolResult unknownOutcome(String message)
    {
        return ToolResult.errorWithUnknownMutationOutcome(message);
    }

    /**
     * @param toolName the importing tool, named in the "do not call again" advice
     * @param job the snapshot after the call's wait
     * @return the answer for this call; a failure's marker is the one the job published
     */
    public static String renderStart(String toolName, JobSnapshot job)
    {
        if (job.getStatus() == Status.DONE)
        {
            return String.valueOf(job.getResult());
        }
        if (job.getStatus() == Status.FAILED)
        {
            String message = job.getErrorMessage();
            if (MARKER_COMMITTED.equals(job.getErrorMarker()))
            {
                return ToolResult.errorAfterMutation(message).toJson();
            }
            if (MARKER_UNKNOWN.equals(job.getErrorMarker()))
            {
                return ToolResult.errorWithUnknownMutationOutcome(message).toJson();
            }
            return ToolResult.error(message).toJson();
        }
        if (job.getStatus() == Status.CANCELLED)
        {
            return BackgroundJobRenderer.render(job);
        }
        return "**Pending:** the import continues in background job `" + job.getId() //$NON-NLS-1$
            + "`. Poll it with `get_job_status` using `jobId=\"" + job.getId() //$NON-NLS-1$
            + "\"`; do not call " + toolName + " again for this project.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + BackgroundJobRenderer.render(job);
    }
}
