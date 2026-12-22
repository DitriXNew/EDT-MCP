/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.ApplicationRemovalCheck.COUNT_UNKNOWN;
import static com.ditrix.edt.mcp.server.tools.infobase.ApplicationRemovalCheck.confirmApplicationRemoved;
import static com.ditrix.edt.mcp.server.tools.infobase.ApplicationRemovalCheck.countAppsWithId;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.CONSENT_DELETE_FILES_SUFFIX;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneDeletionReport.buildDeletedResult;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneDeletionReport.buildStandaloneServerPreview;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneDeletionTarget.resolveDeletionContext;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.ApplicationRemovalCheck.ReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.DbFileOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionReport.IbIdentity;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.tools.infobase.StandaloneDeletionTarget.DeletionContext;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Deletes a confirmed standalone server and optionally cleans up its registration. */
final class StandaloneDeletion
{
    private StandaloneDeletion()
    {
    }

    /** Background-Job timeout for the standalone-server deletion (stop + remove). */
    static final long DELETE_TIMEOUT_SECONDS = 120;

    /** What the caller asked to remove besides the server, and whether the preview was confirmed. */
    record DeleteOptions(boolean deleteRegistration, boolean deleteDatabaseFiles, boolean confirm)
    {
    }

    /**
     * Deletes a standalone (WST) server application — the inverse of
     * {@code create_infobase applicationKind=standaloneServer}. Mirrors EDT's "Delete server" UI action
     * via {@code IStandaloneServerService.deleteServer(...)} (resolved reflectively): it stops the server,
     * removes the WST {@code IServer} (servers.xml) and deletes its config folder (the served database).
     * EDT itself leaves an orphaned entry in the standalone-server {@code infobases.yaml} registry; when
     * {@code deleteRegistration} is true we additionally clean that entry (best-effort).
     *
     * <p><strong>Unattended-safety:</strong> {@code deleteServer} is non-modal and monitor-driven; it runs
     * inside a bounded background Job — never on the UI thread.
     */
    static String deleteStandaloneServer(InfobaseRemoval owner, String projectName, IProject project,
            IApplicationManager appManager, IApplication targetApp, DeleteOptions options)
    {
        final boolean deleteRegistration = options.deleteRegistration();
        final boolean deleteDatabaseFiles = options.deleteDatabaseFiles();
        final String resolvedName = targetApp.getName();
        final String resolvedId = targetApp.getId();
        final IbIdentity id = new IbIdentity(projectName, resolvedId, resolvedName);

        // Resolve the standalone-server service, backing WST server, infobaseId and served-DB
        // directory (read-only: acquires services and reads paths; deletes nothing). On a
        // missing service/server it carries an error payload the caller returns as-is.
        DeletionContext deletionCtx = resolveDeletionContext(targetApp, appManager, project,
            resolvedName, resolvedId, deleteDatabaseFiles && (!options.confirm() || owner.gate().measures()));
        if (deletionCtx.error != null)
        {
            return deletionCtx.error;
        }
        Object service = deletionCtx.service;
        Object server = deletionCtx.server;
        final String infobaseId = deletionCtx.infobaseId;
        final Path dbDir = deletionCtx.dbDir;
        final SharedDatabase dbShared = deletionCtx.dbShared;

        // --- Confirm-preview gate ---
        String preview = buildStandaloneServerPreview(options.confirm(), id,
            deleteRegistration, deleteDatabaseFiles, dbDir, dbShared);
        if (preview != null)
        {
            return preview;
        }

        // Capture how many applications currently carry this id, so the read-back can confirm THIS
        // deletion via a count decrease even when a same-named twin shares the id (a degenerate case).
        final int beforeCount = owner.gate().measures() ? countAppsWithId(appManager, project, resolvedId)
            : COUNT_UNKNOWN;

        // The consent gate: the LAST check before the standalone server is stopped / removed.
        String declined = owner.gate().pass(new DeletionConsent.Target(resolvedName, "This deletes standalone server '" //$NON-NLS-1$
            + resolvedName + "' (stops it, removes the WST server and its config folder)" //$NON-NLS-1$
            + (deleteDatabaseFiles ? CONSENT_DELETE_FILES_SUFFIX : "."), //$NON-NLS-1$
            Arrays.asList(resolvedId, infobaseId, dbDir)));
        if (declined != null)
        {
            return declined;
        }

        // --- Perform deletion + registry cleanup in ONE bounded background Job. deleteServer is
        // non-modal/monitor-driven; keeping the yaml cleanup in the same Job bounds it by one timeout
        // and keeps it off the request thread. ---
        final Object finalService = service;
        final Object finalServer = server;
        final Object finalModule = deletionCtx.module;
        final String finalInfobaseId = infobaseId;
        final boolean doRegistry = deleteRegistration;
        final AtomicReference<IStatus> jobStatus = new AtomicReference<>();
        final AtomicReference<StandaloneServerSupport.RegistryCleanup> jobCleanup =
            new AtomicReference<>(StandaloneServerSupport.RegistryCleanup.NOT_PRESENT);
        final AtomicReference<Exception> jobError = new AtomicReference<>();

        Job deleteJob = new Job("Delete standalone server: " + resolvedName) //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    // Held until EDT's delete has ended, also past the wait below: no other infobase operation
                    // may snapshot or change the registrations meanwhile.
                    InfobaseBindings.mutate(monitor, nativeMonitor -> {
                        IStatus s = StandaloneServerSupport.deleteServer(finalService, finalServer, nativeMonitor);
                        jobStatus.set(s);
                        // Only clean the registry once the server is actually gone — a null/non-OK status
                        // means deleteServer did not run/succeed, so the server still exists.
                        if (s != null && s.isOK() && doRegistry)
                        {
                            jobCleanup.set(StandaloneServerSupport.removeFromInfobaseRegistry(finalModule,
                                finalInfobaseId, nativeMonitor));
                        }
                    });
                }
                catch (Exception e)
                {
                    jobError.set(e);
                }
                return org.eclipse.core.runtime.Status.OK_STATUS;
            }
        };
        deleteJob.setUser(false);
        deleteJob.setSystem(true);
        McpJobs.schedule(deleteJob);

        String waitError = awaitDeletion(deleteJob, resolvedName);
        if (waitError != null)
        {
            return waitError;
        }
        String outcomeError = checkDeletionOutcome(jobError.get(), jobStatus.get(), resolvedName);
        if (outcomeError != null)
        {
            return outcomeError;
        }

        StandaloneServerSupport.RegistryCleanup cleanup = jobCleanup.get();
        Log.info("delete_infobase: standalone server '" + resolvedName //$NON-NLS-1$
            + "' deleted (registryCleanup=" + cleanup + ")"); //$NON-NLS-1$ //$NON-NLS-2$

        // Optionally delete the served-DB files from disk (deleteServer removes only the SERVER config
        // folder, never the served database at database.path — so this is what makes "delete everything").
        boolean dbFilesDeleted = InfobaseDirectory.deleteIfUnshared(deleteDatabaseFiles, dbDir, dbShared);

        // Read-back: confirm THIS deletion via a count decrease (tolerant of same-id twins).
        ReadBack removed = confirmApplicationRemoved(appManager, project, resolvedId, beforeCount);

        return buildDeletedResult(id, deleteRegistration,
            new DbFileOutcome(deleteDatabaseFiles, dbDir, dbFilesDeleted, dbShared),
            cleanup, removed);
    }

    static String awaitDeletion(Job deleteJob, String resolvedName)
    {
        try
        {
            boolean finished = deleteJob.join(TimeUnit.SECONDS.toMillis(DELETE_TIMEOUT_SECONDS), null);
            if (!finished)
            {
                // The reflective deleteServer is a blocking platform call that may not honour
                // cancellation, so do not claim nothing changed — be honest that it may still finish.
                deleteJob.cancel();
                return ToolResult.error("Standalone-server deletion of '" + resolvedName //$NON-NLS-1$
                    + "' did not finish within " + DELETE_TIMEOUT_SECONDS //$NON-NLS-1$
                    + " seconds. It MAY STILL BE COMPLETING in the background — re-run get_applications " //$NON-NLS-1$
                    + "to check the current state before retrying. See the EDT log for details.").toJson(); //$NON-NLS-1$
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error("Standalone-server deletion was interrupted.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Inspects the background deletion Job's outcome (read-only — only reads the captured
     * error/status and logs). Returns an error JSON payload when the Job threw or the
     * platform reported a non-OK / missing status, or {@code null} when the server was
     * cleanly deleted.
     *
     * @param jobError the exception the Job captured, if any
     * @param status the {@link IStatus} the Job captured, if any
     * @param resolvedName the application name (for messages)
     * @return an error payload, or {@code null} when the deletion succeeded cleanly
     */
    static String checkDeletionOutcome(Exception jobError, IStatus status, String resolvedName)
    {
        if (jobError != null)
        {
            Log.error("delete_infobase: standalone-server deletion failed for " //$NON-NLS-1$
                + resolvedName, jobError);
            return ToolResult.error("Standalone-server deletion failed for '" + resolvedName //$NON-NLS-1$
                + "': " + jobError.getMessage()).toJson(); //$NON-NLS-1$
        }
        if (status == null || !status.isOK())
        {
            // null = deleteServer returned a non-IStatus (reflective miss); non-OK = the platform
            // reported a failure. Either way the server was NOT cleanly deleted — report an error.
            String detail = status != null ? status.getMessage() : "no status returned"; //$NON-NLS-1$
            Log.error("delete_infobase: deleteServer did not succeed: " + detail, null); //$NON-NLS-1$
            return ToolResult.error("Standalone-server deletion did not complete cleanly for '" //$NON-NLS-1$
                + resolvedName + "': " + detail).toJson(); //$NON-NLS-1$
        }
        return null;
    }
}
