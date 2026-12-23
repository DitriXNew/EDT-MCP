// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

/** Shared admission, cancellation and delivery budgets, in the units indicated by each name. */
public final class ServerTiming
{
    private ServerTiming() { }

    public static final long TOOL_QUEUE_WAIT_MS = 30_000L;
    /**
     * The longest a tool should take to answer one call: common MCP clients cut a call at about 60 s, and an answer
     * cut there reaches nobody. Bounded searches stop here with a labelled partial answer; job waits cap here.
     */
    public static final long CLIENT_ANSWER_BUDGET_MS = 45_000L;
    public static final long IDLE_DELIVERY_THREAD_S = 5L;
    public static final long RESPONSE_TIMEOUT_S = 600L;
    public static final long DEFERRED_RESPONSE_DEADLINE_MS = (RESPONSE_TIMEOUT_S - 30L) * 1000L;
    /**
     * How long an SSE stream stays open: past {@link #RESPONSE_TIMEOUT_S} the JDK cuts its connection, however much is
     * written to it, so the server ends the stream itself before that.
     */
    public static final long SSE_STREAM_LIFETIME_MS = DEFERRED_RESPONSE_DEADLINE_MS;
    public static final long TOOL_DELIVERY_RESERVE_MS = 30_000L;
    public static final long TOOL_CANCELLATION_RESERVE_MS = 4 * BoundedJob.NOT_STARTED_GRACE_MS;
    public static final int MAX_TOOL_WAIT_SECONDS =
        (int)((DEFERRED_RESPONSE_DEADLINE_MS - TOOL_QUEUE_WAIT_MS
            - TOOL_CANCELLATION_RESERVE_MS - TOOL_DELIVERY_RESERVE_MS) / 1000L);
}
