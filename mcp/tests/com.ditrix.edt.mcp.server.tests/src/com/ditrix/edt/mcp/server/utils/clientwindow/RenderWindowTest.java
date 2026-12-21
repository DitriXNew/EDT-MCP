// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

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
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            assertNull(RenderWindow.bounded(-3, 1, () -> {
                release.await();
                return "late"; //$NON-NLS-1$
            }));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void theFailureOfThePrintIsTheCallersFailure()
    {
        IllegalStateException failure = new IllegalStateException("CreateDIBSection"); //$NON-NLS-1$
        assertSame(failure, assertThrows(IllegalStateException.class, () -> RenderWindow.bounded(-4, PATIENT_MS, () -> {
            throw failure;
        })));
    }
}
