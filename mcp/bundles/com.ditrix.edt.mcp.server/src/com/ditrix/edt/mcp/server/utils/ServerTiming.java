// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

/** Shared admission, cancellation and delivery budgets, in the units indicated by each name. */
public final class ServerTiming
{
    private ServerTiming() { }

    public static final long TOOL_QUEUE_WAIT_MS = 30_000L;
    public static final long IDLE_DELIVERY_THREAD_S = 5L;
    public static final long RESPONSE_TIMEOUT_S = 600L;
    public static final long DEFERRED_RESPONSE_DEADLINE_MS = (RESPONSE_TIMEOUT_S - 30L) * 1000L;
    public static final long TOOL_DELIVERY_RESERVE_MS = 30_000L;
    public static final long TOOL_CANCELLATION_RESERVE_MS = 4 * BoundedJob.NOT_STARTED_GRACE_MS;
    public static final int MAX_TOOL_WAIT_SECONDS =
        (int)((DEFERRED_RESPONSE_DEADLINE_MS - TOOL_QUEUE_WAIT_MS
            - TOOL_CANCELLATION_RESERVE_MS - TOOL_DELIVERY_RESERVE_MS) / 1000L);
}
