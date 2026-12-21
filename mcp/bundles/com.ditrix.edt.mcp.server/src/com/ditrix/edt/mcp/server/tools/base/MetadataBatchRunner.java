// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.HostToolCapabilities;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonObject;

/**
 * Runs an {@code apply_metadata_changes} request (#582): static check of the whole batch, then ONE background job
 * (per project, shared admission) that waits for readiness, checks the steps against the model they will leave
 * behind, asks consent once, and runs the steps in order through the delegated tools' own full pipeline. It stops at
 * the first step that is not applied; earlier steps stay applied, each atomic on its own, the batch is not. The
 * answer says what was done, which step failed and why, and which steps did not run. It lives in
 * {@code tools/base} because it calls the writers' package-private {@code executeStep}.
 */
public final class MetadataBatchRunner
{
    /** The tool's name. */
    public static final String NAME = "apply_metadata_changes"; //$NON-NLS-1$

    /** Default and largest {@code waitForReadySeconds} (per step). */
    public static final int DEFAULT_READY_SECONDS = 120;

    /** Largest {@code waitForReadySeconds}. */
    public static final int MAX_READY_SECONDS = 900;

    /** The job budget (after the readiness wait), overridable by this system property in milliseconds. */
    static final String BUDGET_PROPERTY = "edt.mcp.batch.timeoutMs"; //$NON-NLS-1$

    static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$
    static final String KEY_EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$
    static final String KEY_OPERATIONS = "operations"; //$NON-NLS-1$
    static final String KEY_REASON = "reason"; //$NON-NLS-1$
    static final String KEY_SUCCESS = "success"; //$NON-NLS-1$
    static final String KEY_RESULT = "result"; //$NON-NLS-1$
    static final String KEY_STATUS = "status"; //$NON-NLS-1$
    static final String KEY_PERSISTENCE = "persistenceState"; //$NON-NLS-1$

    /** Output key: the background job's id. */
    public static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    private MetadataBatchRunner()
    {
    }

    /** Reads the model once for the virtual-state check: the work gets a lookup (TRUE, FALSE, or null = cannot tell). */
    interface ModelReader
    {
        <T> T read(String projectName, Function<MetadataBatchVirtualState.ModelLookup, T> work);
    }

    /** Runs one step through its tool's full pipeline. */
    interface StepExecutor
    {
        String execute(IMcpTool tool, Map<String, String> params, AbstractMetadataWriteTool.WriteRun run);
    }

    /** Waits for the project to become ready; the refusal, or {@code null} when ready. */
    interface ReadyWaiter
    {
        String await(IMcpTool tool, Map<String, String> params, long waitMs, BooleanSupplier cancelled);
    }

    /** Everything the runner reaches outside itself, so each can be replaced in a test. */
    record Env(Function<String, IMcpTool> tools, Predicate<String> enabled, BackgroundJobs jobs,
        BiFunction<String, ConsentPreview, ConsentDecision> consent, StepExecutor steps, ModelReader reader,
        ReadyWaiter ready)
    {
    }

    /**
     * The tool's {@code execute} in a running EDT.
     *
     * @param params the tool arguments
     * @return the JSON answer
     */
    public static String execute(Map<String, String> params)
    {
        return execute(liveEnv(), params);
    }

