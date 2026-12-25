/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.jobs.ISchedulingRule;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Runnables;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BatchConsentGrant;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BoundedRule;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PendingInterrupt;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Shared host dispatch, project resolution and post-write export reporting. */
public abstract class AbstractMetadataWriteTool implements IMcpTool
{
    private static final String THE_UI_THREAD_WORK_FOR = "The UI-thread work for '"; //$NON-NLS-1$

    protected static <T> T readPreparation(IProject project, java.util.function.Supplier<T> work)
    {
        return ReadToolExecution.readOnHost(project, "Prepare metadata write", work);
    }

    /** Resolve a fresh root inside the caller's preparation read; retain the windowed context. */
    protected static MetadataScope preparationScope(ProjectContext context)
    {
        return HostKind.current() == HostKind.HEADLESS
            ? com.ditrix.edt.mcp.server.utils.ProjectContext.of(context.project.getName()).resolveMetadataRootInTransaction().scope()
            : context.scope;
    }

    protected static MetadataScope transactionScope(ProjectContext context,
        com._1c.g5.v8.bm.core.IBmTransaction transaction)
    {
        if (HostKind.current() != HostKind.HEADLESS) return context.scope;
        Configuration config = context.scope.isExternalObjects()
            ? com.ditrix.edt.mcp.server.utils.ProjectContext.of(context.project.getName())
                .resolveMetadataRootInTransaction().configuration()
            : (Configuration)transaction.getTopObjectByFqn("Configuration");
        return MetadataScope.of(context.project, config);
    }

    /** Finish preparation in a read before invoking the ID-based write continuation. */
    protected static String prepareWrite(IProject project,
        java.util.function.Supplier<java.util.function.Supplier<String>> preparation)
    {
        return readPreparation(project, preparation).get();
    }

    /** A refusal (e.g. a model that is not up) is not a server error on any host. */
    private static void logExecutionFailure(String context, Throwable failure)
    {
        Refusals.log(context, failure);
    }

    /** Request policy shared by the direct and background execution paths. */
    protected MetadataWritePolicy writePolicy()
    {
        return MetadataWritePolicy.DEFAULT;
    }

    /**
     * Whether this tool's result depends on VALIDATION having finished, not just on the model.
     * <p>
     * The default is {@code false}: a create or a modify needs the metadata model, and MD is
     * AFTER_SYNC, so the model gate proves what they use. Issue #495 is precisely about not making
     * those wait hours for the validation checks.
     *
     * @return {@code true} to gate on the strict project state instead of the model state
     */
    protected boolean requiresFullDerivedData()
    {
        return writePolicy().requiresFullDerivedData();
    }

    /**
     * Optional caller-side bound for this tool's UI-thread work.
     * <p>
     * A value greater than zero runs the existing {@link Display#syncExec(Runnable)} hand-off in a
     * {@link BoundedJob}. The bound limits only how long the MCP request waits: SWT work that has
     * already entered the UI thread cannot be preempted and may finish after the request returns.
     * Consequently, an opting-in tool must also override
     * {@link #uiThreadBoundError(Map, long, BoundedJob.Outcome)} when it can give more precise state
     * and recovery advice than the conservative base message.
     * <p>
     * The default is zero (unbounded) deliberately: every existing metadata writer used a direct
     * {@code syncExec} before this seam existed, and enabling a deadline without tool-specific
     * timeout semantics could both change its behaviour and misreport a mutation that EDT continues
     * applying. Returning zero therefore preserves the original hand-off and export-wait ordering.
     *
     * @param params the raw tool arguments
     * @return the caller-side bound in milliseconds, or zero to keep the direct unbounded hand-off
     */
    protected long uiThreadBoundMs(Map<String, String> params)
    {
        return writePolicy().uiThreadBoundMs(params);
    }

    /** Optional per-invocation phase budget, created before preflight starts. */
    protected ConsentOperationBudget consentOperationBudget(Map<String, String> params)
    {
        return writePolicy().consentOperationBudget(params);
    }

    /**
     * Whether an unfinished bounded UI-thread hand-off may have mutated the model.
     * <p>
     * The default fails closed for work that started and cannot be preempted: a timeout or an
     * interrupted wait is uncertain even when this request's {@link WriteScope} has not yet observed
     * a commit. It returns {@code false} only when the bounded job proves the work never ran. This
     * deliberately favours uncertainty because under-reporting can hide a mutation from a structured
     * caller, whereas over-reporting costs only a redundant re-read.
     *
     * @param params the raw tool arguments
     * @param outcome how the bounded job stopped waiting
     * @return {@code true} when the returned error must conservatively report a possible mutation
     */
    protected boolean uiThreadBoundOutcomeMayHaveMutated(Map<String, String> params,
        BoundedJob.Outcome outcome)
    {
        switch (outcome)
        {
        case TIMED_OUT_BEFORE_START:
        case NOT_RUN:
        case COMPLETED:
            return false;
        case TIMED_OUT:
        case INTERRUPTED:
        default:
            return true;
        }
    }

