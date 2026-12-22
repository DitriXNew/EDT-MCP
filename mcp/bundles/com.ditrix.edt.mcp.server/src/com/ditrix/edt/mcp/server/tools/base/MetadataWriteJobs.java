// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.WriteJobStage;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/**
 * The background-job mode of a metadata writer (#582): a call that asks to wait for the project to become ready
 * ({@code waitForReadySeconds} > 0), or that its tool runs as a job by default (a confirmed delete, #1080), runs the
 * SAME gated pipeline in a job instead of on the HTTP call.
 * <p>
 * Request validation runs first, on the calling thread, and an invalid request starts nothing. Admission is per
 * project and shared with every other project job (export, external-object build): a second call while one runs is
 * refused - it did not run, and the answer names the job that holds the project so the caller repeats its OWN call
 * after that job ends. At most {@link #MAX_WAITING_WRITE_JOBS} write jobs run at once: each holds a worker of the
 * shared job pool while it waits. The caller then waits up to {@code waitSeconds} (never on the SWT thread, which
 * returns the {@code jobId} at once): a job that ended in time answers inline with exactly the synchronous answer,
 * otherwise the pending JSON with the {@code jobId}, whose {@code get_job_status} result is that same answer later.
 * The worker waits for readiness (cancellable), then runs the writer's gates and pre-flight; a writing call commits
 * ({@code tryCommit}) immediately before the UI hand-off, a preview never commits. Every answer of the pipeline -
 * refusals, the readiness-deadline refusal and an outcome-unknown confirm included - is the job's DONE result; FAILED
 * is only a job-level failure, and its error is the writer's finished JSON answer too.
 */
final class MetadataWriteJobs
{
    /** Output key: the background job's id. */
    static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** Output key: the background job's status on the pending branch. */
    static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** Output key of a refused call: the job that holds the project (not this call's job: this call started none). */
    static final String KEY_BLOCKING_JOB_ID = "blockingJobId"; //$NON-NLS-1$

    /**
     * How many write jobs may run at once. Each holds one worker of the shared job pool (4 workers, shared with
     * exports, builds and revalidations) for up to its readiness deadline, so the rest stays free for them.
     */
    static final int MAX_WAITING_WRITE_JOBS = 2;

    /** The owning-tool names of the write jobs started here, for the {@link #MAX_WAITING_WRITE_JOBS} count. */
    private static final Set<String> WRITER_TOOLS = ConcurrentHashMap.newKeySet();

    private MetadataWriteJobs()
    {
    }

    static String submit(AbstractMetadataWriteTool tool, Map<String, String> requested)
    {
        // The job reads its own copy: the caller's map is not shared with a worker that outlives the call.
        Map<String, String> params = new LinkedHashMap<>(requested);
        String validationError = tool.validateRequest(params);
        if (validationError != null)
        {
            return tool.finishAnswer(params, validationError);
        }
        // #1158: the UI thread never waits - the job needs it for the hand-off. Otherwise validateRequest has
        // already refused an invalid waitSeconds (WriteReadinessWait.waitSecondsInvalidMessage).
        int waitSeconds = tool.callerOnUiThread() ? 0 : requestedWaitSeconds(params);
        String name = tool.getName();
        String projectName = params.get(McpKeys.PROJECT_NAME);
        boolean mutating = tool.mutatingCall(params);
        long budgetMs = tool.jobBudgetMs(params);
        long readyWaitMs = tool.waitForReadyMs(params);
        BackgroundJobs jobs = tool.backgroundJobs();
        String target = tool.jobTarget(params);
        String what = mutating ? "the write" : "the preview"; //$NON-NLS-1$ //$NON-NLS-2$
        String accepted = name + " accepted" + (target == null ? "" : " (" + target + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + (readyWaitMs > 0L ? ": waiting for project '" + projectName + "' to become ready, then " + what + "." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                : ": " + what + " runs in this job."); //$NON-NLS-1$ //$NON-NLS-2$
        AtomicReference<WriteJobStage> stage = new AtomicReference<>(WriteJobStage.NOT_HANDED_OFF);
        BackgroundJobAdmission admission = new BackgroundJobAdmission(jobs, name, accepted, budgetMs,
            timeoutMessages(tool, params, budgetMs));
        try
        {
            Capped capped = startCapped(jobs, name,
                () -> admission.startProject(projectName, null,
                    progress -> run(tool, params, readyWaitMs, mutating, progress, stage)));
            if (capped.limitHolder() != null)
            {
                return tool.finishAnswer(params, limitRefusal(name, capped.limitHolder()));
            }
            BackgroundJobAdmission.Submission submission = capped.submission();
            if (!submission.admitted())
            {
                return tool.finishAnswer(params,
                    busy(name, "project '" + projectName + "' is held by another job", submission.job())); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String jobId = submission.job().getId();
            JobSnapshot latest = admission.await(jobId, waitSeconds);
            if (latest == null)
            {
                return tool.finishAnswer(params, ToolResult.errorWithUnknownMutationOutcome(name
                    + " job " + jobId + " is no longer available. " + McpConstants.OUTCOME_UNKNOWN_NO_TOOL //$NON-NLS-1$ //$NON-NLS-2$
                    + " Inspect the target before retrying.").put(KEY_JOB_ID, jobId).toJson()); //$NON-NLS-1$
            }
            return answer(tool, params, latest, stage.get());
        }
        catch (RejectedExecutionException e)
        {
            return tool.finishAnswer(params, ToolResult.error(String.format(Locale.ROOT,
                McpConstants.EDT_DID_NOT_START, name, PlatformFailures.describe(e)) + " " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson());
        }
    }

    /** The outcome of {@link #startCapped}: the submission, or the running write job that made the cap refuse. */
    record Capped(BackgroundJobAdmission.Submission submission, JobSnapshot limitHolder)
    {
    }

    /**
     * Starts a write job of {@code name} under the shared cap of {@link #MAX_WAITING_WRITE_JOBS} waiting writers and
     * registers {@code name} in that count. Every metadata writer that holds a pool worker while it waits for
     * readiness (the single writers and the batch) goes through here, so together they never take more than the cap.
     *
     * @param jobs the job registry
     * @param name the owning tool
     * @param start starts the job; called only when the cap allows
     * @return the submission, or the holder when the cap is reached (nothing started)
     */
    static Capped startCapped(BackgroundJobs jobs, String name,
        java.util.function.Supplier<BackgroundJobAdmission.Submission> start)
    {
        synchronized (WRITER_TOOLS)
        {
            List<JobSnapshot> writing = runningWriteJobs(jobs);
            if (writing.size() >= MAX_WAITING_WRITE_JOBS)
            {
                return new Capped(null, writing.get(0));
            }
            BackgroundJobAdmission.Submission submission = start.get();
            WRITER_TOOLS.add(name);
            return new Capped(submission, null);
        }
    }

    /** The refusal of a call the waiting-writer cap keeps from starting: nothing ran, the holder is named. */
    static String limitRefusal(String name, JobSnapshot holder)
    {
        return busy(name, "the limit of " + MAX_WAITING_WRITE_JOBS //$NON-NLS-1$
            + " metadata write jobs waiting at once is reached", holder); //$NON-NLS-1$
    }

    /** The validated {@code waitSeconds} (validation refused an invalid one), the default when omitted. */
    private static int requestedWaitSeconds(Map<String, String> params)
    {
        Integer seconds = BackgroundJobPolling.readWaitSeconds(params, WriteReadinessWait.KEY_WAIT_SECONDS,
            WriteReadinessWait.DEFAULT_WAIT_SECONDS, WriteReadinessWait.MAX_WAIT_SECONDS);
        return seconds == null ? WriteReadinessWait.DEFAULT_WAIT_SECONDS : seconds.intValue();
    }

    private static List<JobSnapshot> runningWriteJobs(BackgroundJobs jobs)
    {
        List<JobSnapshot> writing = new ArrayList<>();
        for (JobSnapshot job : jobs.running())
        {
            if (WRITER_TOOLS.contains(job.getOwningTool()))
            {
                writing.add(job);
            }
        }
        return writing;
    }

    /**
     * The refusal of a call that another job keeps from starting: it did not run and started no job. The holder's
     * id is reported as {@link #KEY_BLOCKING_JOB_ID}, never as this call's {@code jobId}: its result is not this
     * call's answer, so the caller repeats its own call after that job ends.
     */
    static String busy(String name, String why, JobSnapshot holder)
    {
        return busyResult(name, why, holder).toJson();
    }

    /** {@link #busy} for a caller that adds its own fields. */
    static ToolResult busyResult(String name, String why, JobSnapshot holder)
    {
        String holderTarget = holder.getProgress().isEmpty() ? holder.getOwningTool()
            : holder.getProgress().get(0).getMessage();
        // A job that has ended but keeps its slot still waits for work it started: get_job_status already shows it
        // as ended, so it cannot be the signal to repeat.
        String repeat = holder.getStatus() == BackgroundJobs.Status.RUNNING
            ? "Repeat this call after that job ends (get_job_status " + holder.getId() + " shows when)." //$NON-NLS-1$ //$NON-NLS-2$
            : "That job has ended its wait, but EDT work it started (UI work, a background job, a process) still " //$NON-NLS-1$
                + "runs and keeps what the job held until it ends; repeat this call later."; //$NON-NLS-1$
        return ToolResult.error(name + " was refused: " + why + " (job " + holder.getId() + ", " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + holderTarget + "). " + McpConstants.NOTHING_RAN + " This request started no job; that job's result " //$NON-NLS-1$ //$NON-NLS-2$
            + "is not the answer to this request. " + repeat) //$NON-NLS-1$
            .put("reason", WriteReadinessWait.REASON_BUSY) //$NON-NLS-1$
            .put(KEY_BLOCKING_JOB_ID, holder.getId());
    }

    /**
     * The answer for a job snapshot: the job's own result when DONE (the synchronous answer, byte for byte), the
     * job-level failure or cancellation, or the pending JSON (the tool's own for {@code stage}, else the shared one).
     */
    static String answer(AbstractMetadataWriteTool tool, Map<String, String> params, JobSnapshot latest,
        WriteJobStage stage)
    {
        String jobId = latest.getId();
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            return tool.finishAnswer(params, BackgroundJobPolling.failedAnswer(latest));
        case CANCELLED:
            return tool.finishAnswer(params, ToolResult.error(tool.getName()
                + " job was cancelled before the write. " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE) //$NON-NLS-1$
                .put(KEY_JOB_ID, jobId).toJson());
        default:
            // The snapshot's commit flag is decided under the lock tryCommit takes; the stage follows it a step later.
            WriteJobStage reached = stage == WriteJobStage.NOT_HANDED_OFF && latest.isCommitted()
                ? WriteJobStage.HANDED_OFF : stage;
            String pending = tool.jobPendingAnswer(params, jobId, latest.getStatus().value(), reached);
            if (pending != null)
            {
                return pending;
            }
            // JSON pending branch (update_database / build_external_objects precedent): success means accepted.
            return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, latest.getStatus().value())
                .put(McpKeys.MESSAGE, tool.getName() + " is running as job " + jobId //$NON-NLS-1$
                    + ": accepted, not finished - nothing is reported changed yet. Poll get_job_status with this " //$NON-NLS-1$
                    + "jobId for the final answer; do not repeat the call while it runs. cancel_job stops it " //$NON-NLS-1$
                    + "before the write.") //$NON-NLS-1$
                .toJson();
        }
    }

    /**
     * The worker: the gated pipeline with the readiness wait, the cancel check and the hand-off commit. A failure
     * that escapes it is published as the writer's finished JSON answer (so a poller sees the same facts as the
     * caller); after the commit it is of unknown outcome, whatever it is (an {@link Error} included).
     */
    private static Object run(AbstractMetadataWriteTool tool, Map<String, String> params, long readyWaitMs,
        boolean mutating, BackgroundJobs.ProgressReporter progress, AtomicReference<WriteJobStage> stage)
        throws BackgroundJobs.MarkedFailure
    {
        AtomicBoolean committed = new AtomicBoolean();
        AbstractMetadataWriteTool.WriteRun run = writeRun(readyWaitMs, mutating, progress, committed, stage,
            tool::jobStageNote);
        try
        {
            return tool.finishAnswer(params, tool.executeGated(params, run));
        }
        catch (RuntimeException | Error e) // NOSONAR before the handoff a VirtualMachineError is rethrown; after it every failure is an unknown-outcome answer
        {
            if (!committed.get())
            {
                if (e instanceof VirtualMachineError)
                {
                    throw (VirtualMachineError)e; // not a reportable outcome; the VM is failing
                }
                throw new BackgroundJobs.MarkedFailure(tool.finishAnswer(params, ToolResult.error(tool.getName()
                    + " failed before the write was handed to EDT: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                    + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson()), null);
            }
            Log.error(tool.getName() + " job failed after the write was handed to EDT", e); //$NON-NLS-1$
            throw new BackgroundJobs.MarkedFailure(tool.finishAnswer(params,
                ToolResult.errorWithUnknownMutationOutcome(tool.getName()
                    + " failed after the write was handed to EDT: " + PlatformFailures.describe(e) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                    + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the target before retrying.").toJson()), //$NON-NLS-1$
                ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
        }
    }

    /**
     * The job's drive of the gated pipeline. Cancelled: a cancellation won, or the job budget ran out. Before the
     * hand-off a writing call commits ({@code tryCommit}, recorded in {@code committed}) and proceeds only when that
     * won; a preview never commits and proceeds unless cancelled. A bounded hand-off retains the job's slot (and so
     * its project reservation) until the UI work really ends. Package-visible for tests.
     */
    static AbstractMetadataWriteTool.WriteRun writeRun(long readyWaitMs, boolean mutating,
        BackgroundJobs.ProgressReporter progress, AtomicBoolean committed)
    {
        return writeRun(readyWaitMs, mutating, progress, committed,
            new AtomicReference<>(WriteJobStage.NOT_HANDED_OFF), reached -> null);
    }

    /**
     * {@link #writeRun(long, boolean, BackgroundJobs.ProgressReporter, AtomicBoolean)} that also tracks where a
     * writing call stands in {@code stage} - handed off on the winning {@code tryCommit}, then committed or not
     * when its UI-thread work ends - recording each stage's {@code notes} line as progress.
     */
    static AbstractMetadataWriteTool.WriteRun writeRun(long readyWaitMs, boolean mutating,
        BackgroundJobs.ProgressReporter progress, AtomicBoolean committed, AtomicReference<WriteJobStage> stage,
        Function<WriteJobStage, String> notes)
    {
        BooleanSupplier cancelled = () -> progress.isCancellationRequested() || progress.remainingMillis() <= 0L;
        return new AbstractMetadataWriteTool.WriteRun(readyWaitMs, () -> {
            if (!mutating)
            {
                return !cancelled.getAsBoolean(); // a preview never commits: abandonable throughout
            }
            boolean go = progress.tryCommit();
            committed.set(go);
            if (go)
            {
                progress.add("Project ready; the write was handed to EDT."); //$NON-NLS-1$
                reach(stage, WriteJobStage.HANDED_OFF, notes, progress);
            }
            return go;
        }, cancelled, progress::retainSlot, null, false, scope -> {
            if (mutating && committed.get())
            {
                reach(stage, scope.hasRecordedWrite() ? WriteJobStage.COMMITTED : WriteJobStage.NOT_COMMITTED,
                    notes, progress);
            }
        });
    }

    private static void reach(AtomicReference<WriteJobStage> stage, WriteJobStage reached,
        Function<WriteJobStage, String> notes, BackgroundJobs.ProgressReporter progress)
    {
        stage.set(reached);
        String note = notes.apply(reached);
        if (note != null)
        {
            progress.add(note);
        }
    }

    /** The deadline answers: before the commit the writer's finished refusal (nothing ran), after it a note. */
    private static TimeoutMessages timeoutMessages(AbstractMetadataWriteTool tool, Map<String, String> params,
        long budgetMs)
    {
        String name = tool.getName();
        String budget = budgetMs / 1000L + " s"; //$NON-NLS-1$
        return new TimeoutMessages(tool.finishAnswer(params, ToolResult.error(String.format(Locale.ROOT,
            McpConstants.EDT_DID_NOT_START, name, "the job budget of " + budget + " expired before the write") //$NON-NLS-1$ //$NON-NLS-2$
            + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson()), //$NON-NLS-1$
            "The job budget of " + budget + " expired after the write was handed to EDT; the job reports its " //$NON-NLS-1$ //$NON-NLS-2$
                + "outcome when the write ends. Poll get_job_status; do not repeat the call."); //$NON-NLS-1$
    }
}
