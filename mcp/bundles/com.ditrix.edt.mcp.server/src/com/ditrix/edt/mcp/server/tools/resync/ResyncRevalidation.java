/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.CleanProjectJobs;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Runs the optional clean after the export barrier and interprets its envelope. */
public final class ResyncRevalidation
{
    /** Result key: why the revalidation is not reported as finished. */
    public static final String KEY_REVALIDATE_WARNING = "revalidateWarning"; //$NON-NLS-1$

    /** Result key: {@code running} while the revalidation clean continues as a job. */
    public static final String KEY_REVALIDATE_STATUS = "revalidateStatus"; //$NON-NLS-1$

    private ResyncRevalidation()
    {
    }

    /**
     * Runs the optional post-export revalidation and folds its warning into the result.
     * <p>
     * Deliberately here rather than in {@code executeOnUiThread}: {@code revalidate=true} asks for
     * a rebuild THAT SEES THE EXPORT, and inside the UI-thread body the export is still queued. A
     * local wait there would not do either - it would block the UI thread on EDT's own pipeline,
     * which is the deadlock this whole barrier is arranged to avoid. Running after the barrier
     * costs no second wait: the barrier has already done the waiting there was to do.
     * <p>
     * It is SKIPPED when the barrier could not observe the export at all. That state means the
     * bytes are UNKNOWN, not known-stale - but a rebuild is only worth running on bytes known to
     * be current, so running anyway could reproduce the defect this move fixes, with a different
     * cause and no way to tell afterwards.
     *
     * @param params the tool parameters
     * @param result the JSON produced so far
     * @param drainEstablished whether the export was observed to finish
     * @param revalidator starts the clean and answers with {@code clean_project}'s own envelope, pending included
     * @return the result, with {@code revalidateWarning} added when the revalidation reported one
     *     or was skipped, and {@code jobId} + {@code revalidateStatus: running} while the clean job runs on
     */
    public static String revalidateAfterExport(Map<String, String> params, String result,
        boolean drainEstablished, UnaryOperator<String> revalidator)
    {
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty()
            || !JsonUtils.extractBooleanArgument(params, ResyncFields.KEY_REVALIDATE, false))
        {
            return result;
        }
        if (!drainEstablished)
        {
            return withRevalidateWarning(result, "Revalidation was skipped: the export to disk " //$NON-NLS-1$
                + "could not be confirmed, and a rebuild started from unconfirmed bytes could " //$NON-NLS-1$
                + "report on a stale state. Re-run resync_to_disk with revalidate=true once the " //$NON-NLS-1$
                + "project reports ready."); //$NON-NLS-1$
        }
        // Reached only on a SUCCESS envelope (the base class does not call this otherwise), and a
        // failed export answers with an error - so "the export succeeded" is already established.
        AtomicReference<String> answer = new AtomicReference<>();
        String warning = runOptionalRevalidation(projectName, true, true, name -> {
            String clean = revalidator.apply(name);
            answer.set(clean);
            return clean;
        });
        String jobId = runningJobId(answer.get());
        return warning == null && jobId == null ? result : withRevalidation(result, warning, jobId);
    }

    /**
     * @param cleanResultJson the answer of {@code clean_project}
     * @return the id of the clean job that is still running, or {@code null} when the answer is not pending
     */
    private static String runningJobId(String cleanResultJson)
    {
        if (cleanResultJson == null || cleanResultJson.isEmpty())
        {
            return null;
        }
        try
        {
            JsonElement element = JsonParser.parseString(cleanResultJson);
            if (!element.isJsonObject())
            {
                return null;
            }
            JsonObject obj = element.getAsJsonObject();
            JsonElement id = obj.get(CleanProjectJobs.KEY_JOB_ID);
            return !failed(obj.get("success")) && running(obj) && id != null && id.isJsonPrimitive() //$NON-NLS-1$
                ? id.getAsString() : null;
        }
        catch (RuntimeException e) // NOSONAR not an envelope: no running job to name
        {
            return null;
        }
    }

    /**
     * Adds {@code revalidateWarning} to a result, leaving it untouched when it cannot be parsed.
     *
     * @param result the JSON produced so far
     * @param warning the warning to attach
     * @return the result with the warning attached
     */
    private static String withRevalidateWarning(String result, String warning)
    {
        return withRevalidation(result, warning, null);
    }

    /** Adds the warning and, while the clean job runs on, its {@code jobId} and {@code revalidateStatus}. */
    private static String withRevalidation(String result, String warning, String jobId)
    {
        try
        {
            JsonObject json = JsonParser.parseString(result).getAsJsonObject();
            if (warning != null)
            {
                json.addProperty(KEY_REVALIDATE_WARNING, warning);
            }
            if (jobId != null)
            {
                json.addProperty(CleanProjectJobs.KEY_JOB_ID, jobId);
                json.addProperty(KEY_REVALIDATE_STATUS, "running"); //$NON-NLS-1$
            }
            return GsonProvider.get().toJson(json);
        }
        catch (RuntimeException e)
        {
            Log.error("Could not attach a revalidation warning", e); //$NON-NLS-1$
            return result;
        }
    }

    /**
     * Step 6 (optional, best-effort): refresh stale validation markers. Only runs when a
     * revalidation was requested AND the export actually succeeded - a failed export must
     * not then trigger a full clean build. Any failure is swallowed (logged) and surfaced
     * as the returned warning. The revalidation delegate is injected ({@code ResyncToDiskTool.revalidator()} in
     * production), so the reporting contract can be tested without a live workspace.
     *
     * @param projectName the project to revalidate
     * @param revalidate whether revalidation was requested
     * @param exported whether the export succeeded
     * @param revalidator the delegate that revalidates and returns a tool result envelope
     * @return the warning message when revalidation failed or was reported as failed, else {@code null}
     */
    public static String runOptionalRevalidation(String projectName, boolean revalidate, boolean exported,
        UnaryOperator<String> revalidator)
    {
        if (revalidate && exported)
        {
            try
            {
                // clean_project REPORTS most failures instead of throwing (a missed clean-build
                // deadline, a project that went missing/closed). Ignoring the returned envelope
                // would let resync_to_disk claim success while EDT is still mid-rebuild.
                return revalidateWarningFrom(revalidator.apply(projectName));
            }
            catch (Exception e)
            {
                Log.error("Error revalidating after resync_to_disk: " + projectName, e); //$NON-NLS-1$
                return AbstractMetadataWriteTool.unwrapCauseMessage(e);
            }
        }
        return null;
    }

    /**
     * Extracts the warning to surface from a {@code clean_project} result envelope.
     *
     * <p>Uses the same error rule as the protocol layer: ONLY an explicit {@code success == false}
     * boolean marks an error payload, so a successful result that happens to carry an
     * {@code error}-named field is not mistaken for a failure.
     *
     * @param cleanResultJson the JSON returned by {@code clean_project}
     * @return the message to report as {@code revalidateWarning}, or {@code null} when the
     *     revalidation succeeded (or the payload is not a readable envelope)
     */
    public static String revalidateWarningFrom(String cleanResultJson)
    {
        if (cleanResultJson == null || cleanResultJson.isEmpty())
        {
            return null;
        }
        try
        {
            JsonElement element = JsonParser.parseString(cleanResultJson);
            if (!element.isJsonObject())
            {
                return null;
            }
            return warning(element.getAsJsonObject());
        }
        catch (Exception e)
        {
            Log.error("Could not read the revalidation result envelope", e); //$NON-NLS-1$
            return null;
        }
    }

    private static String warning(JsonObject obj)
    {
        boolean isError = failed(obj.get("success")); //$NON-NLS-1$
        if (!isError && running(obj))
        {
            // A pending clean_project job answers success:true; the revalidation has NOT finished.
            return "Revalidation after resync is still running" //$NON-NLS-1$
                + (obj.has(CleanProjectJobs.KEY_JOB_ID) ? " as clean_project job " //$NON-NLS-1$
                    + obj.get(CleanProjectJobs.KEY_JOB_ID).getAsString() : "") //$NON-NLS-1$
                + ": poll get_job_status with that jobId for its result. What resync_to_disk wrote is already " //$NON-NLS-1$
                + "on disk and stays there: neither the clean nor cancel_job undoes it, and cancel_job stops the " //$NON-NLS-1$
                + "clean only before its first CLEAN_BUILD."; //$NON-NLS-1$
        }
        if (!isError)
        {
            return null;
        }
        JsonElement error = obj.get("error"); //$NON-NLS-1$
        if (error != null && error.isJsonPrimitive())
        {
            return "Revalidation after resync did not complete: " + error.getAsString(); //$NON-NLS-1$
        }
        return "Revalidation after resync did not complete."; //$NON-NLS-1$
    }

    private static boolean running(JsonObject obj)
    {
        JsonElement status = obj.get(CleanProjectJobs.KEY_STATUS);
        return status != null && status.isJsonPrimitive() && "running".equals(status.getAsString()); //$NON-NLS-1$
    }

    private static boolean failed(JsonElement success)
    {
        return success != null && success.isJsonPrimitive()
            && success.getAsJsonPrimitive().isBoolean() && !success.getAsBoolean();
    }
}