    /**
     * Translates a bounded UI hand-off that did not complete into an error result.
     * <p>
     * The final executor marks this result according to
     * {@link #uiThreadBoundOutcomeMayHaveMutated(Map, BoundedJob.Outcome)}, preserving a recorded
     * commit as the strongest known state. A queued job that our deadline kept from starting is
     * reported separately because no UI work can later appear in that case.
     *
     * @param params the raw tool arguments
     * @param timeoutMs the configured caller-side bound
     * @param outcome how the bounded job stopped waiting
     * @return a {@link ToolResult} error JSON
     */
    protected String uiThreadBoundError(Map<String, String> params, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        long seconds = Math.max(1L, Math.round(timeoutMs / 1000.0));
        switch (outcome)
        {
        case TIMED_OUT_BEFORE_START:
            return ToolResult.error(THE_UI_THREAD_WORK_FOR + getName() + "' did not start within " //$NON-NLS-1$
                + seconds + " seconds; cancelling the queued job kept it from starting, so no " //$NON-NLS-1$
                + "cleanup is needed. Retry when EDT's job scheduler is less busy.").toJson(); //$NON-NLS-1$
        case NOT_RUN:
            return ToolResult.error(THE_UI_THREAD_WORK_FOR + getName() + "' was cancelled before " //$NON-NLS-1$
                + "it started. Retry; if it keeps happening, EDT is shutting down or another " //$NON-NLS-1$
                + "operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case INTERRUPTED:
            return ToolResult.error("Waiting for the UI-thread work for '" + getName() //$NON-NLS-1$
                + "' was interrupted. The wait ended, but UI-thread work cannot be preempted and " //$NON-NLS-1$
                + "may still finish; inspect the tool's target before retrying.").toJson(); //$NON-NLS-1$
        case TIMED_OUT:
            return ToolResult.error(THE_UI_THREAD_WORK_FOR + getName() + "' did not finish within " //$NON-NLS-1$
                + seconds + " seconds. The wait ended, but UI-thread work cannot be preempted and " //$NON-NLS-1$
                + "may still finish; inspect the tool's target before retrying.").toJson(); //$NON-NLS-1$
        case COMPLETED:
        default:
            return ToolResult.error(THE_UI_THREAD_WORK_FOR + getName() + "' ended in an " //$NON-NLS-1$
                + "unrecognised bounded state (" + outcome + "). Inspect the tool's target before " //$NON-NLS-1$ //$NON-NLS-2$
                + "retrying.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Applies the structural mutation contract to an unfinished bounded hand-off.
     * <p>
     * Package-visible and independent of SWT so headless tests can drive the return-path decision.
     * The scope stamp runs first: {@link MutationMarkers#markErrorWithUnknownMutationOutcome(String)}
     * preserves an existing {@code mutationCommitted:true}, so a recorded write outranks the
     * conservative uncertainty required for in-flight work. When the work provably never ran, the
     * original error is returned without either marker.
     *
     * @param scope the request's write scope
     * @param error the bounded-outcome error JSON
     * @param outcomeMayHaveMutated whether the unfinished work may have mutated the model
     * @return the structurally marked error JSON
     */
    static String markUiThreadBoundOutcomeError(WriteScope scope, String error,
        boolean outcomeMayHaveMutated)
    {
        if (!outcomeMayHaveMutated)
        {
            return error;
        }
        return MutationMarkers.markErrorWithUnknownMutationOutcome(
            scope.markErrorAfterRecordedWrite(error));
    }

    /**
     * How long to wait for a write's {@code .mdo} export to reach disk before refusing.
     * <p>
     * The same value {@code rename_metadata_object} already uses to let the pipeline settle, and
     * the headroom is measured rather than guessed: on a healthy workspace the bytes land 0.02s
     * (create) to 0.15s (delete) after the tool returns, so this is ~400x the observed worst case,
     * and it is 6x the 10s the e2e suite polls for - a window CI has been seen to exceed.
     */
    private static final long EXPORT_DEADLINE_MS = WriteExportBarrier.DEADLINE_MS;

    /** The result member every tool sets to say whether it succeeded. */
    private static final String KEY_SUCCESS = "success"; //$NON-NLS-1$


    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public final String execute(Map<String, String> params)
    {
        if (jobModeRequested(params))
        {
            return MetadataWriteJobs.submit(this, params);
        }
        return finishAnswer(params, executeGated(params, WriteRun.DIRECT));
    }

    /**
     * Whether this call runs as a background job (#582): by default when it asks to wait for the project to become
     * ready ({@link #waitForReadyMs} positive). Otherwise the synchronous path, unchanged.
     */
    protected boolean jobModeRequested(Map<String, String> params)
    {
        return waitForReadyMs(params) > 0L;
    }

    /**
     * Whether the call writes the model (a preview does not). A writing job commits ({@code tryCommit}) immediately
     * before the UI hand-off; one that does not stays abandonable throughout.
     */
    protected boolean mutatingCall(Map<String, String> params)
    {
        return writePolicy().mutatingCall(params);
    }

    /**
     * What a background job of this call targets, for its accepted message (so a call refused because this job
     * holds the project learns what it is doing); {@code null}: only the project.
     */
    protected String jobTarget(Map<String, String> params)
    {
        return writePolicy().jobTarget(params);
    }

    /** Where a writing background job stands, for the answer of a call that returns before it ends. */
    public enum WriteJobStage
    {
        /** The write was not handed to EDT yet: cancel_job still stops it with nothing changed. */
        NOT_HANDED_OFF,
        /** The write was handed to EDT and can no longer be cancelled; no commit is recorded yet. */
        HANDED_OFF,
        /** The UI-thread work ended with a recorded commit; the job is finishing (export, verification). */
        COMMITTED,
        /** The UI-thread work ended without a recorded commit (refused, blocked or failed). */
        NOT_COMMITTED
    }

    /**
     * The answer of a call whose background job has not ended, or {@code null} (the default) for the shared one.
     *
     * @param params the raw tool arguments
     * @param jobId the job
     * @param status the job's status value
     * @param stage where the write stands
     * @return the pending JSON, or {@code null}
     */
    protected String jobPendingAnswer(Map<String, String> params, String jobId, String status, WriteJobStage stage)
    {
        return null;
    }

    /**
     * The progress line a background job of this call records when it reaches {@code stage}, or {@code null} (the
     * default) for none; {@code get_job_status} shows it while the job runs.
     *
     * @param stage the stage just reached
     * @return the line, or {@code null}
     */
    protected String jobStageNote(WriteJobStage stage)
    {
        return null;
    }

    /**
     * The total budget of this call as a background job: the readiness wait plus the synchronous phases. Writers
     * with a precise phase registry override it.
     */
    protected long jobBudgetMs(Map<String, String> params)
    {
        return waitForReadyMs(params) + ServerTiming.DEFERRED_RESPONSE_DEADLINE_MS;
    }

    /** Test seam: the registry background writes run in. */
    protected BackgroundJobs backgroundJobs()
    {
        return BackgroundJobs.shared();
    }

    /**
     * Test seam: whether the caller is the SWT thread (#1158: the UI thread never waits). Such a call still runs as a
     * job, but returns its {@code jobId} at once: the job itself needs the UI thread for the hand-off.
     */
    protected boolean callerOnUiThread()
    {
        return ProjectLifecycle.onUiThread();
    }

    /**
     * How one run of the gated pipeline is driven: the readiness wait it makes first, the check made immediately
     * before the UI hand-off (a job's {@code tryCommit}; its answer decides whether the hand-off happens at all),
     * whether the run was cancelled, and the hold a bounded hand-off takes (a job retains its project reservation
     * until the UI work really ends, even when the bounded wait for it ends first; {@code null}: none).
     * {@link #DIRECT} is the synchronous call: no wait, the hand-off always allowed, nothing held.
     * {@code precededByCommit}: an earlier step of the same batch already committed. {@code afterUiWork}: told the
     * call's scope once its UI-thread work has ended (a job reports from it whether the write committed).
     */
    record WriteRun(long readyWaitMs, BooleanSupplier beforeHandOff, BooleanSupplier cancelled,
        Supplier<Runnable> handOffHold, BatchConsentGrant consentGrant, boolean precededByCommit,
        Consumer<WriteScope> afterUiWork)
    {
        static final WriteRun DIRECT = new WriteRun(0L, () -> true, () -> false, () -> null, null);

        /** A run nobody observes after its UI-thread work. */
        WriteRun(long readyWaitMs, BooleanSupplier beforeHandOff, BooleanSupplier cancelled,
            Supplier<Runnable> handOffHold, BatchConsentGrant consentGrant, boolean precededByCommit)
        {
            this(readyWaitMs, beforeHandOff, cancelled, handOffHold, consentGrant, precededByCommit, scope -> {
                // not observed
            });
        }

        /** A run that follows no committed step. */
        WriteRun(long readyWaitMs, BooleanSupplier beforeHandOff, BooleanSupplier cancelled,
            Supplier<Runnable> handOffHold, BatchConsentGrant consentGrant)
        {
            this(readyWaitMs, beforeHandOff, cancelled, handOffHold, consentGrant, false);
        }

        /** A run without a batch consent: the tool's own gate asks. */
        WriteRun(long readyWaitMs, BooleanSupplier beforeHandOff, BooleanSupplier cancelled,
            Supplier<Runnable> handOffHold)
        {
            this(readyWaitMs, beforeHandOff, cancelled, handOffHold, null);
        }

        /** The same run whose bounded hand-off also takes over {@code cascade} until the UI work has ended. */
        WriteRun handingOver(SharedRelease cascade)
        {
            return new WriteRun(readyWaitMs, beforeHandOff, cancelled, () -> {
                Runnable own = handOffHold.get();
                return own == null ? cascade.handOver() : Runnables.inOrder(cascade.handOver(), own);
            }, consentGrant, precededByCommit, afterUiWork);
        }
    }

    /**
     * One step of an {@code apply_metadata_changes} batch (#582): the FULL pipeline of a direct call - readiness
     * wait, gates, pre-flight, hand-off, export barrier, markers - under the batch's drive, finished like a direct
     * call. The batch adds no gate of its own.
     *
     * @param params the step's parameters, {@code projectName} included
     * @param run the batch's drive of this step
     * @return the tool's own final answer
     */
    final String executeStep(Map<String, String> params, WriteRun run)
    {
        return finishAnswer(params, executeGated(params, run));
    }

    /**
     * The final answer boundary: EVERY answer of {@link #execute} passes here last - the request validation, the
     * pre-mutation gates, the bounded hand-off outcomes, the export barrier and the admission markers included -
     * so a fact derived from the answer's mutation evidence is derived from its final form. Identity by default.
     *
     * @param params the raw tool arguments
     * @param answer the answer about to leave the tool
     * @return the answer to return
     */
    protected String finishAnswer(Map<String, String> params, String answer)
    {
        return answer;
    }

    String executeGated(Map<String, String> params, WriteRun run)
    {
        String validationError = validateRequest(params);
        if (validationError != null)
        {
            return validationError;
        }
        String projectName = params.get("projectName"); //$NON-NLS-1$
        // #1106: a project EDT is known to be restarting or starting is refused at once - before the tool's own
        // pre-flight (delete's cascade settle waits up to a minute), consent, SWT work or a BM transaction. Every
        // project the call writes is gated (#1154: a cross-project clone's destination too).
        List<String> gated = lifecycleGatedProjects(params);
        if (run.readyWaitMs() > 0L)
        {
            // #582: only a background job waits (its worker is never the SWT thread), before the pre-flight,
            // consent, the hand-off and any change; a project still not ready is refused with nothing run.
            String notReady = awaitReadyOrRefusal(run, projectName, gated);
            if (notReady != null)
            {
                return preMutationRefusal(notReady);
            }
        }
        return executeAfterWait(params, projectName, gated, run);
    }

    private String executeAfterWait(Map<String, String> params, String projectName, List<String> gated,
        WriteRun run)
    {
        String lifecycle = lifecycleRefusalOrNull(gated);
        if (lifecycle != null)
        {
            return preMutationRefusal(lifecycle);
        }
        SharedRelease cascade = cascadeCall(params);
        if (cascade == null)
        {
            return preflightAndWrite(params, projectName, gated, run);
        }
        try
        {
            return preflightAndWrite(params, projectName, gated, run.handingOver(cascade));
        }
        finally
        {
            cascade.creatorHold().run();
        }
    }

    private String preflightAndWrite(Map<String, String> params, String projectName, List<String> gated,
        WriteRun run)
    {
        String preUiError = beforeUiThreadOrError(params);
        if (preUiError != null)
        {
            return preMutationRefusal(preUiError);
        }

        // Refuse to mutate the model while the project's derived data is still building:
        // a delete cascade would resolve an incomplete reference set (silently missing
        // affected references), and a create/add would see a stale duplicate/parent
        // lookup. Only the transient BUILDING state is refused here; a missing/closed
        // project falls through to resolveProjectAndConfig's value-naming error. Checked
        // on the calling thread before marshalling onto the UI thread.
        // Note: this pre-UI derived-data gate covers projectName only; the UI-thread lifecycle re-check later
        // covers every gated project (the clone destination too).
        String building = buildingRefusalOrNull(projectName);
        if (building != null)
        {
            return preMutationRefusal(building);
        }

        // Created only after the preflight phase returned: the two phases never share a deadline.
        ConsentOperationBudget budget = consentOperationBudget(params);
        WriteScope scope = scopeFor(run);
        Invocation invocation = invocation();
        BoundedJob.CallEvidence call = invocation.callEvidence();
        return invocation.complete(scope,
            () -> executeInvocation(params, gated, scope, call, invocation, budget, run));
    }

    /**
     * The write scope of one call: a batch step's scope carries the batch consent of that step (#582), so the grant
     * is bound exactly while the step's work runs in it and never outside.
     *
     * @param run the drive of this call
     * @return the new, unbound scope
     */
    static WriteScope scopeFor(WriteRun run)
    {
        WriteScope scope = new WriteScope();
        scope.setConsentGrant(run.consentGrant());
        if (run.precededByCommit())
        {
            scope.setPrecededByCommit();
        }
        return scope;
    }

    /**
     * The hand-off gate of a job-driven call (#582): its {@code beforeHandOff} is asked right before the UI-thread
     * hand-off and decides whether the hand-off happens at all.
     *
     * @param toolName the tool's name
     * @param run the drive of this call
     * @return the refusal (nothing ran) when the hand-off is not allowed, else {@code null}
     */
    static String handOffRefusalOrNull(String toolName, WriteRun run)
    {
        if (run.beforeHandOff().getAsBoolean())
        {
            return null;
        }
        return handOffRefusal(toolName);
    }

    private static String handOffRefusal(String toolName)
    {
        return ToolResult.error(toolName + " was cancelled or ran out of its job budget before the write. " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson();
    }

    /**
     * The workspace rule this call's UI-thread work holds from before its BM transaction to its end (#1352), or
     * {@code null} (the default) for none. Asked off the UI thread, before the hand-off; the rule is taken there,
     * bounded, so the UI thread never waits for it and the order is rule then model, as a build's. Work under it
     * must commit through {@code WorkspaceModelWrite.withoutImplicitWait}; the export barrier runs after release.
     * Not combined with {@link #uiThreadBoundMs}.
     *
     * @param params the raw tool arguments
     * @return the rule, or {@code null}
     */
    protected ISchedulingRule uiWorkRule(Map<String, String> params)
    {
        return null;
    }

    /**
     * Hands the UI-thread work off while holding {@code rule}: the gate bounds the wait and asks the run's
     * {@code beforeHandOff} once, under the rule.
     *
     * @return the refusal when the work never ran, else {@code null}
     */
    static String handOffUnderRule(String toolName, ISchedulingRule rule, WriteRun run, long waitMs, Runnable work)
    {
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(waitMs);
        WriteStartGate gate = WriteStartGate.of(
            () -> deadline.remainingMs() == 0L || run.cancelled().getAsBoolean(),
            () -> deadline.admit() && run.beforeHandOff().getAsBoolean(), waitMs);
        if (BoundedRule.handOff(toolName + ": UI-thread work", rule, gate, work)) //$NON-NLS-1$
        {
            return null;
        }
        return gate.expiredBeforeEntry() && !run.cancelled().getAsBoolean()
            ? gate.refusal(toolName, BoundedRule.describe(rule), rule) : handOffRefusal(toolName);
    }

    /** The derived-data build gate of the project the call names (#922): a refusal text, or {@code null} when open; a test seam. */
    protected String buildingRefusalOrNull(String projectName)
    {
        return writeGateError(requiresFullDerivedData(),
            () -> ProjectStateChecker.checkoutReloadErrorOrNull(projectName),
            () -> ProjectStateChecker.buildingErrorOrNull(projectName),
            () -> ProjectStateChecker.modelBuildingErrorOrNull(projectName));
    }

    /**
     * Optional wait for the write gates to open (#582, {@code waitForReadySeconds}): zero (the default) leaves the
     * gates to refuse at once, exactly as without the feature; positive runs the call as a background job that waits.
     *
     * @param params the tool parameters, already validated
     * @return the wait in milliseconds, {@code 0} for none
     */
    protected long waitForReadyMs(Map<String, String> params)
    {
        return writePolicy().waitForReadyMs(params);
    }

    /** Test seam: the quiet period a gate must stay open before the wait ends. */
    protected long waitForReadyQuietMs()
    {
        return WriteReadinessWait.QUIET_MS;
    }

    /**
     * Waits - in a background job, before the pre-flight and any change - for the lifecycle and build gates to
     * open. Returns {@code null} to go on (ready); the ordinary gates that follow then decide as always. Otherwise
     * the refusal those gates would give, naming the wait (or the cancellation).
     */
    String awaitReadyOrRefusal(WriteRun run, String projectName, List<String> gated)
    {
        long waitMs = run.readyWaitMs();
        AtomicReference<String> last = new AtomicReference<>();
        Supplier<String> gate = () -> {
            String refusal = lifecycleRefusalOrNull(gated);
            if (refusal == null)
            {
                refusal = buildingRefusalOrNull(projectName);
            }
            last.set(refusal);
            return refusal;
        };
        WriteReadinessWait.Outcome outcome = WriteReadinessWait.await(gate, waitMs, waitForReadyQuietMs(),
            run.cancelled());
        if (outcome == WriteReadinessWait.Outcome.READY)
        {
            return null;
        }
        if (outcome == WriteReadinessWait.Outcome.TIMED_OUT && gate.get() == null)
        {
            return null; // opened at the last moment: carry on, the ordinary gates decide
        }
        return WriteReadinessWait.refusal(last.get(), outcome, (int)(waitMs / 1000L));
    }

    private String executeInvocation(Map<String, String> params, List<String> gated, WriteScope scope,
        BoundedJob.CallEvidence call, Invocation invocation, ConsentOperationBudget budget, WriteRun run)
    {
        AtomicReference<String> resultRef = new AtomicReference<>();
        try
        {
            // #1106: the full lifecycle snapshot again, OFF the UI thread and right before the hand-off - a
            // restart may have begun during the pre-flight. Its reads (base lookup, job scan, BM model manager)
            // must not run on the UI thread, which EDT's restart jobs need; the UI thread re-checks only the
            // cheap facts (uiThreadRefusalOrNull). Registration is read FIRST: a project EDT held here and drops
            // while the write waits for the UI thread (a restart) is refused there, not let through as not held.
            Map<String, Boolean> registeredBefore = registeredBeforeHandOff(gated);
            String lateLifecycle = lifecycleRefusalOrNull(gated);
            if (lateLifecycle != null)
            {
                return preMutationRefusal(lateLifecycle);
            }
            var display = ReadToolExecution.workbenchExecutor();
            Runnable uiThreadWork = () -> WriteScope.runWithScope(scope, () -> {
                // Bound around the tool's own work so that submitting an export IS declaring one:
                // the single place this plugin hands save tasks to the platform records into
                // whatever scope is bound.
                try
                {
                    resultRef.set(recheckedOnUiThread(() -> uiThreadRefusalOrNull(registeredBefore),
                        () -> invocation.execute(params, call)));
                }
                catch (Exception e)
                {
                    logExecutionFailure("Error in " + getName(), e); //$NON-NLS-1$
                    resultRef.set(ToolResult.error(e.getMessage()).toJson());
                }
            });

            long boundMs = uiThreadBoundMs(params);
            ISchedulingRule rule = boundMs > 0L ? null : uiWorkRule(params);
            if (rule != null)
            {
                // #1352: the rule is taken here, off the UI thread and bounded; the run's tryCommit is asked under it.
                String refused = handOffUnderRule(getName(), rule, run, BoundedRule.waitMsForThisThread(),
                    () -> display.accept(uiThreadWork));
                if (refused != null)
                {
                    return preMutationRefusal(refused);
                }
                run.afterUiWork().accept(scope);
                return ConsentOperationBudget.markAfterAdmission(budget,
                    followUp(invocation, params, resultRef.get(), scope));
            }
            // #582: the irreversible step of a background job. Its tryCommit is asked HERE, immediately before the
            // hand-off, and its answer decides whether the hand-off happens at all (the direct call always may).
            String handOffRefusal = handOffRefusalOrNull(getName(), run);
            if (handOffRefusal != null)
            {
                return preMutationRefusal(handOffRefusal);
            }
            if (boundMs > 0L)
            {
                // A job keeps its project reserved until the UI work really ends: the bounded wait below may end
                // first while the UI runnable can still delete (released by the bounded job's completion).
                BoundedJob.Result bounded = ConsentOperationBudget.run(getName() + ": UI-thread work", //$NON-NLS-1$
                    boundMs, budget,
                    monitor -> display.accept(ConsentOperationBudget.bind(budget, uiThreadWork)),
                    run.handOffHold().get());
                if (bounded.getOutcome() != BoundedJob.Outcome.COMPLETED)
                {
                    // The caller is bounded, not SWT. The UI runnable may still record a commit or
                    // finish later, so never proceed to the export barrier and never claim rollback.
                    return boundedOutcomeError(params, boundMs, bounded.getOutcome(), scope, call, budget);
                }
                run.afterUiWork().accept(scope);
                if (bounded.getFailure() != null)
                {
                    logExecutionFailure("Error finishing " + getName(), bounded.getFailure()); //$NON-NLS-1$
                    return ConsentOperationBudget.markAfterAdmission(budget, scope.markErrorAfterRecordedWrite(
                        ToolResult.error(bounded.getFailure().getMessage()).toJson()));
                }
            }
            else
            {
                display.accept(uiThreadWork);
                run.afterUiWork().accept(scope);
            }

            // Deliberately AFTER syncExec returns, i.e. off the UI thread: the export runs on EDT's
            // derived-data pipeline, and waiting for it while holding the UI thread is how a
            // headless MCP call turns into a hung workbench.
            return ConsentOperationBudget.markAfterAdmission(budget,
                followUp(invocation, params, resultRef.get(), scope));
        }
        finally
        {
            call.revoke();
        }
    }

    /** The export and the steps after it: an interrupt that came before them must not cost a committed write them. */
    private String followUp(Invocation invocation, Map<String, String> params, String result, WriteScope scope)
    {
        return PendingInterrupt.setAside(
            () -> invocation.afterExport(params, awaitDiskExport(params, result, scope)));
    }

    /** Per-call continuation, so post-export work retains only this invocation's data. */
    protected class Invocation
    {
        /** Admission evidence shared by the model worker and every caller-side exit. */
        public BoundedJob.CallEvidence callEvidence()
        {
            return new BoundedJob.CallEvidence();
        }

        /** Every exit after invocation entry, including a wrapper exception, passes this boundary. */
        public final String complete(WriteScope scope, java.util.function.Supplier<String> work)
        {
            String result;
            try
            {
                result = work.get();
            }
            catch (RuntimeException e)
            {
                logExecutionFailure("Error finishing " + getName(), e); //$NON-NLS-1$
                result = scope.markErrorAfterRecordedWrite(ToolResult.error(e.getMessage()).toJson());
            }
            return finish(result);
        }

        /** Per-call result assembly after all callbacks, catches and export wrappers have returned. */
        protected String finish(String result)
        {
            return result;
        }

        public String execute(Map<String, String> params, BoundedJob.CallEvidence call) throws Exception
        {
            return executeOnUiThread(params, call);
        }

        public String afterExport(Map<String, String> params, String result) // NOSONAR overridable hook: subclasses read params
        {
            return result;
        }
    }

    protected Invocation invocation()
    {
        return new Invocation();
    }

    /** Default admission surrounds the tool body; writers can narrow it to the model call. */
    protected String executeOnUiThread(Map<String, String> params, BoundedJob.CallEvidence call) throws Exception
    {
        if (!call.enter())
        {
            return preMutationRefusal("The call was revoked before entry; preview again."); //$NON-NLS-1$
        }
        try
        {
            return executeOnUiThread(params);
        }
        finally
        {
            call.returned();
        }
    }

    /** Only revocation proves both that the call did not mutate and that it never will. */
    protected final String boundedOutcomeError(Map<String, String> params, long timeoutMs,
        BoundedJob.Outcome outcome, WriteScope scope, BoundedJob.CallEvidence call)
    {
        return boundedOutcomeError(params, timeoutMs, outcome, scope, call, null);
    }

    /**
     * {@link #boundedOutcomeError(Map, long, BoundedJob.Outcome, WriteScope, BoundedJob.CallEvidence)} for an
     * operation whose mutation is admitted against {@code budget}'s deadline (I6): when the wait ended before that
     * admission, the deadline is closed and the work changed nothing and cannot later, whatever it still reads.
     */
    protected final String boundedOutcomeError(Map<String, String> params, long timeoutMs,
        BoundedJob.Outcome outcome, WriteScope scope, BoundedJob.CallEvidence call, ConsentOperationBudget budget)
    {
        boolean revoked = call.revoke();
        if (revoked)
        {
            return preMutationRefusal(getName() + " was revoked before model entry; retry the call."); //$NON-NLS-1$
        }
        if (budget != null && !budget.mutationAdmitted())
        {
            return scope.markErrorAfterRecordedWrite(ToolWaitBudget.unadmittedMutation(getName(), timeoutMs).toJson());
        }
        BoundedJob.Outcome effective = (outcome == BoundedJob.Outcome.NOT_RUN
            || outcome == BoundedJob.Outcome.TIMED_OUT_BEFORE_START) ? BoundedJob.Outcome.TIMED_OUT : outcome;
        if (budget != null)
        {
            return ToolWaitBudget.markAfterAdmission(budget,
                scope.markErrorAfterRecordedWrite(uiThreadBoundError(params, timeoutMs, effective)));
        }
        boolean mayHaveMutated = uiThreadBoundOutcomeMayHaveMutated(params, effective);
        return markUiThreadBoundOutcomeError(scope,
            uiThreadBoundError(params, timeoutMs, effective), mayHaveMutated);
    }

    /**
     * The UI-thread half of the checkout-reload gate (#922): the reload is asked again right before the write, after
     * the call waited for the UI thread - a branch change of this server that registered meanwhile is refused here
     * instead of being written into. It narrows the window to the time between this probe and the write; EDT offers
     * no "write only if the model is not reloading", so that last window is the declared residual. Package-visible
     * for tests.
     *
     * @param checkoutReload the checkout-reload refusal
     * @param write the write
     * @return the refusal as error JSON, or what the write returned
     * @throws Exception what the write threw
     */
    static String recheckedOnUiThread(java.util.function.Supplier<String> checkoutReload,
        java.util.concurrent.Callable<String> write) throws Exception
    {
        String reload = checkoutReload.get();
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }
        return write.call();
    }

    /**
     * The pre-write refusal. The model gate already includes the checkout-reload check; the STRICT gate does not, so
     * a strict writer ({@code delete_metadata}, {@code apply_quick_fix}) asks it first - right after this server's
     * branch switch the previous branch's model can read fully computed while its reload has not been scheduled yet
     * (#922). Package-visible for tests.
     *
     * @param strict whether the tool uses the strict gate ({@link #requiresFullDerivedData()})
     * @param checkoutReload the checkout-reload refusal
     * @param strictGate the strict gate
     * @param modelGate the model gate
     * @return the refusal, or {@code null}
     */
    static String writeGateError(boolean strict, java.util.function.Supplier<String> checkoutReload,
        java.util.function.Supplier<String> strictGate, java.util.function.Supplier<String> modelGate)
    {
        if (!strict)
        {
            return modelGate.get();
        }
        String reload = checkoutReload.get();
        return reload != null ? reload : strictGate.get();
    }

    /**
     * Turns a model change whose export has not reached disk into a refusal.
     * <p>
     * A write tool that answers "done" while its {@code .mdo} export is still queued makes the
     * caller's next step unsafe: the two files a top-object change touches (the object's own
     * {@code .mdo} and the owning {@code Configuration.mdo}) are separate export tasks with no
     * ordering between them, so the working tree passes through a state where the configuration
     * references an object whose file is already gone. An agent that commits there commits a
     * broken configuration.
     * <p>
     * The refusal is not a false alarm: it fires only once the wait has actually been made and has
     * failed to establish that the queue drained, so the disk is not known to be what the response
     * would have claimed. It says outright that nothing was undone, because the alternative -
     * staying silent about work that already happened - is the failure this whole path exists to
     * prevent.
     *
     * @param params the tool parameters
     * @param result the JSON the tool produced
     * @param scope what the call itself said about where it wrote
     * @return {@code result} unchanged, or an actionable error when the export is still pending
     */
    // Protected, not package-visible: a subclass's own test drives the barrier through this entry
    // to pin that its post-barrier work is ordered AFTER the drain, and that ordering is not
    // observable from anywhere else.
    protected String awaitDiskExport(Map<String, String> params, String result, WriteScope scope)
    {
        JsonObject success = successObject(result);
        boolean committedError = success == null && ToolResult.isErrorPayload(result) && scope.hasRecordedWriteOrExport();
        if (success == null && !committedError)
        {
            return scope.markErrorAfterRecordedWrite(result);
        }
        WriteScope.Verdict verdict = scope.verdict(defaultProjectsToAwait(params));
        if (verdict.written().isEmpty() && verdict.cascaded().isEmpty())
        {
            if (committedError) return scope.markErrorAfterRecordedWrite(result);
            // Nothing to WAIT for, but the post-wait step still runs: a tool may have work that
            // must not start until the barrier is behind it, and skipping it here would silently
            // drop that work for exactly the calls that queued nothing. Reported as established:
            // this call put nothing in the queue, so there is nothing about it left unfinished.
            return scope.markErrorAfterRecordedWrite(
                publish(verdict, refreshAfterExportAwait(params, result, true, scope)));
        }
        WriteExportBarrier.Outcome export = observeDiskExport(verdict, committedError);
        if (committedError)
        {
            return committedFailureAfterExport(scope, result, export);
        }
        if (export.pendingProject() != null)
        {
            return scope.markErrorAfterRecordedWrite(WriteExportBarrier.notConfirmed(export.pendingProject()));
        }
        boolean drainEstablished = export.drained();
        return scope.markErrorAfterRecordedWrite(attachWrittenObjectMarkers(params, verdict, scope,
            publish(verdict, refreshAfterExportAwait(params, result, drainEstablished, scope))));
    }

    private WriteExportBarrier.Outcome observeDiskExport(WriteScope.Verdict verdict, boolean committedError)
    {
        try
        {
            return WriteExportBarrier.await(verdict, ToolWaitBudget.innerWaitMs(exportDeadlineMs()),
                exportEnvironment()::waitForDiskExport);
        }
        catch (RuntimeException e)
        {
            if (!committedError) throw e;
            Log.warning("Could not observe disk export after a failed metadata write: " + e); //$NON-NLS-1$
            return new WriteExportBarrier.Outcome(false, null);
        }
    }

    /** Draining must preserve the original failure and never run success-only refresh work. */
    private static String committedFailureAfterExport(WriteScope scope, String result, WriteExportBarrier.Outcome export)
    {
        String marked = scope.markErrorAfterRecordedWrite(result);
        if (export.drained()) return marked;
        JsonObject error = JsonParser.parseString(marked).getAsJsonObject();
        error.addProperty("exportState", (export.pendingProject() == null //$NON-NLS-1$
            ? BuildUtils.DiskExportState.UNOBSERVABLE : BuildUtils.DiskExportState.PENDING).name());
        return GsonProvider.toJson(error);
    }

    /** The FQN a metadata write addresses; decides whether {@code Configuration} is its target. */
    private static final String KEY_FQN = "fqn"; //$NON-NLS-1$

    /**
     * Whether a successful write reports the EDT markers of the top objects it exported (#643).
     *
     * @return {@code true} to add {@code markersIncomplete} / {@code markerCount} / {@code markers}
     */
    protected boolean reportsWrittenObjectMarkers()
    {
        return false;
    }

    /** Allows a tool with multiple request modes to opt into the shared marker report per call. */
    protected boolean reportsWrittenObjectMarkers(Map<String, String> params) // NOSONAR overridable hook: subclasses read params
    {
        return reportsWrittenObjectMarkers();
    }

    /**
     * The objects whose markers a successful write reports for one project. By default the exported top
     * objects minus a {@code Configuration} that only owns a changed collection; a tool whose exported
     * objects are exactly its targets keeps them all.
     *
     * @param params the call parameters
     * @param exportedFqns the top FQNs the call exported in the project
     * @return the slice, in export order
     */
    protected List<String> writtenObjectSlice(Map<String, String> params, List<String> exportedFqns)
    {
        return WrittenObjectMarkers.slice(exportedFqns, params.get(KEY_FQN));
    }

    /** @return the validation budget of the marker report; overridden only by tests */
    protected long markerDeadlineMs()
    {
        return WrittenObjectMarkers.VALIDATION_BUDGET_MS;
    }

    /** @return the platform seam of the marker report; overridden only by tests */
    protected WrittenObjectMarkers.Environment markerEnvironment()
    {
        return WrittenObjectMarkers.PLATFORM;
    }

    /**
     * Adds the written objects' markers to a success, after the export barrier and off the UI
     * thread. Only the projects this call wrote (never cascade participants), only the top objects
     * it exported; a call that exported nothing gets none of the fields. Never turns a success into
     * an error.
     */
    private String attachWrittenObjectMarkers(Map<String, String> params, WriteScope.Verdict verdict,
        WriteScope scope, String result)
    {
        if (!reportsWrittenObjectMarkers(params))
        {
            return result;
        }
        JsonObject success = successObject(result);
        if (success == null)
        {
            return result;
        }
        Map<String, List<String>> slice = new LinkedHashMap<>();
        for (String projectName : verdict.written())
        {
            List<String> fqns = writtenObjectSlice(params, scope.exportedTopObjects(projectName));
            if (!fqns.isEmpty())
            {
                slice.put(projectName, fqns);
            }
        }
        if (slice.isEmpty())
        {
            return result;
        }
        long budgetMs = ToolWaitBudget.innerWaitMs(markerDeadlineMs());
        WrittenObjectMarkers.Report report;
        try
        {
            report = WrittenObjectMarkers.collect(markerEnvironment(), slice, budgetMs);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not collect the markers of the written objects: " + e); //$NON-NLS-1$
            List<String> objects = new ArrayList<>();
            slice.values().forEach(objects::addAll);
            report = WrittenObjectMarkers.readFailed(objects, budgetMs);
        }
        WrittenObjectMarkers.attach(success, report);
        return GsonProvider.toJson(success);
    }

    /**
     * @return the shared budget for the whole awaited set; overridden only by tests, so the
     *     "a slice too small to be worth starting" guard can be reached without a 60-second test
     */
    protected long exportDeadlineMs()
    {
        return EXPORT_DEADLINE_MS;
    }

    /**
     * Adds the call's own account of where it wrote to the response it is about to return.
     * <p>
     * Done in ONE place, from the very value the barrier waited on, so what the caller is told and
     * what the tool waited for cannot drift apart. Left out entirely - rather than published as an
     * empty list - when the call did not state its scope: an empty list is a finding ("this call
     * wrote in no project of its own"), and showing it for a call that merely could not tell would
     * be the same over-claim this whole path exists to remove.
     *
     * @param verdict the barrier's reading of the call
     * @param result the JSON about to be returned
     * @return the JSON to return
     */
    private static String publish(WriteScope.Verdict verdict, String result)
    {
        Collection<String> projects = verdict.publishable();
        if (projects == null)
        {
            return result;
        }
        JsonObject success = successObject(result);
        if (success == null)
        {
            // The post-wait hook may have turned the success into a refusal; a refusal has no write
            // scope to report.
            return result;
        }
        JsonArray array = new JsonArray();
        for (String project : projects)
        {
            array.add(project);
        }
        success.add(WriteScope.RESULT_MEMBER, array);
        return GsonProvider.toJson(success);
    }

    /**
     * What to wait for when the call said nothing about where it wrote: the project it was asked
     * about. Kept so a tool that declares nothing behaves exactly as it did before #408 rather than
     * silently starting to wait for everything or for nothing.
     *
     * @param params the tool parameters
     * @return the default wait set
     */
    private static Collection<String> defaultProjectsToAwait(Map<String, String> params)
    {
        String projectName = params.get(McpKeys.PROJECT_NAME);
        return projectName == null || projectName.isEmpty() ? Collections.emptyList()
            : Collections.singletonList(projectName);
    }

    /**
     * Lets a tool restate anything in its result that the export wait has just made out of date.
     * <p>
     * A tool that reports on DISK state samples it inside {@code executeOnUiThread}, which is
     * before the barrier ran - so a field like "these files are still missing" can describe a
     * moment that no longer exists by the time the caller reads it. The default changes nothing;
     * only a tool that reports disk state has anything to restate.
     *
     * @param params the tool parameters
     * @param result the JSON the tool produced
     * @param drainEstablished whether the export was actually observed to finish. {@code false}
     *     means the barrier could not observe the export state at all - NOT that anything failed,
     *     and NOT that the disk is current. Work that only makes sense on exported bytes must
     *     check this rather than assume the wait proved something.
     * @return the result to return, possibly updated
     */
    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished)
    {
        return result;
    }

    protected String refreshAfterExportAwait(Map<String, String> params, String result,
        boolean drainEstablished, WriteScope scope) // NOSONAR overridable hook: subclasses read scope
    {
        return refreshAfterExportAwait(params, result, drainEstablished);
    }

    /**
     * Reads a string member of a result, for a subclass restating part of its own answer.
     *
     * @param result the tool's own result
     * @param member the member to read
     * @return the value, or {@code null} when absent or not a primitive
     */
    protected static String resultString(JsonObject result, String member)
    {
        JsonElement value = result.get(member);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    /**
     * Parses a tool result and returns it only when it is a SUCCESS.
     * <p>
     * Success is decided by the explicit {@code success} boolean rather than by "the payload
     * parsed", because an error is a well-formed JSON object too.
     *
     * @param result the JSON the tool produced
     * @return the parsed object, or {@code null} when it is not a successful JSON object
     */
    private static JsonObject successObject(String result)
    {
        if (result == null)
        {
            return null;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(result);
            if (!parsed.isJsonObject())
            {
                return null;
            }
            JsonObject object = parsed.getAsJsonObject();
            JsonElement success = object.get(KEY_SUCCESS);
            boolean ok = success != null && success.isJsonPrimitive()
                && success.getAsJsonPrimitive().isBoolean() && success.getAsBoolean();
            return ok ? object : null;
        }
        catch (RuntimeException e)
        {
            // A payload we cannot read is not evidence of a disk problem, and the work already
            // happened - degrade to "do not gate", never to a refusal built on a guess.
            Log.error("Could not read a metadata write result while checking its export", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Seam so the export barrier can be exercised without a live derived-data pipeline. It takes
     * the project NAME rather than an {@link IProject} so the workspace lookup lives behind it too
     * - otherwise the decision could not be tested without a running workspace, which is exactly
     * the part worth pinning.
     */
    @FunctionalInterface
    protected interface IExportEnvironment
    {
        /**
         * @param projectName the name of the project whose export queue to drain
         * @param timeoutMs the deadline in milliseconds
         * @return how the wait ended
         */
        BuildUtils.DiskExportState waitForDiskExport(String projectName, long timeoutMs);
    }

    /**
     * @return the environment the export barrier runs against; overridden only by tests. Protected
     *     rather than package-visible so a subclass's OWN test can observe the barrier - pinning
     *     that a tool's post-barrier work really happens after the drain needs both ends visible
     *     from one place.
     */
    protected IExportEnvironment exportEnvironment()
    {
        return WriteExportBarrier.PLATFORM::waitForDiskExport;
    }

    /** Formats a refusal observed before any UI-thread work starts; existing writers keep their contract. */
    protected String preMutationRefusal(String message)
    {
        return ToolResult.isErrorPayload(message) ? message : ToolResult.error(message).toJson();
    }

    /**
     * The lifecycle pre-gate (#1106): a refusal when EDT is known to be restarting the project or has not started
     * its registered context, else {@code null}. Asked before the pre-flight and again right before the UI-thread
     * hand-off, never on the UI thread. Reads only snapshots (no wait, no transaction, no SWT);
     * unknown facts, missing/closed/non-EDT projects and a started context whose model is momentarily missing
     * return {@code null}, leaving their specific errors and the bounded settle in charge. Overridable as a
     * test seam.
     *
     * @param projectName the project named in the call, may be {@code null}
     * @return the refusal, or {@code null} to go on
     */
    protected String lifecycleRefusalOrNull(String projectName)
    {
        return ProjectLifecycle.writeRefusalOrNull(projectName, getName());
    }

    /**
     * The projects the lifecycle gate covers, in the order they are asked: by default the project the call names.
     * A tool that writes another project too (a cross-project clone's destination, #1154) adds it, so that the
     * pre-gate, the late off-UI re-check and the UI-thread re-check run for that project as well.
     *
     * @param params the tool parameters
     * @return the project names, never empty; an entry may be {@code null} (no project named)
     */
    protected List<String> lifecycleGatedProjects(Map<String, String> params)
    {
        return Collections.singletonList(params.get("projectName")); //$NON-NLS-1$
    }

    /** The first lifecycle refusal of the gated projects ({@link #lifecycleRefusalOrNull(String)} for each). */
    private String lifecycleRefusalOrNull(List<String> gated)
    {
        for (String name : gated)
        {
            String refusal = lifecycleRefusalOrNull(name);
            if (refusal != null)
            {
                return refusal;
            }
        }
        return null;
    }

    /** Whether EDT holds each gated project, read off the UI thread before the late full re-check. */
    private Map<String, Boolean> registeredBeforeHandOff(List<String> gated)
    {
        Map<String, Boolean> registered = new LinkedHashMap<>();
        for (String name : gated)
        {
            registered.put(name, Boolean.TRUE.equals(registeredBeforeHandOffOrNull(name)));
        }
        return registered;
    }

    /**
     * The UI-thread re-check of every gated project ({@link #uiThreadRefusalOrNull(String, boolean)} for each, with
     * its registration read off the UI thread before the hand-off).
     */
    final String uiThreadRefusalOrNull(Map<String, Boolean> registeredBefore)
    {
        for (Map.Entry<String, Boolean> entry : registeredBefore.entrySet())
        {
            String refusal = uiThreadRefusalOrNull(entry.getKey(), entry.getValue().booleanValue());
            if (refusal != null)
            {
                return refusal;
            }
        }
        return null;
    }

    /**
     * The re-check made ON the UI thread right before the tool's own work: a checkout reload, then the cheap
     * lifecycle re-check (#1106) - never the full snapshot ({@link #lifecycleRefusalOrNull}), whose reads may
     * wait on what an EDT restart job holds while that job waits for this thread.
     *
     * @param projectName the project named in the call, may be {@code null}
     * @param registeredBefore whether EDT held the project off the UI thread right before the hand-off
     * @return the refusal, or {@code null} to write
     */
    final String uiThreadRefusalOrNull(String projectName, boolean registeredBefore)
    {
        return firstRefusal(checkoutReloadOnUiThreadOrNull(projectName),
            () -> uiThreadLifecycleRefusalOrNull(projectName, registeredBefore));
    }

    /**
     * Whether EDT holds the project, read off the UI thread right before the full late lifecycle re-check
     * ({@link ProjectLifecycle#dtProjectRegisteredOrNull}). Overridable as a test seam.
     *
     * @param projectName the project named in the call, may be {@code null}
     * @return {@code TRUE}/{@code FALSE}, or {@code null} when it cannot be told
     */
    protected Boolean registeredBeforeHandOffOrNull(String projectName)
    {
        return ProjectLifecycle.dtProjectRegisteredOrNull(projectName);
    }

    /** The checkout-reload refusal asked on the UI thread; overridable as a test seam. */
    protected String checkoutReloadOnUiThreadOrNull(String projectName)
    {
        return ProjectStateChecker.checkoutReloadErrorOrNull(projectName);
    }

    /**
     * The UI-thread lifecycle re-check (#1106): only the project's own restart-queue entry and the plain
     * registration/{@code isStarted} lookups ({@link ProjectLifecycle#readOnUiThread}); a registration held before
     * the hand-off and lost since is refused. Overridable as a test seam.
     *
     * @param projectName the project named in the call, may be {@code null}
     * @param registeredBefore whether EDT held the project off the UI thread right before the hand-off
     * @return the refusal, or {@code null} to go on
     */
    protected String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
    {
        return ProjectLifecycle.uiThreadWriteRefusalOrNull(projectName, getName(), registeredBefore);
    }

    /** The first non-null refusal: {@code first}, else the lazily asked {@code second}. */
    static String firstRefusal(String first, java.util.function.Supplier<String> second)
    {
        return first != null ? first : second.get();
    }

    /**
     * Optional bounded pre-flight that must run before the SWT UI-thread handoff. Most metadata
     * writes need no additional work here; cascade tools may wait on EDT services that themselves
     * need the UI thread while settling.
     *
     * @param params the tool parameters
     * @return an error message, or {@code null} to continue
     */
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return null;
    }

    /**
     * What a cascade call holds from before its pre-flight until its UI-thread work has ended or is known never to
     * start; {@code null} (the default) for a call without one.
     *
     * @param params the tool parameters
     * @return the call's holds, or {@code null}
     */
    protected SharedRelease cascadeCall(Map<String, String> params)
    {
        return null;
    }

    /** Returns a ready error JSON for input refused before project access, or null. */
    protected String validateRequest(Map<String, String> params)
    {
        return writePolicy().validateRequest(params);
    }

    /**
     * Runs on SWT in windowed EDT and on the caller in headless EDT.
     * Model reads and writes retain their own transaction boundaries.
     *
     * @param params the tool parameters
     * @return the JSON result string
     * @throws Exception on unexpected failure
     */
    protected abstract String executeOnUiThread(Map<String, String> params) throws Exception; // NOSONAR propagates checked exceptions across the reflective boundary by design

    /**
     * Holds the resolved project and configuration, or a ready-to-return JSON
     * error string when resolution failed.
     */
    protected static final class ProjectContext
    {
        /** Resolved project; non-null only when {@link #error} is null. */
        public IProject project;
        /**
         * Resolved configuration; non-null when {@link #error} is null - EXCEPT for an
         * external-objects project linked to no base configuration, which resolves successfully
         * with a null configuration and a non-null {@link #scope} (issue #309).
         */
        public Configuration config;
        /**
         * The ROOT a metadata FQN resolves against for this project: the configuration, or an
         * external-objects project's own root objects. Non-null whenever {@link #error} is null;
         * use it - not {@link #config} - to resolve an FQN.
         */
        public MetadataScope scope;
        /** Non-null when resolution failed: a JSON error to return verbatim. */
        public String error;

        public boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Resolves the EDT project and its configuration, applying the same
     * validation and error messages used across the metadata write tools.
     *
     * @param projectName the project name from the tool parameters
     * @return a {@link ProjectContext}; check {@link ProjectContext#error} first
     */
    protected ProjectContext resolveProjectAndConfig(String projectName)
    {
        return resolveProjectRoot(projectName, false);
    }

    /**
     * Resolves the project and the ROOT a metadata FQN resolves against for it - the configuration,
     * or an external-objects project's own root objects (issue #309).
     *
     * <p>The difference from {@link #resolveProjectAndConfig(String)} is one case: an
     * external-objects project linked to NO base configuration resolves successfully here, with a
     * null {@code config} and a usable {@code scope}. Only a tool that resolves everything through
     * the scope may use this entry; one that dereferences {@code config} must keep the other, which
     * still refuses that case rather than handing it a null.</p>
     *
     * @param projectName the project name from the tool parameters
     * @return a {@link ProjectContext}; check {@link ProjectContext#error} first
     */
    protected ProjectContext resolveProjectAndScope(String projectName)
    {
        return resolveProjectRoot(projectName, true);
    }

    /**
     * {@link #resolveProjectAndScope(String)} plus the TYPE/ROOT check: refuses when {@code fqn}
     * names a type this project kind cannot hold at all - a configuration type addressed at an
     * external-objects project, or a standalone external type addressed at a configuration.
     *
     * <p>Bound to context resolution ON PURPOSE. Every write tool has specialized dispatches
     * that resolve their own context and read the {@code Configuration} directly, and each one
     * that lacked this check answered about the WRONG project: a real owner found in the LINKED
     * base configuration and then "Owner object not found in transaction" when its BM id was
     * used in this project's model, or advice to "create it first" for something this project
     * can never hold. Making the check part of GETTING the context is what stops the next such
     * branch from having to remember it (issue #309).</p>
     *
     * @param projectName the project name from the tool parameters
     * @param fqn the FQN this call addresses; {@code null}/empty checks nothing extra
     * @return a {@link ProjectContext}; check {@link ProjectContext#error} first
     */
    protected ProjectContext resolveProjectAndScope(String projectName, String fqn)
    {
        ProjectContext ctx = resolveProjectAndScope(projectName);
        if (ctx.hasError() || fqn == null || fqn.isEmpty())
        {
            return ctx;
        }
        String hint = readPreparation(ctx.project, () -> preparationScope(ctx).addressingHint(fqn));
        if (!hint.isEmpty())
        {
            ctx.error = ToolResult.error("'" + fqn + "' cannot be addressed in project " //$NON-NLS-1$ //$NON-NLS-2$
                + "'" + projectName + "'." + hint).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            return ctx;
        }
        // Vendor support, checked here for the same reason as the hint: every FQN branch of a
        // writer gets its context from this call, before it writes anything (issue #642).
        ctx.error = vendorSupportRefusal(ctx.scope, fqn);
        return ctx;
    }

    /**
     * What this tool's FQN-addressed call does to its target, for the vendor-support check.
     * The default is {@link VendorSupportGuard.Intent#NONE}: not checked.
     *
     * @return the write intent
     */
    protected VendorSupportGuard.Intent writeIntent()
    {
        return VendorSupportGuard.Intent.NONE;
    }

    /**
     * The vendor-support refusal for this tool's write to {@code fqn}, as ready JSON.
     * Structural tokens use canonical English; programmatic Names keep their spelling and case.
     *
     * @param scope the project's resolution root
     * @param fqn the addressed FQN
     * @return the error JSON, or {@code null} when the write may proceed
     */
    final String vendorSupportRefusal(MetadataScope scope, String fqn)
    {
        String refusal = ReadToolExecution.readOnHost(scope.project(), getName() + ": support preflight",
            () -> VendorSupportGuard.refusalForFqn(HostKind.current() == HostKind.HEADLESS && scope.project() != null
                ? com.ditrix.edt.mcp.server.utils.ProjectContext.of(scope.project().getName())
                    .resolveMetadataRootInTransaction().scope() : scope,
                MetadataTypeUtils.toCanonicalEnglishFqn(fqn), writeIntent()));
        return refusal == null ? null : ToolResult.error(refusal).toJson();
    }

    /** The same rendering for an object already loaded inside the caller's transaction. */
    protected final String vendorSupportRefusal(EObject object, MetadataScope scope, String label,
        String callerAddress, String verb)
    {
        String refusal = VendorSupportGuard.refusalFor(object, scope,
            MetadataTypeUtils.toCanonicalEnglishFqn(label),
            MetadataTypeUtils.toCanonicalEnglishFqn(callerAddress), verb);
        return refusal == null ? null : ToolResult.error(refusal).toJson();
    }

    private ProjectContext resolveProjectRoot(String projectName, boolean allowNoConfiguration)
    {
        return resolveProjectRoot(projectName,
            ResourcesPlugin.getWorkspace().getRoot().getProject(projectName), allowNoConfiguration);
    }

    /** The same write gate with an already-resolved project, for lifecycle snapshot tests. */
    ProjectContext resolveProjectRoot(String projectName, IProject project, boolean allowNoConfiguration)
    {
        return ReadToolExecution.readOnHost(project, getName() + ": resolve root",
            () -> resolveProjectRootInBoundary(projectName, project, allowNoConfiguration));
    }

    private ProjectContext resolveProjectRootInBoundary(String projectName, IProject project,
        boolean allowNoConfiguration)
    {
        ProjectContext ctx = new ProjectContext();

        if (project == null || !project.exists())
        {
            // FQN: this class has its own nested ProjectContext, so the shared resolver's
            // standard not-found message is referenced fully-qualified.
            ctx.error = ToolResult.error(
                com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(projectName)).toJson();
            return ctx;
        }

        IConfigurationProvider configProvider = EdtAccess.projects().getConfigurationProvider();
        if (configProvider == null)
        {
            ctx.error = ToolResult.error("Configuration provider not available").toJson(); //$NON-NLS-1$
            return ctx;
        }

        Configuration config = configProvider.getConfiguration(project);
        MetadataScope scope = MetadataScope.of(project, config);
        // The project HAS no readable root (EDT never started it), so every FQN below would come
        // back "not found" about a project that is simply not up. Refused on BOTH paths - see
        // ProjectContext.unreadableExternalRootMessage.
        if (scope.externalRootUnavailable())
        {
            ctx.error = ToolResult.error(
                com.ditrix.edt.mcp.server.utils.ProjectContext.unreadableExternalRootMessage(
                    projectName)).toJson();
            return ctx;
        }
        // An EXTERNAL-OBJECTS project has no configuration of its own - its roots are its external
        // data processors / reports, and the provider answers with the linked BASE configuration
        // (null when there is none). A scope-driven caller can work without one; a caller that
        // dereferences the configuration cannot, and is refused with the reason. Issue #309.
        if (config == null && !(allowNoConfiguration && scope.isExternalObjects()))
        {
            ctx.error = ToolResult.error(
                com.ditrix.edt.mcp.server.utils.ProjectContext.noConfigurationMessage(
                    projectName, project, scope))
                    .toJson();
            return ctx;
        }

        ctx.project = project;
        ctx.config = config;
        ctx.scope = scope;
        return ctx;
    }

    /**
     * Returns the most specific failure message from an exception thrown by a BM
     * write task: the cause message when present, otherwise the exception's own.
     *
     * @param e the caught exception
     * @return the resolved message
     */
    public static String unwrapCauseMessage(Exception e)
    {
        String msg = e.getMessage();
        if (e.getCause() != null && e.getCause().getMessage() != null)
        {
            msg = e.getCause().getMessage();
        }
        return msg;
    }
}
