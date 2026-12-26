/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.JobOwner;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.SemanticJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** Read-only polling surface shared by every {@link BackgroundJobs} owner. */
public class GetJobStatusTool implements IMcpTool
{
    public static final String NAME = "get_job_status"; //$NON-NLS-1$

    private static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$
    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    private final BackgroundJobs jobs;
    private final Supplier<QueryValidationJobs> queryJobs;
    /** The registries kept apart from the shared one (search_in_code, write_module_source). */
    private final Supplier<List<BackgroundJobs>> dedicatedJobs;

    public GetJobStatusTool()
    {
        this(BackgroundJobs.shared(), QueryValidationJobs::shared, DedicatedJobRegistry::openRegistries);
    }

    GetJobStatusTool(BackgroundJobs jobs)
    {
        this(jobs, () -> null, List::of);
    }

    GetJobStatusTool(BackgroundJobs jobs, QueryValidationJobs queryJobs)
    {
        this(jobs, () -> queryJobs, List::of);
    }

    /** search_in_code keeps its jobs in a registry of its own; polling must find them too. */
    GetJobStatusTool(BackgroundJobs jobs, QueryValidationJobs queryJobs, BackgroundJobs searchJobs)
    {
        this(jobs, () -> queryJobs, () -> searchJobs == null ? List.<BackgroundJobs>of() : List.of(searchJobs));
    }

    private GetJobStatusTool(BackgroundJobs jobs, Supplier<QueryValidationJobs> queryJobs,
        Supplier<List<BackgroundJobs>> dedicatedJobs)
    {
        this.jobs = jobs;
        this.queryJobs = queryJobs;
        this.dedicatedJobs = dedicatedJobs;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Poll any background job by the jobId its owning tool returned: state, progress " //$NON-NLS-1$
            + "journal and terminal result. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_job_status')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Project owning the job (for Multi-EDT routing).")
            .stringProperty(KEY_JOB_ID,
                "Background job id returned by the tool that started the job.", true) //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS,
                "Maximum time this poll may wait for a terminal state, in seconds; defaults to " //$NON-NLS-1$
                    + AskWorkmateTool.DEFAULT_WAIT_SECONDS + " and accepts 0 to " //$NON-NLS-1$
                    + AskWorkmateTool.MAX_WAIT_SECONDS + ". Use 0 to return immediately.", 0, AskWorkmateTool.MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public boolean returnsInfobaseData(Map<String, String> params)
    {
        return JobOwner.returnsInfobaseData(jobs, params, KEY_JOB_ID);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return execute(params, ProjectLifecycle.onUiThread());
    }

    /** {@link #execute(Map)} with the thread decision given: a caller on the UI thread gets the snapshot at once. */
    String execute(Map<String, String> params, boolean onUiThread)
    {
        JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME); // Used by the proxy, ignored locally.
        String required = JsonUtils.requireArgument(params, KEY_JOB_ID,
            ". Pass the id returned by the tool that started the job."); //$NON-NLS-1$
        if (required != null)
        {
            return required;
        }

        String jobId = trimToNull(JsonUtils.extractStringArgument(params, KEY_JOB_ID));
        if (jobId == null)
        {
            return ToolResult.error("jobId must contain a non-empty background job id. Pass the " //$NON-NLS-1$
                + "id returned by the tool that started the job.").toJson(); //$NON-NLS-1$
        }

        Integer requestedWait = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            AskWorkmateTool.DEFAULT_WAIT_SECONDS, AskWorkmateTool.MAX_WAIT_SECONDS);
        if (requestedWait == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), AskWorkmateTool.DEFAULT_WAIT_SECONDS,
                AskWorkmateTool.MAX_WAIT_SECONDS);
        }

        int waitSeconds = BackgroundJobPolling.callerWait(requestedWait.intValue(), onUiThread);
        JobSnapshot snapshot = BackgroundJobPolling.poll(jobs, jobId, waitSeconds);
        var validations = queryJobs.get();
        if (snapshot == null && validations != null)
        {
            snapshot = validations.await(jobId, java.util.concurrent.TimeUnit.SECONDS.toMillis(waitSeconds));
        }
        for (BackgroundJobs dedicated : dedicatedJobs.get())
        {
            if (snapshot == null)
            {
                snapshot = BackgroundJobPolling.poll(dedicated, jobId, waitSeconds);
            }
        }
        if (snapshot == null)
        {
            try { snapshot = SemanticJobs.await(jobId, java.util.concurrent.TimeUnit.SECONDS.toMillis(waitSeconds)); }
            catch (RuntimeException e) { return ToolResult.error("Semantic job '" + jobId
                + "' is unavailable: " + PlatformFailures.describe(e) + ". Retry get_job_status for this project.").toJson(); }
        }
        if (snapshot == null)
        {
            return unknownJobError(jobId);
        }
        ExecutingToolCall.answersAboutJobOf(snapshot.getOwningTool());
        // Located in whichever registry holds it: the answer keeps what the starting call passed.
        java.util.List<String> keep = new java.util.ArrayList<>(LocationScrubber.callerValues());
        keep.addAll(snapshot.getCallerValues());
        return LocationScrubber.scrubCurrent(BackgroundJobRenderer.answer(snapshot), keep);
    }

    static String unknownJobError(String jobId)
    {
        return ToolResult.error("Unknown or expired jobId '" + jobId //$NON-NLS-1$
            + "'. The job it named may have changed the project: if it writes, check its state before " //$NON-NLS-1$
            + "starting it again. To run it again, use the tool that originally created it, then pass the new " //$NON-NLS-1$
            + "jobId to get_job_status.").toJson(); //$NON-NLS-1$
    }

    private static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
