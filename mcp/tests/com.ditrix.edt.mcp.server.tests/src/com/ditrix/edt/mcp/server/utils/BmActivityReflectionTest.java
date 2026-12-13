/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BmActivity.GateCounters;
import com.ditrix.edt.mcp.server.utils.BmActivity.RawTransaction;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;

/**
 * The reader against fake classes that carry EDT's real private field names. None of them has a getter, so a read
 * that tries one fails; one test holds the fake gate monitor and the read must still finish.
 */
public class BmActivityReflectionTest
{
    enum State
    {
        RUNNING, CLOSING
    }

    /** Same simple name and fields as com._1c.g5.v8.bm.core.internal.SynchronizedPlatformOrchestrator. */
    static class SynchronizedPlatformOrchestrator
    {
        private final Object lock = new Object();
        private int activeTransactionCount = 2;
        private boolean serviceOperationRunning;
        private int waitingServiceOperationCount = 1;
        private final HashSet<Object> uninterruptableOperations = new HashSet<>(List.of("a", "b", "c"));
        private volatile Thread exclusiveOperationRunner;
        private State state = State.RUNNING;

        Object lockForTest()
        {
            return lock;
        }
    }

    /** Same simple name and field as com._1c.g5.v8.bm.core.internal.TransactionService. */
    static class TransactionService
    {
        private final Map<Thread, Object> allLocalTransactions = new ConcurrentHashMap<>();
    }

    /** Fields of TransactionService$TransactionHandle that the reader uses. */
    static class TransactionHandle
    {
        private final boolean readOnly;
        private final HashMap<Object, Object> eventBuilders = new HashMap<>();
        private final HashMap<Object, Object> legacyTransactions = new HashMap<>();

        TransactionHandle(boolean readOnly, String... namespaces)
        {
            this.readOnly = readOnly;
            for (String namespace : namespaces)
            {
                eventBuilders.put(namespace, "builder");
            }
        }
    }

    /** Fields of BmPlatformImpl. */
    static class FakePlatform
    {
        private final Object orchestrator;
        private final Object transactionService;

        FakePlatform(Object orchestrator, Object transactionService)
        {
            this.orchestrator = orchestrator;
            this.transactionService = transactionService;
        }
    }

    @Test
    public void readsEveryCounterOfTheGate()
    {
        SynchronizedPlatformOrchestrator orchestrator = new SynchronizedPlatformOrchestrator();
        orchestrator.exclusiveOperationRunner = Thread.currentThread();
        GateCounters gate = BmActivity.readGate(new FakePlatform(orchestrator, new TransactionService()));
        assertTrue(gate.known());
        assertEquals(Integer.valueOf(orchestrator.activeTransactionCount), gate.activeTransactions());
        assertEquals(Boolean.valueOf(orchestrator.serviceOperationRunning), gate.serviceOperationRunning());
        assertEquals(Integer.valueOf(orchestrator.waitingServiceOperationCount), gate.waitingServiceOperations());
        assertEquals(Integer.valueOf(3), gate.uninterruptableOperations());
        assertEquals(orchestrator.state.name(), gate.state());
        assertEquals(Long.valueOf(orchestrator.exclusiveOperationRunner.getId()), gate.runnerThreadId());
        assertEquals(Integer.valueOf(System.identityHashCode(orchestrator.lockForTest())), gate.lockIdentity());
        assertTrue(gate.serviceOperationWaiting());
    }

    @Test
    public void readsTheGateUsedByHintTests()
    {
        Object platform = FakeBmGate.platform(3, true, 2);
        assertEquals(FakeBmGate.expectedCounters(platform), BmActivity.readGate(platform));
    }

