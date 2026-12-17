/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.concurrent.TimeUnit;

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

    /** Returns immediately for zero, otherwise waits up to the validated per-call budget. */
    public static JobSnapshot await(BackgroundJobs jobs, String jobId, int waitSeconds)
    {
        return waitSeconds == 0 ? jobs.get(jobId)
            : jobs.await(jobId, TimeUnit.SECONDS.toMillis(waitSeconds));
    }

    /**
     * The error answer of a FAILED job: its error JSON (or its message as one) with the {@code jobId}, marked
     * {@code mutationOutcomeUnknown} when the job's failure carries a marker.
     *
     * @param failed the snapshot of the failed job
     * @return error result JSON
     */
    public static String failedAnswer(JobSnapshot failed)
    {
        String error = failed.getErrorMessage();
        String answer = ToolResult.isErrorPayload(error) ? withJobId(error, failed.getId())
            : ToolResult.error(error).put(KEY_JOB_ID, failed.getId()).toJson();
        return failed.getErrorMarker() == null ? answer : MutationMarkers.markErrorWithUnknownMutationOutcome(answer);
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
