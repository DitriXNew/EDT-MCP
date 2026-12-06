/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.McpServer;

/**
 * Envelopes complete caller-side phases, including native lookups and result assembly.
 * A timed-out phase cannot enter a later phase. Native work already entered is not preemptible.
 * See {@link MetadataCascadeBudget} for the ordered budget ledger and ToolWaitBudgetTest for its ratchet.
 */
public final class ToolWaitBudget
{
    /** Shared allowance around the explicit debug wait: target/request/settle and snapshot/JSON. */
    public static final long DEBUG_AUXILIARY_MS = 10_000L;
    public static final int MAX_DEBUG_WAIT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)(DEBUG_AUXILIARY_MS / 1000L);

    private static final ThreadLocal<BoundedJob.Deadline> CURRENT = new ThreadLocal<>();

    private ToolWaitBudget()
    {
    }

    /** The explicit event wait gets timeoutMs; all surrounding work shares a finite extra allowance. */
    public static String debugCall(String name, long timeoutMs, Supplier<String> work, boolean mayMutate)
    {
        return call(name, timeoutMs + DEBUG_AUXILIARY_MS, work, mayMutate);
    }

    public static String call(String name, long timeoutMs, Supplier<String> work, boolean mayMutate)
    {
        return call(name, timeoutMs, work, mayMutate, System::nanoTime);
    }

    /** Clock seam for tests of timeout during lookup, cleanup, and result serialization. */
    public static String call(String name, long timeoutMs, Supplier<String> work, boolean mayMutate,
        LongSupplier nanoTime)
    {
        return call(name, timeoutMs, work, mayMutate, new BoundedJob.Deadline(timeoutMs, nanoTime));
    }

    static String call(String name, long timeoutMs, Supplier<String> work, boolean mayMutate,
        BoundedJob.Deadline deadline)
    {
        AtomicReference<String> answer = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.runWithDeadline(name, deadline, monitor -> {
            BoundedJob.Deadline previous = CURRENT.get();
            CURRENT.set(deadline);
            try
            {
                checkActive();
                answer.set(work.get());
            }
            finally
            {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        }, null);
        if (result.isSuccess()) return answer.get();
        String reason = result.getFailure() == null ? result.getOutcome().name()
            : PlatformFailures.describe(result.getFailure());
        String message = name + " did not complete within its " + timeoutMs + "ms budget (" + reason //$NON-NLS-1$ //$NON-NLS-2$
            + "). Work already entered may still be running; inspect the current state before retrying."; //$NON-NLS-1$
        return (mayMutate ? ToolResult.errorWithUnknownMutationOutcome(message) : ToolResult.error(message)).toJson();
    }

    /** Check immediately before an action following a potentially stalled native lookup. */
    public static void checkActive()
    {
        BoundedJob.Deadline deadline = CURRENT.get();
        if (deadline != null && deadline.remainingMs() == 0L) throw new OperationCanceledException();
    }
}
