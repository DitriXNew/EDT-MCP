/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class BoundedProbeTest
{
    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            throw new AssertionError(e);
        }
    }

    @Test public void timeoutRetainsWorkerAndLateCleanupUntilTheProbeActuallyReturns() throws Exception
    {
        BoundedProbe probe = new BoundedProbe("test platform probe");
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch cleaned = null;
        AtomicInteger reads = new AtomicInteger();
        try
        {
            try
            {
                probe.call(100, () -> {
                    reads.incrementAndGet();
                    entered.countDown();
                    await(release);
                    return true;
                });
                fail("the caller must not wait for the wedged platform");
            }
            catch (TimeoutException expected) { assertTrue(entered.await(1, TimeUnit.SECONDS)); }
            cleaned = probe.cleanup(() -> reads.addAndGet(10));
            assertFalse(cleaned.await(10, TimeUnit.MILLISECONDS));
            for (int i = 0; i < 3; i++)
            {
                try
                {
                    probe.call(10, reads::incrementAndGet);
                    fail("a timeout must not admit another worker");
                }
                catch (TimeoutException expected) { assertEquals(1, reads.get()); }
            }
        }
        finally
        {
            release.countDown();
            if (cleaned != null) { assertTrue(cleaned.await(2, TimeUnit.SECONDS)); }
        }
        assertEquals(11, reads.get());
        assertEquals(Integer.valueOf(12), probe.call(1_000, reads::incrementAndGet));
    }

    @Test public void exhaustedBudgetDoesNotStartAProbe() throws Exception
    {
        BoundedProbe probe = new BoundedProbe("exhausted platform probe");
        try
        {
            probe.call(0, () -> { fail("must not start"); return true; });
            fail("must report expiry");
        }
        catch (TimeoutException expected) { /* No read was issued. */ }
    }

    @Test public void cleanupIsAlsoBoundedAndRetainsItsSlot() throws Exception
    {
        BoundedProbe probe = new BoundedProbe("blocked listener removal");
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch cleaned = probe.cleanup(() -> { entered.countDown(); await(release); });
        try
        {
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            try
            {
                probe.call(10, () -> true);
                fail("cleanup retains its worker too");
            }
            catch (TimeoutException expected) { assertEquals(1, cleaned.getCount()); }
        }
        finally
        {
            release.countDown();
            assertTrue(cleaned.await(2, TimeUnit.SECONDS));
        }
    }

    @Test public void failuresAreRethrownAndTheSlotReopens() throws Exception
    {
        BoundedProbe probe = new BoundedProbe("failed platform probe");
        IllegalStateException failure = new IllegalStateException("service failed");
        try
        {
            probe.call(1_000, () -> { throw failure; });
            fail("must retain the exception");
        }
        catch (IllegalStateException expected) { assertSame(failure, expected); }
        assertTrue(probe.call(1_000, () -> true));
    }
}
