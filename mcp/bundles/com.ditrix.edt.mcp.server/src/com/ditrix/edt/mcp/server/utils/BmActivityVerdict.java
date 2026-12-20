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
 * (the JVM deadlock detector, or the BM gate cycle recognised from two stable dumps), {@code likelyStuck} when
 * no transaction owner shows any progress within the sample or for a minute across calls, {@code unknown} when the gate could not be read.
 */
public final class BmActivityVerdict
{
    private static final String TRANSACTION_OWNER = "Transaction owner "; //$NON-NLS-1$
    private static final String BEHIND = " behind "; //$NON-NLS-1$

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

    private static final String MCP_PACKAGE = "com.ditrix.edt.mcp."; //$NON-NLS-1$

    private static final String[] SYNC_EXEC = { "Display.syncExec", "Synchronizer.syncExec", //$NON-NLS-1$ //$NON-NLS-2$
        "UISynchronizer.syncExec" }; //$NON-NLS-1$

    private static final String[] EVENT_LOOP = { "Display.readAndDispatch", "Display.sleep", "runEventLoop", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "Display.runAsyncMessages" }; //$NON-NLS-1$

    private static final String[] EVENT_LOOP_TOP = { "Display.readAndDispatch", "Display.sleep", //$NON-NLS-1$ //$NON-NLS-2$
        "Display.runAsyncMessages" }; //$NON-NLS-1$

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

    /**
     * A proven cycle, or {@code null}. The stack-based rules need two dumps: every thread of the cycle must show
     * the same stack, state and lock in both ({@code stackChangedInSample == FALSE}, never {@code null}), and the
     * transaction must have been in the map before the first dump and after the second. A single dump
     * ({@code sampleMs = 0}) or a thread that moved is at most {@code waiting}.
     */
    private static Verdict deadlock(Snapshot snapshot)
    {
        Verdict jvm = jvmCycle(snapshot);
        if (jvm != null)
        {
            return jvm;
        }
        boolean closedByWaiter = gateClosedByWaiter(snapshot);
        ThreadFacts ui = snapshot.ui();
        Set<Long> parked = stableOnGate(snapshot, ui);
        String gateOperation = snapshot.serviceWaiters().isEmpty() ? "a waiting service operation" //$NON-NLS-1$
            : describe(snapshot.serviceWaiters().get(0));
        for (Transaction transaction : snapshot.transactions())
        {
            ThreadFacts owner = transaction.thread();
            Verdict cycle = transaction.heldThroughSample() && isStable(owner)
                ? ownerCycle(owner, closedByWaiter, ui, parked, gateOperation) : null;
            if (cycle != null)
            {
                return cycle;
            }
        }
        return null;
    }

    /** Whether the gate is closed with a service operation waiting, the only way it waits for the owners. */
    private static boolean gateClosedByWaiter(Snapshot snapshot)
    {
        // SynchronizedPlatformOrchestrator.beginTransaction waits only while no uninterruptable operation is
        // active and a service operation runs or waits. Only a waiting one waits for the owners' transactions: a
        // running one passed the gate with no transaction active, so it alone never closes a cycle through them.
        Integer uninterruptable = snapshot.gate().uninterruptableOperations();
        boolean serviceWaits = snapshot.gate().serviceOperationWaiting() || !snapshot.serviceWaiters().isEmpty();
        boolean gateClosed = uninterruptable != null && uninterruptable.intValue() == 0
            && (serviceWaits || Boolean.TRUE.equals(snapshot.gate().serviceOperationRunning()));
        return gateClosed && serviceWaits;
    }

    /** The ids of the threads, the UI thread included, parked on the gate with the same stack in both dumps. */
    private static Set<Long> stableOnGate(Snapshot snapshot, ThreadFacts ui)
    {
        Set<Long> parked = new HashSet<>();
        for (ThreadFacts thread : snapshot.blockedOnGate())
        {
            if (isStable(thread))
            {
                parked.add(Long.valueOf(thread.id()));
            }
        }
        if (ui != null && isParkedOnGate(ui) && isStable(ui))
        {
            parked.add(Long.valueOf(ui.id()));
        }
        return parked;
    }

    /** The cycle that closes through the owner of a transaction held through the sample, or {@code null}. */
    private static Verdict ownerCycle(ThreadFacts owner, boolean closedByWaiter, ThreadFacts ui, Set<Long> parked,
        String gateOperation)
    {
        if (isParkedOnServiceOperation(owner))
        {
            return cycle(TRANSACTION_OWNER + describe(owner) + " is itself waiting in " //$NON-NLS-1$
                + frameWith(owner, GATE_BEGIN_SERVICE) + " for all transactions to end, including its own."); //$NON-NLS-1$
        }
        if (!closedByWaiter)
        {
            return null;
        }
        if (isParkedOnGate(owner))
        {
            return cycle(TRANSACTION_OWNER + describe(owner) + " is parked in " //$NON-NLS-1$
                + frameWith(owner, GATE_BEGIN_TRANSACTION) + BEHIND + gateOperation
                + ", which waits for that owner's own transaction."); //$NON-NLS-1$
        }
        if ("RUNNABLE".equals(owner.state())) //$NON-NLS-1$
        {
            return null;
        }
        if (ui != null && isWaitingOnUi(owner) && parked.contains(Long.valueOf(ui.id())))
        {
            return cycle(TRANSACTION_OWNER + describe(owner) + " waits in " + frameWith(owner, SYNC_EXEC) //$NON-NLS-1$
                + " for the UI thread, and the UI thread " + describe(ui) + " is parked in " //$NON-NLS-1$ //$NON-NLS-2$
                + frameWith(ui, GATE_BEGIN_TRANSACTION) + BEHIND + gateOperation
                + ", which waits for that owner's transaction."); //$NON-NLS-1$
        }
        Long holder = owner.lockOwnerId();
        if (holder != null && parked.contains(holder) && !isWaitingOnUi(owner))
        {
            return cycle(TRANSACTION_OWNER + describe(owner) + " is blocked on a monitor owned by thread " //$NON-NLS-1$
                + owner.lockOwnerName() + " (id " + holder + "), which is parked in " //$NON-NLS-1$ //$NON-NLS-2$
                + GATE_BEGIN_TRANSACTION + BEHIND + gateOperation
                + ", which waits for that owner's transaction."); //$NON-NLS-1$
        }
        return null;
    }