    static Env liveEnv()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        return new Env(registry::getTool,
            stepToolEnabled(registry::getTool, registry::isToolEnabled, HostKind::current,
                HostToolCapabilities::availableOnCurrentHost),
            BackgroundJobs.shared(),
            (tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview),
            (tool, params, run) -> ((AbstractMetadataWriteTool)tool).executeStep(params, run),
            new ModelReader()
            {
                @Override
                public <T> T read(String projectName, Function<MetadataBatchVirtualState.ModelLookup, T> work)
                {
                    return MetadataBatchModel.liveRead(registry.getTool("delete_metadata"), projectName, work); //$NON-NLS-1$
                }
            },
            (tool, params, waitMs, cancelled) -> {
                AbstractMetadataWriteTool writer = (AbstractMetadataWriteTool)tool;
                return writer.awaitReadyOrRefusal(
                    new AbstractMetadataWriteTool.WriteRun(waitMs, () -> true, cancelled, () -> null),
                    params.get(McpKeys.PROJECT_NAME), writer.lifecycleGatedProjects(params));
            });
    }

    /**
     * Whether a step may use {@code tool}: registered, switched on (a headless host serves every registered tool),
     * and available on this host (a windowed-only tool is refused under a headless host, like its direct call).
     */
    static Predicate<String> stepToolEnabled(Function<String, IMcpTool> registered, Predicate<String> switchedOn,
        Supplier<HostKind> host, Predicate<String> onThisHost)
    {
        return tool -> registered.apply(tool) != null
            && (host.get() == HostKind.HEADLESS || switchedOn.test(tool))
            && onThisHost.test(tool);
    }

    // ----- the call -----

    /**
     * The tool's {@code execute}: validates, then starts (or refuses) the job and answers.
     *
     * @param env the environment
     * @param params the tool arguments
     * @return the JSON answer
     */
    static String execute(Env env, Map<String, String> params)
    {
        return MetadataBatchRequest.validateAndSubmit(env, params);
    }

    /** What {@code cancel_job} does to a batch after its first write (DESIGN-C section 3.8). */
    static final String STOP_WARNING = "Stops before the next step; the running step finishes and stays applied."; //$NON-NLS-1$

    /**
     * The committed-work cancellation of a batch: {@code cancel_job} after the first write asks the batch to stop
     * before its next step. The running step is never interrupted (a BM transaction is not stopped halfway), so the
     * stop is reported as initiated; the job then ends cancelled with the batch's own final answer as its result.
     * {@code finalAnswer} holds that answer once the batch produced it, so a cancel landing after the batch finished
     * but before the registry completed the job still hands the answer over instead of dropping it.
     */
    static BackgroundJobs.CancellationCapability stopCapability(AtomicBoolean stop, AtomicReference<String> finalAnswer)
    {
        return BackgroundJobs.CancellationCapability.of(STOP_WARNING, () -> {
            stop.set(true);
            return BackgroundJobs.CommittedCancellation.stopInitiated(NAME + ": " + STOP_WARNING //$NON-NLS-1$
                + " get_job_status gives the batch's final answer: the applied steps and the steps left.", //$NON-NLS-1$
                finalAnswer.get());
        });
    }

    /** {@link #answer(JobSnapshot, boolean)} for a job that never handed a write to EDT. */
    static String answer(JobSnapshot latest)
    {
        return answer(latest, false);
    }

    /**
     * The answer for a job snapshot: its result when DONE or stopped by {@code cancel_job} (the same text a poller
     * gets), else failure or pending.
     */
    static String answer(JobSnapshot latest, boolean committed)
    {
        String jobId = latest.getId();
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            String error = latest.getErrorMessage();
            String failed = ToolResult.isErrorPayload(error) ? error : ToolResult.error(error).toJson();
            JsonObject json = WriteOutcome.parse(failed);
            if (json != null)
            {
                json.addProperty(KEY_JOB_ID, jobId);
                failed = json.toString();
            }
            return latest.getErrorMarker() == null ? failed : MutationMarkers.markErrorWithUnknownMutationOutcome(failed);
        case CANCELLED:
            if (latest.getResult() != null)
            {
                return String.valueOf(latest.getResult()); // the batch's own final answer, stopped between steps
            }
            if (committed)
            {
                return ToolResult.errorWithUnknownMutationOutcome(NAME + " job " + jobId + " was stopped after its " //$NON-NLS-1$ //$NON-NLS-2$
                    + "first write and left no account of its steps: the steps before the stop stay applied. " //$NON-NLS-1$
                    + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the targets with get_metadata_details " //$NON-NLS-1$
                    + "before sending any step again.").put(KEY_JOB_ID, jobId).toJson(); //$NON-NLS-1$
            }
            return ToolResult.error(NAME + " job was cancelled before the first write. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(KEY_JOB_ID, jobId).toJson();
        default:
            return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, latest.getStatus().value())
                .put(McpKeys.MESSAGE, NAME + " is running as job " + jobId //$NON-NLS-1$
                    + ": accepted, not finished - nothing is reported done yet. Poll get_job_status with this " //$NON-NLS-1$
                    + "jobId for the final answer; do not repeat the call while it runs. cancel_job before the " //$NON-NLS-1$
                    + "first write stops it with nothing written; after it, the batch stops before its next step " //$NON-NLS-1$
                    + "(the running step finishes and stays applied).") //$NON-NLS-1$
                .toJson();
        }
    }

    // ----- the job -----

    /** Test seam: the job's work for an already checked batch, with the given reporter (a write, no readiness wait). */
    static Object runForTest(Env env, MetadataChangeBatch batch, BackgroundJobs.ProgressReporter progress)
    {
        return MetadataBatchExecution.work(env, batch, false, batch.contentHash(), batch.contentHash(),
            new MetadataBatchSteps.JobRun(0L, progress, new AtomicBoolean(), new AtomicBoolean()));
    }

    /** The final answer naming its job, so an inline answer and the polled result are the same text. */
    static String withJobId(String answer, String jobId)
    {
        JsonObject json = jobId == null ? null : WriteOutcome.parse(answer);
        if (json == null)
        {
            return answer;
        }
        json.addProperty(KEY_JOB_ID, jobId);
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(json);
    }
}
