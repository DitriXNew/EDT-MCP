/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.fileexport;

import java.nio.file.Path;
import java.util.concurrent.RejectedExecutionException;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.OutputFile;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport.SyncReading;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

import com.ditrix.edt.mcp.server.tools.fileexport.FileExportTargets.Target;

/** Submits validated export requests and owns the per-infobase lock. */
public final class FileExport
{
    private FileExport()
    {
    }

    public static final String NAME = "export_configuration_to_file"; //$NON-NLS-1$

    public static final String KEY_OUTPUT_FILE = "outputFile"; //$NON-NLS-1$
    public static final String KEY_EXTENSION_NAME = "extensionName"; //$NON-NLS-1$
    public static final String KEY_ALLOW_OUT_OF_DATE = "allowOutOfDate"; //$NON-NLS-1$

    /** Registry safety net; every phase below ends on its own well before it. */
    static final long JOB_TIMEOUT_MS = 60L * 60_000L;
    /** Waiting behind another operation on the same infobase (an update, a launch). */
    static final long LOCK_WAIT_MS = 5L * 60_000L;

    public static String start(BackgroundJobs jobs, String projectName, String extensionName, String applicationId,
        boolean allowOutOfDate, OutputFile output, Integer waitSeconds)
    {
        Target target;
        try
        {
            target = FileExportTargets.resolveTarget(projectName, extensionName);
        }
        catch (RuntimeException e)
        {
            Log.error(NAME + ": could not resolve project " + projectName, e); //$NON-NLS-1$
            return ToolResult.error("Could not resolve project '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(e) + ". Check it with list_projects and retry.").toJson(); //$NON-NLS-1$
        }
        if (target.error != null)
        {
            return ToolResult.error(target.error).toJson();
        }
        String mismatch = ConfigurationFileExportSupport.kindMismatch(KEY_OUTPUT_FILE, output,
            target.extensionName, target.configurationProject.getName());
        if (mismatch != null)
        {
            return ToolResult.error(mismatch).toJson();
        }

        Request request = new Request(target, applicationId, output.path(), allowOutOfDate);
        JobSnapshot started;
        try
        {
            started = jobs.start(NAME, JOB_TIMEOUT_MS, "Accepted the export request for " //$NON-NLS-1$
                + output.path() + ".", progress -> runExport(request, progress)); //$NON-NLS-1$
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error("Could not start " + NAME + " because the background-job " //$NON-NLS-1$ //$NON-NLS-2$
                + "registry is full or stopping: " + PlatformFailures.describe(e) //$NON-NLS-1$
                + ". Poll existing jobs with get_job_status and retry, or restart EDT if the " //$NON-NLS-1$
                + "bundle is stopping.").toJson(); //$NON-NLS-1$
        }
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds.intValue());
        if (latest == null)
        {
            return ToolResult.error("The export background job '" + started.getId() //$NON-NLS-1$
                + "' expired before this call could poll it. Check whether " + output.path() //$NON-NLS-1$
                + " exists before starting " + NAME + " again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return renderSnapshot(latest);
    }

    /**
     * The caller-facing text for a job snapshot: the report when done, an error when failed, and
     * the job id to poll while it still runs.
     *
     * @param job the snapshot
     * @return the text to return
     */
    static String renderSnapshot(JobSnapshot job)
    {
        switch (job.getStatus())
        {
            case DONE:
                return String.valueOf(job.getResult());
            case FAILED:
                return ToolResult.error(job.getErrorMessage()).toJson();
            case RUNNING:
                return "**Pending:** the export continues in background job `" + job.getId() //$NON-NLS-1$
                    + "`. Poll it with `get_job_status` using `jobId=\"" + job.getId() //$NON-NLS-1$
                    + "\"`; do not call " + NAME + " again for this file.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                    + BackgroundJobRenderer.render(job);
            default:
                return BackgroundJobRenderer.render(job);
        }
    }

    /**
     * The background job: resolve the application, take the infobase lock, prepare, check the
     * equality, dump, publish.
     *
     * @param request the validated request
     * @param progress the job's reporter
     * @return the Markdown report
     * @throws Exception a refusal or failure; its message is what the caller sees
     */
    static Object runExport(Request request, ProgressReporter progress) throws Exception
    {
        InfobaseAuthDialogSuppressor.markActivityStart();
        long dialogsBefore = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
        try
        {
            return exportUnderLock(request, progress);
        }
        catch (InterruptedException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            String note = InfobaseAuthDialogSuppressor.accessSettingsDialogFailureNote(dialogsBefore,
                InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount());
            if (note.isEmpty())
            {
                throw e;
            }
            String message = e.getMessage() != null ? e.getMessage() : PlatformFailures.describe(e);
            throw new IllegalStateException(message + ' ' + note, e);
        }
        finally
        {
            InfobaseAuthDialogSuppressor.markActivityEnd();
        }
    }

    private static Object exportUnderLock(Request request, ProgressReporter progress) throws Exception
    {
        IProject project = request.target.configurationProject;
        IApplicationManager manager = EdtAccess.applications().getApplicationManager();
        if (manager == null)
        {
            throw new IllegalStateException("EDT's application manager is not available; retry " //$NON-NLS-1$
                + "once EDT has finished starting. Nothing was exported."); //$NON-NLS-1$
        }
        progress.add("Resolving the application of project '" + project.getName() + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        String applicationId = FileExportApplications.resolveApplicationId(request, manager, progress);
        IApplication application = FileExportApplications.resolveApplication(manager, project, applicationId, progress);
        InfobaseReference infobase = InfobaseAccessSupport.resolveInfobaseReference(application);
        if (infobase == null)
        {
            throw Refusals.state("Application '" + applicationId + "' has no infobase to dump from. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Pick an infobase application with get_applications. Nothing was exported."); //$NON-NLS-1$
        }

        LaunchLifecycleUtils.LaunchLock lock = LaunchLifecycleUtils.lockFor(project.getName(), applicationId);
        acquire(lock, project, applicationId, progress);
        try
        {
            // Prepare and the dump run on in EDT after a cancel, so cancel_job must not call the
            // job cancelled cleanly once they start.
            if (!progress.tryCommit())
            {
                throw new InterruptedException("cancelled before the export was handed to EDT"); //$NON-NLS-1$
            }
            FileExportPreparation.prepare(project, application, applicationId, manager, progress);
            SyncReading sync = FileExportSync.checkSync(request, infobase, progress, applicationId);
            return FileDump.dumpAndPublish(request, applicationId, application, infobase, sync, progress);
        }
        finally
        {
            lock.unlock();
        }
    }

    /** Asks for the cancellation during the wait: an interrupt that came before the wait would not end it. */
    static void acquire(LaunchLifecycleUtils.LaunchLock lock, IProject project, String applicationId,
        ProgressReporter progress) throws InterruptedException
    {
        long lockWait = FileExportPreparation.boundedBy(progress, LOCK_WAIT_MS);
        IProgressMonitor cancelled = new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                return progress.isCancellationRequested();
            }
        };
        LaunchLifecycleUtils.Acquisition acquisition = lock.tryAcquire(lockWait, cancelled);
        if (acquisition == LaunchLifecycleUtils.Acquisition.INTERRUPTED
            || acquisition == LaunchLifecycleUtils.Acquisition.CANCELLED)
        {
            throw new InterruptedException("cancelled while waiting for the infobase"); //$NON-NLS-1$
        }
        if (!acquisition.acquired())
        {
            throw Refusals.state(LaunchLifecycleUtils.lockNotAcquiredMessage(acquisition,
                project.getName(), applicationId, lockWait)
                + " Nothing was exported. Wait for that operation to finish, then call " + NAME //$NON-NLS-1$
                + " again."); //$NON-NLS-1$
        }
    }

    /** One validated call. */
    static final class Request
    {
        final Target target;
        final String applicationId;
        final Path outputFile;
        final boolean allowOutOfDate;

        Request(Target target, String applicationId, Path outputFile, boolean allowOutOfDate)
        {
            this.target = target;
            this.applicationId = applicationId;
            this.outputFile = outputFile;
            this.allowOutOfDate = allowOutOfDate;
        }
    }
}
