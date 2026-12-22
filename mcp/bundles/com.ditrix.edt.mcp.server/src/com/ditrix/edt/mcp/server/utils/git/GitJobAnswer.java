/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The one answer shape of the git tools' background jobs ({@code git clone}, {@code switch_git_branch},
 * {@code create_git_branch} with a checkout): a running job answers {@code success}, {@code jobId},
 * {@code status: running}, the call's own identifying fields and a {@code nextStep}; an ended job answers the
 * tool's own JSON with {@code jobId} and {@code status} added. {@code git fetch}, {@code pull},
 * {@code push} and {@code merge} share only the running shape; ended, they answer their ordinary JSON.
 */
public final class GitJobAnswer
{
    /** Output key: the background job's id. */
    public static final String KEY_JOB_ID = BackgroundJobPolling.KEY_JOB_ID;

    /** Output key: the job's status ({@code running}, {@code done}, {@code failed}, {@code cancelled}). */
    public static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key: what the caller does next. */
    public static final String KEY_NEXT_STEP = "nextStep"; //$NON-NLS-1$

    private GitJobAnswer()
    {
    }

    /**
     * The head of a running job's answer; the caller adds its identifying fields and {@link #KEY_NEXT_STEP}.
     *
     * @param jobId the job's id
     * @return {@code success}, {@code jobId} and {@code status: running}
     */
    public static ToolResult running(String jobId)
    {
        return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, BackgroundJobs.Status.RUNNING.value());
    }

    /**
     * An ended job's answer: the tool's own JSON object with the job's id and status added.
     *
     * @param json the tool's answer, a JSON object
     * @param jobId the job's id
     * @param status the job's status
     * @return the answer
     */
    public static String withJob(String json, String jobId, BackgroundJobs.Status status)
    {
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        result.addProperty(KEY_JOB_ID, jobId);
        result.addProperty(KEY_STATUS, status.value());
        return GsonProvider.toJson(result);
    }
}
