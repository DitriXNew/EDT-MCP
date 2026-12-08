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

    private static Transaction transaction(ThreadFacts owner, Long observedMs)
    {
        return new Transaction(owner, false, List.of("A"), observedMs);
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
        return new Snapshot(gate, null, transactions, waiters, blocked, ui, jvm, List.of());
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
    public void likelyStuckWhenTheOwnerWaitsForTheUiThreadWithoutAnObservationTime()
    {
        ThreadFacts parked = owner(10, "WAITING", 0, false, "java.lang.Object.wait", SYNC_EXEC, "a.B.c");
        ThreadFacts busyUi = thread(1, "main", "RUNNABLE", 400L, true, "org.eclipse.swt.widgets.Display.readAndDispatch");
        Snapshot snapshot = snapshot(gate(1, false, 1), List.of(transaction(parked, null)), List.of(waiter(20)),
            List.of(), busyUi, List.of());
        assertEquals(BmActivityVerdict.LIKELY_STUCK, BmActivityVerdict.classify(snapshot).verdict());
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
        assertEquals(BmActivityVerdict.LIKELY_STUCK, verdict.verdict());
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
