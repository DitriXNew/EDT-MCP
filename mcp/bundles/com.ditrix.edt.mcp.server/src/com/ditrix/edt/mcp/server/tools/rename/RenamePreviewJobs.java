/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

import com.ditrix.edt.mcp.server.host.Runnables;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.rename.HostedRename.IRenameAction;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight.CascadeSettler;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SharedRelease;
import com.google.gson.JsonParser;

/** Owns submission, attachment and place accounting for concurrent previews. */
public final class RenamePreviewJobs
{
    private final CascadeSettler cascadeSettler;

    public RenamePreviewJobs(CascadeSettler cascadeSettler, BackgroundJobs jobs)
    {
        this.cascadeSettler = cascadeSettler;
        this.jobs = jobs;
    }

    /** Rename previews running at once; counted among rename previews only, not other tools' jobs. */
    static final int MAX_RUNNING_PREVIEWS = 2;
    /**
     * Slack between the preview's own stage bounds and the registry deadline, so the stage-named
     * timeout error is what a caller sees, never the registry's generic budget text.
     */
    static final long PREVIEW_JOB_MARGIN_MS = 30_000L;
    /** Smallest bound handed to the bounded preview work when the settle used up the budget. */
    private static final long MIN_PREVIEW_RENAME_BOUND_MS = 1_000L;
    private static final Object PREVIEW_JOBS_LOCK = new Object();
    private static final Map<String, PreviewSubmission> SUBMISSION_JOBS = new ConcurrentHashMap<>();

    private final BackgroundJobs jobs;

    /**
     * A requested rename preview: the rename, its options ({@code textPolicy}, {@code page}) and the
     * caller's cascade bound {@code timeoutMs}.
     */
    public record PreviewRequest(String projectName, String objectFqn, String newName, RenameTextPolicy textPolicy,
        RenamePreviewPage page, long timeoutMs)
    {
    }

    /**
     * One rename preview's place among the {@value #MAX_RUNNING_PREVIEWS}, and its attach entry.
     * <p>
     * The place is held until BOTH the registry job has left RUNNING and every hand-off of the
     * preview work it started has actually ended. A timeout or a {@code cancel_job} cancels the
     * work's monitor, and our own passes stop at their next check, but EDT's own refactoring pass
     * takes no monitor and runs to its end; freeing the place together with the FAILED job would
     * let retries stack new previews on top of a pass EDT is still running, so the place comes back
     * when that pass returns. There is no time cap on that hold: a pass that never ends means EDT
     * is wedged, and a new preview would only queue behind it, so refusing it until EDT is
     * restarted is the honest answer. Options are retained so
     * attaching cannot silently return another requested plan or slice; the target (the key
     * without the timeout) is retained so such a still-building preview refuses a new preview of
     * the same rename whatever its timeout.
     */
    static final class PreviewSubmission
    {
        private final BackgroundJobs owner;
        private final String target;
        private final RenameTextPolicy textPolicy;
        private final RenamePreviewPage page;
        private String jobId; // guarded by PREVIEW_JOBS_LOCK; set right after the job is admitted
        private int handOffsInFlight; // guarded by this
        private boolean released; // guarded by this

        PreviewSubmission(BackgroundJobs owner, String target, RenameTextPolicy textPolicy, RenamePreviewPage page)
        {
            this.owner = owner;
            this.target = target;
            this.textPolicy = textPolicy;
            this.page = page;
        }

