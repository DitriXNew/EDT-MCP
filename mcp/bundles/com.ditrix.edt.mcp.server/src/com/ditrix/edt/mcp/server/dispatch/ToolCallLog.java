/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/** Reports call completion and errors using the same failure detection as the wire response. */
final class ToolCallLog
{
    private ToolCallLog()
    {
    }

    /**
     * A tools/call slower than this (wall-clock, ms) is logged at WARNING so an
     * operator can spot it in the EDT log without enabling debug. Failed calls are
     * also logged at WARNING regardless of duration.
     */
    static final long SLOW_TOOL_CALL_MS = 5000L;

    static void finished(IMcpTool tool, long startNanos, boolean threw, String result, Map<String, String> params)
    {
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        // A thrown exception (escaping execute, contract violation) counts as an
        // error outcome; otherwise reuse the same JSON-error detection the
        // response path uses so the logged outcome matches the wire isError.
        boolean isError = threw || ToolResult.isErrorPayload(result);
        // On a tool-level failure the error payload is diverted into an isError
        // response and would otherwise leave no server-side trace of WHY it
        // failed. Log the extracted message once (WARNING) alongside the
        // outcome=error completion line so an operator can see the cause.
        if (isError)
        {
            Log.warning(formatErrorLogLine(tool.getName(), extractErrorMessage(result)));
        }
        logToolCallCompletion(tool.getName(), elapsedMs, isError, params);
    }

    /**
     * Emits the single per-call completion log line. Routed to WARNING when the
     * outcome is an error or the call was slow (so an operator sees it without
     * enabling debug), INFO otherwise. The line content is produced by the pure
     * {@link #formatCompletionLine(String, long, boolean)} so it can be unit-tested.
     *
     * @param toolName the tool name
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @param params the caller-supplied tool arguments
     */
    private static void logToolCallCompletion(String toolName, long elapsedMs, boolean isError, Map<String, String> params)
    {
        String line = formatCompletionLine(toolName, elapsedMs, isError);
        if (isWarnWorthy(elapsedMs, isError, params))
        {
            Log.warning(line);
        }
        else
        {
            Log.info(line);
        }
    }

    /**
     * Pure classifier: a completion is logged at WARNING when it failed or when it
     * exceeded {@link #SLOW_TOOL_CALL_MS}. Exposed (package-private) for testing.
     *
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @return {@code true} if the completion should be logged at WARNING
     */
    static boolean isWarnWorthy(long elapsedMs, boolean isError)
    {
        return isWarnWorthy(elapsedMs, isError, Map.of());
    }

    static boolean isWarnWorthy(long elapsedMs, boolean isError, Map<String, String> params)
    {
        if (isError)
        {
            return true;
        }
        int waitSeconds = 0;
        try
        {
            waitSeconds = JsonNumbers.extractStrictInt(params, "waitSeconds", 0, 0, Integer.MAX_VALUE); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            // Invalid arguments do not excuse a slow call.
        }
        return elapsedMs - waitSeconds * 1000L >= SLOW_TOOL_CALL_MS;
    }

    /**
     * Pure formatter for the per-call completion log line. Kept side-effect-free so
     * the content (tool name, duration, outcome) is unit-testable without a live log.
     *
     * @param toolName the tool name (may be {@code null})
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @return the formatted completion line
     */
    static String formatCompletionLine(String toolName, long elapsedMs, boolean isError)
    {
        return "Completed tools/call: " + toolName //$NON-NLS-1$
            + " in " + elapsedMs + "ms" //$NON-NLS-1$ //$NON-NLS-2$
            + ", outcome=" + (isError ? "error" : "ok"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Pure formatter for the per-call error log line emitted (once, at WARNING) when
     * a tools/call ends in an error outcome. Carries the tool name plus the error
     * message extracted from the diverted payload so an operator can see WHY a call
     * failed (the completion line only records {@code outcome=error}). Kept
     * side-effect-free so its content is unit-testable without a live log.
     *
     * @param toolName the tool name (may be {@code null})
     * @param errorMessage the extracted error message (may be {@code null} or empty)
     * @return the formatted error line
     */
    static String formatErrorLogLine(String toolName, String errorMessage)
    {
        String detail = (errorMessage == null || errorMessage.isEmpty())
            ? "(no message)" //$NON-NLS-1$
            : errorMessage;
        return "Failed tools/call: " + toolName + " - " + detail; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Pure extractor of a human-readable error message from a tool result payload.
     * Reads the {@code error} field of a {@code ToolResult.error} JSON payload
     * (string error, or an object/array error rendered back to its JSON text);
     * returns {@code null} when the payload is not a JSON object, has no usable
     * {@code error} field, or cannot be parsed (e.g. a thrown exception left no
     * payload). Never throws. Does not handle secrets: tool error messages must not
     * embed the auth token, which is enforced at the source, not here.
     *
     * @param result the tool result string (may be {@code null})
     * @return the extracted error message, or {@code null} if none is available
     */
    static String extractErrorMessage(String result)
    {
        if (result == null || result.isEmpty())
        {
            return null;
        }

        try
        {
            JsonElement element = JsonParser.parseString(result);
            if (!element.isJsonObject())
            {
                return null;
            }

            com.google.gson.JsonObject obj = element.getAsJsonObject();
            if (!obj.has(McpKeys.ERROR))
            {
                return null;
            }

            JsonElement error = obj.get(McpKeys.ERROR);
            if (error.isJsonNull())
            {
                return null;
            }
            if (error.isJsonPrimitive())
            {
                return error.getAsString();
            }
            // An object/array error: keep the structured detail as its JSON text.
            return error.toString();
        }
        catch (Exception e)
        {
            return null;
        }
    }
}
