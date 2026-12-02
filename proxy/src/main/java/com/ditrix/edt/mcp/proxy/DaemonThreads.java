/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

// Mirrors com.ditrix.edt.mcp.server.utils.DaemonThreads of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The threads the server and its stdio bridge start on their own. All of them are daemons: a thread still at
 * work - a stuck tool, a client that does not read - must not keep the JVM alive after the workbench has closed
 * (#135). Depends on the JDK only: the bridge runs from a jar without Eclipse or OSGi.
 */
public final class DaemonThreads
{
    /**
     * How long an idle thread of a {@link #timer} or a {@link #pool} stays, in s, where its owner has nothing of its
     * own to size that by: one with nothing to run holds no thread for longer.
     */
    public static final long IDLE_THREAD_SECONDS = 10L;

    private DaemonThreads()
    {
        // Utility class
    }

    /**
     * @param name the name of every thread
     * @return a factory of daemon threads that all carry {@code name}
     */
    public static ThreadFactory named(String name)
    {
        return task -> daemon(task, name);
    }

    /**
     * @param prefix what the names start with
     * @return a factory of daemon threads named {@code prefix-1}, {@code prefix-2}, ...
     */
    public static ThreadFactory numbered(String prefix)
    {
        AtomicInteger counter = new AtomicInteger();
        return task -> daemon(task, prefix + "-" + counter.incrementAndGet()); //$NON-NLS-1$
    }

    /**
     * A timer for deadlines that are usually cancelled before they pass: one thread, which goes away while
     * nothing is scheduled, and a cancelled task leaves the queue at once instead of keeping what it refers to
     * until its time.
     *
     * @param threads creates the timer's thread
     * @param keepAliveSeconds how long the idle thread stays
     * @return the timer
     */
    public static ScheduledThreadPoolExecutor timer(ThreadFactory threads, long keepAliveSeconds)
    {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, threads);
        timer.setRemoveOnCancelPolicy(true);
        timer.setKeepAliveTime(keepAliveSeconds, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
        return timer;
    }

    /**
     * A pool of {@code threads} threads in front of {@code queue}. A thread is started for each task until all of
     * them run, and one idle for {@code idleSeconds} goes, so an idle pool holds no thread. What it takes on at
     * once is bounded by the two numbers it is given: the threads, and the capacity of the queue.
     *
     * @param threads how many tasks run at once
     * @param queue where tasks wait for a thread
     * @param idleSeconds how long an idle thread stays
     * @param factory makes the threads
     * @return the pool
     */
    public static ThreadPoolExecutor pool(int threads, BlockingQueue<Runnable> queue, long idleSeconds,
        ThreadFactory factory)
    {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, idleSeconds, TimeUnit.SECONDS, queue, factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static Thread daemon(Runnable task, String name)
    {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }
}
