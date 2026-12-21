// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.rename;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.ConfirmedWriteJob;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight.CascadeSettler;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/**
 * Runs a confirmed rename as a job that holds its project (#1080). The settle, the native planning, the consent
 * prompt and every check before the apply run inside the job, in the order of the rename itself; the job commits
 * right before the cascade rewrites the model ({@link RenameProgress#admitApply()}).
 */
public final class RenameConfirmJobs
{
    private static final String COMMITTED = "EDT is applying the rename: from here it cannot be cancelled."; //$NON-NLS-1$

    private final CascadeSettler cascadeSettler;
    private final BackgroundJobs jobs;
    private final UnaryOperator<String> unknownProject;

    /** @param unknownProject the refusal for a project the workspace does not have, or {@code null} to go on */
    public RenameConfirmJobs(CascadeSettler cascadeSettler, BackgroundJobs jobs, UnaryOperator<String> unknownProject)
    {
        this.cascadeSettler = cascadeSettler;
        this.jobs = jobs;
        this.unknownProject = unknownProject;
    }

    /** The bounded rename and its report, run after the settle. */
    @FunctionalInterface
    interface Apply
    {
        /**
         * @param commitApply asked right before the cascade changes the model; {@code false} means it must not
         * @param slot the hold on the project, released when EDT's work has really ended
         */
        String run(BooleanSupplier commitApply, Supplier<Runnable> slot);
    }

    String submit(String projectName, String objectFqn, String newName, long timeoutMs, int waitSeconds, Apply apply)
    {
        String unknown = unknownProject.apply(projectName);
        if (unknown != null)
        {
            return ToolResult.error(unknown).toJson();
        }
        String accepted = "Accepted the rename of " + MetadataTypeUtils.normalizeFqn(objectFqn) + " -> " + newName + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String inspect = "Check with " + RenameOutcome.inspectorFor(objectFqn) //$NON-NLS-1$
            + " / get_project_errors which name exists before renaming again."; //$NON-NLS-1$
        ConfirmedWriteJob.Call call = new ConfirmedWriteJob.Call(RenameOptions.NAME, projectName, accepted,
            jobBudgetMs(timeoutMs), cancelledError(objectFqn, newName), inspect);
        return ConfirmedWriteJob.run(jobs, call, waitSeconds, steps -> {
            steps.reached("Draining the derived-data pipeline"); //$NON-NLS-1$
            String building = settle(projectName);
            if (building != null)
            {
                return building;
            }
            if (steps.cancelled())
            {
                return cancelledError(objectFqn, newName);
            }
            steps.reached("Computing the change points on EDT's UI thread, then asking for consent where EDT asks for " //$NON-NLS-1$
                + "it; nothing is renamed yet"); //$NON-NLS-1$
            return apply.run(() -> steps.commit(COMMITTED), steps::retainSlot);
        }, job -> pending(job, objectFqn, newName));
    }

    /** Drains the pipeline: a busy reference index can produce an incomplete cascade. */
    private String settle(String projectName)
    {
        String building = ToolWaitBudget.call(RenameOptions.NAME + " preflight", RenameOptions.SETTLE_TIMEOUT_MS, //$NON-NLS-1$
            () -> cascadeSettler.settle(projectName, ToolWaitBudget.innerWaitMs(MetadataCascadeBudget.SETTLE_WAIT_MS)),
            false);
        if (building == null)
        {
            return null;
        }
        return ToolResult.isErrorPayload(building) ? building : ToolResult.error(building).toJson();
    }

    /** Every phase of a confirm with this bound, on the larger host; it ends the job only before the apply. */
    private static long jobBudgetMs(long timeoutMs)
    {
        return Math.max(MetadataCascadeBudget.Path.RENAME_CONFIRM.totalMs(timeoutMs, HostKind.WINDOWED),
            MetadataCascadeBudget.Path.RENAME_CONFIRM.totalMs(timeoutMs, HostKind.HEADLESS));
    }

    /** The error of a confirm that a cancellation stopped before the cascade. */
    static String cancelledError(String objectFqn, String newName)
    {
        return ToolResult.error("The rename of '" + objectFqn + "' to '" + newName + "' was cancelled before EDT " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "applied it. Nothing was renamed.").toJson(); //$NON-NLS-1$
    }

    private static String pending(JobSnapshot job, String objectFqn, String newName)
    {
        return "**Pending:** the rename of '" + objectFqn + "' -> '" + newName + "' continues in background job `" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + job.getId() + "`. " + (job.isCommitted() ? COMMITTED //$NON-NLS-1$
                : "Nothing is renamed yet; `cancel_job` stops it only until EDT starts applying the rename.") //$NON-NLS-1$
            + " Poll `get_job_status` with `jobId=\"" + job.getId() + "\"`: its Result or Error is the answer of " //$NON-NLS-1$ //$NON-NLS-2$
            + "this call. Do not repeat the confirm and do not edit the project until it ends.\n\n" //$NON-NLS-1$
            + BackgroundJobRenderer.render(job);
    }
}
