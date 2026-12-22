/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.host.Log;

/** Tracks child processes and terminates them within a shared shutdown deadline. */
final class GitProcessTree
{
    private GitProcessTree()
    {
    }

    /** Grace period for a kill when the caller has no deadline of its own to share. */
    private static final long KILL_GRACE_SECONDS = 5;

    /** How often the run loop looks for new child processes while git is alive. */
    private static final long DESCENDANT_POLL_MILLIS = 250;

    /**
     * The git process of a run and every child of it that was seen, so a clone's cancel can kill them and
     * its rollback can wait until they are all gone before deleting what they were writing.
     */
    static class ProcessWatch
    {
        private final List<ProcessHandle> handles = new ArrayList<>();
        private boolean killRequested;
        private boolean hasStarted;

        /** Records the started process; kills it at once when a kill was already requested. */
        void started(Process process)
        {
            boolean kill;
            synchronized (this)
            {
                hasStarted = true;
                try
                {
                    handles.add(process.toHandle());
                }
                catch (RuntimeException e) // NOSONAR no handle: the process API is used instead
                {
                    Log.error("git: obtaining the clone's process handle failed", e); //$NON-NLS-1$
                }
                kill = killRequested;
            }
            if (kill)
            {
                destroyProcessQuietly(process);
            }
        }

        /** @return whether the process was started at all */
        synchronized boolean hasStarted()
        {
            return hasStarted;
        }

        /** Records children seen while git ran. */
        synchronized void saw(List<ProcessHandle> descendants)
        {
            for (ProcessHandle handle : descendants)
            {
                if (!handles.contains(handle))
                {
                    handles.add(handle);
                }
            }
        }

        /** Kills everything recorded, and every live descendant of it. */
        void killAll()
        {
            List<ProcessHandle> snapshot;
            synchronized (this)
            {
                killRequested = true;
                snapshot = new ArrayList<>(handles);
            }
            for (ProcessHandle handle : snapshot)
            {
                try
                {
                    handle.descendants().forEach(GitProcessTree::destroyQuietly);
                }
                catch (RuntimeException e) // NOSONAR best-effort enumeration
                {
                    Log.error("git: enumerating the clone's child processes failed", e); //$NON-NLS-1$
                }
                destroyQuietly(handle);
            }
        }

        /** Runs {@code action} once, when every recorded process has exited: at once when none is alive. */
        void whenExited(Runnable action)
        {
            CompletableFuture<?>[] exits;
            synchronized (this)
            {
                exits = handles.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::onExit)
                    .toArray(CompletableFuture[]::new);
            }
            CompletableFuture.allOf(exits).whenComplete((exited, failure) -> action.run());
        }

        /**
         * Waits until every recorded process has exited.
         *
         * @param millis the budget
         * @return {@code true} when none is alive any more
         */
        boolean awaitExit(long millis)
        {
            List<ProcessHandle> snapshot;
            synchronized (this)
            {
                snapshot = new ArrayList<>(handles);
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
            for (ProcessHandle handle : snapshot)
            {
                awaitExitQuietly(handle, deadline);
            }
            return snapshot.stream().noneMatch(ProcessHandle::isAlive);
        }
    }