    @Test
    public void readsTheGateWhileAnotherThreadHoldsItsLock() throws Exception
    {
        SynchronizedPlatformOrchestrator orchestrator = new SynchronizedPlatformOrchestrator();
        TransactionService service = new TransactionService();
        service.allLocalTransactions.put(Thread.currentThread(), new TransactionHandle(false, "A"));
        FakePlatform platform = new FakePlatform(orchestrator, service);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() ->
        {
            synchronized (orchestrator.lockForTest())
            {
                held.countDown();
                try
                {
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }, "fake-gate-holder");
        holder.start();
        try
        {
            assertTrue(held.await(10, TimeUnit.SECONDS));
            AtomicReference<GateCounters> gate = new AtomicReference<>();
            AtomicReference<List<RawTransaction>> transactions = new AtomicReference<>();
            Thread reader = new Thread(() ->
            {
                gate.set(BmActivity.readGate(platform));
                transactions.set(BmActivity.readTransactions(platform));
            }, "fake-gate-reader");
            reader.start();
            reader.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse("the read must not wait for the gate monitor", reader.isAlive());
            assertEquals(Integer.valueOf(2), gate.get().activeTransactions());
            assertEquals(1, transactions.get().size());
        }
        finally
        {
            release.countDown();
            holder.join(5000);
        }
    }

    @Test
    public void readsOwnersWithReadOnlyFlagAndNamespaces()
    {
        TransactionService service = new TransactionService();
        Thread other = new Thread(() ->
        {
        }, "other");
        TransactionHandle handle = new TransactionHandle(false, "B", "A");
        handle.legacyTransactions.put("C", "legacy");
        service.allLocalTransactions.put(Thread.currentThread(), handle);
        service.allLocalTransactions.put(other, new TransactionHandle(true));
        List<RawTransaction> transactions = BmActivity.readTransactions(
            new FakePlatform(new SynchronizedPlatformOrchestrator(), service));
        assertEquals(2, transactions.size());
        RawTransaction own = transactions.stream().filter(t -> t.thread() == Thread.currentThread()).findFirst().get();
        assertFalse(own.readOnly());
        assertSame(handle, own.handle());
        assertEquals(handle.readOnly, own.readOnly());
        assertEquals(List.of("A", "B", "C"), own.namespaces());
        RawTransaction readOnly = transactions.stream().filter(t -> t.thread() == other).findFirst().get();
        assertTrue(readOnly.readOnly());
        assertEquals(List.of(), readOnly.namespaces());
    }

    @Test
    public void namespacesStayAbsentWhenTheHandleHasNoReadableMaps()
    {
        assertNull(BmActivity.namespacesOf(new Object()));
    }

    @Test
    public void aMissingFieldIsUnknownAndNeverThrows()
    {
        Object platformWithoutFields = new Object();
        GateCounters gate = BmActivity.readGate(platformWithoutFields);
        assertFalse(gate.known());
        assertSame(GateCounters.UNKNOWN, gate);
        assertNull(BmActivity.readTransactions(platformWithoutFields));
        assertFalse(BmActivity.readGate(null).known());
        assertNull(BmActivity.readTransactions(null));
    }

    /** A different gate class in a future EDT. */
    static class SegmentedAtomicOrchestrator
    {
        private int activeTransactionCount = 5;
    }

    @Test
    public void anUnexpectedOrchestratorClassIsUnknownButTransactionsStillList()
    {
        TransactionService service = new TransactionService();
        service.allLocalTransactions.put(Thread.currentThread(), new TransactionHandle(false));
        SegmentedAtomicOrchestrator foreign = new SegmentedAtomicOrchestrator();
        FakePlatform platform = new FakePlatform(foreign, service);
        assertTrue(foreign.activeTransactionCount > 0);
        assertFalse(BmActivity.readGate(platform).known());
        assertEquals(service.allLocalTransactions.size(), BmActivity.readTransactions(platform).size());
        assertSame(foreign, platform.orchestrator);
        assertSame(service, platform.transactionService);
    }

    /** A gate of the expected name that lost the counters in a future EDT. */
    static class Renamed
    {
        static class SynchronizedPlatformOrchestrator
        {
            private final Object lock = new Object();
            private int activeTransactionCount = 4;
        }
    }

    @Test
    public void aGateMissingACounterIsUnknownAndKeepsTheCountersItHas()
    {
        Renamed.SynchronizedPlatformOrchestrator partial = new Renamed.SynchronizedPlatformOrchestrator();
        GateCounters gate = BmActivity.readGate(new FakePlatform(partial, new TransactionService()));
        assertEquals(Integer.valueOf(System.identityHashCode(partial.lock)), gate.lockIdentity());
        assertFalse(gate.known());
        assertEquals(Integer.valueOf(partial.activeTransactionCount), gate.activeTransactions());
        assertNull(gate.waitingServiceOperations());
        assertNull(gate.state());
    }

    @Test
    public void firstSeenIsAbsentOnTheFirstCallAndCountsFromThere()
    {
        BmActivity.FirstSeen seen = new BmActivity.FirstSeen(true);
        Object key = new Object();
        assertNull(seen.observe(Map.of(key, 1), 1_000L).get(key).observedForMs());
        assertEquals(Long.valueOf(500), seen.observe(Map.of(key, 1), 1_500L).get(key).observedForMs());
        assertNull("a key that went away is forgotten", seen.observe(Map.of(), 2_000L).get(key));
        assertNull("and starts again", seen.observe(Map.of(key, 1), 3_000L).get(key).observedForMs());
    }

    @Test
    public void firstSeenCountsAnUnchangedSignatureAcrossCallsAndRestartsItOnAChange()
    {
        BmActivity.FirstSeen seen = new BmActivity.FirstSeen(true);
        Object key = new Object();
        seen.observe(Map.of(key, 7), 0L);
        assertEquals(Long.valueOf(70_000), seen.observe(Map.of(key, 7), 70_000L).get(key).unchangedForMs());
        BmActivity.FirstSeen.Observation moved = seen.observe(Map.of(key, 8), 80_000L).get(key);
        assertEquals(Long.valueOf(80_000), moved.observedForMs());
        assertEquals(Long.valueOf(0), moved.unchangedForMs());
        assertEquals(Long.valueOf(5_000), seen.observe(Map.of(key, 8), 85_000L).get(key).unchangedForMs());
    }

    @Test
    public void firstSeenDoesNotPinAHandleBmDropped() throws Exception
    {
        BmActivity.FirstSeen seen = new BmActivity.FirstSeen(true);
        Object handle = new Object();
        WeakReference<Object> ref = new WeakReference<>(handle);
        seen.observe(Map.of(handle, 1), 0L);
        handle = null;
        for (int i = 0; i < 50 && ref.get() != null; i++)
        {
            System.gc();
            Thread.sleep(20);
        }
        assertNull("the registry must not keep the handle alive", ref.get());
        assertEquals(0, seen.size());
    }

    @Test
    public void firstSeenKeysByIdentityNotByEquals()
    {
        BmActivity.FirstSeen seen = new BmActivity.FirstSeen(true);
        List<String> a = new java.util.ArrayList<>(List.of("x"));
        List<String> b = new java.util.ArrayList<>(List.of("x"));
        seen.observe(Map.of(a, 1), 0L);
        Map<Object, Integer> both = new java.util.IdentityHashMap<>();
        both.put(a, 1);
        both.put(b, 1);
        Map<Object, BmActivity.FirstSeen.Observation> result = seen.observe(both, 1_000L);
        assertEquals(Long.valueOf(1_000), result.get(a).observedForMs());
        assertNull("an equal but different handle is new", result.get(b).observedForMs());
    }

    /** A sampler that returns fixed facts and runs {@code during} between the transaction-map reads. */
    private static BmActivityReader.Sampler sampler(Runnable during, Map<Long, List<String>> fullStacks,
        ThreadFacts... threads)
    {
        return new BmActivityReader.Sampler()
        {
            @Override
            public BmThreadSampler.Sample sample(int sampleMs)
            {
                during.run();
                Map<Long, ThreadFacts> byId = new HashMap<>();
                for (ThreadFacts thread : threads)
                {
                    byId.put(Long.valueOf(thread.id()), thread);
                }
                return new BmThreadSampler.Sample(byId, List.of(), null);
            }

            @Override
            public Map<Long, List<String>> fullStacks(long[] ids)
            {
                return fullStacks;
            }
        };
    }

    private static SynchronizedPlatformOrchestrator closedGate()
    {
        SynchronizedPlatformOrchestrator orchestrator = new SynchronizedPlatformOrchestrator();
        orchestrator.activeTransactionCount = 1;
        orchestrator.uninterruptableOperations.clear();
        return orchestrator;
    }

    /** The owner parked in beginTransaction with a stack unchanged over the sample: a cycle if it held its transaction. */
    private static ThreadFacts parkedOwner(Thread owner)
    {
        return new ThreadFacts(owner.getId(), owner.getName(), "WAITING", List.of("java.lang.Object.wait",
            "com._1c.g5.v8.bm.core.internal.SynchronizedPlatformOrchestrator.beginTransaction:120", "a.B.c"), null,
            null, null, null, 0L, Boolean.FALSE, null);
    }

    private static BmActivityReader reader(FakePlatform platform, BmActivityReader.Sampler sampler)
    {
        return new BmActivityReader(() -> platform, sampler, new BmActivity.FirstSeen(true),
            new BmActivity.FirstSeen(false));
    }

    @Test
    public void aTransactionOpenedDuringTheSampleCannotCloseACycle()
    {
        Thread owner = Thread.currentThread();
        TransactionService service = new TransactionService();
        FakePlatform platform = new FakePlatform(closedGate(), service);
        BmActivity.Snapshot snapshot = reader(platform, sampler(
            () -> service.allLocalTransactions.put(owner, new TransactionHandle(false, "A")), Map.of(),
            parkedOwner(owner))).read(1000);
        assertEquals(1, snapshot.transactions().size());
        assertFalse(snapshot.transactions().get(0).heldThroughSample());
        assertEquals(BmActivityVerdict.WAITING, BmActivityVerdict.classify(snapshot).verdict());
    }

    @Test
    public void aTransactionReplacedDuringTheSampleIsNotHeldThroughIt()
    {
        Thread owner = Thread.currentThread();
        TransactionService service = new TransactionService();
        service.allLocalTransactions.put(owner, new TransactionHandle(false, "A"));
        FakePlatform platform = new FakePlatform(closedGate(), service);
        BmActivity.Snapshot snapshot = reader(platform, sampler(
            () -> service.allLocalTransactions.put(owner, new TransactionHandle(false, "A")), Map.of(),
            parkedOwner(owner))).read(1000);
        assertFalse(snapshot.transactions().get(0).heldThroughSample());
        assertFalse(BmActivityVerdict.DEADLOCKED.equals(BmActivityVerdict.classify(snapshot).verdict()));
    }

    @Test
    public void aTransactionHeldThroughTheSampleClosesTheCycle()
    {
        Thread owner = Thread.currentThread();
        TransactionService service = new TransactionService();
        service.allLocalTransactions.put(owner, new TransactionHandle(false, "A"));
        FakePlatform platform = new FakePlatform(closedGate(), service);
        BmActivity.Snapshot snapshot = reader(platform, sampler(() -> { }, Map.of(), parkedOwner(owner))).read(1000);
        assertTrue(snapshot.transactions().get(0).heldThroughSample());
        assertEquals(BmActivityVerdict.DEADLOCKED, BmActivityVerdict.classify(snapshot).verdict());
    }

    private static List<String> frames(int count, String last)
    {
        List<String> frames = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++)
        {
            frames.add("a.Deep.frame" + i);
        }
        if (last != null)
        {
            frames.add(last);
        }
        return frames;
    }

