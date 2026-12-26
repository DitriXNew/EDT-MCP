// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tags.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class TagDecorationRefreshTest
{
    @Test
    public void fileChangesAndUiChangesResetOneTimerOnTheDisplayThread()
    {
        Thread display = Thread.currentThread();
        var posted = new ConcurrentLinkedQueue<Runnable>();
        Executor ui = work -> {
            if (Thread.currentThread() == display)
            {
                work.run();
            }
            else
            {
                posted.add(work);
            }
        };
        List<Runnable> timers = new ArrayList<>();
        AtomicInteger updates = new AtomicInteger();
        TagDecorationRefresh refresh = new TagDecorationRefresh(ui, (delay, callback) -> {
            assertSame(display, Thread.currentThread());
            assertEquals(100, delay.intValue());
            timers.add(callback);
        }, updates::incrementAndGet);

        CompletableFuture.runAsync(refresh::schedule).join();
        assertTrue(timers.isEmpty());
        posted.remove().run();
        refresh.schedule();
        assertEquals(2, timers.size());
        assertSame("SWT coalesces by identity", timers.get(0), timers.get(1));
        assertEquals(0, updates.get());
        timers.get(1).run();
        assertEquals(1, updates.get());

        CompletableFuture.runAsync(refresh::schedule).join();
        posted.remove().run();
        timers.get(2).run();
        assertEquals(2, updates.get());
    }

    @Test
    public void rejectedPostCannotSuppressTheNextChange()
    {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();
        TagDecorationRefresh refresh = new TagDecorationRefresh(work -> {
            if (attempts.getAndIncrement() == 0)
            {
                throw new RejectedExecutionException();
            }
            work.run();
        }, (delay, callback) -> callback.run(), updates::incrementAndGet);
        refresh.schedule();
        assertEquals(0, updates.get());
        refresh.schedule();
        assertEquals(1, updates.get());
    }
}
