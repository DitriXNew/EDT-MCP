// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.SecretScrubber;
import com.ditrix.edt.mcp.server.utils.WorkHold;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/**
 * Runs one tool operation as a background job (#1080). A job that ends within {@code waitSeconds} answers the tool's
 * own text unchanged; otherwise the call answers the running job and {@code get_job_status} delivers that text, its
 * mutation marker included.
 * <p>
 * {@link Steps#commit} is the point of no return: {@code cancel_job} and the job budget win only before it. The tool
 * keeps what is its own: the checks and the consent, what the job holds, and the operation.
 */
public final class OperationJob
{
    /** The per-call wait parameter. */
    public static final String KEY_WAIT_SECONDS = WriteReadinessWait.KEY_WAIT_SECONDS;

    /** Output key: {@code running} while the job runs; a finished answer has no such key. */
    public static final String KEY_STATUS = MetadataWriteJobs.KEY_STATUS;

    /** Output key of a busy refusal: the job to wait for, never the caller's own {@code jobId}. */
    public static final String KEY_BLOCKING_JOB_ID = MetadataWriteJobs.KEY_BLOCKING_JOB_ID;

    /** The clause of a tool's description that says it may answer a job. */
    public static final String DESCRIPTION = "Runs in background: an unfinished call returns a jobId - poll " //$NON-NLS-1$
        + "get_job_status, do not call again. "; //$NON-NLS-1$

    /** The job budget of an operation whose own steps are bounded: it covers the queue and the checks. */
    public static final long DEFAULT_BUDGET_MS = TimeUnit.MINUTES.toMillis(10);

    private static final int DEFAULT_WAIT_SECONDS = WriteReadinessWait.DEFAULT_WAIT_SECONDS;

    private static final int MAX_WAIT_SECONDS = WriteReadinessWait.MAX_WAIT_SECONDS;

    private OperationJob()
    {
    }

    /** The operation, run on a background worker. */
    @FunctionalInterface
    public interface Work
    {
        /**
         * @param steps the job's handshake and progress
         * @return the tool's answer; {@code null} only when {@link Steps#commit} declined: the job is settled then
         */
        String run(Steps steps);
    }

    /**
     * What a job holds until its EDT work has ended; a job over any part of it is refused meanwhile.
     *
     * @param what the held thing as a refusal names it, e.g. {@code project 'X'}
     * @param target held against this tool only, or {@code null}
     * @param use what the job does with the projects
     * @param projects held against the jobs of every tool that {@code use} excludes
     */
    public record Hold(String what, Object target, ProjectUse use, Set<String> projects)
    {
        /** Nothing: such jobs never exclude each other. */
        public static final Hold NOTHING = new Hold("", null, ProjectUse.EXCLUSIVE, Set.of()); //$NON-NLS-1$

        /** The project, against every other project job. */
        public static Hold project(String projectName)
        {
            return project(ProjectUse.EXCLUSIVE, projectName);
        }

