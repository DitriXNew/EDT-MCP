/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

/** A resource a bounded worker uses is released only by its last holder (AO1fx class). */
public class SharedReleaseTest
{
    /** Caller + two workers, every order of letting go, each let go twice: exactly one release, after the last. */
    @Test
    public void everyReleaseOrderReleasesOnceAfterTheLastHolder()
    {
        int[][] orders = {{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}};
        for (int[] order : orders)
        {
            AtomicInteger released = new AtomicInteger();
            SharedRelease shared = new SharedRelease(released::incrementAndGet);
            List<Runnable> holds = new ArrayList<>(List.of(shared.creatorHold(), shared.hold(), shared.hold()));
            for (int i = 0; i < order.length; i++)
            {
                holds.get(order[i]).run();
                holds.get(order[i]).run();
                assertEquals(i == order.length - 1 ? 1 : 0, released.get());
            }
            assertTrue(shared.isReleased());
            shared.hold().run();
            assertEquals(1, released.get());
        }
    }

    @Test
    public void aHandedOverHoldOutlivesTheCreatorsExitAndEndsWithTheWorker()
    {
        AtomicInteger released = new AtomicInteger();
        SharedRelease shared = new SharedRelease(released::incrementAndGet);
        Runnable worker = shared.handOver();
        shared.creatorHold().run();
        assertEquals("the worker still runs", 0, released.get());
        worker.run();
        assertEquals("the worker's end is enough", 1, released.get());

        SharedRelease early = new SharedRelease(released::incrementAndGet);
        early.handOver().run();
        assertEquals("the creator's exit is not waited for", 2, released.get());
        early.creatorHold().run();
        assertEquals(2, released.get());
    }

    /**
     * The rename report sequence with a real BoundedJob: the report envelope expires while its worker still uses
     * the observation, the caller exits, and the observation is closed only when the worker ends.
     */
    @Test
    public void timedOutCallerDoesNotCloseWhatTheReportWorkerStillUses() throws Exception
    {
        AtomicBoolean closed = new AtomicBoolean();
        AtomicBoolean usedAfterClose = new AtomicBoolean();
        SharedRelease observation = new SharedRelease(() -> closed.set(true));
        AtomicLong nanos = new AtomicLong();
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(12_000L, nanos::get);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch workDone = new CountDownLatch(1);
        CompletableFuture<String> answer = CompletableFuture.supplyAsync(() -> {
            try
            {
                return ToolWaitBudget.call("report", 12_000L, () -> { //$NON-NLS-1$
                    try
                    {
                        entered.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                        usedAfterClose.set(closed.get()); // the worker reads the observation here
                        return "report"; //$NON-NLS-1$
                    }
                    catch (InterruptedException e)
                    {
                        throw new AssertionError(e);
                    }
                    finally
                    {
                        workDone.countDown();
                    }
                }, false, deadline, observation.hold());
            }
            finally
            {
                observation.creatorHold().run();
            }
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        nanos.set(TimeUnit.SECONDS.toNanos(12));
        assertEquals(0L, deadline.remainingMs()); // observing expiry wakes the waiting caller
        String text = answer.get(5, TimeUnit.SECONDS);
        assertFalse("the caller exited, the worker still holds it: " + text, closed.get()); //$NON-NLS-1$
        release.countDown();
        assertTrue(workDone.await(5, TimeUnit.SECONDS));
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!closed.get() && System.nanoTime() < until)
        {
            Thread.onSpinWait();
        }
        assertTrue("the Job's terminal notification lets the last hold go", closed.get()); //$NON-NLS-1$
        assertFalse(usedAfterClose.get());
    }

    /** Ratchet: the rename tool closes its marker observation only through a SharedRelease. */
    @Test
    public void renameClosesItsObservationOnlyThroughTheLastHolder() throws IOException
    {
        String rel = "bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/tools/rename/" //$NON-NLS-1$
            + "RenameOperation.java"; //$NON-NLS-1$
        Path source = null;
        for (Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath(); dir != null && source == null; //$NON-NLS-1$
            dir = dir.getParent())
        {
            for (Path candidate : List.of(dir.resolve(rel), dir.resolve("mcp").resolve(rel))) //$NON-NLS-1$
            {
                if (Files.isRegularFile(candidate)) source = candidate;
            }
        }
        assertNotNull("positive control: the rename tool source must be found", source); //$NON-NLS-1$
        String text = Files.readString(source);
        assertFalse(text.contains("markers.close()")); //$NON-NLS-1$
        assertTrue(text.contains("new SharedRelease(markers::close)")); //$NON-NLS-1$
        assertTrue(text.contains("both(observation.hold(), slot.get()), budget)")); //$NON-NLS-1$
        assertTrue(text.contains("false, observation.hold())")); //$NON-NLS-1$
    }
}
