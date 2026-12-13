/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormPresenceCheck.PRESENCE_READ_MS;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormPresenceCheck.bounded;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.FormFolderCleanup;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval.FolderRemoval;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval.ResourceCleanup;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormPresenceCheck.FormPresence;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormPresenceCheck.FormPresenceReader;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;

/** Removes a deleted form's folder under the workspace delete rule, checking model presence on retries. */
public final class FormFolderJob implements FormFolderCleanup
{
    /** When the removal job reads a model it could not read again, or that it stops trying. */
    @FunctionalInterface
    public interface RetryPolicy
    {
        /** The answer that ends the attempts: the folder is then kept, and the outcome says to check it. */
        long STOP = -1L;

        /**
         * @param attempt the number of the read that could not be done, from 1
         * @param elapsedMs how long ago the removal was scheduled
         * @return the pause before reading again in milliseconds, or {@link #STOP}
         */
        long nextDelay(int attempt, long elapsedMs);
    }

    /** How long the calling thread waits for the removal before reporting it as still running. */
    private static final long WAIT_MS = 30_000L;

    /** The production pause before reading the model again: doubling from 2 s, at most 1 min apart. */
    private static final long FIRST_RETRY_MS = 2_000L;
    private static final long MAX_RETRY_MS = 60_000L;

    /**
     * How long the job keeps reading a model it could not read. Not a bound on a transient state EDT
     * itself does not bound - the caller's wait is bounded separately - but on how long a closed or
     * removed project keeps a job alive.
     */
    private static final long GIVE_UP_AFTER_MS = 30L * 60_000L;

    private final FormPresenceReader presence;
    private final RetryPolicy retry;

    public FormFolderJob()
    {
        this(bounded(FormPresenceCheck::formPresenceInModel, PRESENCE_READ_MS),
            FormFolderJob::productionRetry);
    }

    public FormFolderJob(FormPresenceReader presence, RetryPolicy retry)
    {
        this.presence = presence;
        this.retry = retry;
    }

    /** The production {@link RetryPolicy}: a doubling pause, and none at all after the give-up time. */
    public static long productionRetry(int attempt, long elapsedMs)
    {
        if (elapsedMs >= GIVE_UP_AFTER_MS)
        {
            return RetryPolicy.STOP;
        }
        long pause = FIRST_RETRY_MS << Math.min(attempt - 1, 5);
        return Math.min(pause, MAX_RETRY_MS);
    }

    @Override
    public FolderRemoval start(IProject project, String folderRel, String ownerFqn, String formName)
    {
        IFolder folder = project.getFolder(new Path(folderRel));
        if (!folder.exists())
        {
            return null;
        }
        FolderRemoval removal = new FolderRemoval(
            "delete_metadata form folder " + UUID.randomUUID(), ownerFqn, formName); //$NON-NLS-1$
        AtomicInteger attempts = new AtomicInteger();
        long scheduledAt = System.currentTimeMillis();
        WorkspaceJob job = new WorkspaceJob("Remove " + folder.getFullPath()) //$NON-NLS-1$
        {
            @Override
            public IStatus runInWorkspace(IProgressMonitor monitor)
            {
                // A queued create_metadata of a form at the same path can run between the delete and
                // this job, and its export may already have written the folder again: it is then the
                // new form's folder. The MODEL decides, not the folder's stamp (a save task of the
                // deleted form that was already running rewrites the same file), and only a model
                // that was actually read: not being able to tell is no licence to delete.
                FormPresence now = presence.read(project, removal.ownerFqn, removal.formName);
                if (now == FormPresence.ABSENT)
                {
                    FormFolderRemoval.removeResource(folder);
                    return Status.OK_STATUS;
                }
                // An unreadable model is asked again for as long as EDT keeps it unreadable, not for a
                // fixed number of tries: giving up while it was still re-registering would leave the
                // folder for good. An owner that could not be named is not transient, so it is not.
                long pause = now == FormPresence.UNKNOWN && removal.ownerFqn != null
                    ? retry.nextDelay(attempts.incrementAndGet(), System.currentTimeMillis() - scheduledAt)
                    : RetryPolicy.STOP;
                if (pause != RetryPolicy.STOP)
                {
                    schedule(pause);
                }
                else
                {
                    Log.info("delete_metadata: kept " + folder.getFullPath() //$NON-NLS-1$
                        + (now == FormPresence.PRESENT
                            ? ": a form of that name was created again after the delete" //$NON-NLS-1$
                            : ": the model could not confirm that no form owns it")); //$NON-NLS-1$
                }
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object candidate)
            {
                return removal.family.equals(candidate);
            }
        };
        job.setRule(folder.getWorkspace().getRuleFactory().deleteRule(folder));
        job.setSystem(true);
        try
        {
            McpJobs.schedule(job);
        }
        catch (RuntimeException e)
        {
            Log.error("Failed to schedule the removal of " + folder.getFullPath() //$NON-NLS-1$
                + " (the model delete already succeeded; remove it manually if it persists).", e); //$NON-NLS-1$
        }
        return removal;
    }

