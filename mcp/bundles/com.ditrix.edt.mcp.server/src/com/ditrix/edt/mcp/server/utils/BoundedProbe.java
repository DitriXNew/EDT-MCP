/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.Activator;

/**
 * A single outstanding platform probe, including after its caller's deadline. No cancellation or
 * caller timeout releases the worker slot. Cleanup is transferred to that worker, so removing a
 * listener cannot wedge the caller either, and late registrations are cleaned after they return.
 */
public final class BoundedProbe
{
    private final String name;
    private final Queue<Runnable> cleanups = new ArrayDeque<>();
    private boolean occupied;

    public BoundedProbe(String name)
    {
        this.name = name;
    }

    /** Executes a read within the remaining budget, including waiting for an earlier probe. */
    public <T> T call(long timeoutMs, Supplier<T> read) throws InterruptedException, TimeoutException
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeoutMs));
        FutureTask<T> task = new FutureTask<>(read::get);
        synchronized (this)
        {
            while (occupied)
            {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0)
                {
                    throw new TimeoutException(name);
                }
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            if (Thread.currentThread().isInterrupted())
            {
                throw new InterruptedException(name);
            }
            if (deadline - System.nanoTime() <= 0)
            {
                throw new TimeoutException(name);
            }
            occupied = true;
            launch(task);
        }
        try
        {
            return task.get(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        }
        catch (ExecutionException e)
        {
            if (e.getCause() instanceof Error)
            {
                throw (Error)e.getCause();
            }
            if (e.getCause() instanceof RuntimeException)
            {
                throw (RuntimeException)e.getCause();
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Schedules eventual cleanup without waiting for or releasing an outstanding read. */
    public synchronized CountDownLatch cleanup(Runnable cleanup)
    {
        CountDownLatch finished = new CountDownLatch(1);
        cleanups.add(() -> {
            try
            {
                cleanup.run();
            }
            finally
            {
                finished.countDown();
            }
        });
        if (!occupied)
        {
            occupied = true;
            launch(() -> {});
        }
        return finished;
    }

    private void launch(Runnable read)
    {
        try
        {
            Thread worker = new Thread(() -> {
                try
                {
                    read.run();
                }
                finally
                {
                    drainCleanup();
                }
            }, name);
            worker.setDaemon(true);
            worker.start();
        }
        catch (RuntimeException | Error e)
        {
            occupied = false;
            notifyAll();
            throw e;
        }
    }

    private void drainCleanup()
    {
        while (true)
        {
            Runnable cleanup;
            synchronized (this)
            {
                cleanup = cleanups.poll();
                if (cleanup == null)
                {
                    occupied = false;
                    notifyAll();
                    return;
                }
            }
            try
            {
                cleanup.run();
            }
            catch (Throwable e) // NOSONAR one failed cleanup must not abandon the remaining owners
            {
                Activator.logError("Error cleaning platform probe resources", e); //$NON-NLS-1$
            }
        }
    }
}
