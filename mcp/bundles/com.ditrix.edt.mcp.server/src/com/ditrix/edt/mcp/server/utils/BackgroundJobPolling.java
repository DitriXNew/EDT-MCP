/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Shared validation and bounded-wait helpers for background-job polling tools. */
public final class BackgroundJobPolling
{
    /** Output key: the background job's id. */
    public static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    private BackgroundJobPolling()
    {
        // Utility class
    }

    /**
     * Reads an optional per-call wait and enforces its transport-safe range.
     *
     * @param params tool arguments
     * @param key wait parameter name
     * @param defaultSeconds value used when the parameter is absent
     * @param maxSeconds largest transport-safe wait
     * @return validated seconds, or {@code null} when the supplied value is invalid
     */
    public static Integer readWaitSeconds(Map<String, String> params, String key,
        int defaultSeconds, int maxSeconds)
    {
        if (params == null || !params.containsKey(key))
        {
            return Integer.valueOf(defaultSeconds);
        }
        try
        {
            return JsonNumbers.extractStrictInt(params, key, defaultSeconds, 0, maxSeconds);
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    /**
     * Builds the canonical actionable error for an invalid polling wait.
     *
     * @param key wait parameter name
     * @param value invalid caller value
     * @param defaultSeconds default per-call wait
     * @param maxSeconds largest transport-safe wait
     * @return error result JSON
     */
    public static String waitSecondsError(String key, String value, int defaultSeconds,
        int maxSeconds)
    {
        return ToolResult.error(key + " must be an integer from 0 to " //$NON-NLS-1$
            + maxSeconds + ", but was '" + asSent(value) + "'. Pass 0 to return immediately, " //$NON-NLS-1$ //$NON-NLS-2$
            + "or omit it to wait up to " + defaultSeconds + " seconds in this call.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /** The value as the client wrote it: a JSON integer arrives here as {@code 60.0}. */
    public static String asSent(String value)
    {
        Long integral = JsonNumbers.parseIntegralLong(value);
        return integral == null ? value : integral.toString();
    }

    /**
     * The wait the calling thread may make: none on the UI thread, where a wait freezes EDT and the job may need
     * that thread to end.
     *
     * @param waitSeconds the validated per-call wait
     * @param onUiThread whether the caller is the UI thread ({@link ProjectLifecycle#onUiThread()})
     * @return {@code waitSeconds}, or 0 on the UI thread
     */
    public static int callerWait(int waitSeconds, boolean onUiThread)
    {
        return onUiThread ? 0 : waitSeconds;
    }

    /**
     * Waits for the job this call started: returns immediately for zero and on the UI thread
     * ({@link #callerWait}), otherwise waits up to the validated per-call budget. A client cancellation of the call ends the wait and cancels the job if its work was not
     * handed over yet ({@link BackgroundJobs#cancelBeforeCommit}): the client never got its id.
     */
    public static JobSnapshot await(BackgroundJobs jobs, String jobId, int waitSeconds)
    {
        return awaitFor(jobs, jobId, waitSeconds, ExecutingToolCall.current(), ProjectLifecycle.onUiThread());
    }

    /** As {@link #await(BackgroundJobs, String, int)} for the given call and thread. Package-visible for tests. */
    static JobSnapshot awaitFor(BackgroundJobs jobs, String jobId, int waitSeconds, ActiveToolCall call,
        boolean onUiThread)
    {
        if (callerWait(waitSeconds, onUiThread) == 0 || call == null)
        {
            return poll(jobs, jobId, waitSeconds, onUiThread);
        }
        ClientCancellation watch = new ClientCancellation(call);
        call.whenSelected(watch);
        JobSnapshot latest;
        try
        {
            latest = jobs.await(jobId, TimeUnit.SECONDS.toMillis(waitSeconds));
        }
        finally
        {
            watch.stopWaiting();
        }
        if (!watch.cancelled())
        {
            return latest;
        }
        BackgroundJobs.CancellationResult result = jobs.cancelBeforeCommit(jobId);
        return result == null ? latest : result.getSnapshot();
    }

    /**
     * The wait of a call that either started its job or attached to an equivalent running one: only the call
     * that started it cancels it on a client cancellation ({@link #await}); an attached call {@link #poll}s.
     */
    public static JobSnapshot await(BackgroundJobs jobs, String jobId, int waitSeconds, boolean startedByThisCall)
    {
        return startedByThisCall ? await(jobs, jobId, waitSeconds) : poll(jobs, jobId, waitSeconds);
    }

    /**
     * Waits for a job the client already holds (get_job_status), by the rule of {@link #callerWait}: a cancellation
     * of this call leaves it alone.
     */
    public static JobSnapshot poll(BackgroundJobs jobs, String jobId, int waitSeconds)
    {
        return poll(jobs, jobId, waitSeconds, ProjectLifecycle.onUiThread());
    }

    /** As {@link #poll(BackgroundJobs, String, int)} for the given thread. Package-visible for tests. */
    static JobSnapshot poll(BackgroundJobs jobs, String jobId, int waitSeconds, boolean onUiThread)
    {
        int wait = callerWait(waitSeconds, onUiThread);
        return wait == 0 ? jobs.get(jobId) : jobs.await(jobId, TimeUnit.SECONDS.toMillis(wait));
    }

    /**
     * Forgets an ended job whose outcome the current call answers with, once that answer is selected as the call's
     * result. A call that ends any other way (a client cancellation above all) sends no such answer, so the record
     * stays for get_job_status.
     *
     * @param jobs the registry of the job
     * @param jobId job identifier
     */
    public static void discardAnswered(BackgroundJobs jobs, String jobId)
    {
        discardAnsweredBy(jobs, jobId, ExecutingToolCall.current());
    }

    /** As {@link #discardAnswered(BackgroundJobs, String)} for the given call. Package-visible for tests. */
    static void discardAnsweredBy(BackgroundJobs jobs, String jobId, ActiveToolCall call)
    {
        if (call == null)
        {
            jobs.discard(jobId);
            return;
        }
        call.whenSelected(() -> {
            if (call.getOutcome() == ActiveToolCall.Outcome.RESULT)
            {
                jobs.discard(jobId);
            }
        });
    }

    /**
     * Wakes the waiting thread when its call is cancelled by the client while it waits. Runs on the selecting
     * thread, so it only interrupts; the job is cancelled on the waiting thread.
     */
    private static final class ClientCancellation implements Runnable
    {
        private final ActiveToolCall call;
        private final Thread waiter = Thread.currentThread();
        private boolean waiting = true;
        private boolean cancelled;

        ClientCancellation(ActiveToolCall call)
        {
            this.call = call;
        }

        @Override
        public void run()
        {
            if (call.getOutcome() != ActiveToolCall.Outcome.CANCELLED)
            {
                return;
            }
            synchronized (this)
            {
                if (waiting)
                {
                    cancelled = true;
                    waiter.interrupt();
                }
            }
        }

        /** Ends the wait; clears the interrupt this watch raised. */
        synchronized void stopWaiting()
        {
            waiting = false;
            if (cancelled)
            {
                Thread.interrupted(); // NOSONAR the interrupt was this watch's own wake-up, not a request to stop
            }
        }

        synchronized boolean cancelled()
        {
            return cancelled;
        }
    }

    /**
     * The error answer of a FAILED job: its error JSON (or its message as one) with the {@code jobId}, marked
     * {@code mutationCommitted} or {@code mutationOutcomeUnknown} when the job's failure carries a marker.
     *
     * @param failed the snapshot of the failed job
     * @return error result JSON
     */
    public static String failedAnswer(JobSnapshot failed)
    {
        String error = failed.getErrorMessage();
        String answer = ToolResult.isErrorPayload(error) ? withJobId(error, failed.getId())
            : ToolResult.error(error).put(KEY_JOB_ID, failed.getId()).toJson();
        if (failed.getErrorMarker() == null)
        {
            return answer;
        }
        return ToolResult.KEY_MUTATION_COMMITTED.equals(failed.getErrorMarker())
            ? MutationMarkers.markErrorAfterMutation(answer) : MutationMarkers.markErrorWithUnknownMutationOutcome(answer);
    }

    private static String withJobId(String errorJson, String jobId)
    {
        try
        {
            JsonObject json = JsonParser.parseString(errorJson).getAsJsonObject();
            json.addProperty(KEY_JOB_ID, jobId);
            return json.toString();
        }
        catch (RuntimeException e)
        {
            return errorJson;
        }
    }
}