    @Override
    public ResourceCleanup await(String projectName, String folderRel, FolderRemoval removal, boolean mayJoin)
    {
        boolean running = awaitRemoval(removal, mayJoin);
        // Fully qualified: the inherited AbstractMetadataWriteTool.ProjectContext shadows the utils one.
        com.ditrix.edt.mcp.server.utils.ProjectContext context =
            com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        if (!context.exists())
        {
            return ResourceCleanup.FAILED;
        }
        boolean folderExists = context.project().getFolder(new Path(folderRel)).exists();
        FormPresence now = folderExists && removal != null && !running
            ? presence.read(context.project(), removal.ownerFqn, removal.formName) : FormPresence.UNKNOWN;
        return outcome(removal, folderExists, running, now);
    }

    /** Joins only when neither the original caller nor this worker holds a scheduling rule. */
    public static boolean awaitRemoval(FolderRemoval removal, boolean mayJoin)
    {
        boolean running = false;
        if (removal != null && Job.getJobManager().find(removal.family).length > 0)
        {
            // A caller that holds a scheduling rule of its own (an in-process caller running in a job)
            // would block the removal it joins until the wait ran out; it is told the removal is still
            // running instead, and the job finishes once that rule is released.
            if (mayJoin && Job.getJobManager().currentRule() == null)
            {
                join(removal.family);
            }
            running = Job.getJobManager().find(removal.family).length > 0;
        }
        return running;
    }

    /**
     * What a removal came to, from what the disk and the model show once the wait is over.
     *
     * @param removal what was scheduled, or {@code null} when the folder was not there to remove
     * @param folderExists whether the folder is on disk now
     * @param running whether the removal job has still not finished
     * @param now what the model shows about the folder's form now
     * @return the cleanup outcome
     */
    public static ResourceCleanup outcome(FolderRemoval removal, boolean folderExists, boolean running,
        FormPresence now)
    {
        if (!folderExists)
        {
            return removal == null ? ResourceCleanup.NOT_FOUND : ResourceCleanup.REMOVED;
        }
        if (removal == null)
        {
            return ResourceCleanup.FAILED;
        }
        if (running)
        {
            return ResourceCleanup.SCHEDULED;
        }
        return now == FormPresence.PRESENT ? ResourceCleanup.KEPT : ResourceCleanup.FAILED;
    }

    /** Waits until no job of {@code family} is left, retries included, or the wait runs out. */
    private static void join(String family)
    {
        long deadline = System.currentTimeMillis() + ToolWaitBudget.innerWaitMs(WAIT_MS);
        Job[] jobs;
        // A job that rescheduled itself to read the model again is SLEEPING between attempts, and a
        // join returns at the end of each attempt, so the family is asked again until it is empty.
        while ((jobs = Job.getJobManager().find(family)).length > 0)
        {
            for (Job job : jobs)
            {
                long left = deadline - System.currentTimeMillis();
                try
                {
                    if (left <= 0 || !job.join(left, new NullProgressMonitor()))
                    {
                        return;
                    }
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
