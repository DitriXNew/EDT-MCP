/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.WriteExportBarrier;
import com.ditrix.edt.mcp.server.utils.DcsAddress;

/** Tracks dispatch and export deadlines and handles the post-write barrier. */
final class DcsCallBudget
{
    private DcsCallBudget() { }

    /** The whole dcs write call is held at most this long, export included (the #803 transport budget). */
    static final long CALL_BUDGET_MS = 45_000L;

    /**
     * The least the export barrier waits even when the mutation itself used up the call budget: below it a
     * healthy export could not be confirmed at all, and the committed write would be reported as unconfirmed.
     */
    static final long MIN_EXPORT_BUDGET_MS = 5_000L;

    /**
     * Below this {@link WrittenObjectMarkers#collect} budget - what the call has left less the floors of
     * the marker reads ({@link WrittenObjectMarkers#collectBudgetWithin}) - the validation is not waited for.
     * It is the lower bound the metadata write tools give the same wait: the platform wait's slot hold is
     * sized by its timeout, so a shorter wait would let a wedged validation collect jobs faster, and the
     * object lookup before it would leave the wait no time to start.
     */
    static final long MIN_USEFUL_VALIDATION_MS = 5_000L;

    /**
     * The export-barrier budget of one dcs write: what is left of {@link #CALL_BUDGET_MS} after the mutation,
     * never below {@link #MIN_EXPORT_BUDGET_MS}. It replaces the shared {@link WriteExportBarrier#DEADLINE_MS}
     * for dcs only, so the export and the validation wait share the one call budget.
     *
     * @param startedAtMs when the call started, on {@link #monotonicMs()}
     * @param nowMs the current {@link #monotonicMs()}
     * @return the budget in milliseconds
     */
    static long exportBudgetMs(long startedAtMs, long nowMs)
    {
        return Math.max(MIN_EXPORT_BUDGET_MS, CALL_BUDGET_MS - Math.max(0L, nowMs - startedAtMs));
    }

    /**
     * The validation budget: what is left of {@link #CALL_BUDGET_MS} once the write and its export are done.
     * No floor - a call whose export used the budget up does not wait for validation and says so.
     *
     * @param startedAtMs when the call started, on {@link #monotonicMs()}
     * @param nowMs the current {@link #monotonicMs()}
     * @return the budget in milliseconds, zero or negative when spent
     */
    static long validationBudgetMs(long startedAtMs, long nowMs)
    {
        return CALL_BUDGET_MS - Math.max(0L, nowMs - startedAtMs);
    }
    /** The clock of the call budget: monotonic, so a wall-clock change neither grants nor takes time. */
    static long monotonicMs()
    {
        return System.nanoTime() / 1_000_000L;
    }

    /**
     * Converts a failed SWT handoff into the tool's structured error contract for every action; a write's
     * export barrier then waits only what is left of the call budget ({@link #exportBudgetMs}).
     *
     * @param startedAtMs when the call started, on {@link #monotonicMs()}
     */
    static String dispatchResult(String action, DcsAddress address, WriteScope scope,
        AtomicReference<String> result, Runnable handoff, long startedAtMs)
    {
        return dispatchResult(action, address, scope, result, handoff, startedAtMs,
            WriteExportBarrier.PLATFORM_FULL_HOLD);
    }

    /** The dispatch with the export platform as a seam. */
    static String dispatchResult(String action, DcsAddress address, WriteScope scope,
        AtomicReference<String> result, Runnable handoff, long startedAtMs, WriteExportBarrier.Environment exports)
    {
        try
        {
            handoff.run();
        }
        catch (RuntimeException e)
        {
            Log.error("Error dispatching DCS action='" + action + "' " + address, e); //$NON-NLS-1$ //$NON-NLS-2$
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            result.set(ToolResult.error("Could not dispatch DCS action='" + action + "' for '" //$NON-NLS-1$ //$NON-NLS-2$
                + address + "': " + message + ". Ensure EDT is open, re-open or clean the project, " //$NON-NLS-1$ //$NON-NLS-2$
                + "then retry action='" + action + "'.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (scope == null) return result.get();
        // Measured after the handoff: the mutation's own time is spent from the same call budget.
        return finalizeWriteResult(scope, result.get(), exports, exportBudgetMs(startedAtMs, monotonicMs()));
    }

    /** Completes exports off the UI thread before returning a mutation result. */
    static String finalizeWriteResult(WriteScope scope, String result)
    {
        return finalizeWriteResult(scope, result, WriteExportBarrier.PLATFORM);
    }

    static String finalizeWriteResult(WriteScope scope, String result, WriteExportBarrier.Environment environment)
    {
        return finalizeWriteResult(scope, result, environment, WriteExportBarrier.DEADLINE_MS);
    }

    /** Completes exports within {@code budgetMs}; a pending export names that budget. */
    static String finalizeWriteResult(WriteScope scope, String result, WriteExportBarrier.Environment environment,
        long budgetMs)
    {
        if (ToolResult.isErrorPayload(result)) return scope.markErrorAfterRecordedWrite(result);
        try
        {
            WriteExportBarrier.Outcome export = WriteExportBarrier.await(scope, budgetMs, environment);
            if (export.pendingProject() != null)
                return scope.markErrorAfterRecordedWrite(
                    WriteExportBarrier.notConfirmed(export.pendingProject(), budgetMs));
            if (!export.drained())
                return scope.markErrorAfterRecordedWrite(ToolResult.error(
                    "DCS changes committed, but EDT's export queue could not be observed. Nothing was rolled back. "
                    + "Check list_projects, save or resync_to_disk, then re-read dcs before retrying.").toJson());
            return result + "\n\n**Export drained:** `true`";
        }
        catch (RuntimeException e)
        {
            return scope.markErrorAfterRecordedWrite(ToolResult.error(
                "Could not confirm DCS export to disk: " + e.getMessage()
                + ". Nothing was rolled back. Check list_projects and resync_to_disk before retrying.").toJson());
        }
    }
}
