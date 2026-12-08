/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.BmActivity.ServiceWaiter;
import com.ditrix.edt.mcp.server.utils.BmActivity.Snapshot;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;
import com.ditrix.edt.mcp.server.utils.BmActivity.Transaction;

/**
 * Turns a {@link Snapshot} into a verdict. Pure: no EDT, no JVM calls.
 * <p>
 * The verdict is a hint and never claims more than the evidence: {@code deadlocked} only on a proven cycle
 * (the JVM deadlock detector, or the BM gate cycle recognised from stacks), {@code likelyStuck} when no
 * transaction owner shows any progress, {@code unknown} when the gate could not be read.
 */
public final class BmActivityVerdict
{
    /** Nothing is running and nothing waits. */
    public static final String IDLE = "idle"; //$NON-NLS-1$
    /** Transactions are active, no service operation waits. */
    public static final String BUSY = "busy"; //$NON-NLS-1$
    /** A service operation waits for transactions that make progress. */
    public static final String WAITING = "waiting"; //$NON-NLS-1$
    /** A service operation waits and no owner shows progress; not a proven cycle. */
    public static final String LIKELY_STUCK = "likelyStuck"; //$NON-NLS-1$
    /** A proven cycle: nothing will move. */
    public static final String DEADLOCKED = "deadlocked"; //$NON-NLS-1$
    /** The gate could not be read. */
    public static final String UNKNOWN = "unknown"; //$NON-NLS-1$

    /** All verdict values, in the order of the output schema. */
    public static final List<String> VALUES = List.of(IDLE, BUSY, WAITING, LIKELY_STUCK, DEADLOCKED, UNKNOWN);

    /** How long an owner without progress is observed before the verdict says {@code likelyStuck}. */
    public static final long STUCK_AFTER_MS = 60_000L;

    static final String GATE_BEGIN_TRANSACTION = "SynchronizedPlatformOrchestrator.beginTransaction"; //$NON-NLS-1$
    static final String GATE_BEGIN_SERVICE = "SynchronizedPlatformOrchestrator.beginServiceOperation"; //$NON-NLS-1$

    private static final String[] SYNC_EXEC = { "Display.syncExec", "Synchronizer.syncExec", //$NON-NLS-1$ //$NON-NLS-2$
        "UISynchronizer.syncExec" }; //$NON-NLS-1$

    private static final String ADVICE_RESTART = "Stop retrying: nothing in the BM platform will move. Save what " //$NON-NLS-1$
        + "you can in EDT and restart it."; //$NON-NLS-1$

    /**
     * The verdict, why, and what to do.
     *
     * @param verdict one of {@link #VALUES}
     * @param reason one sentence with the evidence used
     * @param advice what an agent should do next
     */
    public record Verdict(String verdict, String reason, String advice)
    {
    }

    private BmActivityVerdict()
    {
        // Utility class
    }

    /**
     * Classifies a snapshot.
     *
     * @param snapshot what was read
     * @return the verdict
     */
    public static Verdict classify(Snapshot snapshot)
    {
        if (!snapshot.gate().known())
        {
            return new Verdict(UNKNOWN, "The BM gate counters could not be read on this EDT, so nothing is claimed.", //$NON-NLS-1$
                "Do not conclude anything from this call. Use get_server_status and get_mcp_history to see what is " //$NON-NLS-1$
                    + "running, and wait before retrying."); //$NON-NLS-1$
        }
        Verdict proven = deadlock(snapshot);
        if (proven != null)
        {
            return proven;
        }
        Verdict stuck = likelyStuck(snapshot);
        if (stuck != null)
        {
            return stuck;
        }
        boolean serviceBusy = snapshot.gate().serviceOperationWaiting()
            || Boolean.TRUE.equals(snapshot.gate().serviceOperationRunning()) || !snapshot.serviceWaiters().isEmpty();
        int active = snapshot.gate().activeTransactions().intValue();
        if (serviceBusy)
        {
            return new Verdict(WAITING, "A BM service operation " + (snapshot.gate().serviceOperationWaiting() //$NON-NLS-1$
                ? "is waiting for " + active + " active transaction(s) that still make progress" //$NON-NLS-1$ //$NON-NLS-2$
                : "is running") + ".", //$NON-NLS-1$ //$NON-NLS-2$
                "EDT is busy. Wait and call get_bm_activity again; do not start clean_project or other writers meanwhile."); //$NON-NLS-1$
        }
        if (active > 0 || !snapshot.transactions().isEmpty())
        {
            return new Verdict(BUSY, active + " BM transaction(s) are active and no service operation waits for them.", //$NON-NLS-1$
                "EDT is working. Wait and re-check if the call you are waiting for has not finished."); //$NON-NLS-1$
        }
        return new Verdict(IDLE, "No BM transaction is active and no service operation runs or waits.", //$NON-NLS-1$
            "The BM platform is idle; a slow call is not waiting on it."); //$NON-NLS-1$
    }

