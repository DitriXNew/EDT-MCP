// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
}