        /**
         * Starts a hand-off only while the job is still RUNNING in its registry, and commits the
         * job in the same step. The released flag alone is not enough: the registry deadline or
         * {@link BackgroundJobs#close()} can end the job while nobody calls
         * {@link #releaseIfIdle()}, and a hand-off begun then would build a preview after its
         * FAILED outcome was already published. The status is read under
         * {@link #PREVIEW_JOBS_LOCK} and this submission's monitor - the locks the release takes,
         * in the same order - so the check and the count are one step against the release, and
         * {@link #jobId} (set under that lock right after admission) is visible.
         * <p>
         * A preview mutates nothing and its work polls a monitor, so the job never takes the
         * registry's commit handshake: a {@code cancel_job} stays a real stop for the whole run -
         * before this point it keeps the work from starting, after it it cancels the work's
         * monitor (issue #975). A cancellation that already won is checked here without
         * committing, so a cancelled job never starts the work.
         *
         * @param progress the job's reporter, asked whether a cancellation already won
         * @return {@code false} when the job already left RUNNING, the place was given back, or a
         *     cancellation was accepted, so no hand-off may start
         */
        boolean beginHandOff(BackgroundJobs.ProgressReporter progress)
        {
            synchronized (PREVIEW_JOBS_LOCK)
            {
                synchronized (this)
                {
                    if (released || !jobRunning() || progress.isCancellationRequested())
                    {
                        return false;
                    }
                    handOffsInFlight++;
                    return true;
                }
            }
        }

        /** Called exactly once per begun hand-off, when its work has actually ended. */
        synchronized void endHandOff()
        {
            handOffsInFlight--;
        }

        /** Gives the place back once the job is no longer running and no hand-off is in flight. */
        synchronized boolean releaseIfIdle()
        {
            if (!released && !jobRunning() && handOffsInFlight == 0)
            {
                released = true;
            }
            return released;
        }

        /** @return whether the job already ended but a hand-off it started is still running */
        synchronized boolean isOrphaned()
        {
            return !released && handOffsInFlight > 0 && !jobRunning();
        }

        private boolean jobRunning()
        {
            JobSnapshot job = jobId == null ? null : owner.get(jobId);
            return job != null && job.getStatus() == BackgroundJobs.Status.RUNNING;
        }
    }

