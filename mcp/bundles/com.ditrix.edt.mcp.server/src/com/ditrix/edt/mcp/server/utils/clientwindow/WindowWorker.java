// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One window call on its own daemon thread. PrintWindow is synchronous and cannot be cancelled, so a hung
 * window keeps this thread and never the caller; ask {@link #running()} before starting another one.
 */
final class WindowWorker<T>
{
    static final long ANSWER_MS = 3_000;

    private final FutureTask<T> task;
    private final Thread thread;
    private volatile boolean running;
    private Runnable ended = () -> { };

    WindowWorker(String name, Callable<T> call)
    {
        task = new FutureTask<>(call);
        thread = new Thread(() -> {
            try { task.run(); }
            finally
            {
                running = false;
                ended.run();
            }
        }, name);
        thread.setDaemon(true);
    }

    Thread thread() { return thread; }

    /** Whether the call has started and has not returned yet. */
    boolean running() { return running; }

    void start()
    {
        running = true;
        thread.start();
    }

    /** @param whenEnded runs on the worker once the call has really returned, also after a timeout */
    void start(Runnable whenEnded)
    {
        ended = whenEnded;
        start();
    }

    T answer(long millis) throws InterruptedException, ExecutionException, TimeoutException
    {
        try { return task.get(millis, TimeUnit.MILLISECONDS); }
        finally
        {
            // Nobody reads a late answer: do not keep it.
            if (!task.isDone()) { task.cancel(false); }
        }
    }
}
