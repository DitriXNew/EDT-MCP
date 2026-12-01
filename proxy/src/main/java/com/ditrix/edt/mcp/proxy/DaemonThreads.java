/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

// Mirrors com.ditrix.edt.mcp.server.utils.DaemonThreads of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The threads the server and its stdio bridge start on their own. All of them are daemons: a thread still at
 * work - a stuck tool, a client that does not read - must not keep the JVM alive after the workbench has closed
 * (#135). Depends on the JDK only: the bridge runs from a jar without Eclipse or OSGi.
 */
public final class DaemonThreads
{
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

    private static Thread daemon(Runnable task, String name)
    {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }
}