        /** The project, against the jobs that {@code use} excludes. */
        public static Hold project(ProjectUse use, String projectName)
        {
            return new Hold("project '" + projectName + "'", null, use, Set.of(projectName)); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * What one call says about its job.
     *
     * @param tool the owning tool
     * @param operation the operation as a noun phrase, e.g. {@code the creation of project 'X'}
     * @param inspect the sentence that names where the outcome shows; {@code null} for an operation that only reads
     * @param budgetMs the job budget, queue time included; it ends the job only before the commit
     * @param hold what the job holds
     * @param identity the call's identifying fields, put on every answer built here
     */
    public record Call(String tool, String operation, String inspect, long budgetMs, Hold hold,
        Map<String, Object> identity)
    {
    }

    /** The running operation's handle on its job. */
    public static final class Steps
    {
        private final ProgressReporter progress;

        private final WorkHold hold;

        private volatile boolean committed;

        Steps(ProgressReporter progress, WorkHold hold)
        {
            this.progress = progress;
            this.hold = hold;
        }

        /**
         * Commits the job right before its first change, in one step with {@code cancel_job} and the budget.
         *
         * @param state what runs now
         * @return {@code false} when one of them won: nothing may be changed
         */
        public boolean commit(String state)
        {
            if (!committed && !progress.tryCommit())
            {
                return false;
            }
            committed = true;
            reached(state);
            return true;
        }

        /**
         * For a tool that marks only what it knows: its unmarked error after the commit has an unknown outcome.
         *
         * @param answer the tool's answer
         * @return the answer, marked when it needs to be
         */
        public String markUnproven(String answer)
        {
            return committed ? MutationMarkers.markErrorWithUnknownMutationOutcome(answer) : answer;
        }

        /** Records what has happened and what runs now. */
        public void reached(String state)
        {
            progress.add(state);
        }

        /** @return whether a cancellation was accepted before the commit */
        public boolean cancelled()
        {
            return progress.isCancellationRequested();
        }

        /** @return what is left of the job budget */
        public long remainingMillis()
        {
            return progress.remainingMillis();
        }

        /**
         * Keeps the hold until the returned callback runs: for work that outlives a bounded wait and is no Eclipse job
         * ({@link WorkHold} covers those).
         */
        public Runnable retainSlot()
        {
            return hold.retain();
        }

        /**
         * Hands in the report of a stopped operation ({@link ProgressReporter#cancellationResult}). Work that never
         * commits calls it before it returns, so a cancellation answers what the work had found.
         */
        public void cancellationResult(String report)
        {
            progress.cancellationResult(report);
        }
    }

    /** No job was started; carries the call's answer. */
    public static final class Refused extends RejectedExecutionException
    {
        private static final long serialVersionUID = 1L;

        Refused(String answer)
        {
            super(answer);
        }

        /** @return the error JSON */
        public String answer()
        {
            return getMessage();
        }
    }

    /** Adds the wait parameter to a tool's input schema. */
    public static JsonSchemaBuilder waitProperty(JsonSchemaBuilder schema)
    {
        return schema.integerProperty(KEY_WAIT_SECONDS, "Seconds this call waits before returning the job; default " //$NON-NLS-1$
            + DEFAULT_WAIT_SECONDS + ", integer 0.." + MAX_WAIT_SECONDS //$NON-NLS-1$
            + "; expiry does not cancel the operation", 0, MAX_WAIT_SECONDS); //$NON-NLS-1$
    }

    /** Adds the running answer's fields to a tool's output schema. */
    public static JsonSchemaBuilder jobProperties(JsonSchemaBuilder schema)
    {
        return schema
            .stringProperty(BackgroundJobPolling.KEY_JOB_ID,
                "Only while the job runs: pass it to get_job_status for the final answer") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "'running' while the job runs; absent from the final answer"); //$NON-NLS-1$
    }

    /** @return the validated wait, or {@code null} when the value is invalid ({@link #waitSecondsError}) */
    public static Integer readWaitSeconds(Map<String, String> params)
    {
        return BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
    }

    /** @return the error of an invalid wait */
    public static String waitSecondsError(Map<String, String> params)
    {
        return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
            DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
    }

    /**
     * The refusal of a call whose {@link Hold} another job has, or {@code null}: asked before the checks and the
     * consent, so they never read what that job is changing and nobody confirms a write that cannot start.
     */
    public static String busyRefusal(BackgroundJobs jobs, Call call)
    {
        JobSnapshot holder = admission(jobs, call).activeJob(call.hold().target(), call.hold().use(),
            call.hold().projects());
        return holder == null ? null : busy(call, holder);
    }

    /** {@link #run(BackgroundJobs, Call, int, CancellationCapability, Work, Function)} with the JSON running answer. */
    public static String run(BackgroundJobs jobs, Call call, int waitSeconds, Work work)
    {
        return run(jobs, call, waitSeconds, null, work, job -> running(call, job));
    }

    /**
     * Starts the operation and waits up to {@code waitSeconds} for it.
     *
     * @param cancellation how a committed operation is stopped, or {@code null} when it cannot be
     * @param pending renders the running job
     * @return the tool's answer, the running job or a refusal
     */
    public static String run(BackgroundJobs jobs, Call call, int waitSeconds, CancellationCapability cancellation,
        Work work, Function<JobSnapshot, String> pending)
    {
        try
        {
            return await(jobs, call, start(jobs, call, cancellation, work).getId(), waitSeconds, pending);
        }
        catch (Refused e)
        {
            return e.answer();
        }
    }