    @Test
    public void ownerIsMcpToolLooksBelowATruncatedDump()
    {
        Thread owner = Thread.currentThread();
        ThreadFacts deep = new ThreadFacts(owner.getId(), owner.getName(), "RUNNABLE",
            frames(BmThreadSampler.DEPTH, null), null, null, null, null, 0L, Boolean.TRUE, null);
        String mcpFrame = "com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.execute:5";
        TransactionService service = new TransactionService();
        service.allLocalTransactions.put(owner, new TransactionHandle(false, "A"));
        FakePlatform platform = new FakePlatform(new SynchronizedPlatformOrchestrator(), service);

        BmActivity.Snapshot full = reader(platform, sampler(() -> { },
            Map.of(Long.valueOf(owner.getId()), frames(80, mcpFrame)), deep)).read(0);
        assertEquals(Boolean.TRUE, full.transactions().get(0).ownerIsMcpTool());

        BmActivity.Snapshot unreadable = reader(platform, sampler(() -> { }, Map.of(), deep)).read(0);
        assertNull("truncated and no full stack: unknown", unreadable.transactions().get(0).ownerIsMcpTool());

        ThreadFacts shallow = new ThreadFacts(owner.getId(), owner.getName(), "RUNNABLE", frames(5, null), null,
            null, null, null, 0L, Boolean.TRUE, null);
        BmActivity.Snapshot complete = reader(platform, sampler(() -> { }, Map.of(), shallow)).read(0);
        assertEquals(Boolean.FALSE, complete.transactions().get(0).ownerIsMcpTool());
    }

