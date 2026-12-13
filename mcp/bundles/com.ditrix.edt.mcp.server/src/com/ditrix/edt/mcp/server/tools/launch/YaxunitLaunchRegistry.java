/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.OwnedLaunches;
import java.io.File;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchListener;
import org.eclipse.debug.core.ILaunchManager;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.YaxunitReportUtils;

/** Tracks active clients and removes them on termination. */
final class YaxunitLaunchRegistry
{
    private YaxunitLaunchRegistry() { }

    /** Active launches keyed by stable run id (configName:filterHash). */
    static final Map<String, ILaunch> ACTIVE_LAUNCHES = new ConcurrentHashMap<>();

    /** Lazily registered listener that evicts terminated launches from {@link #ACTIVE_LAUNCHES}. */
    private static final AtomicBoolean LISTENER_REGISTERED = new AtomicBoolean(false);
    private static Runnable listenerDisposable;

    /**
     * Handles a run-key that already has a launch tracked in {@link #ACTIVE_LAUNCHES}:
     * if it terminated, evicts it and reads the report (or reports a missing one);
     * otherwise polls until {@code deadlineMs} and returns the parsed report or a
     * Pending message. Does NOT spawn a launch — it only reads results and updates
     * the {@link #ACTIVE_LAUNCHES} tracking map, exactly as the inline branch did.
     * <p>
     * The terminated remove + read runs under the per-IB lock so remove-then-read is
     * ATOMIC against a concurrent identical call that falls through to a fresh launch:
     * that path holds the SAME lock for cleanupTempDir(reportDir) + spawn, so it cannot
     * wipe reportDir between this thread's remove and read. With the remove OUTSIDE the
     * lock, a racer could observe ACTIVE_LAUNCHES already empty, take the lock first,
     * cleanupTempDir the fresh run's dir and delete junit.xml before this thread reads it
     * — a spurious "no JUnit XML" error. pollLaunch's sibling read guards the same way
     * (see there). remove(runKey, existing) is by identity — it never drops a newer launch
     * a racing identical call may have put under the same runKey since the get() above.
     * Worst case still degrades from a torn parse to a clean null; findJunitXml + readResults
     * are fast (ms), so contention is negligible.
     * <p>
     * The lock is taken with {@link #reportLockTimeoutMs}: the SMALLER of what this call's own
     * deadline still allows and {@link LaunchLifecycleUtils#OPERATION_LOCK_TIMEOUT_MS} — in the
     * shipped call path always the latter, because the owning background job carries no deadline
     * (see {@link #reportLockTimeoutMs}). The long bound is the ceiling because a legitimate holder
     * can be a full configuration publish. Giving up early is safe here ONLY because expiry is a terminal
     * error: a {@code **Pending:**} would send the owning job back through {@code runTests}, where
     * an evicted tracking entry routes it to the spawn path and {@link YaxunitReportPolling#cleanupTempDir} wipes the
     * report this read exists to return.
     *
     * @return for a TERMINATED launch the Markdown report or a structured error, never a Pending;
     *         for one still running the poll result or a Pending — always non-{@code null}
     */
    static String handleExistingLaunch(ILaunch existing, Path reportDir, long deadlineMs, String runKey, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String projectName, String applicationId) throws InterruptedException
    {
        return handleExistingLaunch(existing, reportDir, deadlineMs, runKey, projectName,
            applicationId, reportLockTimeoutMs(deadlineMs));
    }

    /**
     * How long a report read may wait for the launch lock: never past the caller's own deadline,
     * never longer than a publish-sized {@link LaunchLifecycleUtils#OPERATION_LOCK_TIMEOUT_MS}.
     *
     * <p><b>Today this changes nothing, and the javadoc says so rather than implying otherwise.</b>
     * {@code runTests} has exactly ONE production caller and it passes {@link Long#MAX_VALUE}, so
     * the minimum is always the 15-minute ceiling. That is deliberate, not an oversight: the run is
     * owned by a registry background job that must OUTLIVE the MCP call's poll window (the client
     * gets a Pending and polls {@code get_job_status}), and the guarded work is the only read of a
     * finished run's report — a job that gave up when the client's window closed would lose the
     * report rather than answer sooner. Threading the MCP call's own budget in here would do
     * exactly that.
     *
     * <p>So this is the rule for a caller that HAS a deadline: what its budget still allows caps
     * the lock wait, instead of the publish-sized constant being handed to the acquisition
     * regardless. The bound is computed once, at entry, and threaded through {@code pollLaunch} —
     * so a read that polls for a while can still wait the remainder this call STARTED with, not
     * the remainder as of the acquisition. The tests drive it with their own short deadlines and
     * pin that rule; no shipped call path reaches a bound below the ceiling.
     *
     * @param deadlineMs the call's absolute wall-clock deadline
     * @return the lock bound in milliseconds, never negative
     */
    static long reportLockTimeoutMs(long deadlineMs)
    {
        return Math.min(YaxunitRun.remainingMillis(deadlineMs), LaunchLifecycleUtils.OPERATION_LOCK_TIMEOUT_MS);
    }

