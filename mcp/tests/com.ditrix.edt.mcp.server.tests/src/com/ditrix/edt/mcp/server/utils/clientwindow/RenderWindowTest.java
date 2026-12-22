// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** A render process that never answers a print must not hold the caller or collect threads. */
public class RenderWindowTest
{
    private static final long PATIENT_MS = 60_000;

    @Test(timeout = 120_000)
    public void aHungPrintReleasesTheCallerAndGetsNoSecondWorker() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        Thread caller = new Thread(() -> {
            try
            {
                RenderWindow.bounded(-1, PATIENT_MS, () -> {
                    worker.set(Thread.currentThread());
                    entered.countDown();
                    release.await();
                    return "late"; //$NON-NLS-1$
                });
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        });
        caller.start();
        entered.await();
        try
        {
            assertNull("one worker per process", //$NON-NLS-1$
                RenderWindow.bounded(-1, PATIENT_MS, calls::incrementAndGet));
            assertEquals(0, calls.get());
            assertEquals("another process is not affected", Integer.valueOf(1), //$NON-NLS-1$
                RenderWindow.bounded(-2, PATIENT_MS, calls::incrementAndGet));
        }
        finally
        {
            release.countDown();
        }
        worker.get().join();
        assertEquals("the process answers again", Integer.valueOf(2), //$NON-NLS-1$
            RenderWindow.bounded(-1, PATIENT_MS, calls::incrementAndGet));
        caller.join();
    }

    @Test(timeout = 120_000)
    public void theWaitEndsWhileTheCallStillHangs() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WindowWorker<String> worker = RenderWindow.begin(-3, () -> {
            entered.countDown();
            release.await();
            return "late"; //$NON-NLS-1$
        });
        entered.await();
        try
        {
            assertNull(RenderWindow.answer(-3, worker, 1));
            assertTrue("the call still hangs", worker.running()); //$NON-NLS-1$
            assertTrue("and still blocks a second one", RenderWindow.printing(-3)); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
        worker.thread().join();
        assertFalse("the late end releases the process", RenderWindow.printing(-3)); //$NON-NLS-1$
    }

    @Test(timeout = 120_000)
    public void aFinishedPrintIsNotKept() throws Exception
    {
        assertEquals("pixels", RenderWindow.bounded(-5, PATIENT_MS, () -> "pixels")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(RenderWindow.printing(-5));
        assertThrows(IllegalStateException.class, () -> RenderWindow.bounded(-5, PATIENT_MS, () -> {
            throw new IllegalStateException();
        }));
        assertFalse(RenderWindow.printing(-5));
    }

    @Test(timeout = 120_000)
    public void theEndOfAnEarlierPrintLeavesTheNextOneRegistered() throws Exception
    {
        WindowWorker<String> earlier = RenderWindow.begin(-6, () -> "first"); //$NON-NLS-1$
        assertEquals("first", RenderWindow.answer(-6, earlier, PATIENT_MS)); //$NON-NLS-1$
        CountDownLatch release = new CountDownLatch(1);
        WindowWorker<String> next = RenderWindow.begin(-6, () -> {
            release.await();
            return "second"; //$NON-NLS-1$
        });
        try
        {
            RenderWindow.answer(-6, earlier, PATIENT_MS);
            assertTrue(RenderWindow.printing(-6));
        }
        finally
        {
            release.countDown();
        }
        next.thread().join();
        assertFalse(RenderWindow.printing(-6));
    }

    @Test
    public void theFailureOfThePrintIsTheCallersFailure()
    {
        IllegalStateException failure = new IllegalStateException("CreateDIBSection"); //$NON-NLS-1$
        assertSame(failure, assertThrows(IllegalStateException.class, () -> RenderWindow.bounded(-4, PATIENT_MS, () -> {
            throw failure;
        })));
    }

    @Test
    public void pixelsCompareByTheirContent()
    {
        RenderWindow.Pixels first = new RenderWindow.Pixels(2, 1, new int[] { 0x112233, 0x445566 });
        RenderWindow.Pixels same = new RenderWindow.Pixels(2, 1, new int[] { 0x112233, 0x445566 });
        RenderWindow.Pixels other = new RenderWindow.Pixels(2, 1, new int[] { 0x112233, 0x445567 });

        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertFalse(first.equals(other));
        assertFalse(first.equals(new RenderWindow.Pixels(1, 2, new int[] { 0x112233, 0x445566 })));
        assertEquals("Pixels[2x1, 2 pixels]", first.toString()); //$NON-NLS-1$
    }
}
