/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.nio.file.Path;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Renders the result of a completed or still-running clone. */
final class GitCloneResult
{
    private GitCloneResult()
    {
    }

    /**
     * The answer of a clone call: the clone's own result when its job ended within the wait, else the
     * job to poll.
     */
    static String renderClone(BackgroundJobs.JobSnapshot latest, String jobId, String outcome,
        String safeCommand, Path directory)
    {
        if (latest == null)
        {
            return ToolResult.error("The clone job '" + jobId + "' expired before this call could read it. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Check '" + directory + "' before cloning again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BackgroundJobs.Status status = latest.getStatus();
        if (status == BackgroundJobs.Status.RUNNING)
        {
            return ToolResult.success().put(GitCommand.KEY_JOB_ID, jobId).put(GitCommand.KEY_STATUS, status.value())
                .put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_DIRECTORY, directory.toString())
                .put(GitCommand.KEY_NEXT_STEP, "The clone runs in the background (up to " + GitClone.CLONE_TIMEOUT_SECONDS / 60 //$NON-NLS-1$
                    + " minutes). Poll get_job_status with this jobId until it ends; do not call clone again " //$NON-NLS-1$
                    + "- the directory is held until then. cancel_job stops it, kills git and removes the " //$NON-NLS-1$
                    + "partial clone.") //$NON-NLS-1$
                .toJson();
        }
        // A cancel stopped by the clone's own handler carries its rollback report as the job's result.
        String report = status == BackgroundJobs.Status.CANCELLED && latest.getResult() instanceof String
            ? (String)latest.getResult() : outcome;
        if (report != null && status != BackgroundJobs.Status.RUNNING)
        {
            JsonObject result = JsonParser.parseString(report).getAsJsonObject();
            result.addProperty(GitCommand.KEY_JOB_ID, jobId);
            result.addProperty(GitCommand.KEY_STATUS, status.value());
            return GsonProvider.toJson(result);
        }
        String reason = latest.getErrorMessage() != null ? latest.getErrorMessage()
            : "The clone job ended as '" + status.value() + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(reason).put(GitCommand.KEY_JOB_ID, jobId).put(GitCommand.KEY_STATUS, status.value())
            .put(GitCommand.KEY_COMMAND, safeCommand).put(GitCommand.KEY_DIRECTORY, directory.toString()).toJson();
    }

    /** What a successful clone leaves to the caller: the repository is on disk only. */
    static String cloneNextStep(Path directory)
    {
        return "The repository is cloned to '" + directory + "' - on disk only: EDT does not see it, and this " //$NON-NLS-1$ //$NON-NLS-2$
            + "tool imports nothing. If it holds EDT projects (folders with a '.project' file), import them in " //$NON-NLS-1$
            + "EDT with File -> Import -> Git -> Projects from Git -> Existing local repository (or General -> " //$NON-NLS-1$
            + "Existing Projects into Workspace); for a Designer XML dump use import_configuration_from_xml. " //$NON-NLS-1$
            + "Then run git commands for an imported project with its projectName."; //$NON-NLS-1$
    }
}