    /** Whether two dumps showed the thread with the same stack, state and lock. */
    private static boolean isStable(ThreadFacts thread)
    {
        return Boolean.FALSE.equals(thread.stackChangedInSample());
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
        return describeBlockingThreads(snapshot, ids, names);
    }

    private static Verdict describeBlockingThreads(Snapshot snapshot, Set<Long> ids, List<String> names)
    {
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
        if (snapshot.runner() != null && ids.contains(Long.valueOf(snapshot.runner().id())))
        {
            names.add(describe(snapshot.runner()));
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

    /**
     * A waiting service operation and owners that show no progress, or {@code null}. Every owner must be parked
     * with no CPU use and the same stack over the sample, must have held its transaction through the sample, and
     * must have shown the same stack, state and lock for at least {@link #STUCK_AFTER_MS} across calls. An owner
     * counts only when it waits for a known target that is stalled too (see {@code waitsForStalledTarget}); a wait
     * on an unknown target may be a healthy long operation and gives {@code waiting}.
     */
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
            if (!isNotRunning(owner) || !Long.valueOf(0).equals(owner.cpuMsInSample()) || !isStable(owner)
                || !transaction.heldThroughSample())
            {
                return null;
            }
            if (transaction.stackUnchangedForMs() == null
                || transaction.stackUnchangedForMs().longValue() < STUCK_AFTER_MS)
            {
                return null;
            }
            if (!waitsForStalledTarget(owner, snapshot))
            {
                return null;
            }
        }
        return new Verdict(LIKELY_STUCK, "A service operation waits for " + snapshot.transactions().size() //$NON-NLS-1$
            + " transaction(s) whose owners are all parked with no CPU use and an unchanged stack over the sample " //$NON-NLS-1$
            + "and for at least a minute across calls (" + describe(snapshot.transactions().get(0).thread()) //$NON-NLS-1$
            + (snapshot.transactions().size() > 1 ? " and others" : "") + "); no cycle is proven.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Stop retrying. Re-check once in about a minute; if the owners are unchanged, save your work and " //$NON-NLS-1$
                + "restart EDT."); //$NON-NLS-1$
    }

    /**
     * Whether the owner waits for something that is KNOWN and stalled too: the UI thread for a {@code syncExec}
     * (it must be stalled and outside its event loop), or the thread that holds the lock the owner is blocked on.
     * A wait on an unknown target (a job join, {@code Process.waitFor}, a sleep loop, a monitor nobody owns) may be
     * a healthy long operation, so it never counts.
     */
    private static boolean waitsForStalledTarget(ThreadFacts owner, Snapshot snapshot)
    {
        if (isWaitingOnUi(owner))
        {
            return snapshot.ui() != null && isStalled(snapshot.ui(), snapshot);
        }
        ThreadFacts holder = owner.lockOwnerId() == null ? null : snapshot.lockHolders().get(owner.lockOwnerId());
        return holder != null && isStalled(holder, snapshot);
    }

    /**
     * Whether the thread is not running, showed the same stack, state and lock over the sample and for at least
     * {@link #STUCK_AFTER_MS} across calls, and is not idle in the SWT event loop (a thread waiting for events is alive; one stalled in a handler is not).
     */
    private static boolean isStalled(ThreadFacts thread, Snapshot snapshot)
    {
        Long unchanged = snapshot.threadUnchangedForMs().get(Long.valueOf(thread.id()));
        return isNotRunning(thread) && isStable(thread) && unchanged != null && unchanged.longValue() >= STUCK_AFTER_MS
            && !isIdleInEventLoop(thread.frames());
    }

    /**
     * Whether the thread is idle in or pumping the SWT event loop itself: after the leading platform natives
     * ({@code org.eclipse.swt.internal.*}: OS.g_main_context_iteration, poll, NSApplication nextEvent,
     * WaitMessage, GetMessage and so on) the top frame is {@code Display.sleep}, {@code Display.readAndDispatch}
     * or {@code Display.runAsyncMessages}. An event-loop frame further down, under application code, means a
     * handler or an async runnable is running (or stalled) and is no evidence of progress.
     */
    public static boolean isIdleInEventLoop(List<String> frames)
    {
        for (String frame : frames)
        {
            if (frame.startsWith("org.eclipse.swt.internal.")) //$NON-NLS-1$
            {
                continue;
            }
            for (String fragment : EVENT_LOOP_TOP)
            {
                if (frame.contains(fragment))
                {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    /** Whether the stack shows the SWT event loop (also a modal dialog's loop): the UI thread is alive. */
    public static boolean isInEventLoop(List<String> frames)
    {
        for (String frame : frames)
        {
            for (String fragment : EVENT_LOOP)
            {
                if (frame.contains(fragment))
                {
                    return true;
                }
            }
        }
        return false;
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
        return isMcpTool(thread.frames());
    }

    /** Whether any of the frames belongs to the MCP plugin itself. */
    public static boolean isMcpTool(List<String> frames)
    {
        for (String frame : frames)
        {
            if (frame.contains(MCP_PACKAGE))
            {
                return true;
            }
        }
        return false;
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
