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
        return new Snapshot(gate, null, transactions, waiters, blocked, ui, jvm, List.of(), Map.of(), Map.of());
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
        ThreadFacts parked = ownerOnLockHeldBy(30);
        ThreadFacts holder = owner(30, "WAITING", 0, false, "java.lang.Object.wait", "x.Y.z");
        assertEquals(BmActivityVerdict.LIKELY_STUCK, classifyWithHolder(parked, 61_000L, holder, 61_000L));
        assertEquals(BmActivityVerdict.WAITING, classifyWithHolder(parked, 59_000L, holder, 61_000L));
        assertEquals(BmActivityVerdict.WAITING, classifyWithHolder(parked, null, holder, 61_000L));
    }

    private static ThreadFacts ownerOnLockHeldBy(long holderId)
    {
        return new ThreadFacts(10, "Worker-10", "WAITING",
            List.of("jdk.internal.misc.Unsafe.park", "java.util.concurrent.locks.ReentrantLock.lock", "a.B.c"),
            Integer.valueOf(5), "java.util.concurrent.locks.ReentrantLock$NonfairSync", Long.valueOf(holderId),
            "Worker-" + holderId, 0L, Boolean.FALSE, null);
    }

    private static String classifyWithHolder(ThreadFacts owner, Long ownerUnchangedMs, ThreadFacts holder,
        Long holderUnchangedMs)
    {
        Map<Long, Long> unchanged = holderUnchangedMs == null ? Map.of()
            : Map.of(Long.valueOf(holder.id()), holderUnchangedMs);
        return BmActivityVerdict.classify(new Snapshot(gate(1, false, 1), null,
            List.of(transaction(owner, ownerUnchangedMs)), List.of(waiter(20)), List.of(), null, List.of(), List.of(),
            Map.of(Long.valueOf(holder.id()), holder), unchanged)).verdict();
    }

    @Test
    public void aLockHolderThatMovedAcrossCallsIsNotLikelyStuck()
    {
        ThreadFacts parked = ownerOnLockHeldBy(30);
        ThreadFacts holder = owner(30, "WAITING", 0, false, "java.lang.Object.wait", "x.Y.z");
        assertEquals("holder changed 5 s ago", BmActivityVerdict.WAITING,
            classifyWithHolder(parked, 120_000L, holder, 5_000L));
        ThreadFacts running = owner(30, "RUNNABLE", 200, true, "x.Y.z");
        assertEquals("holder runs", BmActivityVerdict.WAITING, classifyWithHolder(parked, 120_000L, running, 120_000L));
        assertEquals("holder first seen", BmActivityVerdict.WAITING,
            classifyWithHolder(parked, 120_000L, holder, null));
        assertEquals("holder parked unchanged for two minutes", BmActivityVerdict.LIKELY_STUCK,
            classifyWithHolder(parked, 120_000L, holder, 120_000L));
    }

    @Test
    public void anOwnerJoiningALongJobIsNotLikelyStuck()
    {
        // Job.join waits on org.eclipse.core.internal.jobs.Semaphore (Object.wait on a monitor nobody owns).
        ThreadFacts onJoin = new ThreadFacts(10, "Worker-10", "WAITING",
            List.of("java.lang.Object.wait", "org.eclipse.core.internal.jobs.Semaphore.acquire",
                "org.eclipse.core.internal.jobs.JobManager.join", "a.B.c"),
            Integer.valueOf(5), "org.eclipse.core.internal.jobs.Semaphore", null, null, 0L, Boolean.FALSE, null);
        assertVerdict(BmActivityVerdict.WAITING, gate(1, false, 1), onJoin, 600_000L);
        ThreadFacts onProcess = owner(10, "WAITING", 0, false, "java.lang.Object.wait", "java.lang.Process.waitFor",
            "a.B.c");
        assertVerdict(BmActivityVerdict.WAITING, gate(1, false, 1), onProcess, 600_000L);
    }

    @Test
    public void aSyncExecOwnerWhileTheUiShowsADialogIsNotLikelyStuck()
    {
        ThreadFacts modalUi = thread(1, "main", "TIMED_WAITING", 0L, false, "org.eclipse.swt.internal.cocoa.OS.objc_msgSend",
            "org.eclipse.swt.widgets.Display.sleep:4000", "org.eclipse.swt.widgets.Display.readAndDispatch:3500",
            "org.eclipse.jface.window.Window.runEventLoop:800");
        assertEquals(BmActivityVerdict.WAITING, classifyOnUi(ownerInSyncExec(Boolean.FALSE), modalUi, 600_000L));
    }

    @Test
    public void aUiStalledInAHandlerUnderTheEventLoopIsNotAlive()
    {
        ThreadFacts stalledInHandler = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait",
            "a.app.Handler.execute:50", "org.eclipse.swt.widgets.Display.readAndDispatch:3500",
            "org.eclipse.jface.window.Window.runEventLoop:800");
        assertEquals(BmActivityVerdict.LIKELY_STUCK,
            classifyOnUi(ownerInSyncExec(Boolean.FALSE), stalledInHandler, 600_000L));
        assertEquals("not a minute yet", BmActivityVerdict.WAITING,
            classifyOnUi(ownerInSyncExec(Boolean.FALSE), stalledInHandler, 3_000L));
        ThreadFacts stalledInAsync = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait",
            "a.app.Job.run:50", "org.eclipse.swt.widgets.Synchronizer.runAsyncMessages:40",
            "org.eclipse.swt.widgets.Display.runAsyncMessages:3000");
        assertEquals(BmActivityVerdict.LIKELY_STUCK,
            classifyOnUi(ownerInSyncExec(Boolean.FALSE), stalledInAsync, 600_000L));
    }

    @Test
    public void aUiIdleInDisplaySleepIsAliveOnEveryPlatform()
    {
        for (String nativeWait : List.of("org.eclipse.swt.internal.gtk.OS.g_main_context_iteration:10",
            "org.eclipse.swt.internal.cocoa.OS.objc_msgSend:5", "org.eclipse.swt.internal.win32.OS.WaitMessage:3"))
        {
            ThreadFacts idle = thread(1, "main", "TIMED_WAITING", 0L, false, nativeWait,
                "org.eclipse.swt.widgets.Display.sleep:4000", "org.eclipse.swt.widgets.Display.readAndDispatch:3500");
            assertEquals(nativeWait, BmActivityVerdict.WAITING,
                classifyOnUi(ownerInSyncExec(Boolean.FALSE), idle, 600_000L));
        }
        assertTrue(BmActivityVerdict.isIdleInEventLoop(List.of("org.eclipse.swt.widgets.Display.readAndDispatch:1")));
        assertFalse(BmActivityVerdict.isIdleInEventLoop(
            List.of("a.B.c:1", "org.eclipse.swt.widgets.Display.readAndDispatch:1")));
    }

    @Test
    public void aJvmDeadlockThroughOnlyTheServiceRunnerIsDeadlocked()
    {
        ThreadFacts runner = thread(30, "Worker-30", "BLOCKED", 0L, false, "a.B.c");
        Snapshot snapshot = new Snapshot(gate(0, true, 0), runner, List.of(), List.of(), List.of(), null,
            List.of(Long.valueOf(30)), List.of(), Map.of(), Map.of());
        BmActivityVerdict.Verdict verdict = BmActivityVerdict.classify(snapshot);
        assertEquals(BmActivityVerdict.DEADLOCKED, verdict.verdict());
        assertTrue(verdict.reason(), verdict.reason().contains("Worker-30"));
    }

    @Test
    public void aSyncExecOwnerBehindAStalledUiThreadIsStillLikelyStuck()
    {
        // The UI thread is parked on something else than the gate, so no cycle is proven, only the stall.
        ThreadFacts stalledUi = thread(1, "main", "WAITING", 0L, false, "java.lang.Object.wait", "a.UiLock.sync");
        assertEquals(BmActivityVerdict.LIKELY_STUCK, classifyOnUi(ownerInSyncExec(Boolean.FALSE), stalledUi, 600_000L));
        assertEquals("the UI thread moved 3 s ago", BmActivityVerdict.WAITING,
            classifyOnUi(ownerInSyncExec(Boolean.FALSE), stalledUi, 3_000L));
    }

    @Test
    public void aSyncExecOwnerBehindAUiParkedInBeginTransactionIsDeadlocked()
    {
        assertEquals(BmActivityVerdict.DEADLOCKED, BmActivityVerdict.classify(uiCycle(gate(1, false, 1),
            transaction(ownerInSyncExec(Boolean.FALSE), 600_000L), uiParkedOnGate(Boolean.FALSE), true)).verdict());
    }

    @Test
    public void theEventLoopIsRecognizedFromTheFrames()
    {
        assertTrue(BmActivityVerdict.isInEventLoop(List.of("org.eclipse.swt.widgets.Display.readAndDispatch")));
        assertFalse(BmActivityVerdict.isInEventLoop(List.of("a.B.c", BEGIN_TX)));
        assertFalse(BmThreadSampler.inEventLoop(Thread.currentThread().getStackTrace()));
        assertTrue(BmThreadSampler.inEventLoop(new StackTraceElement[] {
            new StackTraceElement("org.eclipse.swt.widgets.Display", "readAndDispatch", "Display.java", 1) }));
    }

    private static String classifyOnUi(ThreadFacts owner, ThreadFacts ui, long uiUnchangedMs)
    {
        return BmActivityVerdict.classify(new Snapshot(gate(1, false, 1), null,
            List.of(transaction(owner, 600_000L)), List.of(waiter(20)), List.of(), ui, List.of(), List.of(), Map.of(),
            Map.of(Long.valueOf(ui.id()), Long.valueOf(uiUnchangedMs)))).verdict();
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
            List.of(uiParkedOnGate(Boolean.FALSE)), uiParkedOnGate(Boolean.FALSE), List.of(), List.of(), Map.of(),
            Map.of());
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
