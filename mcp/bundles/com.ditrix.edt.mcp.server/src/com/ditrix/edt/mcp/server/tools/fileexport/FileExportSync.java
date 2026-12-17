/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncReading;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncState;
import com.ditrix.edt.mcp.server.utils.Refusals;

import com.ditrix.edt.mcp.server.tools.fileexport.FileExport.Request;

/** Checks infobase freshness before a binary dump. */
final class FileExportSync
{
    private FileExportSync()
    {
    }

    /** How long a LOADING equality state may be waited out. */
    static final long SYNC_SETTLE_MS = 30_000L;
    /** How long past the settle wait EDT's synchronization service may take to answer. */
    static final long SYNC_READ_MARGIN_MS = 30_000L;

    /** The job is committed here, so a stalled synchronization service must not hold it forever. */
    private static SyncReading readSyncBounded(Request request, InfobaseReference infobase,
        ProgressReporter progress) throws InterruptedException
    {
        long timeout = FileExportPreparation.boundedBy(progress, SYNC_SETTLE_MS + SYNC_READ_MARGIN_MS);
        AtomicReference<SyncReading> reading = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.run(FileExport.NAME + ": read the synchronization state", timeout, //$NON-NLS-1$
            monitor -> reading.set(readSync(request, infobase)));
        if (result.getOutcome() == BoundedJob.Outcome.INTERRUPTED)
        {
            throw new InterruptedException("cancelled while reading the synchronization state"); //$NON-NLS-1$
        }
        SyncReading value = reading.get();
        if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && value != null)
        {
            return value;
        }
        return new SyncReading(SyncState.UNKNOWN, "EDT did not report the synchronization state within " //$NON-NLS-1$
            + FileExportPreparation.seconds(timeout));
    }

    private static SyncReading readSync(Request request, InfobaseReference infobase)
        throws InterruptedException
    {
        IProject syncProject = request.target.syncProject;
        if (syncProject == null)
        {
            return new SyncReading(SyncState.UNKNOWN, "no project in this workspace holds extension '" //$NON-NLS-1$
                + request.target.extensionName + "'"); //$NON-NLS-1$
        }
        return ConfigurationFileExportSupport.readSyncState(syncProject, infobase, SYNC_SETTLE_MS);
    }

    static String outOfDateRefusal(Request request, String applicationId, SyncReading sync)
    {
        String what = request.target.extensionName == null ? "configuration" //$NON-NLS-1$
            : "extension '" + request.target.extensionName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        return "The infobase of application '" + applicationId + "' is out of date (" //$NON-NLS-1$ //$NON-NLS-2$
            + sync.detail() + "), so the " + what + " dump would hold the infobase's content, " //$NON-NLS-1$ //$NON-NLS-2$
            + "not the project's. Nothing was exported. Which side is newer is unknown: if the " //$NON-NLS-1$
            + "infobase was changed in the Designer, update_database would overwrite that change. " //$NON-NLS-1$
            + "To export the project, apply it first with update_database (projectName='" //$NON-NLS-1$
            + request.target.configurationProject.getName()
            + "', applicationId='" + applicationId + "'), then call " + FileExport.NAME + " again - or pass " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + FileExport.KEY_ALLOW_OUT_OF_DATE + "=true to export what the infobase holds now."; //$NON-NLS-1$
    }

    static SyncReading checkSync(Request request, InfobaseReference infobase,
        ProgressReporter progress, String applicationId) throws Exception // NOSONAR wraps calls that throw unrelated checked exceptions and passes them on unchanged
    {
        SyncReading sync = readSyncBounded(request, infobase, progress);
        progress.add("Infobase vs project: " + sync.state().wire() + " - " + sync.detail() + '.'); //$NON-NLS-1$ //$NON-NLS-2$
        if (sync.state() == SyncState.OUT_OF_DATE && !request.allowOutOfDate)
        {
            throw Refusals.state(outOfDateRefusal(request, applicationId, sync));
        }
        return sync;
    }
}
