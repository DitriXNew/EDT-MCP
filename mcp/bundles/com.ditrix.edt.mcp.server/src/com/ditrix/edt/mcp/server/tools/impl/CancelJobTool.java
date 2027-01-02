/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.base.JobOwner;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.SemanticJobs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.ditrix.edt.mcp.server.utils.DedicatedJobRegistry;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** Confirm-preview cancellation surface shared by every {@link BackgroundJobs} owner. */
public class CancelJobTool implements IMcpTool
{
    public static final String NAME = "cancel_job"; //$NON-NLS-1$

    private static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$
    private static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$

    private final BackgroundJobs jobs;
    private final Supplier<QueryValidationJobs> queryJobs;
    /** The registries kept apart from the shared one (search_in_code, write_module_source). */
    private final Supplier<List<BackgroundJobs>> dedicatedJobs;

    public CancelJobTool()
    {
        this(BackgroundJobs.shared(), QueryValidationJobs::shared, DedicatedJobRegistry::openRegistries);
    }

    CancelJobTool(BackgroundJobs jobs)
    {
        this(jobs, () -> null, List::of);
    }

    CancelJobTool(BackgroundJobs jobs, QueryValidationJobs queryJobs)
    {
        this(jobs, () -> queryJobs, List::of);
    }

    /** search_in_code keeps its jobs in a registry of its own; cancellation must find them too. */
    CancelJobTool(BackgroundJobs jobs, QueryValidationJobs queryJobs, BackgroundJobs searchJobs)
    {
        this(jobs, () -> queryJobs, () -> searchJobs == null ? List.<BackgroundJobs>of() : List.of(searchJobs));
    }

    private CancelJobTool(BackgroundJobs jobs, Supplier<QueryValidationJobs> queryJobs,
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
        return "Cancel a background job by jobId. DESTRUCTIVE. Two-phase: call once WITHOUT " //$NON-NLS-1$
            + "confirm to see the owning tool, state and progress, then again with confirm=true " //$NON-NLS-1$
            + "to cancel. Cancellation is not guaranteed - a committed job whose owner declares " //$NON-NLS-1$
            + "no destructive stop stays in flight. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('cancel_job')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Project owning the job (for Multi-EDT routing).")
            .stringProperty(KEY_JOB_ID,
                "Background job id returned by the tool that started the job.", true) //$NON-NLS-1$
            .booleanProperty(KEY_CONFIRM,
                "true = request cancellation, including an owner-declared destructive stop when " //$NON-NLS-1$
                    + "available; false or omitted = preview only, with no change.") //$NON-NLS-1$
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

        var validations = queryJobs.get();
        List<BackgroundJobs> dedicated = dedicatedJobs.get();
        boolean confirm = JsonUtils.extractBooleanArgument(params, KEY_CONFIRM, false);
        if (!confirm)
        {
            return preview(jobId, validations, dedicated);
        }

