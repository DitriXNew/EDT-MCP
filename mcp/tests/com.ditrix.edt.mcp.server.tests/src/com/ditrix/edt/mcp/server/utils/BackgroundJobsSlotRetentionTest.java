// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/** Child jobs keep admission and polling identity after the bounded owner returns. */
public class BackgroundJobsSlotRetentionTest
{
    @Test
    public void terminalOwnerIsNotEvictedUntilEveryChildReturnsItsSlot() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(1, 1))
        {
            AtomicReference<Runnable> first = new AtomicReference<>();
            AtomicReference<Runnable> second = new AtomicReference<>();
            String id = jobs.start("owner", Long.MAX_VALUE, "accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                first.set(progress.retainSlot());
                second.set(progress.retainSlot());
                return "done"; //$NON-NLS-1$
            }).getId();
            assertEquals(BackgroundJobs.Status.DONE, jobs.await(id, 5000).getStatus());
            assertTrue(jobs.get(id).isSlotHeld());
            assertThrows(RejectedExecutionException.class,
                () -> jobs.start("other", Long.MAX_VALUE, "accepted", p -> null)); //$NON-NLS-1$ //$NON-NLS-2$
            first.get().run();
            first.get().run();
            assertTrue(jobs.get(id).isSlotHeld());
            second.get().run();
            // The owner may still be returning from record.complete; wait for its own slot handoff.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
            {
                java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertFalse(jobs.get(id).isSlotHeld());
            assertNotEquals(id, jobs.start("other", Long.MAX_VALUE, "accepted", p -> null).getId()); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(jobs.get(id));
        }
    }
}