    /**
     * Force-kills every handle that is still alive, bounded by an EXISTING deadline so cleanup cannot
     * be added on top of a budget the call already spent. Best-effort: a process that is already gone,
     * or that we may not signal, is skipped.
     *
     * @param handles the process handles to kill
     * @param callDeadlineNanos the call's deadline in {@link System#nanoTime()} terms
     */
    static void killAll(List<ProcessHandle> handles, long callDeadlineNanos)
    {
        long deadlineNanos = Math.min(callDeadlineNanos,
            System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_GRACE_SECONDS));
        for (ProcessHandle handle : handles)
        {
            try
            {
                if (handle.isAlive())
                {
                    handle.destroyForcibly();
                }
            }
            catch (RuntimeException e) // NOSONAR cleanup must never replace the command's result
            {
                Log.error("git: killing a child process failed", e); //$NON-NLS-1$
            }
        }
        // destroyForcibly() is ASYNCHRONOUS: without awaiting, the tool could return while a child it
        // did sample is still running. Bounded by one shared grace period for the whole list.
        for (ProcessHandle handle : handles)
        {
            awaitExitQuietly(handle, deadlineNanos);
        }
    }

    /**
     * Waits for git to exit by the call's shared deadline, collecting its descendants as it runs.
     * <p>
     * The wait is POLLED rather than a single blocking one because a descendant can only be observed
     * while the parent is alive: once git exits, its children are re-parented and
     * {@link Process#descendants()} no longer reports them - and a hook, filter, credential helper or
     * ssh wrapper may background exactly such a child, which would then hold the output pipe forever.
     *
     * @param process the git process
     * @param descendants the collected handles, appended to as they appear
     * @param deadline the call's shared deadline in {@link System#nanoTime()} terms
     * @return {@code true} when git exited within the timeout
     */
    static boolean awaitExit(Process process, List<ProcessHandle> descendants, long deadline)
        throws InterruptedException
    {
        for (long remaining = deadline - System.nanoTime(); remaining > 0;
            remaining = deadline - System.nanoTime())
        {
            captureDescendants(process, descendants);
            // The last slice is clamped to what is LEFT of the budget, so polling can never stretch
            // the timeout past TIMEOUT_SECONDS.
            long slice = Math.min(DESCENDANT_POLL_MILLIS, TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
            if (process.waitFor(slice, TimeUnit.MILLISECONDS))
            {
                return true;
            }
        }
        return !process.isAlive();
    }

    /**
     * Adds the process' current descendants to {@code sink}, ignoring the ones already there.
     * Best-effort: on a platform (or under a security manager) where the JVM refuses to enumerate
     * them, the command's own result must not be lost over it.
     *
     * @param process the git process
     * @param sink the collected handles
     */
    static void captureDescendants(Process process, List<ProcessHandle> sink)
    {
        try
        {
            process.descendants().forEach(handle -> {
                if (!sink.contains(handle))
                {
                    sink.add(handle);
                }
            });
        }
        catch (RuntimeException e) // NOSONAR cleanup is best-effort by contract
        {
            Log.error("git: listing child processes failed", e); //$NON-NLS-1$
        }
    }

    /**
     * Force-kills {@code process} AND every descendant captured at call time (a hook / ssh / helper child),
     * then awaits each against a shared deadline so the kill is real - and no orphan keeps holding the
     * output pipe - before we return. Best-effort and platform-dependent, but never throws.
     */
    static void killTree(Process process)
    {
        killTree(process, System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_GRACE_SECONDS));
    }

    /**
     * As {@link #killTree(Process)}, but bounded by an EXISTING deadline so teardown cannot be added
     * on top of the budget the call already spent (the timeout path would otherwise pay 120 s plus a
     * fresh grace period, twice).
     *
     * @param process the process to kill together with its captured descendants
     * @param deadlineNanos the call's deadline in {@link System#nanoTime()} terms
     */
    static void killTree(Process process, long deadlineNanos)
    {
        List<ProcessHandle> descendants = new ArrayList<>();
        try
        {
            process.descendants().forEach(descendants::add);
        }
        catch (RuntimeException e) // NOSONAR descendants() is best-effort and platform-dependent
        {
            Log.error("git: enumerating process descendants failed", e); //$NON-NLS-1$
        }
        // Acquire the parent handle ONCE inside a guard - toHandle() can throw
        // UnsupportedOperationException/SecurityException, which must not skip the parent kill.
        ProcessHandle parent = null;
        try
        {
            parent = process.toHandle();
        }
        catch (RuntimeException e) // NOSONAR fall back to the Process API below
        {
            Log.error("git: obtaining the process handle failed; using the Process API", e); //$NON-NLS-1$
        }

        // Destroy the parent INDEPENDENTLY of any descendant failure, and guard each descendant kill so
        // one platform hiccup cannot stop the loop before the rest (and the parent) are killed.
        if (parent != null)
        {
            destroyQuietly(parent);
        }
        else
        {
            destroyProcessQuietly(process);
        }
        for (ProcessHandle handle : descendants)
        {
            destroyQuietly(handle);
        }
        if (parent != null)
        {
            awaitExitQuietly(parent, deadlineNanos);
        }
        else
        {
            try
            {
                // The SAME deadline as the handle path: a fallback must not extend the budget either.
                long remaining = deadlineNanos - System.nanoTime();
                process.waitFor(Math.max(0, TimeUnit.NANOSECONDS.toMillis(remaining)),
                    TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
        for (ProcessHandle handle : descendants)
        {
            awaitExitQuietly(handle, deadlineNanos);
        }
    }

    /** {@code Process.destroyForcibly()} fallback that never propagates a failure (handle-less path). */
    private static void destroyProcessQuietly(Process process)
    {
        try
        {
            process.destroyForcibly();
        }
        catch (RuntimeException e) // NOSONAR best-effort: killing must not throw out of cleanup
        {
            Log.error("git: destroying the process failed", e); //$NON-NLS-1$
        }
    }

    /** {@code destroyForcibly()} that never propagates a platform/permission failure. */
    private static void destroyQuietly(ProcessHandle handle)
    {
        try
        {
            handle.destroyForcibly();
        }
        catch (RuntimeException e) // NOSONAR best-effort: killing must not throw out of cleanup
        {
            Log.error("git: destroying a process handle failed", e); //$NON-NLS-1$
        }
    }

    /** Waits for {@code handle} to exit, bounded by the shared {@code deadlineNanos}; never throws. */
    private static void awaitExitQuietly(ProcessHandle handle, long deadlineNanos)
    {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0)
        {
            return;
        }
        try
        {
            handle.onExit().get(remaining, TimeUnit.NANOSECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (Exception e) // NOSONAR timed out or already gone; best-effort cleanup
        {
            // cannot wait longer than the shared deadline
        }
    }
}