    /**
     * Starts the operation; {@link #await} gives the call's answer.
     *
     * @return the started job
     * @throws Refused when another job has the hold or the registry takes no job
     */
    public static JobSnapshot start(BackgroundJobs jobs, Call call, Work work)
    {
        return start(jobs, call, null, work);
    }

    private static JobSnapshot start(BackgroundJobs jobs, Call call, CancellationCapability cancellation, Work work)
    {
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = admission(jobs, call).start(call.hold().target(), call.hold().use(), call.hold().projects(),
                cancellation, progress -> {
                    try (WorkHold hold = WorkHold.enter(progress.retainSlot()))
                    {
                        return settle(call, new Steps(progress, hold), work);
                    }
                });
        }
        catch (RejectedExecutionException e)
        {
            throw new Refused(notStarted(call, PlatformFailures.describe(e)));
        }
        if (!submission.admitted())
        {
            throw new Refused(busy(call, submission.job()));
        }
        jobs.uncommittedCancellationAnswer(submission.job().getId(), cancelled(call));
        return submission.job();
    }

    /** Waits up to {@code waitSeconds} for a job this call started; never on the UI thread, which the job needs. */
    public static String await(BackgroundJobs jobs, Call call, String jobId, int waitSeconds)
    {
        return await(jobs, call, jobId, waitSeconds, job -> running(call, job));
    }

    private static String await(BackgroundJobs jobs, Call call, String jobId, int waitSeconds,
        Function<JobSnapshot, String> pending)
    {
        return await(jobs, call, jobId, waitSeconds, pending, ProjectLifecycle.onUiThread());
    }

    /** Package-visible for tests: a caller on the UI thread gets the running job at once. */
    static String await(BackgroundJobs jobs, Call call, String jobId, int waitSeconds,
        Function<JobSnapshot, String> pending, boolean onUiThread)
    {
        return render(call, BackgroundJobPolling.await(jobs, jobId, onUiThread ? 0 : waitSeconds), pending);
    }

    private static BackgroundJobAdmission admission(BackgroundJobs jobs, Call call)
    {
        String budget = "the job budget of " + call.budgetMs() / 1000L + " s ran out "; //$NON-NLS-1$ //$NON-NLS-2$
        return new BackgroundJobAdmission(jobs, call.tool(), call.operation(), accepted(call), call.budgetMs(),
            new TimeoutMessages(notStarted(call, budget + "before the first change"), //$NON-NLS-1$
                budget + "after the first change; the job reports its outcome when it ends. Do not call " //$NON-NLS-1$
                    + call.tool() + " again meanwhile.")); //$NON-NLS-1$
    }

