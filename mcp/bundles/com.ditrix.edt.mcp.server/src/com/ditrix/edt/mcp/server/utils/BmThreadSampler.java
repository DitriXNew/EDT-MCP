/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.utils.BmActivity.ThreadFacts;

/**
 * Two thread dumps {@code sampleMs} apart, joined into {@link ThreadFacts}. Thread dumps and CPU times are
 * JVM safepoint operations that take no Java monitor, so this works even against a deadlocked EDT; it makes
 * no UI call and no BM call. The Eclipse job of a thread comes from {@code Job.getThread()}.
 */
public final class BmThreadSampler
{
    /** Stack depth of the dumps: deep enough to see the gate and {@code syncExec} frames of a waiting thread. */
    static final int DEPTH = 40;

    private BmThreadSampler()
    {
        // Utility class
    }

    /**
     * What a sample found.
     *
     * @param byId the facts of every live thread, by thread id
     * @param deadlockedIds ids the JVM deadlock detector reports (empty when none or unsupported)
     * @param uiThreadId id of the UI thread, or {@code null} on a headless host or when it cannot be told
     */
    public record Sample(Map<Long, ThreadFacts> byId, List<Long> deadlockedIds, Long uiThreadId)
    {
    }

    /**
     * Samples all threads.
     *
     * @param sampleMs the pause between the two dumps; {@code 0} takes one dump (progress then unknown)
     * @return the sample; never {@code null}
     */
    public static Sample sample(int sampleMs)
    {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        ThreadInfo[] first = sampleMs > 0 ? dump(mx) : null;
        Map<Long, Long> cpuBefore = first == null ? Map.of() : cpuTimes(mx, first);
        if (sampleMs > 0)
        {
            try
            {
                Thread.sleep(sampleMs);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
        ThreadInfo[] second = dump(mx);
        Map<Long, Long> cpuAfter = cpuTimes(mx, second);
        Map<Long, List<String>> before = new HashMap<>();
        if (first != null)
        {
            for (ThreadInfo info : first)
            {
                before.put(Long.valueOf(info.getThreadId()), frames(info));
            }
        }
        Map<Long, String> jobs = jobsByThread();
        Map<Long, ThreadFacts> byId = new HashMap<>();
        for (ThreadInfo info : second)
        {
            Long id = Long.valueOf(info.getThreadId());
            List<String> now = frames(info);
            Long cpu = null;
            if (first != null && cpuBefore.containsKey(id) && cpuAfter.containsKey(id))
            {
                cpu = Long.valueOf(Math.max(0L, cpuAfter.get(id) - cpuBefore.get(id)) / 1_000_000L);
            }
            Boolean changed = before.containsKey(id) ? Boolean.valueOf(!before.get(id).equals(now)) : null;
            LockInfo lock = info.getLockInfo();
            byId.put(id, new ThreadFacts(id.longValue(), info.getThreadName(), info.getThreadState().name(), now,
                lock == null ? null : Integer.valueOf(lock.getIdentityHashCode()),
                lock == null ? null : lock.getClassName(),
                info.getLockOwnerId() < 0 ? null : Long.valueOf(info.getLockOwnerId()),
                info.getLockOwnerName(), cpu, changed, jobs.get(id)));
        }
        return new Sample(byId, deadlocked(mx), uiThreadId(byId));
    }

    private static ThreadInfo[] dump(ThreadMXBean mx)
    {
        return mx.dumpAllThreads(false, false, DEPTH);
    }

    private static List<String> frames(ThreadInfo info)
    {
        List<String> result = new ArrayList<>();
        for (StackTraceElement element : info.getStackTrace())
        {
            result.add(element.getClassName() + '.' + element.getMethodName()
                + (element.getLineNumber() >= 0 ? ":" + element.getLineNumber() : "")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result;
    }

    private static Map<Long, Long> cpuTimes(ThreadMXBean mx, ThreadInfo[] infos)
    {
        Map<Long, Long> result = new HashMap<>();
        try
        {
            if (!mx.isThreadCpuTimeSupported() || !mx.isThreadCpuTimeEnabled())
            {
                return result;
            }
            for (ThreadInfo info : infos)
            {
                long nanos = mx.getThreadCpuTime(info.getThreadId());
                if (nanos >= 0)
                {
                    result.put(Long.valueOf(info.getThreadId()), Long.valueOf(nanos));
                }
            }
        }
        catch (UnsupportedOperationException | SecurityException e)
        {
            return Map.of();
        }
        return result;
    }

    private static List<Long> deadlocked(ThreadMXBean mx)
    {
        try
        {
            long[] ids = mx.findDeadlockedThreads();
            List<Long> result = new ArrayList<>();
            if (ids != null)
            {
                for (long id : ids)
                {
                    result.add(Long.valueOf(id));
                }
            }
            return result;
        }
        catch (UnsupportedOperationException | SecurityException e)
        {
            return List.of();
        }
    }

    /** Running Eclipse jobs by the id of the thread that runs them; empty when the job manager cannot be read. */
    private static Map<Long, String> jobsByThread()
    {
        Map<Long, String> result = new HashMap<>();
        try
        {
            for (Job job : Job.getJobManager().find(null))
            {
                Thread thread = job.getThread();
                if (thread != null)
                {
                    result.put(Long.valueOf(thread.getId()), job.getName());
                }
            }
        }
        catch (VirtualMachineError e)
        {
            throw e;
        }
        catch (Throwable e)
        {
            return Map.of();
        }
        return result;
    }

    /**
     * The UI thread without touching the UI: the display's own thread when a workbench runs, else the thread
     * whose stack sits in the SWT event loop. {@code null} on a headless host.
     */
    private static Long uiThreadId(Map<Long, ThreadFacts> byId)
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return null;
        }
        try
        {
            Thread thread = Swt.displayThread();
            if (thread != null)
            {
                return Long.valueOf(thread.getId());
            }
        }
        catch (LinkageError | RuntimeException e)
        {
            // Fall back to the stack scan.
        }
        for (ThreadFacts facts : byId.values())
        {
            for (String frame : facts.frames())
            {
                if (frame.contains("Display.readAndDispatch") || frame.contains("Workbench.runUI")) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    return Long.valueOf(facts.id());
                }
            }
        }
        return null;
    }

    /** Holds the SWT reference so that a headless host never loads {@code Display}. */
    private static final class Swt
    {
        static Thread displayThread()
        {
            return org.eclipse.ui.PlatformUI.isWorkbenchRunning()
                ? org.eclipse.ui.PlatformUI.getWorkbench().getDisplay().getThread() : null;
        }
    }
}
