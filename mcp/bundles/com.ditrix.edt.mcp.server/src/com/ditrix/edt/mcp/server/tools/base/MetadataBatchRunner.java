// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.BatchConsentGrant;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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

    private static final long DEFAULT_BUDGET_MS = 30L * 60_000L;

    private static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String KEY_EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$
    private static final String KEY_OPERATIONS = "operations"; //$NON-NLS-1$
    private static final String KEY_REASON = "reason"; //$NON-NLS-1$
    private static final String KEY_SUCCESS = "success"; //$NON-NLS-1$
    private static final String KEY_RESULT = "result"; //$NON-NLS-1$
    private static final String KEY_STATUS = "status"; //$NON-NLS-1$
    private static final String KEY_PERSISTENCE = "persistenceState"; //$NON-NLS-1$

    /** Output key: the background job's id. */
    public static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    private MetadataBatchRunner()
    {
    }

    /** Reads the model once for the virtual-state check: the work gets a lookup (TRUE, FALSE, or null = cannot tell). */
    interface ModelReader
    {
        <T> T read(String projectName, Function<Function<String, Boolean>, T> work);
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
            tool -> registry.getTool(tool) != null
                && (HostKind.current() == HostKind.HEADLESS || registry.isToolEnabled(tool)),
            BackgroundJobs.shared(),
            (tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview),
            (tool, params, run) -> ((AbstractMetadataWriteTool)tool).executeStep(params, run),
            new ModelReader()
            {
                @Override
                public <T> T read(String projectName, Function<Function<String, Boolean>, T> work)
                {
                    return liveRead(registry.getTool("delete_metadata"), projectName, work); //$NON-NLS-1$
                }
            },
            (tool, params, waitMs, cancelled) -> {
                AbstractMetadataWriteTool writer = (AbstractMetadataWriteTool)tool;
                return writer.awaitReadyOrRefusal(
                    new AbstractMetadataWriteTool.WriteRun(waitMs, () -> true, cancelled, () -> null),
                    params.get(McpKeys.PROJECT_NAME), writer.lifecycleGatedProjects(params));
            });
    }

    private static <T> T liveRead(IMcpTool tool, String projectName, Function<Function<String, Boolean>, T> work)
    {
        AbstractMetadataWriteTool writer = (AbstractMetadataWriteTool)tool;
        AbstractMetadataWriteTool.ProjectContext ctx = writer.resolveProjectAndScope(projectName);
        if (ctx.hasError())
        {
            throw new IllegalStateException(MetadataChangeBatch.messageOf(ctx.error));
        }
        return AbstractMetadataWriteTool.readPreparation(ctx.project, () -> {
            MetadataScope scope = AbstractMetadataWriteTool.preparationScope(ctx);
            return work.apply(fqn -> modelHas(scope, fqn));
        });
    }

    /** Whether the model holds the address; {@code null} for an address this lookup cannot judge (form members). */
    private static Boolean modelHas(MetadataScope scope, String fqn)
    {
        String[] segments = fqn.split("\\.", -1); //$NON-NLS-1$
        for (int i = 2; i < segments.length; i += 2)
        {
            if ("Form".equalsIgnoreCase(segments[i])) //$NON-NLS-1$
            {
                return null;
            }
        }
        try
        {
            return Boolean.valueOf(MetadataNodeResolver.resolveExisting(scope, fqn) != null);
        }
        catch (RuntimeException e)
        {
            return null;
        }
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
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isBlank())
        {
            return ToolResult.error("projectName is required. " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        Integer ready = readySeconds(params);
        if (ready == null)
        {
            return ToolResult.error(WriteReadinessWait.invalidMessage(params, MAX_READY_SECONDS) + " " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, WriteReadinessWait.KEY_WAIT_SECONDS,
            WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return ToolResult.error(WriteReadinessWait.KEY_WAIT_SECONDS + " must be an integer from 0 to " //$NON-NLS-1$
                + WriteReadinessWait.MAX_WAIT_SECONDS + ". " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$
        }
        String confirm = params.get(KEY_CONFIRM);
        if (confirm != null && !"true".equalsIgnoreCase(confirm) && !"false".equalsIgnoreCase(confirm)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("confirm must be true or false, but was '" + confirm + "'. " + McpConstants.NOTHING_RAN).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        MetadataChangeBatch batch = MetadataChangeBatch.parse(projectName, params.get(KEY_OPERATIONS), env.tools(),
            env.enabled());
        if (!batch.errors().isEmpty())
        {
            return invalidBatch(batch, batch.errors());
        }
        Boolean confirmed = confirm == null ? null : Boolean.valueOf(confirm.toLowerCase(Locale.ROOT));
        boolean preview = Boolean.FALSE.equals(confirmed) || confirmed == null && batch.hasDelete();
        String hash = batch.contentHash();
        String expected = params.get(KEY_EXPECTED_HASH);
        if (!preview && (batch.hasDelete() && expected == null || expected != null && !expected.equals(hash)))
        {
            return hashMismatch(batch, expected, hash);
        }
        return submit(env, params, batch, preview, hash, ready.intValue(), waitSeconds.intValue());
    }

    private static Integer readySeconds(Map<String, String> params)
    {
        try
        {
            return Integer.valueOf(JsonUtils.extractStrictInt(params, WriteReadinessWait.KEY, DEFAULT_READY_SECONDS, 0,
                MAX_READY_SECONDS));
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    private static String submit(Env env, Map<String, String> params, MetadataChangeBatch batch, boolean preview,
        String hash, int readySeconds, int waitSeconds)
    {
        String projectName = batch.projectName();
        long readyMs = readySeconds * 1000L;
        long budgetMs = readyMs + Long.getLong(BUDGET_PROPERTY, DEFAULT_BUDGET_MS);
        String accepted = NAME + " accepted: " + batch.steps().size() + " step(s) on project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
            + "' (" + (preview ? "preview" : "write") + ")."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String beforeCommit = stopped(batch, "notReady", "The batch job ran out of its budget before the first " //$NON-NLS-1$ //$NON-NLS-2$
            + "write. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE); //$NON-NLS-1$
        TimeoutMessages messages = new TimeoutMessages(beforeCommit, "The batch job ran out of its budget after the " //$NON-NLS-1$
            + "first write; it stops before the next step and reports what was done. Poll get_job_status."); //$NON-NLS-1$
        BackgroundJobAdmission admission = new BackgroundJobAdmission(env.jobs(), NAME, accepted, budgetMs, messages);
        try
        {
            BackgroundJobAdmission.Submission submission = admission.startProject(projectName, null,
                progress -> run(env, params, batch, preview, hash, readyMs, progress));
            if (!submission.admitted())
            {
                return MetadataWriteJobs.busy(NAME, "project '" + projectName + "' is held by another job", //$NON-NLS-1$ //$NON-NLS-2$
                    submission.job());
            }
            String jobId = submission.job().getId();
            JobSnapshot latest = admission.await(jobId, waitSeconds);
            if (latest == null)
            {
                return ToolResult.errorWithUnknownMutationOutcome(NAME + " job " + jobId + " is no longer available. " //$NON-NLS-1$ //$NON-NLS-2$
                    + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the targets before retrying.") //$NON-NLS-1$
                    .put(KEY_JOB_ID, jobId).toJson();
            }
            return answer(latest);
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, NAME,
                PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
    }

    /** The answer for a job snapshot: its result when DONE (the same text a poller gets), else failure or pending. */
    static String answer(JobSnapshot latest)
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
            return latest.getErrorMarker() == null ? failed : ToolResult.markErrorWithUnknownMutationOutcome(failed);
        case CANCELLED:
            return ToolResult.error(NAME + " job was cancelled before the first write. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(KEY_JOB_ID, jobId).toJson();
        default:
            return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, latest.getStatus().value())
                .put(McpKeys.MESSAGE, NAME + " is running as job " + jobId //$NON-NLS-1$
                    + ": accepted, not finished - nothing is reported done yet. Poll get_job_status with this " //$NON-NLS-1$
                    + "jobId for the final answer; do not repeat the call while it runs. cancel_job stops it " //$NON-NLS-1$
                    + "before the first write.") //$NON-NLS-1$
                .toJson();
        }
    }

    // ----- the job -----

    /** Test seam: the job's work for an already checked batch, with the given reporter (a write, no readiness wait). */
    static Object runForTest(Env env, MetadataChangeBatch batch, BackgroundJobs.ProgressReporter progress)
    {
        return work(env, batch, false, batch.contentHash(), 0L, progress, new AtomicBoolean());
    }

    private static Object run(Env env, Map<String, String> params, MetadataChangeBatch batch, boolean preview,
        String hash, long readyMs, BackgroundJobs.ProgressReporter progress) throws BackgroundJobs.MarkedFailure
    {
        AtomicBoolean committed = new AtomicBoolean();
        try
        {
            return work(env, batch, preview, hash, readyMs, progress, committed);
        }
        catch (RuntimeException | Error e)
        {
            if (e instanceof VirtualMachineError)
            {
                throw (VirtualMachineError)e;
            }
            if (!committed.get())
            {
                throw new BackgroundJobs.MarkedFailure(ToolResult.error(NAME + " failed before the first write: " //$NON-NLS-1$
                    + PlatformFailures.describe(e) + ". " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), null); //$NON-NLS-1$
            }
            Activator.logError(NAME + " job failed after the first write", e); //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(ToolResult.errorWithUnknownMutationOutcome(NAME
                + " failed after a write was handed to EDT: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the targets before retrying.").toJson(), //$NON-NLS-1$
                ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
        }
    }

    private static String work(Env env, MetadataChangeBatch batch, boolean preview, String hash, long readyMs,
        BackgroundJobs.ProgressReporter progress, AtomicBoolean committed)
    {
        List<MetadataChangeBatch.Step> steps = batch.steps();
        AtomicBoolean stop = new AtomicBoolean();
        BooleanSupplier cancelled = () -> committed.get()
            ? stop.get() || progress.remainingMillis() <= 0L
            : progress.isCancellationRequested() || progress.remainingMillis() <= 0L;
        MetadataChangeBatch.Step first = steps.get(0);
        Map<String, String> firstParams = stepParams(batch, first, false);
        if (readyMs > 0L)
        {
            String notReady = env.ready().await(env.tools().apply(first.toolName()), firstParams, readyMs, cancelled);
            if (notReady != null)
            {
                return stopped(batch, "notReady", MetadataChangeBatch.messageOf(notReady));
            }
        }
        Set<Integer> createdEarlier = new LinkedHashSet<>();
        List<Map<String, Object>> problems;
        try
        {
            problems = env.reader().read(batch.projectName(), lookup -> virtualProblems(batch, lookup, createdEarlier));
        }
        catch (IllegalStateException | IllegalArgumentException e)
        {
            return stopped(batch, "notReady", "The project's model could not be read, so the batch was not " //$NON-NLS-1$ //$NON-NLS-2$
                + "checked: " + e.getMessage() + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!problems.isEmpty())
        {
            return invalidBatch(batch, problems);
        }
        if (preview)
        {
            return previewAnswer(env, batch, hash, createdEarlier, cancelled);
        }
        if (batch.hasDelete())
        {
            ConsentDecision decision = env.consent().apply(NAME, consentPreview(batch));
            if (decision != ConsentDecision.ALLOW)
            {
                return stopped(batch, "consentDenied", DestructiveConsentGate.consentDeniedMessage(decision, NAME) //$NON-NLS-1$
                    + " " + McpConstants.NOTHING_RAN); //$NON-NLS-1$
            }
        }
        return runSteps(env, batch, hash, readyMs, progress, committed, stop, cancelled);
    }

    private static String runSteps(Env env, MetadataChangeBatch batch, String hash, long readyMs,
        BackgroundJobs.ProgressReporter progress, AtomicBoolean committed, AtomicBoolean stop,
        BooleanSupplier cancelled)
    {
        String batchId = UUID.randomUUID().toString().substring(0, 8);
        List<MetadataChangeBatch.Step> steps = batch.steps();
        List<Map<String, Object>> entries = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        BatchStop failure = null;
        int next = 0;
        for (; next < steps.size(); next++)
        {
            MetadataChangeBatch.Step step = steps.get(next);
            if (committed.get() && cancelled.getAsBoolean())
            {
                stop.set(true);
                failure = new BatchStop("stoppedBetweenSteps", null, "The batch ended before step " + step.index() //$NON-NLS-1$ //$NON-NLS-2$
                    + " (cancelled or out of its job budget). Steps before it stay applied."); //$NON-NLS-1$
                break;
            }
            BatchConsentGrant grant = batch.hasDelete() && !"create_metadata".equals(step.toolName()) //$NON-NLS-1$
                ? new BatchConsentGrant(batchId, hash, step.toolName()) : null;
            AbstractMetadataWriteTool.WriteRun run = new AbstractMetadataWriteTool.WriteRun(readyMs,
                () -> beforeHandOff(progress, committed, stop, cancelled), cancelled, progress::retainSlot, grant);
            String answer;
            try
            {
                answer = env.steps().execute(env.tools().apply(step.toolName()), stepParams(batch, step, true), run);
            }
            catch (RuntimeException e)
            {
                Activator.logError(NAME + " step " + step.index() + " threw", e); //$NON-NLS-1$ //$NON-NLS-2$
                answer = ToolResult.errorWithUnknownMutationOutcome(step.toolName() + " failed: " //$NON-NLS-1$
                    + PlatformFailures.describe(e) + ". " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL).toJson(); //$NON-NLS-1$
            }
            WriteOutcome.Kind kind = WriteOutcome.classify(answer);
            entries.add(entry(step, statusOf(kind), answer));
            if (kind == WriteOutcome.Kind.APPLIED)
            {
                completed.add(step.index());
                progress.add("Step " + step.index() + " (" + step.action() + ") applied."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                continue;
            }
            failure = new BatchStop(reasonOf(kind, answer, stop.get()), kind, MetadataChangeBatch.messageOf(answer));
            next++;
            break;
        }
        return terminal(batch, entries, completed, failure, steps.subList(Math.min(next, steps.size()), steps.size()));
    }

    private static boolean beforeHandOff(BackgroundJobs.ProgressReporter progress, AtomicBoolean committed,
        AtomicBoolean stop, BooleanSupplier cancelled)
    {
        if (!committed.get())
        {
            boolean go = progress.tryCommit();
            committed.set(go);
            if (go)
            {
                progress.add("Project ready; the first write was handed to EDT."); //$NON-NLS-1$
            }
            return go;
        }
        if (cancelled.getAsBoolean())
        {
            stop.set(true);
            return false;
        }
        return true;
    }

    /** Why the batch stopped, and what the failed step's answer proved ({@code null}: stopped between steps). */
    private record BatchStop(String reason, WriteOutcome.Kind kind, String message)
    {
    }

    private static String reasonOf(WriteOutcome.Kind kind, String answer, boolean stopped)
    {
        if (kind == WriteOutcome.Kind.APPLIED_NOT_PERSISTED)
        {
            return "persistenceIncomplete"; //$NON-NLS-1$
        }
        if (kind == WriteOutcome.Kind.OUTCOME_UNKNOWN)
        {
            return "stepOutcomeUnknown"; //$NON-NLS-1$
        }
        if (stopped)
        {
            return "stoppedBetweenSteps"; //$NON-NLS-1$
        }
        return answer.contains("is still not ready") ? "notReady" : "stepFailed"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String statusOf(WriteOutcome.Kind kind)
    {
        switch (kind)
        {
        case APPLIED:
            return "applied"; //$NON-NLS-1$
        case APPLIED_NOT_PERSISTED:
            return "appliedNotPersisted"; //$NON-NLS-1$
        case OUTCOME_UNKNOWN:
            return "outcomeUnknown"; //$NON-NLS-1$
        default:
            return "failed"; //$NON-NLS-1$
        }
    }

    private static Map<String, String> stepParams(MetadataChangeBatch batch, MetadataChangeBatch.Step step,
        boolean write)
    {
        Map<String, String> params = new LinkedHashMap<>(step.arguments());
        params.put(McpKeys.PROJECT_NAME, batch.projectName());
        if (write && MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
        {
            params.put(KEY_CONFIRM, "true"); //$NON-NLS-1$
        }
        return params;
    }

    // ----- the virtual-state check -----

    private static List<Map<String, Object>> virtualProblems(MetadataChangeBatch batch,
        Function<String, Boolean> lookup, Set<Integer> deleteOfCreated)
    {
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(lookup);
        List<Map<String, Object>> problems = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            boolean yo = !"false".equalsIgnoreCase(step.arguments().get("normalizeYo")); //$NON-NLS-1$ //$NON-NLS-2$
            for (String target : step.targets())
            {
                String fqn = MetadataDeleteBatch.canonicalFqn(target);
                MetadataBatchVirtualState.Problem problem;
                switch (step.action())
                {
                case MetadataChangeBatch.ACTION_CREATE:
                    problem = state.create(step.index(), fqn, yo);
                    break;
                case MetadataChangeBatch.ACTION_MODIFY:
                    problem = state.modify(step.index(), fqn, yo);
                    break;
                default:
                    if (state.createdByStep(fqn) != null)
                    {
                        deleteOfCreated.add(step.index());
                    }
                    problem = state.delete(step.index(), fqn);
                    break;
                }
                if (problem != null)
                {
                    problems.add(MetadataChangeBatch.error(step.index(), problem.reason(), problem.message()));
                }
            }
        }
        return problems;
    }

    // ----- answers -----

    private static List<Integer> allIndexes(MetadataChangeBatch batch, int from)
    {
        List<Integer> indexes = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (step.index() >= from)
            {
                indexes.add(step.index());
            }
        }
        return indexes;
    }

    private static Map<String, Object> entry(MetadataChangeBatch.Step step, String status, String answer)
    {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", step.index()); //$NON-NLS-1$
        entry.put(McpKeys.ACTION, step.action());
        entry.put("fqn", step.fqn()); //$NON-NLS-1$
        entry.put(KEY_STATUS, status);
        if (answer != null)
        {
            entry.put(KEY_RESULT, parseOrText(answer));
        }
        return entry;
    }

    private static JsonElement parseOrText(String answer)
    {
        try
        {
            return JsonParser.parseString(answer);
        }
        catch (RuntimeException e)
        {
            return new com.google.gson.JsonPrimitive(answer);
        }
    }

    private static Map<String, Object> failedStep(MetadataChangeBatch.Step step, String reason, String message)
    {
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("index", step.index()); //$NON-NLS-1$
        failed.put(McpKeys.ACTION, step.action());
        failed.put("fqn", step.fqn()); //$NON-NLS-1$
        failed.put(KEY_REASON, reason);
        failed.put("message", message); //$NON-NLS-1$
        return failed;
    }

    private static Map<String, Object> retry(boolean safe, String instruction, List<JsonObject> remaining)
    {
        Map<String, Object> retry = new LinkedHashMap<>(MetadataDeleteBatch.retry(safe, instruction));
        if (remaining != null)
        {
            retry.put("remainingOperations", remaining); //$NON-NLS-1$
        }
        return retry;
    }

    /** The refusal of a batch whose static or virtual check found errors: nothing was written. */
    static String invalidBatch(MetadataChangeBatch batch, List<Map<String, Object>> errors)
    {
        Map<String, Object> first = errors.get(0);
        int index = (Integer)first.get("operationIndex"); //$NON-NLS-1$
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(KEY_SUCCESS, false);
        out.put(KEY_REASON, "invalidBatch"); //$NON-NLS-1$
        out.put(ToolResult.KEY_ERROR, "The batch was refused before anything was written: " + errors.size() //$NON-NLS-1$
            + " error(s). Correct all listed errors and send the batch again."); //$NON-NLS-1$
        out.put("errors", errors); //$NON-NLS-1$
        MetadataChangeBatch.Step step = index >= 0 && index < batch.steps().size() ? batch.steps().get(index) : null;
        if (step == null)
        {
            for (MetadataChangeBatch.Step candidate : batch.steps())
            {
                if (candidate.index() == index)
                {
                    step = candidate;
                }
            }
        }
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("index", index); //$NON-NLS-1$
        failed.put(McpKeys.ACTION, step == null ? null : step.action());
        failed.put("fqn", step == null ? null : step.fqn()); //$NON-NLS-1$
        failed.put(KEY_REASON, first.get(KEY_REASON));
        failed.put("message", first.get(ToolResult.KEY_ERROR)); //$NON-NLS-1$
        out.put("failedStep", failed); //$NON-NLS-1$
        out.put("completedSteps", List.of()); //$NON-NLS-1$
        out.put("notExecutedSteps", allIndexes(batch, 0)); //$NON-NLS-1$
        out.put(KEY_PERSISTENCE, "unchanged"); //$NON-NLS-1$
        out.put("retry", MetadataDeleteBatch.retry(true, "Correct all listed errors and send the batch again.")); //$NON-NLS-1$ //$NON-NLS-2$
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    private static String hashMismatch(MetadataChangeBatch batch, String expected, String hash)
    {
        String message = expected == null
            ? "A batch with a delete step needs confirm=true AND expectedHash from its preview. Call without confirm " //$NON-NLS-1$
                + "to get the preview and its contentHash."  //$NON-NLS-1$
            : "expectedHash does not match these operations (they changed since the preview). Preview again."; //$NON-NLS-1$
        return stopped(batch, "hashMismatch", message + " " + McpConstants.NOTHING_RAN); //$NON-NLS-1$
    }

    /** A terminal answer in which no step was run. */
    private static String stopped(MetadataChangeBatch batch, String reason, String message)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(KEY_SUCCESS, false);
        out.put(McpKeys.ACTION, "stopped"); //$NON-NLS-1$
        out.put(KEY_REASON, reason);
        out.put(ToolResult.KEY_ERROR, message);
        out.put("stepCount", batch.steps().size()); //$NON-NLS-1$
        out.put("completedSteps", List.of()); //$NON-NLS-1$
        out.put("notExecutedSteps", allIndexes(batch, 0)); //$NON-NLS-1$
        out.put(KEY_PERSISTENCE, "unchanged"); //$NON-NLS-1$
        List<JsonObject> remaining = new ArrayList<>();
        batch.steps().forEach(step -> remaining.add(step.sent()));
        out.put("retry", retry(true, McpConstants.NOTHING_RAN + " Send the batch again once the cause is fixed.", //$NON-NLS-1$
            remaining));
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    private static String terminal(MetadataChangeBatch batch, List<Map<String, Object>> entries,
        List<Integer> completed, BatchStop failure, List<MetadataChangeBatch.Step> rest)
    {
        List<MetadataChangeBatch.Step> steps = batch.steps();
        Map<String, Object> out = new LinkedHashMap<>();
        boolean ok = failure == null;
        out.put(KEY_SUCCESS, ok);
        out.put(McpKeys.ACTION, ok ? "executed" : "stopped"); //$NON-NLS-1$ //$NON-NLS-2$
        out.put(McpKeys.PROJECT_NAME, batch.projectName());
        out.put("stepCount", steps.size()); //$NON-NLS-1$
        out.put("completedSteps", completed); //$NON-NLS-1$
        List<Integer> notExecuted = new ArrayList<>();
        List<JsonObject> remaining = new ArrayList<>();
        boolean uncertain = failure != null && failure.kind != null && failure.kind != WriteOutcome.Kind.NOT_APPLIED;
        MetadataChangeBatch.Step failedStep = null;
        if (failure != null && failure.kind != null)
        {
            failedStep = steps.get(entries.size() - 1);
        }
        if (failedStep != null && !uncertain)
        {
            remaining.add(failedStep.sent());
        }
        for (MetadataChangeBatch.Step step : rest)
        {
            notExecuted.add(step.index());
            remaining.add(step.sent());
            entries.add(entry(step, "notExecuted", null)); //$NON-NLS-1$
        }
        out.put("outcomeUnknownSteps", uncertain && failure.kind == WriteOutcome.Kind.OUTCOME_UNKNOWN //$NON-NLS-1$
            ? List.of(failedStep.index()) : List.of());
        out.put("notExecutedSteps", notExecuted); //$NON-NLS-1$
        out.put("steps", entries); //$NON-NLS-1$
        String persistence = persistence(entries, failure);
        out.put(KEY_PERSISTENCE, persistence);
        out.put("writtenProjects", written(entries)); //$NON-NLS-1$
        if (ok)
        {
            out.put(McpKeys.MESSAGE, "All " + steps.size() + " step(s) were applied."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            if (failedStep != null)
            {
                out.put("failedStep", failedStep(failedStep, failure.reason, failure.message)); //$NON-NLS-1$
            }
            out.put(KEY_REASON, failure.reason);
            out.put(ToolResult.KEY_ERROR, summary(completed, failedStep, failure, notExecuted));
            out.put("retry", retry(!uncertain, retryInstruction(completed, failedStep, uncertain, failure), remaining)); //$NON-NLS-1$
        }
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    private static String summary(List<Integer> completed, MetadataChangeBatch.Step failedStep, BatchStop failure,
        List<Integer> notExecuted)
    {
        return "The batch stopped: steps " + completed + " applied; " //$NON-NLS-1$ //$NON-NLS-2$
            + (failedStep == null ? "no step failed" : "step " + failedStep.index() + " (" + failedStep.action() + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + failedStep.fqn() + ") " + failure.reason + ": " + failure.message) //$NON-NLS-1$ //$NON-NLS-2$
            + "; steps " + notExecuted + " are unexecuted."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String retryInstruction(List<Integer> completed, MetadataChangeBatch.Step failedStep,
        boolean uncertain, BatchStop failure)
    {
        String applied = completed.isEmpty() ? "No step is applied." : "Steps " + completed //$NON-NLS-1$ //$NON-NLS-2$
            + " are applied: never resend them."; //$NON-NLS-1$
        if (uncertain)
        {
            return applied + " The outcome of step " + failedStep.index() + " (" + failedStep.fqn() + ") is not " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + "known or it is not on disk: inspect it with get_metadata_details first. retry.remainingOperations " //$NON-NLS-1$
                + "excludes it; send those as a new batch only after that check."; //$NON-NLS-1$
        }
        return applied + " Fix the cause, then send retry.remainingOperations as a new batch. Before any retry " //$NON-NLS-1$
            + "check this job with get_job_status."; //$NON-NLS-1$
    }

    private static String persistence(List<Map<String, Object>> entries, BatchStop failure)
    {
        int worst = -1;
        for (Map<String, Object> entry : entries)
        {
            Object status = entry.get(KEY_STATUS);
            if (!"applied".equals(status) && !"appliedNotPersisted".equals(status)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            String state = "applied".equals(status) ? "persisted" : "exportPending"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (entry.get(KEY_RESULT) instanceof JsonObject result && result.has(KEY_PERSISTENCE)
                && result.get(KEY_PERSISTENCE).isJsonPrimitive())
            {
                state = result.get(KEY_PERSISTENCE).getAsString();
            }
            worst = Math.max(worst, rank(state));
        }
        if (failure != null && failure.kind == WriteOutcome.Kind.OUTCOME_UNKNOWN)
        {
            worst = Math.max(worst, 2);
        }
        return worst < 0 ? "unchanged" : worst == 0 ? "persisted" : worst == 1 ? "exportPending" : "unknown"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    private static int rank(String state)
    {
        return "persisted".equals(state) ? 0 : "unknown".equals(state) ? 2 : 1; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<String> written(List<Map<String, Object>> entries)
    {
        Set<String> projects = new LinkedHashSet<>();
        for (Map<String, Object> entry : entries)
        {
            if (entry.get(KEY_RESULT) instanceof JsonObject result && result.has("writtenProjects") //$NON-NLS-1$
                && result.get("writtenProjects").isJsonArray()) //$NON-NLS-1$
            {
                for (JsonElement project : result.getAsJsonArray("writtenProjects")) //$NON-NLS-1$
                {
                    projects.add(project.getAsString());
                }
            }
        }
        return new ArrayList<>(projects);
    }

    // ----- preview and consent -----

    private static String previewAnswer(Env env, MetadataChangeBatch batch, String hash, Set<Integer> deleteOfCreated,
        BooleanSupplier cancelled)
    {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (!MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
            {
                entries.add(entry(step, "checked", null)); //$NON-NLS-1$
            }
            else if (deleteOfCreated.contains(step.index()))
            {
                Map<String, Object> entry = entry(step, "previewUnavailable", null); //$NON-NLS-1$
                entry.put(McpKeys.MESSAGE, "the target is created by an earlier step of this batch"); //$NON-NLS-1$
                entries.add(entry);
            }
            else
            {
                Map<String, String> params = stepParams(batch, step, false);
                params.put(KEY_CONFIRM, "false"); //$NON-NLS-1$
                AbstractMetadataWriteTool.WriteRun run = new AbstractMetadataWriteTool.WriteRun(0L, () -> true,
                    cancelled, () -> null);
                entries.add(entry(step, "previewed", env.steps().execute(env.tools().apply(step.toolName()), params, run))); //$NON-NLS-1$
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(KEY_SUCCESS, true);
        out.put(McpKeys.ACTION, "preview"); //$NON-NLS-1$
        out.put("contentHash", hash); //$NON-NLS-1$
        out.put("stepCount", batch.steps().size()); //$NON-NLS-1$
        out.put("steps", entries); //$NON-NLS-1$
        out.put("checks", "arguments and step targets only; each tool's own checks run at execution"); //$NON-NLS-1$ //$NON-NLS-2$
        out.put(McpKeys.MESSAGE, "Nothing changed. Call again with confirm=true" //$NON-NLS-1$
            + (batch.hasDelete() ? " and expectedHash=" + hash : "") + " to run it."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    private static ConsentPreview consentPreview(MetadataChangeBatch batch)
    {
        List<String> names = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (!MetadataChangeBatch.ACTION_CREATE.equals(step.action()))
            {
                for (String target : step.targets())
                {
                    names.add(step.action() + " " + MetadataDeleteBatch.canonicalFqn(target)); //$NON-NLS-1$
                }
            }
        }
        return new ConsentPreview("Apply " + batch.steps().size() + " metadata changes", //$NON-NLS-1$ //$NON-NLS-2$
            "The batch deletes and modifies objects of project " + batch.projectName() //$NON-NLS-1$
                + "; steps run in order and stop at the first failure.", //$NON-NLS-1$
            names.size(), names.size() > 20 ? names.subList(0, 20) : names);
    }
}
