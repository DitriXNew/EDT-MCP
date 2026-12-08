/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;
import com.ditrix.edt.mcp.server.utils.BmActivity.ServiceWaiter;
import com.ditrix.edt.mcp.server.utils.BmActivity.Snapshot;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;
import com.ditrix.edt.mcp.server.utils.BmActivity.Transaction;

/** Verdict cases on fake snapshots: nothing here reads a JVM or an EDT. */
public class BmActivityVerdictTest
{
    private static final String BEGIN_TX = "com._1c.g5.v8.bm.core.internal.SynchronizedPlatformOrchestrator.beginTransaction:120";
    private static final String BEGIN_SERVICE = "com._1c.g5.v8.bm.core.internal.SynchronizedPlatformOrchestrator.beginServiceOperation:80";
    private static final String SYNC_EXEC = "org.eclipse.swt.widgets.Display.syncExec:4500";
    private static final int GATE_LOCK = 77;

    private static ThreadFacts thread(long id, String name, String state, Long cpu, Boolean changed, String... frames)
    {
        return new ThreadFacts(id, name, state, List.of(frames), null, null, null, null, cpu, changed, null);
    }

    private static ThreadFacts owner(long id, String state, long cpu, boolean changed, String... frames)
    {
        return thread(id, "Worker-" + id, state, Long.valueOf(cpu), Boolean.valueOf(changed), frames);
    }

    private static GateCounters gate(int active, boolean running, int waiting)
    {
        return new GateCounters(Integer.valueOf(active), Boolean.valueOf(running), Integer.valueOf(waiting),
            Integer.valueOf(0), "RUNNING", null, Integer.valueOf(GATE_LOCK));
    }

    /** A transaction held through the sample whose owner showed the same stack for {@code unchangedMs}. */
    private static Transaction transaction(ThreadFacts owner, Long unchangedMs)
    {
        return new Transaction(owner, false, List.of("A"), unchangedMs, unchangedMs, true, Boolean.FALSE);
    }

    /** A transaction that was not in the map before the first dump. */
    private static Transaction openedDuringSample(ThreadFacts owner, Long unchangedMs)
    {
        return new Transaction(owner, false, List.of("A"), unchangedMs, unchangedMs, false, Boolean.FALSE);
    }

    private static GateCounters gate(int active, boolean running, int waiting, int uninterruptable)
    {
        return new GateCounters(Integer.valueOf(active), Boolean.valueOf(running), Integer.valueOf(waiting),
            Integer.valueOf(uninterruptable), "RUNNING", null, Integer.valueOf(GATE_LOCK));
    }

    private static ServiceWaiter waiter(long id)
    {
        return new ServiceWaiter(thread(id, "Worker-" + id, "WAITING", 0L, false, "java.lang.Object.wait", BEGIN_SERVICE,
            "com._1c.g5.v8.bm.core.internal.BmPlatformImpl.createNamespaceDataStore:50"),
            "createNamespaceDataStore", Long.valueOf(5000));
    }

    private static Snapshot snapshot(GateCounters gate, List<Transaction> transactions, List<ServiceWaiter> waiters,
        List<ThreadFacts> blocked, ThreadFacts ui, List<Long> jvm)
    {
        return new Snapshot(gate, null, transactions, waiters, blocked, ui, jvm, List.of(), Map.of());
    }

    private static Snapshot uiCycle(GateCounters gate, Transaction transaction, ThreadFacts ui, boolean withWaiter)
    {
        return snapshot(gate, List.of(transaction), withWaiter ? List.of(waiter(20)) : List.of(), List.of(ui), ui,
            List.of());
    }

    private static ThreadFacts uiParkedOnGate(Boolean changed)
    {
        return thread(1, "main", "WAITING", 0L, changed, "java.lang.Object.wait", BEGIN_TX,
            "com._1c.g5.v8.bm.core.internal.TransactionService.beginReadOnlyTransaction:90");
    }

