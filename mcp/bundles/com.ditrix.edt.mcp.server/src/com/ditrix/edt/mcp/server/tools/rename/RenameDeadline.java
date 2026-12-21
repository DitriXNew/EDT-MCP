/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.rename.HostedRename.IRenameAction;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/** Runs the bounded rename with admission-aware cleanup. */
public final class RenameDeadline
{
    private static final String THE_RENAME_OF = "The rename of '"; //$NON-NLS-1$

    private RenameDeadline()
    {
    }

    /**
     * Runs the rename under a hard deadline and translates anything but a completed run into an
     * actionable error.
     *
     * <p>The work runs in a {@link BoundedJob}, so the caller stops waiting when the deadline
     * elapses whatever the work does. At the deadline the job's monitor - the one handed to the
     * action - is cancelled: a preview's own passes poll it and stop, but EDT's refactoring polls
     * nothing and WILL run to completion on its own, and a confirm is not cut short by it at all.
     * Atomic admission decides whether the model could have changed; {@link RenameProgress.Phase} selects
     * recovery advice and can record a completed apply. An unadmitted mutation cannot start after the answer.
     *
     * @param objectFqn the rename target, for the message
     * @param newName the requested new Name, for the message
     * @param confirm whether this call was allowed to apply anything at all - a preview cannot
     *     reach the apply path, so no phase it times out in may be reported as possibly-applied
     * @param timeoutMs the bound, in milliseconds
     * @param action the rename action (production: {@link HostedRename#hostedAction}; tests substitute a
     *     controllable action to exercise the deadline without a workbench)
     * @return the action's own payload when it completed, otherwise the error JSON
     */
    public static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action)
    {
        return runRenameBounded(objectFqn, newName, confirm, timeoutMs, action, null);
    }

    /**
     * {@link #runRenameBounded(String, String, boolean, long, IRenameAction)} that also reports when
     * the bounded work has ACTUALLY ended, which after a timeout or an interruption is later than
     * this method's return: the deadline stops the waiting and cancels the monitor, not EDT's own
     * refactoring work.
     *
     * @param workEnded run exactly once when the work has ended - at once after a conclusive
     *     outcome, else ONLY on the Job's terminal notification. There is no time cap: work that
     *     never ends means EDT is wedged, and its place stays held until EDT is restarted;
     *     {@code null} for none
     */
    public static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action, Runnable workEnded)
    {
        return runRenameBounded(objectFqn, newName, confirm, timeoutMs, action, workEnded, null);
    }

    public static String runRenameBounded(String objectFqn, String newName, boolean confirm, long timeoutMs,
        IRenameAction action, Runnable workEnded, ConsentOperationBudget budget)
    {
        // The headless action seam has the same admission contract as production, even without an injected budget.
        if (confirm && budget == null) budget = new ConsentOperationBudget(timeoutMs, HostKind.HEADLESS);
        RenameProgress progress = new RenameProgress();
        AtomicReference<String> resultRef = new AtomicReference<>();

        BoundedJob.DeferredCleanup ended = workEnded == null ? null
            : BoundedJob.DeferredCleanup.untilJobFinished(workEnded);
        BoundedJob.Result result = null;
        try
        {
            // The Job manager delivers done() for every scheduled job once it ends - ran, raised,
            // or was cancelled before it started - and BoundedJob runs the callback itself when
            // scheduling raises. So the done notification is the release for every inconclusive
            // outcome; no timer stands in for it.
            // The job's own monitor goes to the action: BoundedJob cancels it at the deadline and
            // on an interruption (a cancel_job of the preview job), which is what stops a preview.
            result = ConsentOperationBudget.run(RenameOptions.NAME + ": " + objectFqn, timeoutMs, budget, //$NON-NLS-1$
                monitor -> resultRef.set(action.rename(progress, monitor)), ended == null ? null : ended::jobFinished);
        }
        finally
        {
            // Released at once only when the work provably ended or never started: COMPLETED,
            // TIMED_OUT_BEFORE_START (our cancel kept it from starting), or run() raising - it
            // raises only before the job is scheduled, from the scheduler after running the
            // callback itself, or with the work's Error after its Job ended. TIMED_OUT,
            // INTERRUPTED and NOT_RUN (a suspended Job manager may
            // still run the job) wait for the done notification.
            boolean conclusive = result == null
                || result.getOutcome() == BoundedJob.Outcome.COMPLETED
                || result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START;
            if (ended != null)
            {
                ended.afterBoundedWait(conclusive);
            }
        }

        // I6: with a budget the rename is admitted to its apply phase only against the live deadline, and a wait that
        // ended closed that deadline - an unadmitted rename changed nothing and cannot start after this answer.
        return outcome(new BoundedCall(objectFqn, newName, confirm, timeoutMs), budget, progress, result, resultRef);
    }

    /** What the bounded rename was asked to do, as its messages name it. */
    private record BoundedCall(String objectFqn, String newName, boolean confirm, long timeoutMs)
    {
    }

    private static String outcome(BoundedCall call, ConsentOperationBudget budget, RenameProgress progress,
        BoundedJob.Result result, AtomicReference<String> resultRef)
    {
        String objectFqn = call.objectFqn();
        String newName = call.newName();
        boolean confirm = call.confirm();
        long timeoutMs = call.timeoutMs();
        boolean admitted = ConsentOperationBudget.mutationAdmitted(budget);
        switch (result.getOutcome())
        {
        case TIMED_OUT:
            return ToolWaitBudget.markAfterAdmission(budget,
                RenameOutcome.timeoutError(objectFqn, newName, confirm, timeoutMs, progress.getPhase(), admitted));
        case TIMED_OUT_BEFORE_START:
            return RenameOutcome.notStartedError(objectFqn, newName, timeoutMs);
        case INTERRUPTED:
            return ToolWaitBudget.markAfterAdmission(budget,
                ToolResult.error(THE_RENAME_OF + objectFqn + "' was interrupted while " //$NON-NLS-1$
                    + "waiting for it. " + RenameOutcome.stateAdvice(confirm, progress.getPhase(), //$NON-NLS-1$
                        RenameOutcome.inspectorFor(objectFqn), admitted)).toJson());
        case NOT_RUN:
            return ToolResult.error(THE_RENAME_OF + objectFqn + "' was cancelled before it " //$NON-NLS-1$
                + "started, so nothing was renamed. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
            break;
        default:
            // Fail CLOSED on an outcome added to BoundedJob later. The old 'default: break' fell
            // through and returned the (possibly null) payload below, which for a cascade rename
            // means answering an agent with silence about a model it may have changed.
            return ToolWaitBudget.markAfterAdmission(budget,
                ToolResult.error(THE_RENAME_OF + objectFqn + "' ended in an unrecognised " //$NON-NLS-1$
                    + "state (" + result.getOutcome() + "). " //$NON-NLS-1$ //$NON-NLS-2$
                    + RenameOutcome.stateAdvice(confirm, progress.getPhase(), RenameOutcome.inspectorFor(objectFqn), admitted)).toJson());
        }

        Throwable failure = result.getFailure();
        if (failure != null)
        {
            // The service catches its own exceptions; reaching here means the hand-off to the UI
            // thread itself failed (a disposed display, a workbench shutting down).
            Log.error("Error in rename_metadata_object", failure); //$NON-NLS-1$
            return ConsentOperationBudget.markAfterAdmission(budget,
                RenameOutcome.markCompletedMutationError(ToolResult.error(failure.getMessage()).toJson(),
                    confirm, progress.getPhase()));
        }
        String answer = resultRef.get();
        return ConsentOperationBudget.markAfterAdmission(budget,
            RenameOutcome.markCompletedMutationError(answer, confirm, progress.getPhase()));
    }
}
