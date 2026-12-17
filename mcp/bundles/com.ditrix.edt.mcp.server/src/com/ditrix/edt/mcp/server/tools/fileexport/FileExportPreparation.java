/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import com.ditrix.edt.mcp.server.utils.LaunchConflictWatches;
import com.ditrix.edt.mcp.server.utils.LaunchAttribution;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.DebugServerTargetSupport;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Prepares the application under a bounded wait with port conflict attribution. */
final class FileExportPreparation
{
    private static final String PREPARING_APPLICATION = "Preparing application '"; //$NON-NLS-1$

    private FileExportPreparation()
    {
    }

    /** Starting a standalone server and connecting the project. */
    static final long PREPARE_TIMEOUT_MS = 5L * 60_000L;
    /** How long a prepare that outlived its wait still holds the infobase before it is released. */
    static final long PREPARE_END_CAP_MS = 2L * 60_000L;

    /** The mode EDT's Applications-view export command prepares the application in. */
    private static final String PREPARE_MODE = "run"; //$NON-NLS-1$

    /**
     * Prepares the application the way EDT's export wizard does before talking to the infobase:
     * starts a standalone server if needed and connects the project, which is also what makes the
     * equality state meaningful. A port-conflict modal is cancelled and reported, never left open.
     */
    static void prepare(IProject project, IApplication application, String applicationId,
        IApplicationManager manager, ProgressReporter progress) throws InterruptedException
    {
        progress.add(PREPARING_APPLICATION + applicationId
            + "' (starting its server if needed, connecting the project)."); //$NON-NLS-1$
        // No shell and so no UI-thread wait under the lock: prepare never reads one, and EDT's
        // own export command passes an empty context too.
        ExecutionContext context = new ExecutionContext();
        boolean serverApplication = DebugServerTargetSupport.isServerApplicationId(applicationId);
        String infobaseName = LaunchAttribution.conflictAttributionName(application);
        String serverName = serverApplication
            ? LaunchAttribution.attributionServerName(manager, project, applicationId) : null;
        StandaloneServerPortConflictPolicy portPolicy =
            serverApplication ? StandaloneServerPortConflictPolicy.CANCEL : null;
        long timeout = boundedBy(progress, PREPARE_TIMEOUT_MS);
        BoundedJob.Result result;
        try (LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
            LaunchConflictWatches.beginConflictWatch(infobaseName, serverName))
        {
            boolean armed = portPolicy != null && LaunchUpdateDialogAutoConfirmer.arm(false, false,
                false, null, infobaseName, portPolicy, serverName);
            CountDownLatch prepareEnded = new CountDownLatch(1);
            try
            {
                result = BoundedJob.run(FileExport.NAME + ": prepare " + applicationId, timeout, monitor -> { //$NON-NLS-1$
                    StandaloneServerStateRecovery.ensureStartable(project, application, applicationId,
                        manager);
                    manager.prepare(application, PREPARE_MODE, context, monitor);
                }, prepareEnded::countDown);
                // A prepare that outlived the wait may still start the server and raise its
                // port modal: keep the arm, the watch and the caller's infobase lock until it ends.
                if (BoundedJob.isInconclusive(result.getOutcome())
                    && !awaitEnd(prepareEnded, PREPARE_END_CAP_MS))
                {
                    progress.add("Preparing is still running " + seconds(PREPARE_END_CAP_MS) //$NON-NLS-1$
                        + " after the wait ended; releasing the infobase anyway."); //$NON-NLS-1$
                }
            }
            finally
            {
                if (armed)
                {
                    LaunchUpdateDialogAutoConfirmer.disarm(false, false, false, null, infobaseName,
                        portPolicy, serverName);
                }
            }
            if (watch.portConflicted())
            {
                throw Refusals.state(portConflictRefusal(applicationId, watch.portConflictDetail()));
            }
        }
        checkPreparation(result, applicationId, timeout);
    }

    private static void checkPreparation(BoundedJob.Result result, String applicationId, long timeout)
        throws InterruptedException
    {
        switch (result.getOutcome())
        {
            case COMPLETED:
                if (result.getFailure() != null)
                {
                    Log.error(FileExport.NAME + ": preparing application " + applicationId + " failed", //$NON-NLS-1$ //$NON-NLS-2$
                        result.getFailure());
                    throw new IllegalStateException("Could not prepare application '" + applicationId //$NON-NLS-1$
                        + "' (start its server / connect the project): " //$NON-NLS-1$
                        + PlatformFailures.describeWithRootCause(result.getFailure())
                        + ". Nothing was exported. Check the application with get_applications and " //$NON-NLS-1$
                        + "retry.", result.getFailure()); //$NON-NLS-1$
                }
                return;
            case INTERRUPTED:
                throw new InterruptedException("cancelled while preparing the application"); //$NON-NLS-1$
            case TIMED_OUT:
                throw new IllegalStateException(PREPARING_APPLICATION + applicationId
                    + "' did not finish within " + seconds(timeout) + " and may still be running in " //$NON-NLS-1$ //$NON-NLS-2$
                    + "EDT. Nothing was exported. Check the server in EDT's Servers view, then retry."); //$NON-NLS-1$
            default:
                throw new IllegalStateException(PREPARING_APPLICATION + applicationId
                    + "' never started (EDT's job queue did not run it). Nothing was exported; " //$NON-NLS-1$
                    + "retrying is safe."); //$NON-NLS-1$
        }
    }

    /**
     * Waits for {@code ended} at most {@code capMs}, through interrupts (a cancelled call still
     * holds what the running work needs); the interrupt flag is restored afterwards.
     *
     * @return {@code true} when the work ended within the cap
     */
    static boolean awaitEnd(CountDownLatch ended, long capMs)
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(capMs);
        boolean interrupted = false;
        try
        {
            while (true)
            {
                long left = deadline - System.nanoTime();
                if (left <= 0)
                {
                    return ended.getCount() == 0;
                }
                try
                {
                    return ended.await(left, TimeUnit.NANOSECONDS);
                }
                catch (InterruptedException e)
                {
                    interrupted = true;
                }
            }
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** The refusal for a standalone server whose ports are taken; the modal was cancelled. */
    static String portConflictRefusal(String applicationId, String detail)
    {
        return "Could not prepare application '" + applicationId + "': its standalone server could " //$NON-NLS-1$ //$NON-NLS-2$
            + "not start because its network ports are already in use" //$NON-NLS-1$
            + (detail == null || detail.isBlank() ? "." : ": " + detail) //$NON-NLS-1$ //$NON-NLS-2$
            + " EDT's offer to move the server to free ports was declined, because that rewrites " //$NON-NLS-1$
            + "the server configuration. Nothing was exported. Free those ports - most often an " //$NON-NLS-1$
            + "ibsrv process left from an earlier EDT session (stop it, or stop the server in " //$NON-NLS-1$
            + "EDT's Servers view) - then retry."; //$NON-NLS-1$
    }
    /** A phase bound that never outlasts what is left of the job's own budget. */
    static long boundedBy(ProgressReporter progress, long phaseMax)
    {
        long remaining = progress.remainingMillis();
        return Math.max(1L, Math.min(phaseMax, remaining));
    }

    static String seconds(long millis)
    {
        return (millis / 1000L) + " s"; //$NON-NLS-1$
    }
}