        CancellationResult cancellation = cancelInRegistries(jobId, validations, dedicated);
        boolean semantic = cancellation == null;
        if (semantic)
        {
            try { cancellation = SemanticJobs.cancel(jobId); }
            catch (RuntimeException e) { return ToolResult.error("Semantic job '" + jobId
                + "' is unavailable: " + PlatformFailures.describe(e) + ". Retry get_job_status for this project.").toJson(); }
        }
        if (cancellation == null)
        {
            return unknownJobError(jobId);
        }
        return renderOutcome(cancellation, semantic);
    }

    /** The confirm=false answer: the job's state and what cancelling it would do, with no change. */
    private String preview(String jobId, QueryValidationJobs validations, List<BackgroundJobs> dedicated)
    {
        JobSnapshot snapshot = findInRegistries(jobId, validations, dedicated);
        if (snapshot == null)
        {
            try { snapshot = SemanticJobs.await(jobId, 0); }
            catch (RuntimeException e) { return ToolResult.error("Semantic job '" + jobId
                + "' is unavailable: " + PlatformFailures.describe(e) + ". Retry get_job_status for this project.").toJson(); }
        }
        if (snapshot == null)
        {
            return unknownJobError(jobId);
        }
        ExecutingToolCall.answersAboutJobOf(snapshot.getOwningTool());
        String capabilityWarning = snapshot.getCancellationPreview();
        String destructivePreview = capabilityWarning == null ? "" //$NON-NLS-1$
            : "\n\n**Destructive committed-run cancellation:** " //$NON-NLS-1$
                + capabilityWarning;
        return scrubbed("# Background job cancellation: preview\n\n" //$NON-NLS-1$
            + "No change was made. This would request cancellation of job `" + jobId //$NON-NLS-1$
            + "`, owned by `" + snapshot.getOwningTool() + "`, while its current state is `" //$NON-NLS-1$ //$NON-NLS-2$
            + snapshot.getStatus().value() + "`." + destructivePreview //$NON-NLS-1$
            + "\n\nRe-call cancel_job with the same jobId and " //$NON-NLS-1$
            + "confirm=true to act.\n\n" //$NON-NLS-1$
            + BackgroundJobRenderer.render(snapshot), snapshot);
    }

    /** The job's snapshot from the general, query-validation and dedicated registries, in that order. */
    private JobSnapshot findInRegistries(String jobId, QueryValidationJobs validations, List<BackgroundJobs> dedicated)
    {
        JobSnapshot snapshot = jobs.get(jobId);
        if (snapshot == null && validations != null)
        {
            snapshot = validations.await(jobId, 0);
        }
        for (int i = 0; snapshot == null && i < dedicated.size(); i++)
        {
            snapshot = dedicated.get(i).get(jobId);
        }
        return snapshot;
    }

    /** Cancels the job in the first of the general, query-validation and dedicated registries that knows it. */
    private CancellationResult cancelInRegistries(String jobId, QueryValidationJobs validations,
        List<BackgroundJobs> dedicated)
    {
        CancellationResult cancellation = jobs.cancel(jobId);
        if (cancellation == null && validations != null)
        {
            cancellation = validations.cancel(jobId);
        }
        for (int i = 0; cancellation == null && i < dedicated.size(); i++)
        {
            cancellation = dedicated.get(i).cancel(jobId);
        }
        return cancellation;
    }

    /** The message of a {@link CancellationOutcome#CANCELLED} outcome: still running, a semantic job, or any other job. */
    private static String cancelledMessage(JobSnapshot snapshot, boolean semantic)
    {
        if (snapshot.getStatus() == BackgroundJobs.Status.RUNNING)
        {
            return "Cancellation was requested, but the worker has not exited. Keep polling " //$NON-NLS-1$
                + "get_job_status; interruption alone does not prove the work has stopped."; //$NON-NLS-1$
        }
        if (semantic)
        {
            return "The semantic job stopped. Read the cancellation section below."; //$NON-NLS-1$
        }
        return "The job was cancelled before `" + snapshot.getOwningTool() //$NON-NLS-1$
            + "` handed its work over. No external request from this job remains to be " //$NON-NLS-1$
            + "recalled."; //$NON-NLS-1$
    }

    private static String renderOutcome(CancellationResult cancellation, boolean semantic)
    {
        JobSnapshot snapshot = cancellation.getSnapshot();
        ExecutingToolCall.answersAboutJobOf(snapshot.getOwningTool());
        CancellationOutcome outcome = cancellation.getOutcome();
        String message;
        if (outcome == CancellationOutcome.CANCELLED)
        {
            message = cancelledMessage(snapshot, semantic);
        }
        else if (outcome == CancellationOutcome.TERMINATED)
        {
            message = "The committed job was stopped through the destructive cancellation " //$NON-NLS-1$
                + "capability declared by `" + snapshot.getOwningTool() //$NON-NLS-1$
                + "`. Read the cancellation section below for the effects and any partial " //$NON-NLS-1$
                + "result. Never treat a terminated run as a clean outcome."; //$NON-NLS-1$
            if (snapshot.getResult() == null && cancellation.getDetail() != null)
            {
                // The launch may be proven stopped before the worker exits. Its result cannot be
                // published on the non-terminal job yet, but the cancellation caller must still
                // receive the owner's partial-report/no-rollback explanation immediately.
                message += "\n\n" + cancellation.getDetail(); //$NON-NLS-1$
            }
        }
        else if (outcome == CancellationOutcome.TERMINATION_REQUESTED)
        {
            message = cancellation.getDetail() != null
                ? cancellation.getDetail()
                : "The owning tool requested termination, but completion was not confirmed. " //$NON-NLS-1$
                    + "The job is cancellation-pending; continue polling it with " //$NON-NLS-1$
                    + "get_job_status until its run actually ends."; //$NON-NLS-1$
        }
        else if (outcome == CancellationOutcome.ALREADY_COMMITTED)
        {
            message = cancellation.getDetail() != null
                ? cancellation.getDetail() + " Continue polling this job with get_job_status " //$NON-NLS-1$
                    + "and do not start a duplicate job." //$NON-NLS-1$
                : "The job was NOT cancelled: `" + snapshot.getOwningTool() //$NON-NLS-1$
                    + "` had already handed the work over, so the underlying request cannot be " //$NON-NLS-1$
                    + "recalled. Continue polling this job with get_job_status and do not start a " //$NON-NLS-1$
                    + "duplicate job."; //$NON-NLS-1$
        }
        else
        {
            message = "No cancellation was performed because the job was already terminal in " //$NON-NLS-1$
                + "state `" + snapshot.getStatus().value() + "`. Start a new job with `" //$NON-NLS-1$ //$NON-NLS-2$
                + snapshot.getOwningTool() + "` only if the work must run again."; //$NON-NLS-1$
        }

        return scrubbed("# Background job cancellation: " + outcome.value() + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + message + "\n\n" + BackgroundJobRenderer.render(snapshot), snapshot); //$NON-NLS-1$
    }

    /**
     * The answer without this host's private locations, the way get_job_status hides them: a location the
     * cancelling call or the call that started the job passed in is kept as it was written.
     *
     * @param answer the rendered answer
     * @param snapshot the job the answer reports on
     * @return the answer without private locations
     */
    private static String scrubbed(String answer, JobSnapshot snapshot)
    {
        List<String> keep = new ArrayList<>(LocationScrubber.callerValues());
        keep.addAll(snapshot.getCallerValues());
        return LocationScrubber.scrubCurrent(answer, keep);
    }

    private static String unknownJobError(String jobId)
    {
        return ToolResult.error("Unknown or expired jobId '" + jobId //$NON-NLS-1$
            + "'. The job it named may have changed the project: if it writes, check its state before " //$NON-NLS-1$
            + "starting it again. To run it again, use the tool that originally created it, then pass the new " //$NON-NLS-1$
            + "jobId to cancel_job.").toJson(); //$NON-NLS-1$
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
