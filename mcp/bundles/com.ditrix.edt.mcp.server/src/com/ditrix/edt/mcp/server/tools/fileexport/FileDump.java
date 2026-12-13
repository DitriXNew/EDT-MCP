/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.PublishedFile;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncReading;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.e1c.g5.dt.applications.IApplication;

import com.ditrix.edt.mcp.server.tools.fileexport.FileExport.Request;

/** Runs the bounded dump, abandoning partial files on failure and publishing completed files. */
final class FileDump
{
    private FileDump()
    {
    }

    /** How long an abandoned dump still holds the infobase before it is released. */
    static final long DUMP_END_CAP_MS = 2L * 60_000L;
    /** The Designer dump itself. */
    static final long EXPORT_TIMEOUT_MS = 30L * 60_000L;

    /**
     * Runs the dump into a partial file under a deadline, then publishes it. An abandoned dump
     * (deadline, cancel) has its monitor cancelled and its partial file removed once EDT's call
     * returns; the Designer can outlive that, so the partial file may reappear.
     */
    static Object dumpAndPublish(Request request, String applicationId, IApplication application,
        InfobaseReference infobase, SyncReading sync, ProgressReporter progress) throws Exception
    {
        Path partial = ConfigurationFileExportSupport.partialFileFor(request.outputFile,
            UUID.randomUUID().toString().substring(0, 8));
        AtomicBoolean abandoned = new AtomicBoolean();
        CountDownLatch dumpEnded = new CountDownLatch(1);
        long timeout = FileExportPreparation.boundedBy(progress, EXPORT_TIMEOUT_MS);
        long startMillis = System.currentTimeMillis();
        progress.add("Dumping the " + FileExportReport.describeSource(request) + " with the 1C Designer into " //$NON-NLS-1$ //$NON-NLS-2$
            + partial + '.');
        BoundedJob.Result result = BoundedJob.run(FileExport.NAME + ": " + request.outputFile.getFileName(), //$NON-NLS-1$
            timeout,
            monitor -> {
                ConfigurationFileExportSupport.export(request.target.configurationProject, infobase,
                    request.target.extensionName, partial, monitor);
                // A cancelled platform call returns normally, leaving a partial or no file.
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
            },
            () -> {
                if (abandoned.get())
                {
                    ConfigurationFileExportSupport.deleteQuietly(partial);
                }
                dumpEnded.countDown();
            });
        if (result.getOutcome() != BoundedJob.Outcome.COMPLETED)
        {
            abandoned.set(true);
            abandon(request, partial, result, dumpEnded, progress, timeout);
        }
        checkFailure(result, partial, request, applicationId);

        PublishedFile published;
        try
        {
            published = ConfigurationFileExportSupport.publish(partial, request.outputFile, startMillis);
        }
        catch (IOException e)
        {
            String leftover = removePartial(partial);
            String written = e instanceof ConfigurationFileExportSupport.LeftAtDestinationException ? "" //$NON-NLS-1$
                : " Nothing was written to " + request.outputFile + '.'; //$NON-NLS-1$
            throw new IllegalStateException("The dump was not published: " + e.getMessage() + '.' //$NON-NLS-1$
                + written + leftover + " Retry; if it repeats, check the EDT log.", e); //$NON-NLS-1$
        }
        progress.add("Wrote " + published.sizeBytes() + " bytes to " + published.path() + '.'); //$NON-NLS-1$ //$NON-NLS-2$
        return FileExportReport.renderReport(request, applicationId, application, infobase, sync, published);
    }

    private static void abandon(Request request, Path partial, BoundedJob.Result result, CountDownLatch dumpEnded,
        ProgressReporter progress, long timeout)
    {
        String leftover = removePartial(partial);
        // The caller's infobase lock and dialog suppression stay on while the dump still runs.
        if (BoundedJob.isInconclusive(result.getOutcome()) && !FileExportPreparation.awaitEnd(dumpEnded, DUMP_END_CAP_MS))
        {
            progress.add("The abandoned dump is still running " + FileExportPreparation.seconds(DUMP_END_CAP_MS) //$NON-NLS-1$
                + " later; releasing the infobase anyway."); //$NON-NLS-1$
        }
        if (result.getOutcome() == BoundedJob.Outcome.INTERRUPTED)
        {
            // The job is committed, so its message must name what the abandoned dump may leave.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The dump was interrupted and abandoned. " //$NON-NLS-1$
                + abandonedDumpNote(request.outputFile, partial) + leftover);
        }
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT)
        {
            throw new IllegalStateException("The dump did not finish within " + FileExportPreparation.seconds(timeout) //$NON-NLS-1$
                + " and was abandoned. " + abandonedDumpNote(request.outputFile, partial) + leftover //$NON-NLS-1$
                + " Retry, or check the infobase in EDT."); //$NON-NLS-1$
        }
        throw new IllegalStateException("The dump never started (EDT's job queue did not run " //$NON-NLS-1$
            + "it). Nothing was written to " + request.outputFile + "; retrying is safe."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void checkFailure(BoundedJob.Result result, Path partial, Request request, String applicationId)
    {
        if (result.getFailure() instanceof OperationCanceledException)
        {
            String leftover = removePartial(partial);
            throw new IllegalStateException("The dump was cancelled in EDT (its progress job was " //$NON-NLS-1$
                + "stopped). " + abandonedDumpNote(request.outputFile, partial) + leftover + " Call " + FileExport.NAME //$NON-NLS-1$ //$NON-NLS-2$
                + " again to retry."); //$NON-NLS-1$
        }
        if (result.getFailure() != null)
        {
            String leftover = removePartial(partial);
            if (ConfigurationFileExportSupport.isDeclaredPlatformFailure(result.getFailure()))
            {
                // An operational outcome the caller is told in full; the platform logs its stack.
                Log.warning(FileExport.NAME + ": the dump of " + applicationId + " failed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + PlatformFailures.describeWithRootCause(result.getFailure()));
            }
            else
            {
                Log.error(FileExport.NAME + ": the dump of " + applicationId + " failed", //$NON-NLS-1$ //$NON-NLS-2$
                    result.getFailure());
            }
            throw new IllegalStateException(ConfigurationFileExportSupport.describeExportFailure(
                result.getFailure(), request.target.extensionName,
                request.target.configurationProject.getName())
                + " Nothing was written to " + request.outputFile + '.' + leftover, result.getFailure()); //$NON-NLS-1$
        }
    }

    /** Removes the temporary file, or names it when it could not be removed. */
    static String removePartial(Path partial)
    {
        return ConfigurationFileExportSupport.deleteQuietly(partial) ? "" //$NON-NLS-1$
            : " The temporary file " + partial + " could not be removed; delete it."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * What an abandoned dump may leave behind. EDT kills a Designer process it started, but does
     * not stop a dump in its Designer-agent session, so the temporary file can appear later.
     */
    static String abandonedDumpNote(Path outputFile, Path partial)
    {
        return outputFile + " was not created. The Designer may still be running (EDT does not " //$NON-NLS-1$
            + "stop a dump in its Designer-agent session): if " + partial + " appears later, " //$NON-NLS-1$ //$NON-NLS-2$
            + "delete it."; //$NON-NLS-1$
    }
}
