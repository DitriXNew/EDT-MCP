/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.history;

/**
 * One immutable per-tool row of the MCP context-usage statistics.
 *
 * <p>A row aggregates every recorded call that maps to the same key: for a
 * {@code tools/call} message the key is the tool name; every other JSON-RPC method
 * (initialize / tools/list / notifications / ping / ...) is keyed by its own method
 * name, so each gets its own row (see {@link StatsAggregator#keyOf}). Only a record
 * with no method at all falls back to the synthetic
 * {@link StatsAggregator#NON_TOOL_METHODS_KEY} bucket.
 *
 * <p>The headline metric is the <b>context weight</b> &mdash; a heuristic ranking
 * of how much of the LLM context a tool tends to fill. It is defined as the
 * (pre-truncation) response character total plus the approximate token count
 * ({@code responseChars / 4}). Token counts are <i>approximate</i> and are always
 * rendered with a tilde prefix ({@link StatsAggregator#APPROX_PREFIX}); they must
 * never be presented as exact. Response word count is exposed as its own displayed
 * statistic but is deliberately NOT part of the ranking metric, so ordering depends
 * only on size and is not perturbed by whitespace or language.
 *
 * <p>Instances are produced only by {@link StatsAggregator}; the class is a
 * side-effect-free value holder.
 */
public final class ToolStats
{
    private final String toolName;
    private final long calls;
    private final double sharePercent;
    private final long totalDurationMs;
    private final long avgDurationMs;
    private final long requestChars;
    private final long requestWords;
    private final long responseChars;
    private final long responseWords;
    private final long approxTokens;
    private final long contextWeight;
    private final long errorCount;

    /**
     * Summed character and word counts of one side (request or response) of the calls in a row.
     *
     * @param chars summed JSON character count
     * @param words summed JSON word count
     */
    record Size(long chars, long words)
    {
    }

    /**
     * Builds a per-tool row from the accumulated raw sums. Derived values (share,
     * average duration, approximate tokens, context weight) are computed once here
     * so the formula lives in a single place.
     *
     * @param toolName the row key (a tool name, or the synthetic non-tool bucket)
     * @param calls number of recorded calls in this row (&gt; 0)
     * @param totalDurationMs summed wall-clock duration across the calls, in ms
     * @param request summed request-JSON character and word counts
     * @param response summed response-JSON character count (context input) and word count
     * @param errorCount number of calls classified as an error outcome
     * @param totalCallsForShare the grand total of calls across all rows, used to
     *            compute this row's share percentage
     */
    ToolStats(String toolName, long calls, long totalDurationMs, Size request, Size response, long errorCount,
        long totalCallsForShare)
    {
        this.toolName = toolName;
        this.calls = calls;
        this.totalDurationMs = totalDurationMs;
        this.requestChars = request.chars();
        this.requestWords = request.words();
        this.responseChars = response.chars();
        this.responseWords = response.words();
        this.errorCount = errorCount;
        this.avgDurationMs = calls > 0 ? Math.round((double)totalDurationMs / calls) : 0L;
        this.sharePercent = totalCallsForShare > 0 ? (calls * 100.0d) / totalCallsForShare : 0.0d;
        this.approxTokens = responseChars / 4;
        // Context weight = response size + approximate tokens (size-driven only). Response
        // words is a displayed statistic, NOT a ranking term, so the order is not perturbed
        // by whitespace/language density.
        this.contextWeight = responseChars + this.approxTokens;
    }

    /**
     * @return the row key: a tool name for {@code tools/call} rows, otherwise the
     *         synthetic {@link StatsAggregator#NON_TOOL_METHODS_KEY} bucket
     */
    public String getToolName()
    {
        return toolName;
    }

    /**
     * @return number of recorded calls aggregated into this row
     */
    public long getCalls()
    {
        return calls;
    }

    /**
     * @return this row's share of all recorded calls, in percent (0..100)
     */
    public double getSharePercent()
    {
        return sharePercent;
    }

    /**
     * @return summed wall-clock duration across the calls, in milliseconds
     */
    public long getTotalDurationMs()
    {
        return totalDurationMs;
    }

    /**
     * @return mean call duration in milliseconds (rounded), or 0 when no calls
     */
    public long getAvgDurationMs()
    {
        return avgDurationMs;
    }

    /**
     * @return summed request-JSON character count across the calls
     */
    public long getRequestChars()
    {
        return requestChars;
    }

    /**
     * @return summed request-JSON word count across the calls
     */
    public long getRequestWords()
    {
        return requestWords;
    }

    /**
     * @return summed response-JSON character count (what enters the LLM context)
     */
    public long getResponseChars()
    {
        return responseChars;
    }

    /**
     * @return summed response-JSON word count across the calls
     */
    public long getResponseWords()
    {
        return responseWords;
    }

    /**
     * Approximate number of tokens carried by the responses, estimated as
     * {@code responseChars / 4}. This is a coarse heuristic, never an exact count.
     *
     * @return the approximate token estimate
     */
    public long getApproxTokens()
    {
        return approxTokens;
    }

    /**
     * @return the approximate token estimate rendered with a leading tilde
     *         (e.g. {@code "~1234"}), signalling it is not an exact figure
     */
    public String getApproxTokensDisplay()
    {
        return StatsAggregator.formatApproxTokens(approxTokens);
    }

    /**
     * The context weight used to rank context-eaters: the (pre-truncation) response
     * characters plus the approximate token estimate ({@code responseChars / 4}).
     * Response words are intentionally excluded so the ranking is size-driven only.
     * Higher means the tool tends to fill more of the LLM context.
     *
     * @return the composite context-weight metric
     */
    public long getContextWeight()
    {
        return contextWeight;
    }

    /**
     * @return number of calls in this row classified as an error outcome
     */
    public long getErrorCount()
    {
        return errorCount;
    }
}