    /** An error answer fails the job with its own marker; what escapes after the commit has an unknown outcome. */
    private static String settle(Call call, Steps steps, Work work) throws MarkedFailure
    {
        String answer;
        try
        {
            answer = work.run(steps);
        }
        catch (RuntimeException | Error e) // NOSONAR a change that began must answer with its outcome, whatever ended it
        {
            if (!steps.committed && e instanceof VirtualMachineError)
            {
                throw e;
            }
            // The types only, in the log too: a message may carry a credential of the call.
            Log.error(call.tool() + ": " + call.operation() + " failed", SecretScrubber.withoutMessages(e)); //$NON-NLS-1$ //$NON-NLS-2$
            answer = failed(call, steps, "it failed (" + e.getClass().getSimpleName() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (answer == null)
        {
            answer = failed(call, steps, "it ended without an answer"); //$NON-NLS-1$
        }
        if (ToolResult.isErrorPayload(answer))
        {
            throw new MarkedFailure(answer, MutationMarkers.markerOf(answer));
        }
        return answer;
    }

    private static String failed(Call call, Steps steps, String why)
    {
        return steps.committed ? unknownOutcome(call, "After " + call.operation() + " began, " + why + ".") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : notStarted(call, why);
    }

    /** {@link #render(Call, JobSnapshot, Function)} with the JSON running answer; package-visible for tests. */
    static String render(Call call, JobSnapshot latest)
    {
        return render(call, latest, job -> running(call, job));
    }

    private static String render(Call call, JobSnapshot latest, Function<JobSnapshot, String> pending)
    {
        if (latest == null)
        {
            String lost = "The record of the job of " + call.operation() + " is gone."; //$NON-NLS-1$ //$NON-NLS-2$
            return call.inspect() != null ? unknownOutcome(call, lost)
                : error(call, lost + " It changed nothing; call " + call.tool() + " again."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return switch (latest.getStatus())
        {
            case DONE -> String.valueOf(latest.getResult());
            // The tool's own error, with its marker in it; anything else is the registry's text.
            case FAILED -> ToolResult.isErrorPayload(latest.getErrorMessage()) ? latest.getErrorMessage()
                : BackgroundJobPolling.failedAnswer(latest);
            case CANCELLED -> cancelledAnswer(call, latest);
            case RUNNING -> pending.apply(latest);
        };
    }

    /** A cancelled job's own report, else what its cancellation means for the change it may have begun. */
    private static String cancelledAnswer(Call call, JobSnapshot latest)
    {
        if (latest.getResult() instanceof String report)
        {
            return report;
        }
        return latest.isCommitted()
            ? unknownOutcome(call, "After " + call.operation() + " began, it was cancelled.") //$NON-NLS-1$ //$NON-NLS-2$
            : cancelled(call);
    }

    private static String running(Call call, JobSnapshot job)
    {
        List<ProgressEntry> progress = job.getProgress();
        String stage = progress.isEmpty() ? accepted(call) : progress.get(progress.size() - 1).getMessage();
        return identified(call, ToolResult.success().put(BackgroundJobPolling.KEY_JOB_ID, job.getId())
            .put(KEY_STATUS, job.getStatus().value()))
                .put(McpKeys.MESSAGE, stage + " Poll get_job_status with this jobId for the final answer; do not " //$NON-NLS-1$
                    + "call " + call.tool() + " again meanwhile. " //$NON-NLS-1$ //$NON-NLS-2$
                    + cancelHint(call, job))
                .toJson();
    }

    /** What cancel_job can still do for a running job, and how to inspect a lost one that may have changed things. */
    private static String cancelHint(Call call, JobSnapshot job)
    {
        if (call.inspect() == null)
        {
            return "cancel_job can stop it: it changes nothing."; //$NON-NLS-1$
        }
        return "cancel_job stops the job only before its first change" //$NON-NLS-1$
            + (job.isCommitted() ? ", which has begun. " : ". ") //$NON-NLS-1$ //$NON-NLS-2$
            + "If the job is lost: " + call.inspect(); //$NON-NLS-1$
    }

    private static String busy(Call call, JobSnapshot holder)
    {
        return identified(call, busy(call.tool(), call.hold().what(), holder)).toJson();
    }

    /** The refusal of a call that must not run beside {@code holder}, which holds {@code what}. */
    public static ToolResult busy(String tool, String what, JobSnapshot holder)
    {
        return MetadataWriteJobs.busyResult(tool, what + " is held by another job", holder); //$NON-NLS-1$
    }

    private static String accepted(Call call)
    {
        return "Accepted: " + call.operation() + (call.inspect() == null ? "." : ". Nothing is changed yet."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String cancelled(Call call)
    {
        return notStarted(call, "it was cancelled before the first change"); //$NON-NLS-1$
    }

    private static String notStarted(Call call, String why)
    {
        return error(call, String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, call.operation(), why) + " " //$NON-NLS-1$
            + McpConstants.NOTHING_RAN_RETRY_IS_SAFE);
    }

    private static String error(Call call, String message)
    {
        return identified(call, ToolResult.error(message)).toJson();
    }

    private static String unknownOutcome(Call call, String what)
    {
        return identified(call, ToolResult.errorWithUnknownMutationOutcome(what + " " //$NON-NLS-1$
            + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " " + call.inspect())).toJson(); //$NON-NLS-1$
    }

    private static ToolResult identified(Call call, ToolResult answer)
    {
        call.identity().forEach(answer::put);
        return answer;
    }
}