    @Test
    public void fullStacksReadsBelowTheDumpDepth()
    {
        Map<Long, List<String>> stacks = BmThreadSampler.fullStacks(new long[] { Thread.currentThread().getId() });
        List<String> frames = stacks.get(Long.valueOf(Thread.currentThread().getId()));
        assertNotNull(frames);
        assertTrue(frames.stream().anyMatch(frame -> frame.contains("fullStacksReadsBelowTheDumpDepth")));
        assertTrue(BmThreadSampler.fullStacks(new long[0]).isEmpty());
    }

    @Test
    public void samplerSeesAThreadWaitingOnAMonitorAndItsStack() throws Exception
    {
        Object monitor = new Object();
        CountDownLatch waiting = new CountDownLatch(1);
        Thread parked = new Thread(() ->
        {
            synchronized (monitor)
            {
                waiting.countDown();
                try
                {
                    monitor.wait(30_000);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }, "fake-parked");
        parked.start();
        try
        {
            assertTrue(waiting.await(10, TimeUnit.SECONDS));
            Thread.sleep(100);
            BmThreadSampler.Sample sample = BmThreadSampler.sample(150);
            ThreadFacts facts = sample.byId().get(Long.valueOf(parked.getId()));
            assertNotNull(facts);
            assertEquals("TIMED_WAITING", facts.state());
            assertFalse(facts.frames().isEmpty());
            assertEquals(Boolean.FALSE, facts.stackChangedInSample());
            assertNotNull(facts.waitLockIdentity());
            assertEquals(Integer.valueOf(System.identityHashCode(monitor)), facts.waitLockIdentity());
            assertTrue(sample.deadlockedIds().isEmpty());
            assertNull("headless test host has no UI thread", sample.uiThreadId());
        }
        finally
        {
            parked.interrupt();
            parked.join(5000);
        }
    }
}
