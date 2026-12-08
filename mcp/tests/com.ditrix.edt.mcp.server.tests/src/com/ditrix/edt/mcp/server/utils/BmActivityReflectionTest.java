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
        private long logWaitingPeriod = 60_000L;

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
        assertEquals(Integer.valueOf(2), gate.activeTransactions());
        assertEquals(Boolean.FALSE, gate.serviceOperationRunning());
        assertEquals(Integer.valueOf(1), gate.waitingServiceOperations());
        assertEquals(Integer.valueOf(3), gate.uninterruptableOperations());
        assertEquals("RUNNING", gate.state());
        assertEquals(Long.valueOf(Thread.currentThread().getId()), gate.runnerThreadId());
        assertEquals(Integer.valueOf(System.identityHashCode(orchestrator.lockForTest())), gate.lockIdentity());
        assertTrue(gate.serviceOperationWaiting());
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
        service.allLocalTransactions.put(Thread.currentThread(), new TransactionHandle(false, "B", "A"));
        service.allLocalTransactions.put(other, new TransactionHandle(true));
        List<RawTransaction> transactions = BmActivity.readTransactions(
            new FakePlatform(new SynchronizedPlatformOrchestrator(), service));
        assertEquals(2, transactions.size());
        RawTransaction own = transactions.stream().filter(t -> t.thread() == Thread.currentThread()).findFirst().get();
        assertFalse(own.readOnly());
        assertEquals(List.of("A", "B"), own.namespaces());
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
        FakePlatform platform = new FakePlatform(new SegmentedAtomicOrchestrator(), service);
        assertFalse(BmActivity.readGate(platform).known());
        assertEquals(1, BmActivity.readTransactions(platform).size());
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
        GateCounters gate = BmActivity.readGate(new FakePlatform(new Renamed.SynchronizedPlatformOrchestrator(),
            new TransactionService()));
        assertFalse(gate.known());
        assertEquals(Integer.valueOf(4), gate.activeTransactions());
        assertNull(gate.waitingServiceOperations());
        assertNull(gate.state());
    }

    @Test
    public void firstSeenIsAbsentOnTheFirstCallAndCountsFromThere()
    {
        BmActivity.FirstSeen seen = new BmActivity.FirstSeen();
        Object key = new Object();
        assertNull(seen.observe(List.of(key), 1_000L).get(key));
        assertEquals(Long.valueOf(500), seen.observe(List.of(key), 1_500L).get(key));
        assertNull("a key that went away is forgotten", seen.observe(List.of(), 2_000L).get(key));
        assertNull("and starts again", seen.observe(List.of(key), 3_000L).get(key));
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
