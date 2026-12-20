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

import com.ditrix.edt.mcp.server.host.HostKind;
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
            pause(sampleMs);
        }
        ThreadInfo[] second = dump(mx);
        Map<Long, Long> cpuAfter = cpuTimes(mx, second);
        Map<Long, Progress> before = progressOf(first);
        Map<Long, String> jobs = jobsByThread();
        Map<Long, ThreadFacts> byId = new HashMap<>();
        for (ThreadInfo info : second)
        {
            Long id = Long.valueOf(info.getThreadId());
            List<String> now = frames(info);
            Long cpu = cpuMillis(first != null, cpuBefore, cpuAfter, id);
            Boolean changed = before.containsKey(id) ? Boolean.valueOf(!before.get(id).equals(Progress.of(info, now)))
                : null;
            LockInfo lock = info.getLockInfo();
            byId.put(id, new ThreadFacts(id.longValue(), info.getThreadName(), info.getThreadState().name(), now,
                lock == null ? null : Integer.valueOf(lock.getIdentityHashCode()),
                lock == null ? null : lock.getClassName(),
                info.getLockOwnerId() < 0 ? null : Long.valueOf(info.getLockOwnerId()),
                info.getLockOwnerName(), cpu, changed, jobs.get(id)));
        }
        return new Sample(byId, deadlocked(mx), uiThreadId(byId));
    }

    /** Sleeps between the two dumps; an interrupt ends the pause and stays set. */
    private static void pause(int sampleMs)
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

    /** The progress of every thread of the first dump, by thread id; empty with no first dump. */
    private static Map<Long, Progress> progressOf(ThreadInfo[] first)
    {
        Map<Long, Progress> before = new HashMap<>();
        if (first != null)
        {
            for (ThreadInfo info : first)
            {
                before.put(Long.valueOf(info.getThreadId()), Progress.of(info, frames(info)));
            }
        }
        return before;
    }

    /** The CPU milliseconds the thread used between the dumps, or {@code null} when both do not tell. */
    private static Long cpuMillis(boolean sampled, Map<Long, Long> cpuBefore, Map<Long, Long> cpuAfter, Long id)
    {
        Long cpu = null;
        if (sampled && cpuBefore.containsKey(id) && cpuAfter.containsKey(id))
        {
            cpu = Long.valueOf(Math.max(0L, cpuAfter.get(id) - cpuBefore.get(id)) / 1_000_000L);
        }
        return cpu;
    }

    /** What must stay the same between the dumps for a thread to count as making no progress. */
    private record Progress(List<String> frames, Thread.State state, Integer lockIdentity, long lockOwnerId)
    {
        static Progress of(ThreadInfo info, List<String> frames)
        {
            LockInfo lock = info.getLockInfo();
            return new Progress(frames, info.getThreadState(),
                lock == null ? null : Integer.valueOf(lock.getIdentityHashCode()), info.getLockOwnerId());
        }
    }

    /**
     * The full stacks of a few threads (no depth limit), for questions a {@link #DEPTH}-frame dump cannot answer.
     *
     * @param ids the thread ids
     * @return the frames by thread id; a thread that ended or could not be read is absent
     */
    public static Map<Long, List<String>> fullStacks(long[] ids)
    {
        Map<Long, List<String>> result = new HashMap<>();
        if (ids.length == 0)
        {
            return result;
        }
        try
        {
            for (ThreadInfo info : ManagementFactory.getThreadMXBean().getThreadInfo(ids, Integer.MAX_VALUE))
            {
                if (info != null)
                {
                    result.put(Long.valueOf(info.getThreadId()), frames(info));
                }
            }
        }
        catch (UnsupportedOperationException | SecurityException | IllegalArgumentException e)
        {
            return Map.of();
        }
        return result;
    }

    /**
     * Whether the calling thread is the UI thread (for example an in-process bridge call), told without the
     * display lock. {@code false} on a headless host or when it cannot be told.
     */
    public static boolean callerIsUiThread()
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return false;
        }
        try
        {
            Thread display = Swt.displayThread();
            if (display != null)
            {
                return display == Thread.currentThread();
            }
        }
        catch (LinkageError | RuntimeException e)
        {
            // Fall through to the stack check.
        }
        return inEventLoop(Thread.currentThread().getStackTrace());
    }

    /** Whether the stack shows the SWT event loop, which only the UI thread runs; the fallback when the field is gone. */
    static boolean inEventLoop(StackTraceElement[] stack)
    {
        List<String> frames = new ArrayList<>();
        for (StackTraceElement element : stack)
        {
            frames.add(element.getClassName() + '.' + element.getMethodName());
        }
        return BmActivityVerdict.isInEventLoop(frames);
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
        /**
         * The display's thread, read from its private {@code thread} field: {@code Display.getThread()} takes the
         * {@code Device.class} monitor, which a stuck UI-side call may hold.
         */
        static Thread displayThread()
        {
            if (!org.eclipse.ui.PlatformUI.isWorkbenchRunning())
            {
                return null;
            }
            return BmActivity.field(org.eclipse.ui.PlatformUI.getWorkbench().getDisplay(),
                "thread") instanceof Thread thread ? thread : null; //$NON-NLS-1$
        }
    }
}
