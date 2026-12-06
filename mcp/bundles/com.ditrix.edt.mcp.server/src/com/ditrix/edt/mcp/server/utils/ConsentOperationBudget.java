/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.Callable;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Preflight, pausable operation and separate consent, measured by a monotonic clock:
 * <ol>
 * <li>Preflight (index settle, application lookup) is its own {@link ToolWaitBudget} envelope of
 * {@link #PREFLIGHT_WAIT_MS}. The budget is created AFTER it returns, so the two phases never share a
 * deadline; its initial {@link #PREFLIGHT_WAIT_MS} only bounds the non-blocking gap to the operation.</li>
 * <li>Consent spends only its actual elapsed time, at most {@link #CONSENT_WAIT_MS} on a
 * windowed host (probe included). Headless consent consumes operation time, with no extra allowance.</li>
 * <li>The operation starts BEFORE scheduling its worker, UI dispatch, model/backend preparation
 * and native refactoring planning. Windowed consent suspends its exact nanosecond remainder;
 * return resumes that remainder, never a fresh timeout. Planning plus work after consent gets
 * exactly {@code operationMs}; neither spent nor unused consent time changes it.</li>
 * </ol>
 * The callers cap operationMs so admission + preflight + maximum consent + operation + any
 * separate post-phase and cancellation grace is at most 540s, leaving 30s for delivery before the 570s transport
 * deadline. Every enveloped phase keeps ToolWaitBudget.PHASE_SLACK_MS after its inner waits (see
 * MetadataCascadeBudget). Expiry or interruption closes admission permanently; a late UI callback/Allow
 * cannot restart the clock or start a mutation. Already running native work is not preemptible.
 * A budget belongs to one invocation; its binding is explicitly carried across the UI hand-off.
 * <p>
 * Mutation admission (MODEL.md I6): the operation's mutation boundary calls {@link ToolWaitBudget#beginMutation()},
 * which admits it against this deadline under the deadline's monitor and records it. A caller that stops waiting
 * closes the deadline under the same monitor first, so {@link #mutationAdmitted()} is final from then on: false means
 * nothing was changed and nothing can be after the answer.
 */
public final class ConsentOperationBudget
{
    public static final long PREFLIGHT_WAIT_MS = 60_000L;

    /** Longest prompt these callers show, whatever the stored preference says. */
    public static final int MAX_PROMPT_WAIT_SECONDS = 55;

    /**
     * The consent phase: shell probe, prompt, and {@link ToolWaitBudget#PHASE_SLACK_MS} for dialog setup,
     * policy lookup and teardown, so the user's own TIMEOUT/REJECT is what closes the phase. It does not
     * consume the operation's timeout.
     */
    public static final long CONSENT_WAIT_MS = DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS
        + MAX_PROMPT_WAIT_SECONDS * 1000L + ToolWaitBudget.PHASE_SLACK_MS;

    private static final ThreadLocal<ConsentOperationBudget> CURRENT = new ThreadLocal<>();

    private final long operationMs;
    private final HostKind host;
    private final BoundedJob.Deadline deadline;
    private boolean asking;
    private boolean answered;
    private boolean operating;
    private long operationRemainingNanos;
    /** Guarded by {@link #deadline}'s monitor, like the deadline's own admission. */
    private boolean mutating;

    public ConsentOperationBudget(long operationMs, HostKind host)
    {
        this(operationMs, host, System::nanoTime);
    }

    /** Clock injection for deterministic deadline tests; production uses {@link System#nanoTime()}. */
    public ConsentOperationBudget(long operationMs, HostKind host, LongSupplier nanoTime)
    {
        this.operationMs = operationMs;
        this.host = host;
        deadline = new BoundedJob.Deadline(PREFLIGHT_WAIT_MS, nanoTime);
    }

    public BoundedJob.Deadline deadline()
    {
        return deadline;
    }

    /** Ends preflight once, before any worker/UI scheduling or non-cancellable planning pass. */
    public synchronized boolean startOperation()
    {
        if (!operating)
        {
            operating = true;
            return deadline.startPhase(operationMs);
        }
        return deadline.remainingMs() > 0L;
    }

    /** Explicitly propagates this invocation, including to SWT; always restores the prior binding. */
    public static Runnable bind(ConsentOperationBudget budget, Runnable work)
    {
        return () -> {
            ConsentOperationBudget previous = CURRENT.get();
            try
            {
                if (budget != null && budget.deadline.remainingMs() == 0L)
                {
                    throw new OperationCanceledException();
                }
                if (budget == null) CURRENT.remove();
                else CURRENT.set(budget);
                work.run();
            }
            finally
            {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        };
    }

    public static Runnable bindCurrent(Runnable work)
    {
        return bind(CURRENT.get(), work);
    }

    /** One consent transition, including an injected requester; nested gate adapters share it. */
    public static <T> T consent(Supplier<T> request)
    {
        try (Consent phase = beginConsent())
        {
            return request.get();
        }
    }

    /** A lexical scope also keeps the requester's direct invocation visible to bytecode ratchets. */
    public static Consent beginConsent()
    {
        ConsentOperationBudget budget = CURRENT.get();
        if (budget == null || budget.asking)
        {
            return new Consent(null);
        }
        if (budget.answered || !budget.startOperation())
        {
            throw new OperationCanceledException();
        }
        if (budget.host == HostKind.WINDOWED)
        {
            budget.operationRemainingNanos = budget.deadline.suspendFor(CONSENT_WAIT_MS);
            if (budget.operationRemainingNanos == 0L) throw new OperationCanceledException();
        }
        budget.asking = true;
        return new Consent(budget);
    }

    /** Closing the outer consent scope resumes only the operation time planning left, even on refusal. */
    public static final class Consent implements AutoCloseable
    {
        private ConsentOperationBudget owner;

        private Consent(ConsentOperationBudget owner)
        {
            this.owner = owner;
        }

        @Override
        public void close()
        {
            ConsentOperationBudget budget = owner;
            if (budget == null) return;
            owner = null;
            budget.asking = false;
            budget.answered = true;
            if (budget.host == HostKind.WINDOWED
                ? !budget.deadline.startPhaseNanos(budget.operationRemainingNanos)
                : budget.deadline.remainingMs() == 0L)
            {
                throw new OperationCanceledException();
            }
        }
    }

    /**
     * Runs the operation phase against the budget's deadline with the worker binding installed, so inner waits
     * ({@link ToolWaitBudget#innerWaitMs}) and mutation admission see the live remainder. Without a budget (a preview)
     * an operation-only budget of {@code operationMs} is used: no consent, the same clamps. Any non-success closes the
     * deadline before returning, so no mutation is admitted after the caller's answer.
     */
    public static BoundedJob.Result run(String name, long operationMs, ConsentOperationBudget budget,
        BoundedJob.IBoundedWork work, Runnable completion)
    {
        ConsentOperationBudget effective = budget != null ? budget
            : new ConsentOperationBudget(operationMs, HostKind.HEADLESS);
        effective.startOperation();
        BoundedJob.Result result = BoundedJob.runWithDeadline(name, effective.deadline, monitor -> {
            // The runnable seam cannot throw checked exceptions; preserve them for BoundedJob.
            Exception[] failure = new Exception[1];
            bind(effective, () -> {
                try
                {
                    work.run(monitor);
                }
                catch (Exception e)
                {
                    failure[0] = e;
                }
            }).run();
            if (failure[0] != null) throw failure[0];
        }, completion);
        if (!result.isSuccess())
        {
            synchronized (effective.deadline)
            {
                effective.deadline.close();
            }
        }
        return result;
    }

    /**
     * Admits the bound operation's mutation atomically with its deadline (I6). Called by
     * {@link ToolWaitBudget#beginMutation()} outside an enveloped phase.
     *
     * @return {@code false} when no operation is bound to this thread
     * @throws OperationCanceledException when the deadline is closed or the consent prompt is still open:
     *     nothing may be changed
     */
    static boolean beginMutationOfCurrent()
    {
        ConsentOperationBudget budget = CURRENT.get();
        if (budget == null) return false;
        synchronized (budget.deadline)
        {
            if (budget.asking || !budget.deadline.admit()) throw new OperationCanceledException();
            budget.mutating = true;
        }
        return true;
    }

    /** Whether the mutation was admitted; final once the caller's wait ended without success. */
    public boolean mutationAdmitted()
    {
        synchronized (deadline)
        {
            return mutating;
        }
    }

    /** {@link #mutationAdmitted()} of a possibly absent budget (a preview has none: it cannot mutate). */
    public static boolean mutationAdmitted(ConsentOperationBudget budget)
    {
        return budget != null && budget.mutationAdmitted();
    }

    /** An error answered after the mutation was admitted says its outcome is unknown (I3). */
    public static String markAfterAdmission(ConsentOperationBudget budget, String answer)
    {
        return mutationAdmitted(budget) ? ToolResult.markErrorAfterAdmittedMutation(answer) : answer;
    }

    /** The operation bound to this thread, to carry it across a hand-off whose thread is not ours. */
    public static ConsentOperationBudget current()
    {
        return CURRENT.get();
    }

    /** Runs {@code work} with {@code budget} bound; {@code null} leaves the thread's binding as it is. */
    public static <T> T call(ConsentOperationBudget budget, Callable<T> work) throws Exception
    {
        if (budget == null) return work.call();
        Object[] value = new Object[1];
        Exception[] failure = new Exception[1];
        bind(budget, () -> {
            try
            {
                value[0] = work.call();
            }
            catch (Exception e)
            {
                failure[0] = e;
            }
        }).run();
        if (failure[0] != null) throw failure[0];
        @SuppressWarnings("unchecked") //$NON-NLS-1$
        T result = (T)value[0];
        return result;
    }

    /** Worst-case arithmetic only, NOT the operation's runnable deadline. */
    public static long maximumWaitAfterPreflightMs(long operationMs, boolean confirm, HostKind host)
    {
        return operationMs + (confirm && host == HostKind.WINDOWED ? CONSENT_WAIT_MS : 0L);
    }

    /**
     * Bound legacy stored prompt settings by the allowance reserved by these callers, and inside a running
     * consent phase by what is left of it after {@link ToolWaitBudget#PHASE_SLACK_MS}: a slow probe shortens
     * the prompt instead of pushing the phase's close past its deadline.
     */
    public static int promptWaitSeconds(String toolName, int configured)
    {
        int capped = switch (toolName)
        {
            case "delete_metadata", "rename_metadata_object", "infobase_extensions" -> //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                Math.min(configured, MAX_PROMPT_WAIT_SECONDS);
            default -> configured;
        };
        ConsentOperationBudget budget = CURRENT.get();
        if (budget == null || !budget.asking)
        {
            return capped;
        }
        long liveSeconds = (budget.deadline.remainingMs() - ToolWaitBudget.PHASE_SLACK_MS) / 1000L;
        return (int)Math.max(1L, Math.min(capped, liveSeconds));
    }

    /** @return the deadline of the consent operation bound to this thread, or {@code null} */
    static BoundedJob.Deadline currentDeadline()
    {
        ConsentOperationBudget budget = CURRENT.get();
        return budget == null ? null : budget.deadline;
    }
}
