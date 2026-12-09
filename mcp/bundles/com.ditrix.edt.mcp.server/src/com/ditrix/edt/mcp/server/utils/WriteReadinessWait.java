/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * The optional {@code waitForReadySeconds} of a metadata writer (#582): before any change, wait - bounded - for the
 * write gates (lifecycle and derived-data build) to open instead of refusing at once.
 * <p>
 * The wait only re-asks the gates the writer already has ({@link LifecycleWaiter#waitForQuiescence} polls them), so
 * what "ready" means is never defined twice. It runs strictly BEFORE the writer's own pre-flight, consent, UI-thread
 * hand-off and transaction; a gate that does not open in time is answered with the refusal the caller would have got
 * without the wait, plus a note that the wait was made. Never taken on the SWT thread.
 */
public final class WriteReadinessWait
{
    /** The tool parameter. */
    public static final String KEY = "waitForReadySeconds"; //$NON-NLS-1$

    /** A gate must stay open this long before the wait ends: restart and build phases flicker between jobs. */
    public static final long QUIET_MS = 1_000L;

    private WriteReadinessWait()
    {
    }

    /** How a wait ended. */
    public enum Outcome
    {
        /** The gates were open at once, or opened within the wait. */
        READY,
        /** The wait ran out with a gate still closed. */
        TIMED_OUT,
        /** The calling thread was interrupted (the call was cancelled). */
        INTERRUPTED
    }

    /**
     * The requested wait in whole seconds; {@code 0} when omitted. A malformed, negative or too large value is an
     * error - never silently clamped.
     *
     * @param params the tool arguments
     * @param maxSeconds the largest accepted value
     * @return the seconds, or {@code null} when the value is invalid ({@link #invalidMessage})
     */
    public static Integer requestedSeconds(Map<String, String> params, int maxSeconds)
    {
        try
        {
            return Integer.valueOf(JsonUtils.extractStrictInt(params, KEY, 0, 0, maxSeconds));
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    /**
     * The refusal text for an invalid value.
     *
     * @param params the tool arguments
     * @param maxSeconds the largest accepted value
     * @return the message, or {@code null} when the value is absent or valid
     */
    public static String invalidMessage(Map<String, String> params, int maxSeconds)
    {
        if (requestedSeconds(params, maxSeconds) != null)
        {
            return null;
        }
        return KEY + " must be an integer from 0 to " + maxSeconds + " (seconds), but was '" //$NON-NLS-1$ //$NON-NLS-2$
            + params.get(KEY) + "'. Omit it or pass 0 to refuse at once while the project is not ready."; //$NON-NLS-1$
    }

    /**
     * Waits until {@code gate} reports no refusal. The first read is immediate and the wait is made only when it
     * refuses.
     *
     * @param gate the writer's own gate: a refusal text while the project is not ready, else {@code null}
     * @param waitMs the bound in milliseconds
     * @param quietMs how long the gate must stay open
     * @return how the wait ended
     */
    public static Outcome await(Supplier<String> gate, long waitMs, long quietMs)
    {
        if (gate.get() == null)
        {
            return Outcome.READY;
        }
        if (LifecycleWaiter.waitForQuiescence(() -> gate.get() != null, waitMs, quietMs))
        {
            return Outcome.READY;
        }
        return Thread.currentThread().isInterrupted() ? Outcome.INTERRUPTED : Outcome.TIMED_OUT;
    }

    /**
     * The answer of a wait that did not end ready: the refusal the caller would have got, naming the wait.
     *
     * @param refusal the gate's last refusal (JSON error or plain text)
     * @param outcome {@link Outcome#TIMED_OUT} or {@link Outcome#INTERRUPTED}
     * @param waitSeconds the requested wait
     * @return the error JSON
     */
    public static String refusal(String refusal, Outcome outcome, int waitSeconds)
    {
        String base = refusal == null ? ToolResult.error("The project is not ready.").toJson() //$NON-NLS-1$
            : ToolResult.isErrorPayload(refusal) ? refusal : ToolResult.error(refusal).toJson();
        String note = outcome == Outcome.INTERRUPTED
            ? "The wait for the project to become ready (" + KEY + "=" + waitSeconds //$NON-NLS-1$ //$NON-NLS-2$
                + ") was interrupted. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE //$NON-NLS-1$
            : "Waited " + waitSeconds + " s (" + KEY + ") and the project is still not ready. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
        return ToolResult.appendErrorNote(base, note);
    }
}
