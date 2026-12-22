/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * Envelopes complete caller-side phases, including native lookups and result assembly.
 * <p>
 * The answer is a function of two facts, both decided by ONE atomic admission against the phase deadline:
 * did the work enter, and did it begin a mutation ({@link #beginMutation()}). Any non-success closes admission,
 * so a work that had not entered never will. Success returns the work's answer; never entered says nothing ran;
 * entered without a mutation says the read did not finish; a begun mutation (or one an earlier phase recorded)
 * says the outcome is unknown. Native work already entered is not preemptible. An error the work itself answers
 * after its mutation was admitted is marked unknown too: no exception or error after admission reads as an
 * ordinary failure.
 * <p>
 * Inner waits of an enveloped phase take {@link #innerWaitMs(long)}, so every phase keeps
 * {@link #PHASE_SLACK_MS} after its last inner wait and the inner wait's own answer is the one returned.
 * See {@link MetadataCascadeBudget} for the phase registry and its ratchets.
 */
public final class ToolWaitBudget
{
    /** Setup/teardown/serialization a phase keeps after its inner waits; reserved by every enveloped phase. */
    public static final long PHASE_SLACK_MS = 2_000L;

    /** Shared allowance around the explicit debug wait: target/request/settle and snapshot/JSON. */
    public static final long DEBUG_AUXILIARY_MS = 10_000L;
    public static final int MAX_DEBUG_WAIT_SECONDS = ServerTiming.MAX_TOOL_WAIT_SECONDS
        - (int)(DEBUG_AUXILIARY_MS / 1000L);

    private static final ThreadLocal<Phase> CURRENT = new ThreadLocal<>();

    /** Entry evidence of one phase; written and read only while holding its deadline's monitor. */
    private static final class Phase
    {
        final BoundedJob.Deadline deadline;
        boolean entered;
        boolean mutating;

        Phase(BoundedJob.Deadline deadline)
        {
            this.deadline = deadline;
        }
    }

    private ToolWaitBudget()
    {
    }

    /** The explicit event wait gets timeoutMs; all surrounding work shares a finite extra allowance. */
    public static String debugCall(String name, long timeoutMs, Supplier<String> work)
    {
        return call(name, timeoutMs + DEBUG_AUXILIARY_MS, work, false);
    }

    /**
     * @param priorMutation an earlier phase of this call already recorded a mutation, so no failure of this one
     *     may be reported as "nothing ran"
     */
    public static String call(String name, long timeoutMs, Supplier<String> work, boolean priorMutation)
    {
        return call(name, timeoutMs, work, priorMutation, (Runnable)null);
    }

    /**
     * @param workEnded run once when the work can no longer touch what it was given: before this method returns on a
     *     conclusive outcome (finished, or never entered), else on the Job's terminal notification; {@code null} for
     *     none
     */
    public static String call(String name, long timeoutMs, Supplier<String> work, boolean priorMutation,
        Runnable workEnded)
    {
        return call(name, timeoutMs, work, priorMutation, new BoundedJob.Deadline(timeoutMs), workEnded);
    }

    /** Clock seam for tests of timeout during lookup, cleanup, and result serialization. */
    public static String call(String name, long timeoutMs, Supplier<String> work, boolean priorMutation,
        LongSupplier nanoTime)
    {
        return call(name, timeoutMs, work, priorMutation, new BoundedJob.Deadline(timeoutMs, nanoTime), null);
    }

    static String call(String name, long timeoutMs, Supplier<String> work, boolean priorMutation,
        BoundedJob.Deadline deadline, Runnable workEnded)
    {
        Phase phase = new Phase(deadline);
        BoundedJob.DeferredCleanup ended = BoundedJob.DeferredCleanup.untilJobFinished(
            workEnded == null ? () -> { } : workEnded);
        AtomicReference<String> answer = new AtomicReference<>();
        BoundedJob.Result result;
        boolean entered;
        boolean mutating;
        // BoundedJob raises only before scheduling, or after the work ended: either way nothing runs any more.
        boolean conclusive = true;
        try
        {
            result = BoundedJob.runWithDeadline(name, deadline, monitor -> {
                Phase previous = CURRENT.get();
                CURRENT.set(phase);
                try
                {
                    synchronized (phase.deadline)
                    {
                        if (!phase.deadline.admit()) throw new OperationCanceledException();
                        phase.entered = true;
                    }
                    answer.set(work.get());
                }
                finally
                {
                    if (previous == null) CURRENT.remove();
                    else CURRENT.set(previous);
                }
            }, ended::jobFinished);
            synchronized (phase.deadline)
            {
                if (!result.isSuccess()) phase.deadline.close();
                entered = phase.entered;
                mutating = phase.mutating;
            }
            conclusive = result.getOutcome() == BoundedJob.Outcome.COMPLETED || !entered;
        }
        finally
        {
            ended.afterBoundedWait(conclusive);
        }
        return classify(name, timeoutMs, result, answer.get(), entered, mutating, priorMutation);
    }

    /** The single classifier for errors of a consent operation, using its atomic admission record (I3/I6). */
    public static String markAfterAdmission(ConsentOperationBudget budget, String answer)
    {
        return MutationMarkers.markErrorAfterAdmittedMutation(answer, ConsentOperationBudget.mutationAdmitted(budget));
    }

    /**
     * The whole outcome table (MODEL.md I3/I6): completion chooses the failure text, admission and recorded
     * evidence choose the mutation marker. An answer sampled after expiry can supply stronger mutation evidence,
     * never a late success. Package-visible for the parameterized matrix.
     */
    static String classify(String name, long timeoutMs, BoundedJob.Result result, String answer,
        boolean entered, boolean mutating, boolean priorMutation)
    {
        BoundedJob.Outcome outcome = result.getOutcome();
        Throwable failure = result.getFailure();
        if (outcome != BoundedJob.Outcome.COMPLETED || failure != null)
        {
            boolean errorPayload = ToolResult.isErrorPayload(answer);
            JsonObject observed = errorPayload ? JsonParser.parseString(answer).getAsJsonObject() : new JsonObject();
            boolean recorded = new JsonPrimitive(true).equals(observed.get(ToolResult.KEY_MUTATION_COMMITTED))
                || new JsonPrimitive(true).equals(observed.get(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
            long seconds = Math.max(1L, (timeoutMs + 999L) / 1000L);
            String head;
            if (outcome == BoundedJob.Outcome.COMPLETED)
            {
                head = "The EDT operation '" + name + "' failed: " + PlatformFailures.describe(failure) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            else if (!entered)
            {
                head = notStartedHead(name, outcome, seconds, !mutating && !priorMutation && !recorded);
            }
            else
            {
                head = notFinishedHead(name, seconds, failure);
            }
            answer = (errorPayload ? ToolResult.parse(answer) : ToolResult.error(head))
                .put(ToolResult.KEY_ERROR, head).toJson();
        }
        return MutationMarkers.markErrorAfterAdmittedMutation(answer, mutating || priorMutation);
    }

    /** The failure text of an operation that never started; {@code retryIsSafe} when nothing could have changed. */
    private static String notStartedHead(String name, BoundedJob.Outcome outcome, long seconds, boolean retryIsSafe)
    {
        String why = switch (outcome)
        {
            case INTERRUPTED -> "the wait for it was interrupted"; //$NON-NLS-1$
            case NOT_RUN -> "its job was cancelled"; //$NON-NLS-1$
            default -> "its " + seconds + " s budget elapsed first"; //$NON-NLS-1$ //$NON-NLS-2$
        };
        String head = String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, name, why);
        if (retryIsSafe)
        {
            head += " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE; //$NON-NLS-1$
        }
        return head;
    }

    /** The failure text of an operation that started but did not finish within its wait. */
    private static String notFinishedHead(String name, long seconds, Throwable failure)
    {
        return String.format(Locale.ROOT, McpConstants.OPERATION_DID_NOT_FINISH, name, seconds)
            + McpConstants.ENDS_THE_WAIT
            + (failure == null || failure instanceof OperationCanceledException ? "" //$NON-NLS-1$
                : " Failure: " + PlatformFailures.describe(failure) + "."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The answer of a mutating operation whose wait ended before its mutation was admitted (I6): it did not finish,
     * it changed nothing, and its closed deadline keeps it from changing anything later.
     *
     * @param name the tool name
     * @param timeoutMs the operation's bound
     * @return the error, without a mutation marker
     */
    public static ToolResult unadmittedMutation(String name, long timeoutMs)
    {
        long seconds = Math.max(1L, (timeoutMs + 999L) / 1000L);
        return ToolResult.error(String.format(Locale.ROOT, McpConstants.OPERATION_DID_NOT_FINISH, name, seconds)
            + McpConstants.ENDS_THE_WAIT + " " + McpConstants.CHANGED_NOTHING); //$NON-NLS-1$
    }

    /** Check immediately before an action following a potentially stalled native lookup. */
    public static void checkActive()
    {
        Phase phase = CURRENT.get();
        if (phase != null && phase.deadline.remainingMs() == 0L) throw new OperationCanceledException();
    }

    /**
     * The ONE mutation boundary of every tool under a wait cap (MODEL.md I6): admits the mutation atomically with the
     * live deadline - of the enveloped phase, else of the bound consent operation - and records it. After it returns,
     * a failed wait or an error answer reports an unknown outcome; when it throws, nothing was mutated and, the
     * deadline being closed, nothing can be after the answer. Outside both it is a no-op.
     */
    public static void beginMutation()
    {
        Phase phase = CURRENT.get();
        if (phase == null)
        {
            ConsentOperationBudget.beginMutationOfCurrent();
            return;
        }
        synchronized (phase.deadline)
        {
            if (!phase.deadline.admit()) throw new OperationCanceledException();
            phase.mutating = true;
        }
    }

    /**
     * An inner wait of the current phase: its own cap, but never past the live phase remainder minus
     * {@link #PHASE_SLACK_MS}. Outside any phase (or consent operation) the cap is returned unchanged.
     *
     * @param capMs the inner wait's own bound
     * @return the wait to use, never negative
     */
    public static long innerWaitMs(long capMs)
    {
        Phase phase = CURRENT.get();
        BoundedJob.Deadline deadline = phase != null ? phase.deadline : ConsentOperationBudget.currentDeadline();
        if (deadline == null) return capMs;
        return Math.max(0L, Math.min(capMs, deadline.remainingMs() - PHASE_SLACK_MS));
    }
}
