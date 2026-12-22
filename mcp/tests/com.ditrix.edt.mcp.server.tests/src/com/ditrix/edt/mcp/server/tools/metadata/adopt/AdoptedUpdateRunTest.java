// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** EDT's update runs to its end, and one extension takes one update at a time until that end. */
public class AdoptedUpdateRunTest
{
    @Test
    public void testOffTheUiThreadTheUpdateRunsOnTheCallingThread()
    {
        AtomicReference<Thread> ranOn = new AtomicReference<>();

        assertNull(AdoptedUpdateRun.runToEnd(() -> ranOn.set(Thread.currentThread())));
        assertSame(Thread.currentThread(), ranOn.get());
    }

    @Test
    public void testWhatTheUpdateThrowsReachesTheCaller()
    {
        IllegalStateException thrown = new IllegalStateException("merge failed"); //$NON-NLS-1$

        assertSame(thrown, AdoptedUpdateRun.runToEnd(() -> {
            throw thrown;
        }));
    }

    @Test
    public void testAnOverlappingUpdateOfTheSameExtensionIsRefusedUntilTheFirstEnds() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread first = new Thread(() -> {
            try (AdoptedUpdateRun.Lease lease = AdoptedUpdateRun.tryBegin("Ext.first")) //$NON-NLS-1$
            {
                assertNotNull(lease);
                AdoptedUpdateRun.runToEnd(() -> {
                    entered.countDown();
                    release.await();
                });
            }
        });
        first.start();
        try
        {
            assertTrue(entered.await(10, TimeUnit.SECONDS));

            assertNull("a second update of the same extension is refused", AdoptedUpdateRun.tryBegin("Ext.first")); //$NON-NLS-1$ //$NON-NLS-2$
            try (AdoptedUpdateRun.Lease other = AdoptedUpdateRun.tryBegin("Ext.second")) //$NON-NLS-1$
            {
                assertNotNull("another extension is not blocked", other); //$NON-NLS-1$
            }
        }
        finally
        {
            release.countDown();
        }
        first.join(10_000L);
        try (AdoptedUpdateRun.Lease again = AdoptedUpdateRun.tryBegin("Ext.first")) //$NON-NLS-1$
        {
            assertNotNull("the extension is free once the update ended", again); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnInterruptedCallerStillWaitsForTheWorkerAndKeepsItsInterrupt() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean workerEnded = new AtomicBoolean();
        AtomicBoolean endedBeforeReturn = new AtomicBoolean();
        AtomicBoolean interruptKept = new AtomicBoolean();
        AdoptedUpdateRun.Pump stopped = new AdoptedUpdateRun.Pump()
        {
            @Override
            public boolean stopped()
            {
                return true;
            }

            @Override
            public void turn()
            {
                // Never turned: the loop is stopped.
            }

            @Override
            public void wake()
            {
                // Nothing sleeps in this loop.
            }
        };
        Thread caller = new Thread(() -> {
            Thread.currentThread().interrupt();
            AdoptedUpdateRun.runOnWorker(() -> {
                entered.countDown();
                release.await();
                workerEnded.set(true);
            }, stopped);
            endedBeforeReturn.set(workerEnded.get());
            interruptKept.set(Thread.currentThread().isInterrupted());
        });
        caller.start();
        try
        {
            assertTrue("the worker runs", entered.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            Thread.State state = caller.getState();
            while (state != Thread.State.WAITING && state != Thread.State.TERMINATED && System.nanoTime() < deadline)
            {
                Thread.onSpinWait();
                state = caller.getState();
            }
            assertEquals("the interrupted caller waits for the worker", Thread.State.WAITING, state); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
        caller.join(10_000L);
        assertTrue("the worker ended before the caller returned", endedBeforeReturn.get()); //$NON-NLS-1$
        assertTrue("the caller's interrupt survives the wait", interruptKept.get()); //$NON-NLS-1$
    }

    @Test
    public void testAThrowingEventLoopKeepsTheExtensionClaimedUntilTheWorkerEnds() throws Exception
    {
        // The pump stands in for the SWT loop: test bundles run headless, so a callback dispatched by
        // readAndDispatch is modelled by turn() throwing while EDT's update is held on its worker.
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch pumpThrew = new CountDownLatch(1);
        RuntimeException dispatched = new IllegalStateException("a dispatched callback failed"); //$NON-NLS-1$
        AtomicReference<Throwable> reachedCaller = new AtomicReference<>();
        AdoptedUpdateRun.Pump pump = new AdoptedUpdateRun.Pump()
        {
            @Override
            public boolean stopped()
            {
                return false;
            }

            @Override
            public void turn()
            {
                try
                {
                    entered.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                pumpThrew.countDown();
                throw dispatched;
            }

            @Override
            public void wake()
            {
                // Nothing sleeps in this loop.
            }
        };
        Thread caller = new Thread(() -> {
            try (AdoptedUpdateRun.Lease lease = AdoptedUpdateRun.tryBegin("Ext.pump")) //$NON-NLS-1$
            {
                AdoptedUpdateRun.runOnWorker(() -> {
                    entered.countDown();
                    release.await();
                }, pump);
            }
            catch (Throwable t) // NOSONAR the test reads what reached the caller
            {
                reachedCaller.set(t);
            }
        });
        caller.start();
        try
        {
            assertTrue(pumpThrew.await(10, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (caller.isAlive() && caller.getState() != Thread.State.WAITING && System.nanoTime() < deadline)
            {
                Thread.onSpinWait();
            }

            assertTrue("the caller waits for the worker instead of leaving with the pump's failure", //$NON-NLS-1$
                caller.isAlive());
            assertNull("the extension stays claimed while EDT's update runs", AdoptedUpdateRun.tryBegin("Ext.pump")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            release.countDown();
        }
        caller.join(10_000L);
        assertSame("the pump's failure is raised once the worker ended", dispatched, reachedCaller.get()); //$NON-NLS-1$
        try (AdoptedUpdateRun.Lease again = AdoptedUpdateRun.tryBegin("Ext.pump")) //$NON-NLS-1$
        {
            assertNotNull(again);
        }
    }
}
