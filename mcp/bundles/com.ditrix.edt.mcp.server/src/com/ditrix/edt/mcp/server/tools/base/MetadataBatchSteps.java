// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchResult.BatchStop;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner.Env;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BatchConsentGrant;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonObject;

/** Executes approved writes, tracking the first handoff and the first failed step. */
final class MetadataBatchSteps
{
    private MetadataBatchSteps()
    {
    }

    /** The job a batch runs in: its readiness wait, its progress reporter and its commit and stop flags. */
    record JobRun(long readyMs, BackgroundJobs.ProgressReporter progress, AtomicBoolean committed,
        AtomicBoolean stop)
    {
    }

    static String runSteps(Env env, MetadataChangeBatch batch, String hash, Map<Integer, String> scopeHashes,
        Set<Integer> covered, JobRun job, BooleanSupplier cancelled)
    {
        long readyMs = job.readyMs();
        BackgroundJobs.ProgressReporter progress = job.progress();
        AtomicBoolean committed = job.committed();
        AtomicBoolean stop = job.stop();
        String batchId = UUID.randomUUID().toString().substring(0, 8);
        List<MetadataChangeBatch.Step> steps = batch.steps();
        List<Map<String, Object>> entries = new ArrayList<>();
        List<Integer> completed = new ArrayList<>();
        BatchStop failure = null;
        int next = 0;
        while (failure == null && next < steps.size())
        {
            MetadataChangeBatch.Step step = steps.get(next);
            if (committed.get() && cancelled.getAsBoolean())
            {
                // 'next' stays on this step, so it is reported with the steps that did not run.
                stop.set(true);
                failure = new BatchStop("stoppedBetweenSteps", null, "The batch ended before step " + step.index() //$NON-NLS-1$ //$NON-NLS-2$
                    + " (cancelled or out of its job budget). Steps before it stay applied."); //$NON-NLS-1$
            }
            else
            {
                BatchConsentGrant grant = covered.contains(step.index())
                    ? new BatchConsentGrant(batchId, hash, step.toolName(), MetadataBatchForms.canonicalTargets(step))
                    : null;
                AbstractMetadataWriteTool.WriteRun run = new AbstractMetadataWriteTool.WriteRun(readyMs,
                    () -> beforeHandOff(progress, committed, stop, cancelled), cancelled, progress::retainSlot, grant,
                    !completed.isEmpty());
                String answer = executeStep(env, batch, step, scopeHashes, run);
                WriteOutcome.Kind kind = WriteOutcome.classify(answer);
                entries.add(MetadataBatchAnswers.entry(step, statusOf(kind), answer));
                if (kind == WriteOutcome.Kind.APPLIED)
                {
                    completed.add(step.index());
                    progress.add("Step " + step.index() + " (" + step.action() + ") applied."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                }
                else
                {
                    JsonObject failedAnswer = WriteOutcome.parse(answer);
                    failure = new BatchStop(reasonOf(kind, answer, stop.get()), kind, MetadataChangeBatch.messageOf(answer),
                        failedAnswer != null && WriteOutcome.committed(failedAnswer));
                }
                next++;
            }
        }
        return MetadataBatchResult.terminal(batch, entries, completed, failure, steps.subList(Math.min(next, steps.size()), steps.size()));
    }

    private static String executeStep(Env env, MetadataChangeBatch batch, MetadataChangeBatch.Step step,
        Map<Integer, String> scopeHashes, AbstractMetadataWriteTool.WriteRun run)
    {
        try
        {
            Map<String, String> stepParams = stepParams(batch, step, true);
            String scope = scopeHashes.get(step.index());
            if (scope != null && !MetadataBatchForms.formTouchedEarlier(batch, step))
            {
                stepParams.put(MetadataBatchRunner.KEY_EXPECTED_HASH, scope); // the delete's own form-scope guard, as previewed
            }
            return env.steps().execute(env.tools().apply(step.toolName()), stepParams, run);
        }
        catch (RuntimeException e)
        {
            Log.error(MetadataBatchRunner.NAME + " step " + step.index() + " threw", e); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResult.errorWithUnknownMutationOutcome(step.toolName() + " failed: " //$NON-NLS-1$
                + PlatformFailures.describe(e) + ". " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL).toJson(); //$NON-NLS-1$
        }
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

    static Map<String, String> stepParams(MetadataChangeBatch batch, MetadataChangeBatch.Step step,
        boolean write)
    {
        Map<String, String> params = new LinkedHashMap<>(step.arguments());
        params.put(McpKeys.PROJECT_NAME, batch.projectName());
        if (write && MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
        {
            params.put(MetadataBatchRunner.KEY_CONFIRM, "true"); //$NON-NLS-1$
        }
        return params;
    }
}