    /** Admission and attachment share a lock; terminal previews are retrieved only by jobId. */
    public String startOrAttachJob(PreviewRequest request, int waitSeconds, IRenameAction action)
    {
        String projectName = request.projectName();
        String objectFqn = request.objectFqn();
        String newName = request.newName();
        long timeoutMs = request.timeoutMs();
        String target = RenamePreviewIdentity.previewTarget(projectName, objectFqn, newName);
        String key = RenamePreviewIdentity.previewKey(projectName, objectFqn, newName, timeoutMs);
        JobSnapshot started;
        boolean startedHere = false;
        try
        {
            synchronized (PREVIEW_JOBS_LOCK)
            {
                // After this purge the map holds the rename previews that still hold a place: a
                // running job, or a finished one whose preview work EDT is still running.
                SUBMISSION_JOBS.entrySet().removeIf(entry -> entry.getValue().releaseIfIdle());
                PreviewSubmission submission = SUBMISSION_JOBS.get(key);
                started = findRunningJob(submission);
                if (started != null && (submission.textPolicy != request.textPolicy()
                    || !submission.page.equals(request.page())))
                {
                    return ToolResult.error("A preview of this rename is already running with " //$NON-NLS-1$
                        + "different textOccurrences, maxResults or offset in job '" + started.getId() //$NON-NLS-1$
                        + "'. Poll get_job_status with that jobId, then retry with the desired " //$NON-NLS-1$
                        + "options when it finishes.").toJson(); //$NON-NLS-1$
                }
                if (started == null)
                {
                    String refusal = admissionRefusal(target, objectFqn, newName);
                    if (refusal != null)
                    {
                        return refusal;
                    }
                    started = launch(key, target, request, action);
                    if (started == null)
                    {
                        return ToolResult.error("All " + jobs.getWorkerThreads() //$NON-NLS-1$
                            + " background-job workers are busy with other jobs, so the rename " //$NON-NLS-1$
                            + "preview was not started. Nothing was renamed. Retry when one of " //$NON-NLS-1$
                            + "them finishes (get_job_status shows a job's state).").toJson(); //$NON-NLS-1$
                    }
                    startedHere = true;
                }
            }
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error("Could not start the rename preview because the background-job " //$NON-NLS-1$
                + "registry is full or stopping: " + e.getMessage() //$NON-NLS-1$
                + ". Poll existing jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
        }
        // A call attached to an equivalent preview must not cancel that preview's job when it is cancelled.
        JobSnapshot latest = BackgroundJobPolling.await(jobs, started.getId(), waitSeconds, startedHere);
        if (latest == null)
        {
            return ToolResult.error("The rename preview job '" + started.getId() //$NON-NLS-1$
                + "' expired before this call could poll it. Start a new preview.").toJson(); //$NON-NLS-1$
        }
        return RenamePreviewResponse.renderSnapshot(latest, objectFqn, newName);
    }

    /**
     * How many rename previews of this registry hold a place right now, after giving back the
     * places whose job and preview work have both ended.
     *
     * @return the number of held places
     */
    public int heldPreviewPlaces()
    {
        synchronized (PREVIEW_JOBS_LOCK)
        {
            SUBMISSION_JOBS.entrySet().removeIf(entry -> entry.getValue().releaseIfIdle());
            int held = 0;
            for (PreviewSubmission submission : SUBMISSION_JOBS.values())
            {
                held += submission.owner == jobs ? 1 : 0;
            }
            return held;
        }
    }

    /**
     * A preview of the same rename (project, target, new name - any timeout) of this registry whose
     * job already ended while its preview work is still running. Called under
     * {@link #PREVIEW_JOBS_LOCK}.
     */
    private PreviewSubmission orphanedPreviewOf(String target)
    {
        for (PreviewSubmission other : SUBMISSION_JOBS.values())
        {
            if (other.owner == jobs && other.target.equals(target) && other.isOrphaned())
            {
                return other;
            }
        }
        return null;
    }

    /**
     * The bound for the preview work inside a preview job: the caller's {@code timeout}, cut
     * down when the settle ran long so the stage-named timeout still fires
     * {@link #PREVIEW_JOB_MARGIN_MS} before the registry deadline would fail the job with its
     * generic budget text.
     *
     * @param jobDeadlineNanos the registry deadline of the job, on the {@code nanoTime} clock
     * @param nowNanos the current {@code nanoTime}
     * @param timeoutMs the caller's cascade bound
     * @return the bound in milliseconds, never below {@value #MIN_PREVIEW_RENAME_BOUND_MS}
     */
    static long previewRenameBoundMs(long jobDeadlineNanos, long nowNanos, long timeoutMs)
    {
        long remainingMs = (jobDeadlineNanos - nowNanos) / 1_000_000L - PREVIEW_JOB_MARGIN_MS;
        return Math.max(MIN_PREVIEW_RENAME_BOUND_MS, Math.min(timeoutMs, remainingMs));
    }

    private JobSnapshot findRunningJob(PreviewSubmission submission)
    {
        if (submission == null || submission.owner != jobs)
        {
            return null; // another registry's preview (a restarted registry, a test)
        }
        String jobId = submission.jobId;
        JobSnapshot job = jobId == null ? null : jobs.get(jobId);
        return job != null && job.getStatus() == BackgroundJobs.Status.RUNNING ? job : null;
    }

    private String admissionRefusal(String target, String objectFqn, String newName)
    {
        // Keyed WITHOUT the timeout: a retry with a larger timeout - what the timeout
        // error suggests - would otherwise start a second build of the same preview
        // beside the refactoring pass EDT is still running for the first.
        PreviewSubmission orphan = orphanedPreviewOf(target);
        if (orphan != null)
        {
            return ToolResult.error(RenamePreviewResponse.orphanedPreviewRefusal(objectFqn, newName,
                orphan.jobId)).toJson();
        }
        int held = 0;
        int orphaned = 0;
        for (PreviewSubmission other : SUBMISSION_JOBS.values())
        {
            if (other.owner == jobs)
            {
                held++;
                orphaned += other.isOrphaned() ? 1 : 0;
            }
        }
        if (held >= MAX_RUNNING_PREVIEWS)
        {
            return ToolResult.error(RenamePreviewResponse.previewLimitRefusal(orphaned)).toJson();
        }
        return null;
    }

    private JobSnapshot launch(String key, String target, PreviewRequest request, IRenameAction action)
    {
        JobSnapshot started = null;
        PreviewSubmission placed = new PreviewSubmission(jobs, target, request.textPolicy(),
            request.page());
        long jobBudgetMs = RenameOptions.SETTLE_TIMEOUT_MS + request.timeoutMs() + PREVIEW_JOB_MARGIN_MS;
        long jobDeadlineNanos = System.nanoTime() + jobBudgetMs * 1_000_000L;
        // Placed under the admission lock before start, so the limit count and the
        // attach entry exist the moment the job can run; removed below if start
        // refused it.
        SUBMISSION_JOBS.put(key, placed);
        try
        {
            // Capped at the worker count, not at the preview limit: other tools' jobs
            // then never refuse a preview while a worker is free, and a preview is never
            // admitted to wait in the queue while its registry deadline runs down.
            started = jobs.start(RenameOptions.NAME, jobBudgetMs, jobs.getWorkerThreads(),
                "Accepted the rename preview for " //$NON-NLS-1$
                    + MetadataTypeUtils.normalizeFqn(request.objectFqn()) // shared by attached calls
                    + " -> " + request.newName() + ".", //$NON-NLS-1$ //$NON-NLS-2$
                    progress -> runPreview(request, action, placed, jobDeadlineNanos, progress));
        }
        finally
        {
            if (started == null)
            {
                SUBMISSION_JOBS.remove(key, placed);
            }
        }
        if (started != null)
        {
            placed.jobId = started.getId();
        }
        return started;
    }

    private String runPreview(PreviewRequest request, IRenameAction action, PreviewSubmission placed,
        long jobDeadlineNanos, BackgroundJobs.ProgressReporter progress) throws BackgroundJobs.MarkedFailure
    {
        SharedRelease cascade = BslIndexBuild.cascadeCall();
        try
        {
            return settleAndPreview(request, action, placed, jobDeadlineNanos, progress, cascade);
        }
        finally
        {
            cascade.creatorHold().run();
        }
    }

    private String settleAndPreview(PreviewRequest request, IRenameAction action, PreviewSubmission placed,
        long jobDeadlineNanos, BackgroundJobs.ProgressReporter progress, SharedRelease cascade)
        throws BackgroundJobs.MarkedFailure
    {
        progress.add("Draining the derived-data pipeline"); //$NON-NLS-1$
        String building = cascadeSettler.settle(request.projectName(), RenameOptions.SETTLE_TIMEOUT_MS);
        if (building != null)
        {
            throw new BackgroundJobs.MarkedFailure(building, null);
        }
        if (!placed.beginHandOff(progress))
        {
            // The job already left RUNNING (its registry deadline, or
            // EDT-MCP stopping), whether or not a later request gave
            // its place back, or a cancel_job was accepted: building
            // the preview now would run after its FAILED or cancelled
            // outcome. That outcome stands, so this failure only stops
            // the work; its text is a fallback.
            throw new BackgroundJobs.MarkedFailure("The rename preview " //$NON-NLS-1$
                + "ended before its computation began. " //$NON-NLS-1$
                + "Nothing was renamed. Start a new preview.", null); //$NON-NLS-1$
        }
        progress.add("Computing the change points in the background; " //$NON-NLS-1$
            + "EDT's UI thread stays free"); //$NON-NLS-1$
        String result = RenameDeadline.runRenameBounded(request.objectFqn(), request.newName(), false,
            previewRenameBoundMs(jobDeadlineNanos, System.nanoTime(), request.timeoutMs()),
            action, Runnables.inOrder(cascade.handOver(), placed::endHandOff));
        if (ToolResult.isErrorPayload(result))
        {
            String errorText = JsonParser.parseString(result).getAsJsonObject()
                .get("error").getAsString(); //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(errorText, null);
        }
        return result;
    }
}
