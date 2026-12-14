// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonObject;

/** Summarizes applied, failed and skipped steps and marks the strongest known mutation outcome. */
final class MetadataBatchResult
{
    private MetadataBatchResult()
    {
    }

    /** Why the batch stopped, and what the failed step's answer proved ({@code null}: stopped between steps). */
    record BatchStop(String reason, WriteOutcome.Kind kind, String message, boolean committed)
    {
        BatchStop(String reason, WriteOutcome.Kind kind, String message)
        {
            this(reason, kind, message, false);
        }
    }

    private static Map<String, Object> failedStep(MetadataChangeBatch.Step step, String reason, String message)
    {
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("index", step.index()); //$NON-NLS-1$
        failed.put(McpKeys.ACTION, step.action());
        failed.put("fqn", step.fqn()); //$NON-NLS-1$
        failed.put(MetadataBatchRunner.KEY_REASON, reason);
        failed.put("message", message); //$NON-NLS-1$
        return failed;
    }

    static String terminal(MetadataChangeBatch batch, List<Map<String, Object>> entries,
        List<Integer> completed, BatchStop failure, List<MetadataChangeBatch.Step> rest)
    {
        List<MetadataChangeBatch.Step> steps = batch.steps();
        Map<String, Object> out = new LinkedHashMap<>();
        boolean ok = failure == null;
        out.put(MetadataBatchRunner.KEY_SUCCESS, ok);
        out.put(McpKeys.ACTION, ok ? "executed" : "stopped"); //$NON-NLS-1$ //$NON-NLS-2$
        out.put(McpKeys.PROJECT_NAME, batch.projectName());
        out.put("stepCount", steps.size()); //$NON-NLS-1$
        out.put("completedSteps", completed); //$NON-NLS-1$
        List<Integer> notExecuted = new ArrayList<>();
        List<JsonObject> remaining = new ArrayList<>();
        MetadataChangeBatch.Step failedStep = failure == null || failure.kind == null
            ? null : steps.get(entries.size() - 1);
        boolean uncertain = failedStep != null && failure.kind != WriteOutcome.Kind.NOT_APPLIED;
        appendRemaining(entries, rest, notExecuted, remaining, failedStep, uncertain);
        out.put("outcomeUnknownSteps", unknownSteps(failure, failedStep)); //$NON-NLS-1$
        List<Integer> notPersisted = notPersisted(entries);
        out.put("appliedNotPersistedSteps", notPersisted); //$NON-NLS-1$
        out.put("notExecutedSteps", notExecuted); //$NON-NLS-1$
        out.put("steps", entries); //$NON-NLS-1$
        String persistence = MetadataBatchPersistence.persistence(entries, failure);
        out.put(MetadataBatchRunner.KEY_PERSISTENCE, persistence);
        out.put("writtenProjects", MetadataBatchPersistence.written(entries)); //$NON-NLS-1$
        if (ok)
        {
            out.put(McpKeys.MESSAGE, "All " + steps.size() + " step(s) were applied."); //$NON-NLS-1$ //$NON-NLS-2$
            return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
        }
        if (failedStep != null)
        {
            out.put("failedStep", failedStep(failedStep, failure.reason, failure.message)); //$NON-NLS-1$
        }
        out.put(MetadataBatchRunner.KEY_REASON, failure.reason);
        out.put(ToolResult.KEY_ERROR, summary(completed, failedStep, failure, notExecuted, notPersisted));
        out.put("retry", MetadataBatchAnswers.retry(!uncertain, retryInstruction(completed, failedStep, uncertain, failure), remaining)); //$NON-NLS-1$
        String json = com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
        return markFailure(json, completed, notPersisted, failure);
    }

    private static void appendRemaining(List<Map<String, Object>> entries, List<MetadataChangeBatch.Step> rest,
        List<Integer> notExecuted, List<JsonObject> remaining, MetadataChangeBatch.Step failedStep, boolean uncertain)
    {
        if (failedStep != null && !uncertain)
        {
            remaining.add(failedStep.sent());
        }
        for (MetadataChangeBatch.Step step : rest)
        {
            notExecuted.add(step.index());
            remaining.add(step.sent());
            entries.add(MetadataBatchAnswers.entry(step, "notExecuted", null)); //$NON-NLS-1$
        }
    }

    private static List<Integer> unknownSteps(BatchStop failure, MetadataChangeBatch.Step failedStep)
    {
        return failedStep != null && failure != null && failure.kind == WriteOutcome.Kind.OUTCOME_UNKNOWN
            ? List.of(failedStep.index()) : List.of();
    }

    private static List<Integer> notPersisted(List<Map<String, Object>> entries)
    {
        List<Integer> notPersisted = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            if ("appliedNotPersisted".equals(entry.get(MetadataBatchRunner.KEY_STATUS))) //$NON-NLS-1$
            {
                notPersisted.add((Integer)entry.get("index")); //$NON-NLS-1$
            }
        }
        return notPersisted;
    }

    private static String markFailure(String json, List<Integer> completed, List<Integer> notPersisted, BatchStop failure)
    {
        // The batch's own marker, by the strongest known state: an applied step (on disk or not) is a commit, which
        // outranks an unknown outcome; an unknown first step with nothing applied before it is an unknown outcome.
        if (!completed.isEmpty() || !notPersisted.isEmpty() || failure.committed)
        {
            return MutationMarkers.markErrorAfterMutation(json);
        }
        return failure.kind == WriteOutcome.Kind.OUTCOME_UNKNOWN ? MutationMarkers.markErrorWithUnknownMutationOutcome(json)
            : json;
    }

    private static String summary(List<Integer> completed, MetadataChangeBatch.Step failedStep, BatchStop failure,
        List<Integer> notExecuted, List<Integer> notPersisted)
    {
        return "The batch stopped: steps " + completed + " applied; " //$NON-NLS-1$ //$NON-NLS-2$
            + (notPersisted.isEmpty() ? "" : "steps " + notPersisted + " applied in the model but NOT on disk " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "(appliedNotPersistedSteps); ") //$NON-NLS-1$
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
            + "check this job (jobId of this answer) with get_job_status."; //$NON-NLS-1$
    }
}
