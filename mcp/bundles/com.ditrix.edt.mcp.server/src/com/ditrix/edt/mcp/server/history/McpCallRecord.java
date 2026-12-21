/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.history;

/**
 * One immutable record of a single MCP JSON-RPC request/response exchange, as
 * captured by the protocol handler or the interruptible transport.
 *
 * <p>Instances are value objects: every field is {@code final}, there are no
 * setters, and stored references are immutable values. A record can therefore be handed to the UI reader
 * thread and to file-log consumers without any copying or synchronization.</p>
 *
 * <p>The {@code requestJson} / {@code responseJson} payloads may already have been
 * truncated (with a trailing truncation marker) by {@link McpCallHistory} to keep
 * the in-memory ring bounded; this class stores whatever text it is given verbatim
 * without mutating it. The recorder supplies the error classification before capping.
 * Because a stored body may be capped, the record
 * ALSO carries {@link #getOriginalRequestChars()} / {@link #getOriginalResponseChars()}
 * &mdash; the true character counts of the payloads <em>before</em> truncation &mdash;
 * so the context-usage statistics measure the real size a large response contributed
 * to the LLM context, not the capped stored length.</p>
 */
public final class McpCallRecord
{
    /** Wall-clock time the exchange was recorded, in epoch milliseconds. */
    private final long timestampMs;

    /** JSON-RPC method (e.g. {@code "tools/call"}, {@code "initialize"}); may be {@code null}. */
    private final String method;

    /**
     * The tool name for a {@code tools/call} exchange, or {@code null} for any
     * other method (there is no tool associated with, e.g., {@code initialize}).
     */
    private final String toolName;

    /** The (possibly truncated) request JSON body; may be {@code null}. */
    private final String requestJson;

    /**
     * The (possibly truncated) response JSON body, or {@code null} when the
     * exchange produced no response body (e.g. a notification answered with 202).
     */
    private final String responseJson;

    /** Wall-clock duration of the exchange in milliseconds. */
    private final long durationMs;

    /** Character count of the request payload BEFORE any truncation (0 when null). */
    private final int originalRequestChars;

    /** Character count of the response payload BEFORE any truncation (0 when null). */
    private final int originalResponseChars;

    private final boolean interrupted;
    private final boolean error;
    private final BackgroundOutcome backgroundOutcome;

    /**
     * One side of an exchange as the ring stores it: the (possibly truncated) JSON body and the
     * character count of the payload BEFORE truncation.
     *
     * @param json the (possibly truncated) body (may be {@code null})
     * @param originalChars the body length BEFORE truncation (0 when null)
     */
    public record Payload(String json, int originalChars)
    {
    }

    /**
     * How a recorded exchange ended.
     *
     * @param interrupted whether the call was interrupted
     * @param error whether the delivered response failed, classified before its body was capped
     * @param backgroundOutcome the outcome of the background work the call started, or {@code null}
     */
    record Status(boolean interrupted, boolean error, BackgroundOutcome backgroundOutcome)
    {
    }

    /**
     * Creates an immutable call record. The request / response bodies are stored verbatim
     * (the caller caps them for the bounded ring); each {@link Payload#originalChars()} carries
     * the true pre-truncation size so the statistics never undercount a capped payload.
     *
     * @param timestampMs epoch-millisecond timestamp of the exchange
     * @param method the JSON-RPC method (may be {@code null})
     * @param toolName the tool name for a {@code tools/call}, else {@code null}
     * @param request the (possibly truncated) request body and its length BEFORE truncation
     * @param response the (possibly truncated) response body and its length BEFORE truncation
     * @param durationMs the exchange duration in milliseconds
     */
    public McpCallRecord(long timestampMs, String method, String toolName, Payload request, Payload response,
        long durationMs)
    {
        this(timestampMs, method, toolName, request, response, durationMs,
            new Status(false, StatsAggregator.isErrorResponse(response.json()), null));
    }

    McpCallRecord(long timestampMs, String method, String toolName, Payload request, Payload response,
        long durationMs, Status status)
    {
        this.timestampMs = timestampMs;
        this.method = method;
        this.toolName = toolName;
        this.requestJson = request.json();
        this.responseJson = response.json();
        this.durationMs = durationMs;
        this.originalRequestChars = request.originalChars();
        this.originalResponseChars = response.originalChars();
        this.interrupted = status.interrupted();
        this.error = status.interrupted() || status.error();
        this.backgroundOutcome = status.backgroundOutcome();
    }

    public boolean isInterrupted()
    {
        return interrupted;
    }

    /** Whether the delivered response failed, classified before its body was capped. */
    public boolean isError()
    {
        return error;
    }

    public BackgroundOutcome getBackgroundOutcome()
    {
        return backgroundOutcome;
    }

    McpCallRecord withBackgroundOutcome(BackgroundOutcome outcome)
    {
        return new McpCallRecord(timestampMs, method, toolName, new Payload(requestJson, originalRequestChars),
            new Payload(responseJson, originalResponseChars), durationMs, new Status(interrupted, error, outcome));
    }

    /**
     * @return the epoch-millisecond timestamp of the exchange
     */
    public long getTimestampMs()
    {
        return timestampMs;
    }

    /**
     * @return the JSON-RPC method, or {@code null}
     */
    public String getMethod()
    {
        return method;
    }

    /**
     * @return the tool name for a {@code tools/call} exchange, or {@code null}
     */
    public String getToolName()
    {
        return toolName;
    }

    /**
     * @return the (possibly truncated) request JSON body, or {@code null}
     */
    public String getRequestJson()
    {
        return requestJson;
    }

    /**
     * @return the (possibly truncated) response JSON body, or {@code null}
     */
    public String getResponseJson()
    {
        return responseJson;
    }

    /**
     * @return the exchange duration in milliseconds
     */
    public long getDurationMs()
    {
        return durationMs;
    }

    /**
     * The true request-payload size in characters, measured BEFORE the ring truncated
     * the stored body. Use this (not {@code getRequestJson().length()}) for size
     * statistics so a capped payload is not undercounted.
     *
     * @return the pre-truncation request character count (0 when the request was null)
     */
    public int getOriginalRequestChars()
    {
        return originalRequestChars;
    }

    /**
     * The true response-payload size in characters, measured BEFORE the ring truncated
     * the stored body. Use this (not {@code getResponseJson().length()}) for size
     * statistics so a large, capped response is ranked by its real context contribution.
     *
     * @return the pre-truncation response character count (0 when the response was null)
     */
    public int getOriginalResponseChars()
    {
        return originalResponseChars;
    }
}
