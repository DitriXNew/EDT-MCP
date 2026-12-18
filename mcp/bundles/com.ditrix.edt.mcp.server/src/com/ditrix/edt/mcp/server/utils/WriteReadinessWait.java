/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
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

    /** The caller-side wait for the background job a positive {@link #KEY} starts (#582). */
    public static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /**
     * The {@code reason} of a write job refused because another job holds the project (or the write-job limit is
     * reached): it did not run, and the caller repeats its own call after that job ends.
     */
    public static final String REASON_BUSY = "busyWithAnotherJob"; //$NON-NLS-1$

    /** Default {@link #KEY_WAIT_SECONDS}. */
    public static final int DEFAULT_WAIT_SECONDS = 20;

    /** Largest {@link #KEY_WAIT_SECONDS}: the same transport-safe poll as every other job tool. */
    public static final int MAX_WAIT_SECONDS = 45;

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
        INTERRUPTED,
        /** The background job that waits was cancelled, or its budget ran out. */
        CANCELLED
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
            return Integer.valueOf(JsonNumbers.extractStrictInt(params, KEY, 0, 0, maxSeconds));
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
     * The refusal text for {@link #KEY_WAIT_SECONDS}: it applies only to the job a positive {@link #KEY} starts, so
     * without one it is refused rather than silently ignored; with one it must be an integer 0..45.
     *
     * @param params the tool arguments
     * @param maxReadySeconds the largest accepted {@link #KEY}
     * @return the message, or {@code null} when absent or valid
     */
    public static String waitSecondsInvalidMessage(Map<String, String> params, int maxReadySeconds)
    {
        return waitSecondsInvalidMessage(params, maxReadySeconds, null, false);
    }

    /**
     * {@link #waitSecondsInvalidMessage(Map, int)} for a tool that also runs a call as a job without {@link #KEY}
     * (#1080: a confirmed delete).
     *
     * @param params the tool arguments
     * @param maxReadySeconds the largest accepted {@link #KEY}
     * @param jobByDefaultWhen the argument that makes such a call, e.g. {@code confirm=true}; {@code null}: none
     * @param jobByDefault whether this call is one
     * @return the message, or {@code null} when absent or valid
     */
    public static String waitSecondsInvalidMessage(Map<String, String> params, int maxReadySeconds,
        String jobByDefaultWhen, boolean jobByDefault)
    {
        if (!params.containsKey(KEY_WAIT_SECONDS))
        {
            return null;
        }
        Integer ready = requestedSeconds(params, maxReadySeconds);
        if (ready == null || (ready.intValue() <= 0 && !jobByDefault))
        {
            if (jobByDefaultWhen != null)
            {
                return KEY_WAIT_SECONDS + " applies only with " + KEY + " > 0 or " + jobByDefaultWhen //$NON-NLS-1$ //$NON-NLS-2$
                    + " (the call then runs as a background job). Omit " + KEY_WAIT_SECONDS + " on this call."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return KEY_WAIT_SECONDS + " applies only with " + KEY + " > 0 (the call then runs as a background " //$NON-NLS-1$ //$NON-NLS-2$
                + "job). Omit " + KEY_WAIT_SECONDS + ", or pass a positive " + KEY + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS,
            MAX_WAIT_SECONDS) == null)
        {
            return KEY_WAIT_SECONDS + " must be an integer from 0 to " + MAX_WAIT_SECONDS + ", but was '" //$NON-NLS-1$ //$NON-NLS-2$
                + BackgroundJobPolling.asSent(params.get(KEY_WAIT_SECONDS)) + "'. Pass 0 to return the jobId at once, or omit it to wait up to " //$NON-NLS-1$
                + DEFAULT_WAIT_SECONDS + " seconds in this call."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Waits until {@code gate} reports no refusal. The first read is immediate and the wait is made only when it
     * refuses.
     *
     * @param gate the writer's own gate: a refusal text while the project is not ready, else {@code null}
     * @param waitMs the bound in milliseconds
     * @param quietMs how long the gate must stay open
     * @param cancelled whether the job that waits was cancelled or ran out of its budget (asked as well as the interrupt: a cancel before the commit interrupts the worker, a budget expiry may not)
     * @return how the wait ended
     */
    public static Outcome await(Supplier<String> gate, long waitMs, long quietMs, BooleanSupplier cancelled)
    {
        if (cancelled.getAsBoolean())
        {
            return Outcome.CANCELLED;
        }
        if (gate.get() == null)
        {
            return Outcome.READY;
        }
        if (LifecycleWaiter.waitForQuiescence(() -> gate.get() != null, waitMs, quietMs, cancelled))
        {
            return Outcome.READY;
        }
        if (cancelled.getAsBoolean())
        {
            return Outcome.CANCELLED;
        }
        return Thread.currentThread().isInterrupted() ? Outcome.INTERRUPTED : Outcome.TIMED_OUT;
    }

    /**
     * The answer of a wait that did not end ready: the refusal the caller would have got, naming the wait.
     *
     * @param refusal the gate's last refusal (JSON error or plain text)
     * @param outcome {@link Outcome#TIMED_OUT}, {@link Outcome#INTERRUPTED} or {@link Outcome#CANCELLED}
     * @param waitSeconds the requested wait
     * @return the error JSON
     */
    public static String refusal(String refusal, Outcome outcome, int waitSeconds)
    {
        String base;
        if (refusal == null)
        {
            base = ToolResult.error("The project is not ready.").toJson(); //$NON-NLS-1$
        }
        else
        {
            base = ToolResult.isErrorPayload(refusal) ? refusal : ToolResult.error(refusal).toJson();
        }
        String note;
        if (outcome == Outcome.CANCELLED)
        {
            note = "The job was cancelled (or ran out of its budget) while waiting for the project to become ready. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
        }
        else if (outcome == Outcome.INTERRUPTED)
        {
            note = "The wait for the project to become ready (" + KEY + "=" + waitSeconds //$NON-NLS-1$ //$NON-NLS-2$
                + ") was interrupted. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE; //$NON-NLS-1$
        }
        else
        {
            note = "Waited " + waitSeconds + " s (" + KEY + ") and the project is still not ready. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;
        }
        return ToolResult.appendErrorNote(base, note);
    }
}