    /**
     * Same handling with an explicit lock bound, so a test can drive the refusal path without
     * waiting out the production bound. Production always calls the overload above.
     */
    static String handleExistingLaunch(ILaunch existing, Path reportDir, long deadlineMs, String runKey, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String projectName, String applicationId, long lockTimeoutMs)
        throws InterruptedException
    {
        if (existing.isTerminated())
        {
            LaunchLifecycleUtils.LaunchLock readLock =
                LaunchLifecycleUtils.lockFor(projectName, applicationId);
            LaunchLifecycleUtils.Acquisition acquisition = readLock.tryAcquire(lockTimeoutMs, null);
            if (!acquisition.acquired())
            {
                return YaxunitReportPolling.reportReadLockRefusal(acquisition, reportDir, projectName, applicationId,
                    lockTimeoutMs);
            }
            try
            {
                ACTIVE_LAUNCHES.remove(runKey, existing);
                File junitXml = YaxunitReportUtils.findJunitXml(reportDir);
                if (junitXml != null)
                {
                    return YaxunitReportUtils.renderAndSave(junitXml);
                }
                return ToolResult.error("Previous launch finished but no JUnit XML found in " //$NON-NLS-1$
                        + reportDir + ". Make sure YAXUnit extension is installed.").toJson(); //$NON-NLS-1$
            }
            finally
            {
                readLock.unlock();
            }
        }
        String pollResult = YaxunitReportPolling.pollLaunch(existing, reportDir, deadlineMs, runKey,
                projectName, applicationId, lockTimeoutMs);
        return pollResult != null ? pollResult : YaxunitReportPolling.buildPendingMessage(reportDir);
    }

    /**
     * Phase 1 reuse check (read-only — no launch is spawned): under JVM-wide sync,
     * returns the active launch tracked for {@code runKey} when it is still running,
     * or {@code null} when there is none. A tracked-but-terminated entry is evicted
     * from {@link #ACTIVE_LAUNCHES} so the caller proceeds to a fresh launch.
     *
     * @return the reusable running launch, or {@code null} when none can be reused
     */
    static ILaunch reuseActiveLaunch(String runKey)
    {
        synchronized (ACTIVE_LAUNCHES)
        {
            ILaunch concurrent = ACTIVE_LAUNCHES.get(runKey);
            if (concurrent != null && !concurrent.isTerminated())
            {
                Log.info("Reusing active YAXUnit launch for runKey=" + runKey); //$NON-NLS-1$
                return concurrent;
            }
            if (concurrent != null)
            {
                ACTIVE_LAUNCHES.remove(runKey);
            }
        }
        return null;
    }

    /**
     * Lazily registers a launch listener that evicts terminated launches from
     * {@link #ACTIVE_LAUNCHES}, preventing memory leaks for launches that the
     * tool never observes itself (for example because the caller never polls
     * again after a Pending response and the launch then crashes or finishes).
     */
    static synchronized Runnable ensureLaunchListenerRegistered()
    {
        if (LISTENER_REGISTERED.compareAndSet(false, true))
        {
            DebugPlugin debugPlugin = DebugPlugin.getDefault();
            if (debugPlugin == null)
            {
                LISTENER_REGISTERED.set(false);
                return listenerDisposable;
            }
            ILaunchManager launchManager = debugPlugin.getLaunchManager();
            if (launchManager == null)
            {
                LISTENER_REGISTERED.set(false);
                return listenerDisposable;
            }
            ILaunchListener listener = new ILaunchListener()
            {
                @Override
                public void launchAdded(ILaunch launch)
                {
                    // ignored
                }

                @Override
                public void launchChanged(ILaunch launch)
                {
                    if (launch != null && launch.isTerminated())
                    {
                        evict(launch);
                    }
                }

                @Override
                public void launchRemoved(ILaunch launch)
                {
                    evict(launch);
                }
            };
            launchManager.addLaunchListener(listener);
            listenerDisposable = com.ditrix.edt.mcp.server.utils.ListenerDisposables.register(() -> {
                launchManager.removeLaunchListener(listener);
                LISTENER_REGISTERED.set(false);
            });
            Log.info("YAXUnit launch listener registered"); //$NON-NLS-1$
        }
        return listenerDisposable;
    }

    /** Removes the given launch from {@link #ACTIVE_LAUNCHES} regardless of which key it lives under. */
    static void evict(ILaunch launch)
    {
        if (launch == null)
        {
            return;
        }
        ACTIVE_LAUNCHES.entrySet().removeIf(e -> e.getValue() == launch);
        OwnedLaunches.unregisterOwnedLaunch(launch);
    }

    /** Defensive sweep that drops any terminated launches still lingering in the map. */
    static void purgeTerminatedLaunches()
    {
        ACTIVE_LAUNCHES.entrySet().removeIf(e -> {
            ILaunch l = e.getValue();
            return l == null || l.isTerminated();
        });
    }
}