    /** A proven cycle, or {@code null}. */
    private static Verdict deadlock(Snapshot snapshot)
    {
        Verdict jvm = jvmCycle(snapshot);
        if (jvm != null)
        {
            return jvm;
        }
        boolean gateClosed = snapshot.gate().serviceOperationWaiting() || !snapshot.serviceWaiters().isEmpty();
        Set<Long> parked = new HashSet<>();
        for (ThreadFacts thread : snapshot.blockedOnGate())
        {
            parked.add(Long.valueOf(thread.id()));
        }
        ThreadFacts ui = snapshot.ui();
        if (ui != null && isParkedOnGate(ui))
        {
            parked.add(Long.valueOf(ui.id()));
        }
        String gateOperation = snapshot.serviceWaiters().isEmpty() ? "a service operation" //$NON-NLS-1$
            : describe(snapshot.serviceWaiters().get(0));
        for (Transaction transaction : snapshot.transactions())
        {
            ThreadFacts owner = transaction.thread();
            if (isParkedOnServiceOperation(owner))
            {
                return cycle("Transaction owner " + describe(owner) + " is itself waiting in " //$NON-NLS-1$ //$NON-NLS-2$
                    + frameWith(owner, GATE_BEGIN_SERVICE) + " for all transactions to end, including its own."); //$NON-NLS-1$
            }
            if (gateClosed && isParkedOnGate(owner) && !Boolean.TRUE.equals(owner.stackChangedInSample()))
            {
                return cycle("Transaction owner " + describe(owner) + " is parked in " //$NON-NLS-1$ //$NON-NLS-2$
                    + frameWith(owner, GATE_BEGIN_TRANSACTION) + " behind " + gateOperation //$NON-NLS-1$
                    + ", which waits for that owner's own transaction."); //$NON-NLS-1$
            }
            if (!gateClosed || "RUNNABLE".equals(owner.state())) //$NON-NLS-1$
            {
                continue;
            }
            if (ui != null && isWaitingOnUi(owner) && parked.contains(Long.valueOf(ui.id())))
            {
                return cycle("Transaction owner " + describe(owner) + " waits in " + frameWith(owner, SYNC_EXEC) //$NON-NLS-1$ //$NON-NLS-2$
                    + " for the UI thread, and the UI thread " + describe(ui) + " is parked in " //$NON-NLS-1$ //$NON-NLS-2$
                    + frameWith(ui, GATE_BEGIN_TRANSACTION) + " behind " + gateOperation //$NON-NLS-1$
                    + ", which waits for that owner's transaction."); //$NON-NLS-1$
            }
            Long holder = owner.lockOwnerId();
            if (holder != null && parked.contains(holder) && !isWaitingOnUi(owner))
            {
                return cycle("Transaction owner " + describe(owner) + " is blocked on a monitor owned by thread " //$NON-NLS-1$ //$NON-NLS-2$
                    + owner.lockOwnerName() + " (id " + holder + "), which is parked in " //$NON-NLS-1$ //$NON-NLS-2$
                    + GATE_BEGIN_TRANSACTION + " behind " + gateOperation //$NON-NLS-1$
                    + ", which waits for that owner's transaction."); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static Verdict jvmCycle(Snapshot snapshot)
    {
        if (snapshot.jvmDeadlockedIds().isEmpty())
        {
            return null;
        }
        Set<Long> ids = new HashSet<>(snapshot.jvmDeadlockedIds());
        List<String> names = new java.util.ArrayList<>();
        for (Transaction transaction : snapshot.transactions())
        {
            if (ids.contains(Long.valueOf(transaction.thread().id())))
            {
                names.add(describe(transaction.thread()));
            }
        }
        for (ServiceWaiter waiter : snapshot.serviceWaiters())
        {
            if (ids.contains(Long.valueOf(waiter.thread().id())))
            {
                names.add(describe(waiter.thread()));
            }
        }
        for (ThreadFacts thread : snapshot.blockedOnGate())
        {
            if (ids.contains(Long.valueOf(thread.id())))
            {
                names.add(describe(thread));
            }
        }
        if (snapshot.ui() != null && ids.contains(Long.valueOf(snapshot.ui().id())))
        {
            names.add(describe(snapshot.ui()));
        }
        if (names.isEmpty())
        {
            return null;
        }
        return cycle("The JVM deadlock detector reports a cycle through " + String.join(", ", names) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static Verdict cycle(String reason)
    {
        return new Verdict(DEADLOCKED, reason, ADVICE_RESTART);
    }

    /** A waiting service operation and owners that show no progress, or {@code null}. */
    private static Verdict likelyStuck(Snapshot snapshot)
    {
        boolean waiting = snapshot.gate().serviceOperationWaiting() || !snapshot.serviceWaiters().isEmpty();
        if (!waiting || snapshot.transactions().isEmpty())
        {
            return null;
        }
        for (Transaction transaction : snapshot.transactions())
        {
            ThreadFacts owner = transaction.thread();
            if (!isNotRunning(owner) || !Long.valueOf(0).equals(owner.cpuMsInSample())
                || !Boolean.FALSE.equals(owner.stackChangedInSample()))
            {
                return null;
            }
            boolean longEnough = transaction.observedForMs() != null
                && transaction.observedForMs().longValue() >= STUCK_AFTER_MS;
            if (!longEnough && !isWaitingOnUi(owner))
            {
                return null;
            }
        }
        return new Verdict(LIKELY_STUCK, "A service operation waits for " + snapshot.transactions().size() //$NON-NLS-1$
            + " transaction(s) whose owners are all parked with no CPU use and an unchanged stack over the sample " //$NON-NLS-1$
            + "(" + describe(snapshot.transactions().get(0).thread()) + (snapshot.transactions().size() > 1 //$NON-NLS-1$
                ? " and others" : "") + "); no cycle is proven.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Stop retrying. Re-check once in about a minute; if the owners are unchanged, save your work and " //$NON-NLS-1$
                + "restart EDT."); //$NON-NLS-1$
    }

    /** Whether the thread is waiting or blocked rather than runnable. */
    static boolean isNotRunning(ThreadFacts thread)
    {
        String state = thread.state();
        return "WAITING".equals(state) || "TIMED_WAITING".equals(state) || "BLOCKED".equals(state); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Whether the thread's stack shows a {@code syncExec} wait on the UI thread. */
    public static boolean isWaitingOnUi(ThreadFacts thread)
    {
        return isNotRunning(thread) && !frameWith(thread, SYNC_EXEC).isEmpty();
    }

    /** Whether the thread is parked behind the gate in {@code beginTransaction}. */
    public static boolean isParkedOnGate(ThreadFacts thread)
    {
        return hasFrame(thread, GATE_BEGIN_TRANSACTION) || isParkedOnServiceOperation(thread);
    }

    /** Whether the thread is the waiter of a service operation. */
    public static boolean isParkedOnServiceOperation(ThreadFacts thread)
    {
        return hasFrame(thread, GATE_BEGIN_SERVICE);
    }

    /** Whether any frame of the thread contains a frame of the MCP plugin itself. */
    public static boolean isMcpTool(ThreadFacts thread)
    {
        return hasFrame(thread, "com.ditrix.edt.mcp."); //$NON-NLS-1$
    }

    /**
     * What the thread is waiting on, as one label.
     *
     * @param thread the thread
     * @param gateLockIdentity identity hash of the gate monitor, or {@code null}
     * @return the label, or {@code null} when the thread is not waiting
     */
    public static String waitingOn(ThreadFacts thread, Integer gateLockIdentity)
    {
        if (!isNotRunning(thread))
        {
            return null;
        }
        if (isParkedOnGate(thread) || gateLockIdentity != null && gateLockIdentity.equals(thread.waitLockIdentity()))
        {
            return "BM gate"; //$NON-NLS-1$
        }
        if (isWaitingOnUi(thread))
        {
            return "UI thread (syncExec)"; //$NON-NLS-1$
        }
        if (thread.lockOwnerName() != null)
        {
            return "monitor owned by " + thread.lockOwnerName(); //$NON-NLS-1$
        }
        if (thread.waitLockClass() != null)
        {
            return "lock " + thread.waitLockClass(); //$NON-NLS-1$
        }
        return null;
    }

    private static boolean hasFrame(ThreadFacts thread, String... fragments)
    {
        return !frameWith(thread, fragments).isEmpty();
    }

    /** The first frame containing one of the fragments, or an empty string. */
    private static String frameWith(ThreadFacts thread, String... fragments)
    {
        for (String frame : thread.frames())
        {
            for (String fragment : fragments)
            {
                if (frame.contains(fragment))
                {
                    return frame;
                }
            }
        }
        return ""; //$NON-NLS-1$
    }

    private static String describe(ThreadFacts thread)
    {
        return "'" + thread.name() + "' (id " + thread.id() + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String describe(ServiceWaiter waiter)
    {
        return "the service operation " + (waiter.operation() == null ? "" : waiter.operation() + " ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "on " + describe(waiter.thread()); //$NON-NLS-1$
    }
}
