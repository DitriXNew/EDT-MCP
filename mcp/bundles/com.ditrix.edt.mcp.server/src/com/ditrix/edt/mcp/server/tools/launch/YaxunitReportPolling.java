/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import org.eclipse.debug.core.ILaunch;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.PreLaunchResult;
import com.ditrix.edt.mcp.server.utils.YaxunitReportUtils;

/** Polls client completion and reads the report under the application lock. */
final class YaxunitReportPolling
{
    private YaxunitReportPolling() { }

    /**
     * Polls a launch until the absolute {@code deadline}. Returns the parsed Markdown report
     * if the launch finished, or {@code null} if still running (caller should return a Pending message).
     * <p>
     * The post-completion read ({@code ACTIVE_LAUNCHES.remove} +
     * {@link YaxunitReportUtils#findJunitXml(Path)} + report rendering) runs under the per-IB
     * lock, for the SAME reason the existing-terminated
     * and pending-fetch read paths do: a concurrent identical call that falls through to a fresh
     * launch holds the SAME lock for {@link #cleanupTempDir}(reportDir) + spawn, so it cannot wipe
     * {@code reportDir} mid-read. The {@code remove} is INSIDE the lock together with the read so
     * remove-then-read is atomic against that cleanup — otherwise a racer could observe the launch
     * already gone, fall through to a fresh run, and {@code cleanupTempDir} the directory between
     * this thread's remove and read. The poll loop itself is deliberately OUTSIDE the lock: holding
     * it across the {@link Thread#sleep} window would serialise the whole IB for the poll duration.
     * Worst case still degrades from a torn parse to a clean null.
     * <p>
     * Same bound rule as the sibling read — production passes {@link YaxunitLaunchRegistry#reportLockTimeoutMs}, the
     * smaller of the caller's remaining deadline and the publish-sized ceiling. The bound stays a
     * parameter so the refusal can report the value this call actually used.
     */
    static String pollLaunch(ILaunch launch, Path reportDir, long deadline, String runKey, // NOSONAR signature is inherent; a parameter-object would not improve clarity
            String projectName, String applicationId, long lockTimeoutMs)
            throws InterruptedException
    {
        // An ABSOLUTE deadline, not a second count: rounding the remainder down to whole seconds
        // threw away everything below a second, so a short window polled for exactly zero time
        // and answered Pending without ever having waited.
        while (!launch.isTerminated())
        {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0)
            {
                return null;
            }
            // Capped to the remainder: a full-interval sleep taken just before the deadline
            // overshoots it by up to a second on every call, which the whole-call bound cannot
            // absorb on a short window.
            Thread.sleep(Math.min(RunYaxunitTestsTool.POLL_INTERVAL_MS, remaining));
        }