    private static ThreadFacts ownerInSyncExec(Boolean changed)
    {
        return thread(10, "Worker-10", "WAITING", 0L, changed, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
    }

    @Test
    public void idleWhenNothingRuns()
    {
        assertEquals(BmActivityVerdict.IDLE, BmActivityVerdict.classify(
            snapshot(gate(0, false, 0), List.of(), List.of(), List.of(), null, List.of())).verdict());
    }

    @Test
    public void busyWhenTransactionsRunWithoutAWaitingServiceOperation()
    {
        ThreadFacts running = owner(10, "RUNNABLE", 300, true, "a.B.c");
        assertEquals(BmActivityVerdict.BUSY, BmActivityVerdict.classify(snapshot(gate(1, false, 0),
            List.of(transaction(running, null)), List.of(), List.of(), null, List.of())).verdict());
    }

    @Test
    public void waitingWhenOwnersMakeProgress()
    {
        ThreadFacts running = owner(10, "RUNNABLE", 300, true, "a.B.c");
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(running, Long.valueOf(90_000))), List.of(waiter(20)), List.of(), null, List.of()))
            .verdict());
    }

    @Test
    public void parkedOwnerWithProgressOfStackIsStillWaiting()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, true, "java.lang.Object.wait", "a.B.c");
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(parked, Long.valueOf(90_000))), List.of(waiter(20)), List.of(), null, List.of()))
            .verdict());
    }

    @Test
    public void likelyStuckNeedsNoProgressAndOneMinute()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "sun.misc.Unsafe.park", "a.B.c");
        BmActivityVerdictTest.assertVerdict(BmActivityVerdict.LIKELY_STUCK, gate(1, false, 1), parked, 61_000L);
        BmActivityVerdictTest.assertVerdict(BmActivityVerdict.WAITING, gate(1, false, 1), parked, 59_000L);
        BmActivityVerdictTest.assertVerdict(BmActivityVerdict.WAITING, gate(1, false, 1), parked, null);
    }

    @Test
    public void aShortUiWaitIsNotLikelyStuck()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts busyUi = thread(1, "main", "RUNNABLE", 400L, true, "org.eclipse.swt.widgets.Display.readAndDispatch");
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(parked, Long.valueOf(2_000))), List.of(waiter(20)), List.of(), busyUi, List.of()))
            .verdict());
        assertEquals("the first sight is never likelyStuck", BmActivityVerdict.WAITING, BmActivityVerdict.classify(
            snapshot(gate(1, false, 1), List.of(transaction(parked, null)), List.of(waiter(20)), List.of(), busyUi,
                List.of())).verdict());
    }

    @Test
    public void aHealthyLongTransactionWaitingOnAFutureIsNotLikelyStuck()
    {
        ThreadFacts onFuture = new ThreadFacts(10, "Worker-10", "WAITING",
            List.of("jdk.internal.misc.Unsafe.park", "java.util.concurrent.FutureTask.get", "a.B.c"),
            Integer.valueOf(5), "java.util.concurrent.FutureTask", null, null, 0L, Boolean.FALSE, null);
        assertVerdict(BmActivityVerdict.WAITING, gate(1, false, 1), onFuture, 600_000L);
    }

    @Test
    public void aConcurrentLockWaitIsLikelyStuckOnlyWhenItsHolderIsParkedToo()
    {
        ThreadFacts onLock = new ThreadFacts(10, "Worker-10", "WAITING",
            List.of("jdk.internal.misc.Unsafe.park", "java.util.concurrent.locks.ReentrantLock.lock", "a.B.c"),
            Integer.valueOf(5), "java.util.concurrent.locks.ReentrantLock$NonfairSync", Long.valueOf(30), "Worker-30",
            0L, Boolean.FALSE, null);
        ThreadFacts parkedHolder = owner(30, "WAITING", 0, false, "java.lang.Object.wait", "x.Y.z");
        ThreadFacts runningHolder = owner(30, "RUNNABLE", 200, true, "x.Y.z");
        assertEquals(BmActivityVerdict.LIKELY_STUCK, BmActivityVerdict.classify(new Snapshot(gate(1, false, 1), null,
            List.of(transaction(onLock, 120_000L)), List.of(waiter(20)), List.of(), null, List.of(), List.of(),
            Map.of(Long.valueOf(30), parkedHolder))).verdict());
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(new Snapshot(gate(1, false, 1), null,
            List.of(transaction(onLock, 120_000L)), List.of(waiter(20)), List.of(), null, List.of(), List.of(),
            Map.of(Long.valueOf(30), runningHolder))).verdict());
        assertEquals("an unknown holder", BmActivityVerdict.WAITING, BmActivityVerdict.classify(new Snapshot(
            gate(1, false, 1), null, List.of(transaction(onLock, 120_000L)), List.of(waiter(20)), List.of(), null,
            List.of(), List.of(), Map.of())).verdict());
    }

    @Test
    public void aTransactionOpenedDuringTheSampleIsNeverStuckOrDeadlocked()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "sun.misc.Unsafe.park", "a.B.c");
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(openedDuringSample(parked, 120_000L)), List.of(waiter(20)), List.of(), null, List.of())).verdict());
        ThreadFacts ui = uiParkedOnGate(Boolean.FALSE);
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(uiCycle(gate(1, false, 1),
            openedDuringSample(ownerInSyncExec(Boolean.FALSE), null), ui, true)).verdict());
        ThreadFacts selfWaiting = owner(10, "WAITING", 0, false, "java.lang.Object.wait", BEGIN_SERVICE, "a.B.c");
        assertFalse(BmActivityVerdict.DEADLOCKED.equals(BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(openedDuringSample(selfWaiting, null)), List.of(waiter(10)), List.of(), null, List.of()))
            .verdict()));
    }

    @Test
    public void aSingleDumpNeverProvesTheGateCycle()
    {
        // sampleMs=0: one dump, so stackChangedInSample is unknown for every thread.
        Snapshot snapshot = uiCycle(gate(1, false, 1), transaction(ownerInSyncExec(null), null), uiParkedOnGate(null),
            true);
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot).verdict());
        ThreadFacts selfWaiting = thread(10, "Worker-10", "WAITING", 0L, null, "java.lang.Object.wait", BEGIN_SERVICE);
        assertFalse(BmActivityVerdict.DEADLOCKED.equals(BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(selfWaiting, null)), List.of(waiter(10)), List.of(), null, List.of())).verdict()));
    }

    @Test
    public void aMovingThreadBreaksTheGateCycle()
    {
        assertEquals("the UI thread moved", BmActivityVerdict.WAITING, BmActivityVerdict.classify(uiCycle(
            gate(1, false, 1), transaction(ownerInSyncExec(Boolean.FALSE), null), uiParkedOnGate(Boolean.TRUE), true))
            .verdict());
        assertEquals("the owner moved", BmActivityVerdict.WAITING, BmActivityVerdict.classify(uiCycle(
            gate(1, false, 1), transaction(ownerInSyncExec(Boolean.TRUE), null), uiParkedOnGate(Boolean.FALSE), true))
            .verdict());
    }

    @Test
    public void anUninterruptableOperationKeepsTheGateOpen()
    {
        // beginTransaction waits only while uninterruptableOperations is empty (javap of the EDT 2026.2 gate).
        Snapshot open = uiCycle(gate(1, false, 1, 1), transaction(ownerInSyncExec(Boolean.FALSE), null),
            uiParkedOnGate(Boolean.FALSE), true);
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(open).verdict());
        Snapshot unknown = new Snapshot(new GateCounters(1, false, 1, null, "RUNNING", null, GATE_LOCK), null,
            List.of(transaction(ownerInSyncExec(Boolean.FALSE), null)), List.of(waiter(20)),
            List.of(uiParkedOnGate(Boolean.FALSE)), uiParkedOnGate(Boolean.FALSE), List.of(), List.of(), Map.of());
        assertEquals("an unreadable set proves nothing", BmActivityVerdict.WAITING,
            BmActivityVerdict.classify(unknown).verdict());
    }

    @Test
    public void aRunningServiceOperationAloneIsNoCycleThroughTheOwner()
    {
        Snapshot snapshot = uiCycle(gate(1, true, 0), transaction(ownerInSyncExec(Boolean.FALSE), null),
            uiParkedOnGate(Boolean.FALSE), false);
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot).verdict());
    }

    @Test
    public void oneOwnerWithProgressKeepsItWaiting()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "x.Y.z");
        ThreadFacts running = owner(11, "RUNNABLE", 50, true, "x.Y.z");
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot(gate(2, false, 1),
            List.of(transaction(parked, Long.valueOf(120_000)), transaction(running, Long.valueOf(120_000))),
            List.of(waiter(20)), List.of(), null, List.of())).verdict());
    }

    @Test
    public void deadlockedOnTheGateCycleThroughTheUiThread()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts ui = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait", BEGIN_TX,
            "com._1c.g5.v8.bm.core.internal.TransactionService.beginReadOnlyTransaction:90");
        Snapshot snapshot = snapshot(gate(1, false, 1), List.of(transaction(parked, null)), List.of(waiter(20)),
            List.of(ui), ui, List.of());
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot);
        assertEquals(BmActivityVerdict.DEADLOCKED, verdict.verdict());
        assertTrue(verdict.reason(), verdict.reason().contains("Worker-10"));
        assertTrue(verdict.reason(), verdict.reason().contains("UI thread"));
        assertTrue(verdict.reason(), verdict.reason().contains("beginTransaction"));
    }

    @Test
    public void noGateCycleOnAHeadlessHost()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        Snapshot snapshot = snapshot(gate(1, false, 1), List.of(transaction(parked, null)), List.of(waiter(20)),
            List.of(), null, List.of());
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot);
        assertFalse(BmActivityVerdict.DEADLOCKED.equals(verdict.verdict()));
        assertEquals("not a minute across calls yet", BmActivityVerdict.WAITING, verdict.verdict());
    }

    @Test
    public void noGateCycleWhenTheUiThreadIsNotParkedOnTheGate()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts busyUi = thread(1, "main", "RUNNABLE", 400L, true, "org.eclipse.swt.widgets.Display.readAndDispatch");
        assertFalse(BmActivityVerdict.DEADLOCKED.equals(BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(parked, null)), List.of(waiter(20)), List.of(), busyUi, List.of())).verdict()));
    }

    @Test
    public void noGateCycleWhenNoServiceOperationWaits()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts ui = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait", BEGIN_TX);
        assertEquals(BmActivityVerdict.BUSY, BmActivityVerdict.classify(snapshot(gate(1, false, 0),
            List.of(transaction(parked, null)), List.of(), List.of(ui), ui, List.of())).verdict());
    }

    @Test
    public void deadlockedThroughAMonitorOwnedByAThreadParkedOnTheGate()
    {
        ThreadFacts blockedOwner = new ThreadFacts(10, "Worker-10", "BLOCKED",
            List.of("a.B.lockMe", "a.B.c"), Integer.valueOf(5), "java.lang.Object", Long.valueOf(30), "Worker-30", 0L,
            Boolean.FALSE, null);
        ThreadFacts holder = thread(30, "Worker-30", "WAITING", 0L, false, "java.lang.Object.wait", BEGIN_TX);
        Snapshot snapshot = snapshot(gate(1, false, 1), List.of(transaction(blockedOwner, null)),
            List.of(waiter(20)), List.of(holder), null, List.of());
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot);
        assertEquals(BmActivityVerdict.DEADLOCKED, verdict.verdict());
        assertTrue(verdict.reason(), verdict.reason().contains("Worker-30"));
    }

    @Test
    public void deadlockedWhenAnOwnerWaitsForAServiceOperationItselfBlocks()
    {
        ThreadFacts self = owner(10, "WAITING", 0, false, "java.lang.Object.wait", BEGIN_SERVICE, "a.B.c");
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot(gate(1, false, 1),
            List.of(transaction(self, null)), List.of(waiter(10)), List.of(), null, List.of()));
        assertEquals(BmActivityVerdict.DEADLOCKED, verdict.verdict());
    }

    @Test
    public void deadlockedWhenTheJvmReportsACycleThroughAnOwner()
    {
        ThreadFacts owner = owner(10, "BLOCKED", 0, false, "a.B.c");
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot(gate(1, false, 0),
            List.of(transaction(owner, null)), List.of(), List.of(), null, List.of(Long.valueOf(10), Long.valueOf(11))));
        assertEquals(BmActivityVerdict.DEADLOCKED, verdict.verdict());
        assertTrue(verdict.reason(), verdict.reason().contains("JVM deadlock detector"));
    }

    @Test
    public void aJvmCycleOfUnrelatedThreadsIsNotABmDeadlock()
    {
        assertEquals(BmActivityVerdict.IDLE, BmActivityVerdict.classify(snapshot(gate(0, false, 0), List.of(),
            List.of(), List.of(), null, List.of(Long.valueOf(99)))).verdict());
    }

    @Test
    public void unknownGateClaimsNothingEvenWithStuckLookingStacks()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts ui = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait", BEGIN_TX);
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot(GateCounters.UNKNOWN,
            List.of(transaction(parked, Long.valueOf(900_000))), List.of(waiter(20)), List.of(ui), ui, List.of(Long.valueOf(10))));
        assertEquals(BmActivityVerdict.UNKNOWN, verdict.verdict());
    }

    @Test
    public void waitingOnLabelsTheGateTheUiThreadAndMonitors()
    {
        assertEquals("BM gate", BmActivityVerdict.waitingOn(
            thread(1, "t", "WAITING", 0L, false, BEGIN_TX), null));
        assertEquals("UI thread (syncExec)", BmActivityVerdict.waitingOn(
            thread(1, "t", "WAITING", 0L, false, SYNC_EXEC), null));
        assertEquals("BM gate", BmActivityVerdict.waitingOn(new ThreadFacts(1, "t", "WAITING", List.of("x.Y.z"),
            Integer.valueOf(GATE_LOCK), "java.lang.Object", null, null, null, null, null), Integer.valueOf(GATE_LOCK)));
        assertEquals("monitor owned by Worker-30", BmActivityVerdict.waitingOn(new ThreadFacts(1, "t", "BLOCKED",
            List.of("x.Y.z"), Integer.valueOf(5), "java.lang.Object", Long.valueOf(30), "Worker-30", null, null, null), null));
        assertNull(BmActivityVerdict.waitingOn(thread(1, "t", "RUNNABLE", 5L, true, BEGIN_TX), null));
    }

    @Test
    public void ownerIsMcpToolWhenAFrameBelongsToThePlugin()
    {
        assertTrue(BmActivityVerdict.isMcpTool(thread(1, "t", "RUNNABLE", 0L, false,
            "com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.execute:10")));
        assertFalse(BmActivityVerdict.isMcpTool(thread(1, "t", "RUNNABLE", 0L, false, "a.B.c")));
    }

    private static void assertVerdict(String expected, GateCounters gate, ThreadFacts owner, Long observedMs)
    {
        assertEquals(expected, BmActivityVerdict.classify(snapshot(gate, List.of(transaction(owner, observedMs)),
            List.of(waiter(20)), List.of(), null, List.of())).verdict());
    }
}
