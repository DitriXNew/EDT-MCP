/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;

/**
 * Ordered caller-wait ledger. All durations below are milliseconds; T is the accepted timeout.
 * Each HTTP path first pays McpServer.TOOL_QUEUE_WAIT_MS (30s). After the listed phases it reserves
 * McpServer.TOOL_CANCELLATION_RESERVE_MS (2s: four outer BoundedJob cancellation graces) and
 * McpServer.TOOL_DELIVERY_RESERVE_MS (30s: local final formatting and transport delivery).
 * The sum must not exceed McpServer.DEFERRED_RESPONSE_DEADLINE_MS (570s).
 * ToolWaitBudgetTest sums the actual constants for every accepted T and both host kinds.
 *
 * <table border="1">
 * <caption>Phases in execution order after admission, before cleanup and delivery</caption>
 * <tr><th>Path</th><th>Preflight</th><th>Planning, consent, operation</th><th>Post-phases</th></tr>
 * <tr><td>delete_metadata single/batch preview</td><td>PREFLIGHT_TIMEOUT_MS: index settle</td>
 * <td>T: UI dispatch, lookup, plan, preview serialization; no consent/write</td>
 * <td>deletePostMs(host): bounded post dispatch; preview submits no export</td></tr>
 * <tr><td>delete_metadata single/batch confirm</td><td>PREFLIGHT_TIMEOUT_MS: index settle</td>
 * <td>T: UI dispatch, lookup, plan, write; paused only for CONSENT_WAIT_MS windowed</td>
 * <td>deletePostMs(host): ONE envelope for folder join + presence read, export, headless retry,
 * disk verification, batch markers and serialization. Internal waits never add to that envelope.</td></tr>
 * <tr><td>rename_metadata_object preview</td><td>inside background job</td>
 * <td>HTTP polls at most RENAME_PREVIEW_WAIT_SECONDS; background settle + T + job margin are NOT
 * additional HTTP phases. No consent/write.</td><td>snapshot rendering inside delivery reserve</td></tr>
 * <tr><td>rename_metadata_object confirm</td><td>PREFLIGHT_TIMEOUT_MS: index settle</td>
 * <td>T: baseline marker read, UI dispatch, lookup, native planning, write, headless export,
 * verification and rename rendering. Paused only for CONSENT_WAIT_MS windowed.</td>
 * <td>RENAME_REPORT_TIMEOUT_MS: shared handler + validation/marker report envelope</td></tr>
 * <tr><td>infobase_extensions list/preview/confirm</td><td>PREFLIGHT_TIMEOUT_MS: two application lookups</td>
 * <td>T: lifecycle lock, connection, inventory/file planning, optional write, read-back, disconnect,
 * serialization. Confirm pauses only for CONSENT_WAIT_MS windowed.</td><td>none</td></tr>
 * <tr><td>step, wait_for_break, debug_pause</td><td>none outside operation</td>
 * <td>T event wait plus ToolWaitBudget.DEBUG_AUXILIARY_MS shared by target resolution, request,
 * step settle and snapshot/frames/serialization, under ONE ToolWaitBudget envelope.
 * No consent. MAX_DEBUG_WAIT_SECONDS reserves that auxiliary time.</td><td>inside the envelope</td></tr>
 * <tr><td>standalone consent preference (phase only)</td><td>3 * ApplicationSupport.LOOKUP_TIMEOUT_MS</td>
 * <td>DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS +
 * PreferenceConstants.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS * 1000</td><td>none in this phase</td></tr>
 * </table>
 *
 * Caller bounds: preflight/post/debug envelopes use ToolWaitBudget/BoundedJob; metadata operation
 * and consent share ConsentOperationBudget's monotonic deadline. Expiry closes later admission;
 * consent is capped by a probe and prompt timer. Monitored work cancels cooperatively; native model,
 * refactoring, file and debugger calls can continue after timeout, so confirm errors retain unknown
 * mutation evidence. Standalone consent callers do not thereby acquire a bound on their later work;
 * their operations use their own contracts (clean_project is outside this change).
 */
public final class MetadataCascadeBudget
{
    /** Maximum preflight wait before the bounded cascade starts. */
    public static final long PREFLIGHT_TIMEOUT_MS = ConsentOperationBudget.PREFLIGHT_WAIT_MS;

    public static final long RENAME_REPORT_TIMEOUT_MS = WrittenObjectMarkers.VALIDATION_BUDGET_MS;

    public static final int RENAME_PREVIEW_WAIT_SECONDS = 45;

    /** Reserve index preflight, consent and the report AFTER the bounded rename. */
    public static final int MAX_TIMEOUT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)((PREFLIGHT_TIMEOUT_MS + ConsentOperationBudget.CONSENT_WAIT_MS + RENAME_REPORT_TIMEOUT_MS) / 1000L);

    public static final int DEFAULT_RENAME_TIMEOUT_SECONDS = Math.min(420, MAX_TIMEOUT_SECONDS);

    /** Delete may drain its initial export and retry a stale headless registration once. */
    public static final long DELETE_EXPORT_TIMEOUT_MS = 2 * WriteExportBarrier.DEADLINE_MS;

    /** All post-delete work shares this envelope; nested waits cannot extend it. */
    public static long deletePostMs(com.ditrix.edt.mcp.server.HostKind host)
    {
        return host == com.ditrix.edt.mcp.server.HostKind.HEADLESS
            ? DELETE_EXPORT_TIMEOUT_MS : WriteExportBarrier.DEADLINE_MS;
    }

    public static final int MAX_EXTENSION_TIMEOUT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)((PREFLIGHT_TIMEOUT_MS + ConsentOperationBudget.CONSENT_WAIT_MS) / 1000L);

    /**
     * Headless delete may export twice but never prompts. Windowed delete exports once and
     * reserves the other export window for consent. Both paths retain the same transport margin.
     */
    public static final int MAX_DELETE_TIMEOUT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)((PREFLIGHT_TIMEOUT_MS + DELETE_EXPORT_TIMEOUT_MS) / 1000L);

    /** Preserve the old 420s default only when it fits the complete delete wait budget. */
    public static final int DEFAULT_DELETE_TIMEOUT_SECONDS = Math.min(420, MAX_DELETE_TIMEOUT_SECONDS);

    private MetadataCascadeBudget()
    {
    }
}
