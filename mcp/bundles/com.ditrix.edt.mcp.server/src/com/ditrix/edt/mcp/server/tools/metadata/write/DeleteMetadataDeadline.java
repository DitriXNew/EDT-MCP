/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DEFAULT_DELETE_TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.KEY_TIMEOUT;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.MAX_DELETE_TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.MIN_DELETE_TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.TOOL_NAME;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;

/** Resolves delete time limits and explains whether a timed-out operation can still change the model. */
public final class DeleteMetadataDeadline
{
    private DeleteMetadataDeadline() {}

    /**
     * Resolves the UI-thread delete bound for this call: the explicit {@code timeout} argument when
     * given, otherwise the configured per-tool default, clamped to the accepted range.
     *
     * @param params the raw tool arguments
     * @return the bound in milliseconds
     */
    public static long resolveDeleteTimeoutMs(Map<String, String> params)
    {
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(TOOL_NAME, KEY_TIMEOUT, DEFAULT_DELETE_TIMEOUT_SECONDS);
        int seconds = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, configuredDefault);
        return clampTimeoutSeconds(seconds) * 1000L;
    }

    /**
     * Clamps a delete bound to the range chosen for a non-preemptible cascade.
     *
     * @param seconds the requested bound in seconds
     * @return the accepted bound in seconds
     */
    public static int clampTimeoutSeconds(int seconds)
    {
        if (seconds < MIN_DELETE_TIMEOUT_SECONDS)
        {
            return MIN_DELETE_TIMEOUT_SECONDS;
        }
        return Math.min(seconds, MAX_DELETE_TIMEOUT_SECONDS);
    }

    /**
     * Translates every non-completed bounded outcome without requiring a live workbench.
     * <p>
     * Distinguishes a queued
     * delete our cancellation kept from starting and UI work that may still finish after the caller
     * stopped waiting.
     *
     * @param fqn the requested delete target
     * @param confirm whether this call could mutate the model
     * @param timeoutMs the configured caller-side bound
     * @param outcome the bounded-job outcome
     * @return the actionable error JSON
     */
    public static String boundedOutcomeError(String fqn, boolean confirm, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        String target = fqn == null || fqn.isEmpty() ? "<missing fqn>" : fqn; //$NON-NLS-1$
        return boundedOutcomeError("'" + target + "'", "call get_metadata_details on '" + target //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "'; for a top-level target, also call get_metadata_objects for its metadata type.", //$NON-NLS-1$
            confirm, timeoutMs, outcome);
    }

    /** {@link #boundedOutcomeError(String, boolean, long, BoundedJob.Outcome)} of an {@code operations} batch. */
    public static String batchBoundedOutcomeError(boolean confirm, long timeoutMs, BoundedJob.Outcome outcome)
    {
        return boundedOutcomeError("the operations batch", "read back every target of the batch with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and inspect Form.form.", confirm, timeoutMs, outcome); //$NON-NLS-1$
    }

    private static String boundedOutcomeError(String subject, String inspect, boolean confirm, long timeoutMs,
        BoundedJob.Outcome outcome)
    {
        long seconds = Math.max(1L, Math.round(timeoutMs / 1000.0));
        switch (outcome)
        {
        case TIMED_OUT:
            return inFlightBoundError("Deleting " + subject + " did not finish within " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                + secondsSuffix(seconds) + ".", inspect, confirm, seconds); //$NON-NLS-1$
        case TIMED_OUT_BEFORE_START:
            return ToolResult.error("Deleting " + subject + " did not START within " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                + secondsSuffix(seconds) + ": the deadline elapsed while its UI-thread work was " //$NON-NLS-1$
                + "still queued, and cancelling it kept it from starting. NOTHING was deleted and " //$NON-NLS-1$
                + "the model is untouched - no check or cleanup is needed. Retry when EDT's job " //$NON-NLS-1$
                + "scheduler is less busy, or " + largerTimeoutAdvice(seconds)).toJson(); //$NON-NLS-1$
        case INTERRUPTED:
            return inFlightBoundError("Waiting for the deletion of " + subject //$NON-NLS-1$
                + " was interrupted after " + seconds + secondsSuffix(seconds) + ".", //$NON-NLS-1$ //$NON-NLS-2$
                inspect, confirm, seconds);
        case NOT_RUN:
            return ToolResult.error("The delete request for " + subject + " was cancelled before " //$NON-NLS-1$ //$NON-NLS-2$
                + "its UI-thread work started, so NOTHING was deleted and the model is untouched - " //$NON-NLS-1$
                + "no check or cleanup is needed. Retry; if it keeps happening, EDT is shutting " //$NON-NLS-1$
                + "down or another operation is cancelling background jobs.").toJson(); //$NON-NLS-1$
        case COMPLETED:
        default:
            return ToolResult.error("The deletion of " + subject + " ended in an unrecognised " //$NON-NLS-1$ //$NON-NLS-2$
                + "bounded state (" + outcome + "). Before retrying, " + inspect).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A running preview is harmless; a running confirmed delete must be treated as possibly applied. */
    private static String inFlightBoundError(String prefix, String inspect, boolean confirm, long seconds)
    {
        if (!confirm)
        {
            return ToolResult.error(prefix + " This was a PREVIEW (confirm=false), which never " //$NON-NLS-1$
                + "writes: nothing was deleted and the model is unchanged. EDT may still finish " //$NON-NLS-1$
                + "computing the preview, but it cannot apply the deletion. Retry later, or " //$NON-NLS-1$
                + largerTimeoutAdvice(seconds)).toJson();
        }
        // The caller adds uncertainty only from its admission record; this formatter supplies recovery advice.
        return ToolResult.error(prefix + " Before retrying, " + inspect + " " //$NON-NLS-1$ //$NON-NLS-2$
            + largerTimeoutAdvice(seconds)).toJson();
    }

    /** Grammar helper for error messages that name the configured bound. */
    private static String secondsSuffix(long seconds)
    {
        return seconds == 1L ? " second" : " seconds"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The actionable lever, without recommending a value above the accepted maximum. */
    private static String largerTimeoutAdvice(long seconds)
    {
        if (seconds >= MAX_DELETE_TIMEOUT_SECONDS)
        {
            return "this is already the largest accepted '" + KEY_TIMEOUT + "', so check for a " //$NON-NLS-1$ //$NON-NLS-2$
                + "stuck build or another EDT operation holding the workspace."; //$NON-NLS-1$
        }
        return "pass a larger '" + KEY_TIMEOUT + "' (seconds, up to " //$NON-NLS-1$ //$NON-NLS-2$
            + MAX_DELETE_TIMEOUT_SECONDS + ") or raise the default in Preferences > MCP Server > " //$NON-NLS-1$ //$NON-NLS-2$
            + "Tools > " + TOOL_NAME + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

}