        LaunchLifecycleUtils.LaunchLock readLock =
            LaunchLifecycleUtils.lockFor(projectName, applicationId);
        LaunchLifecycleUtils.Acquisition acquisition = readLock.tryAcquire(lockTimeoutMs, null);
        if (!acquisition.acquired())
        {
            return reportReadLockRefusal(acquisition, reportDir, projectName, applicationId,
                lockTimeoutMs);
        }
        try
        {
            // Remove by identity. While this thread was blocked on the lock, a concurrent identical
            // call could have observed THIS launch already evicted (the termination listener) and
            // spawned a fresh one under the SAME runKey + cleanupTempDir(reportDir). An unconditional
            // remove(runKey) would then drop that newer launch's tracking, orphaning it.
            // remove(runKey, launch) deletes the entry only if it still maps to our own launch.
            YaxunitLaunchRegistry.ACTIVE_LAUNCHES.remove(runKey, launch);
            Log.info("YAXUnit tests completed for " + runKey); //$NON-NLS-1$

            File junitXml = YaxunitReportUtils.findJunitXml(reportDir);
            if (junitXml == null)
            {
                return ToolResult.error("No JUnit XML report found in " + reportDir //$NON-NLS-1$
                        + ". Make sure YAXUnit extension is installed in the infobase " //$NON-NLS-1$
                        + "and test configuration is correct.").toJson(); //$NON-NLS-1$
            }

            return YaxunitReportUtils.renderAndSave(junitXml);
        }
        finally
        {
            readLock.unlock();
        }
    }

    /**
     * Terminal answer for a finished run whose report could not be read because the launch lock
     * was not acquired.
     *
     * <p>Deliberately an ERROR and not a {@code **Pending:**}: a Pending sends the owning job's
     * loop back through {@code runTests}, which may find the tracking entry evicted, take the spawn
     * path and wipe the report. A structured error ends the job with the report still on disk, and
     * names where it is.
     *
     * <p>The file is named as the place the report SURVIVES, not as an MCP recovery: no tool in
     * this surface reads an arbitrary path, so the message says so rather than pointing the caller
     * at a step it cannot take. A second {@code run_yaxunit_tests} is not an alternative either:
     * with the terminated launch already evicted it reaches the spawn path, whose
     * {@code cleanupTempDir(reportDir)} wipes exactly the directory this message points at.
     *
     * @param acquisition why the lock was not acquired (never
     *     {@link LaunchLifecycleUtils.Acquisition#ACQUIRED}) — an interrupted read must not be
     *     reported as a rival operation
     * @param reportDir the report directory of the finished run
     * @param projectName the project whose lock was wanted
     * @param applicationId the application whose lock was wanted
     * @param lockTimeoutMs the bound the CALL SITE gave the acquisition, so the sentence can never
     *     name a deadline the site did not actually use
     * @return the structured error JSON, never {@code null}
     */
    static String reportReadLockRefusal(LaunchLifecycleUtils.Acquisition acquisition, Path reportDir,
        String projectName, String applicationId, long lockTimeoutMs)
    {
        return ToolResult.error(LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition,
            projectName, applicationId, lockTimeoutMs)
            + " The run itself finished; only its report could not be read, and nothing was " //$NON-NLS-1$
            + "changed. The JUnit XML is still on disk at " + reportDir //$NON-NLS-1$
            + " — no EDT-MCP tool reads an arbitrary file, so read it outside MCP if you need it. " //$NON-NLS-1$
            + "Do NOT call run_yaxunit_tests again first: a fresh run clears that directory " //$NON-NLS-1$
            + "before it starts, and this report would be lost.") //$NON-NLS-1$
            .toJson();
    }

    /** Defensive internal marker; the owning registry job normally polls to completion. */
    static String buildPendingMessage(Path reportDir)
    {
        return "**Pending:** YAXUnit tests are still running (phase: `" + RunYaxunitTestsTool.PHASE_RUN + "`).\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                + "Report directory: `" + reportDir + "`\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                + "The owning background job continues waiting for the report.\n"; //$NON-NLS-1$
    }

    /**
     * Prepends a one-line pre-launch summary to the given report, but only when
     * the auto-chain actually terminated a live launch — a no-op chain is silent
     * to avoid cluttering reports.
     */
    static String prependPreLaunchInfo(PreLaunchResult preLaunch, String report)
    {
        if (preLaunch == null || preLaunch.getTerminatedCount() == 0)
        {
            return report;
        }
        return "> **Pre-launch:** " + preLaunch.summary() + "\n\n" + report; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Recursively deletes a temp directory if it exists. Silent if missing.
     */
    static void cleanupTempDir(Path tempDir)
    {
        if (tempDir == null || !Files.exists(tempDir))
        {
            return;
        }
        // try-with-resources releases the file-system handle held by Files.walk's stream; // NOSONAR explanatory comment, not commented-out code
        // on Windows, leaving it open can prevent subsequent deletions of the same path.
        try (java.util.stream.Stream<Path> stream = Files.walk(tempDir))
        {
            stream.sorted(Comparator.reverseOrder())
                .forEach(p -> {
                    try
                    {
                        Files.delete(p);
                    }
                    catch (IOException ex)
                    {
                        Log.error("Failed to delete " + p, ex); //$NON-NLS-1$
                    }
                });
        }
        catch (IOException e)
        {
            Log.error("Failed to cleanup temp directory: " + tempDir, e); //$NON-NLS-1$
        }
    }
}
