/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.HostKind;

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

    /** A fixed preview deadline, or the shared phase deadline with the worker binding installed. */
    public static BoundedJob.Result run(String name, long operationMs, ConsentOperationBudget budget,
        BoundedJob.IBoundedWork work, Runnable completion)
    {
        if (budget == null)
        {
            return BoundedJob.run(name, operationMs, work, completion);
        }
        budget.startOperation();
        return BoundedJob.runWithDeadline(name, budget.deadline, monitor -> {
            // The runnable seam cannot throw checked exceptions; preserve them for BoundedJob.
            Exception[] failure = new Exception[1];
            bind(budget, () -> {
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
