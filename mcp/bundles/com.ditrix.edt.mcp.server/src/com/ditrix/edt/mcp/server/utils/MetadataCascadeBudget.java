/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
import com.ditrix.edt.mcp.server.tools.base.WriteExportBarrier;

/**
 * The phase registry of every bounded synchronous path, and the caps derived from it.
 * <p>
 * Each HTTP path first pays McpServer.TOOL_QUEUE_WAIT_MS, then the envelopes of its {@link Path#phases phases}
 * in order, then McpServer.TOOL_CANCELLATION_RESERVE_MS (outer BoundedJob cancellation graces) and
 * McpServer.TOOL_DELIVERY_RESERVE_MS. That sum is at most McpServer.DEFERRED_RESPONSE_DEADLINE_MS (570s)
 * for every accepted timeout T and both host kinds: every MAX_* below is DERIVED from the registry.
 * <p>
 * An {@link Kind#ENVELOPE} phase is timed by us around inner waits with their own answers (settle, lookup,
 * probe + prompt, export, marker report, debug event): its envelope keeps at least
 * {@link ToolWaitBudget#PHASE_SLACK_MS} after them, and at run time every inner wait takes
 * {@link ToolWaitBudget#innerWaitMs}, so the inner answer - not the envelope's generic timeout - is returned.
 * The {@link Kind#OPERATION} phase is the caller's T itself (planning included; windowed consent suspends it).
 * ToolWaitBudgetTest ratchets both rules over the whole registry.
 */
public final class MetadataCascadeBudget
{
    /** Envelope of index settle / application lookup before the bounded operation. */
    public static final long PREFLIGHT_TIMEOUT_MS = ConsentOperationBudget.PREFLIGHT_WAIT_MS;

    /** The settle inside the preflight envelope. */
    public static final long SETTLE_WAIT_MS = PREFLIGHT_TIMEOUT_MS - ToolWaitBudget.PHASE_SLACK_MS;

    /** The handler note + marker report after an applied rename. */
    public static final long RENAME_REPORT_WAIT_MS = WrittenObjectMarkers.VALIDATION_BUDGET_MS;

    /** Envelope of the rename report. */
    public static final long RENAME_REPORT_TIMEOUT_MS = RENAME_REPORT_WAIT_MS + ToolWaitBudget.PHASE_SLACK_MS;

    public static final int RENAME_PREVIEW_WAIT_SECONDS = 45;

    /** Delete may drain its initial export and retry a stale headless registration once. */
    public static final long DELETE_EXPORT_TIMEOUT_MS = 2 * WriteExportBarrier.DEADLINE_MS;

    /** What a phase is, for the ratchets. */
    public enum Kind
    {
        /** Timed by us around inner waits: keeps PHASE_SLACK_MS after them. */
        ENVELOPE,
        /** The caller's own timeout T. */
        OPERATION,
        /** A wait that is its own bound, with nothing after it inside the phase. */
        SELF_BOUNDED
    }

    /** One phase: its envelope on the HTTP path and the inner waits it must hold with slack. */
    public record Phase(String name, Kind kind, long envelopeMs, long innerMs)
    {
        public long slackMs()
        {
            return envelopeMs - innerMs;
        }
    }

    /** Every bounded synchronous path of the tools under this budget. */
    public enum Path
    {
        DELETE_PREVIEW(60), DELETE_CONFIRM(60), RENAME_CONFIRM(60), RENAME_PREVIEW_POLL(0),
        EXTENSIONS_READ(10), EXTENSIONS_CONFIRM(10), DEBUG(1), CONSENT_STANDALONE(
            PreferenceConstants.MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS);

        /** Smallest accepted T, in seconds. */
        public final int minSeconds;

        Path(int minSeconds)
        {
            this.minSeconds = minSeconds;
        }

        /** The phases of this path, in execution order, for timeout T on this host. */
        public List<Phase> phases(long timeoutMs, HostKind host)
        {
            List<Phase> phases = new ArrayList<>();
            boolean windowed = host == HostKind.WINDOWED;
            switch (this)
            {
            case DELETE_PREVIEW, DELETE_CONFIRM:
                phases.add(preflight());
                if (this == DELETE_CONFIRM && windowed) phases.add(consent());
                phases.add(operation(timeoutMs));
                phases.add(new Phase("post-delete", Kind.ENVELOPE, deletePostMs(host), deletePostWaitMs(host))); //$NON-NLS-1$
                break;
            case RENAME_CONFIRM:
                phases.add(preflight());
                if (windowed) phases.add(consent());
                phases.add(operation(timeoutMs));
                phases.add(new Phase("report", Kind.ENVELOPE, RENAME_REPORT_TIMEOUT_MS, RENAME_REPORT_WAIT_MS)); //$NON-NLS-1$
                break;
            case RENAME_PREVIEW_POLL:
                // The preview worker (settle + T + margin) is not on the HTTP path; only this poll is.
                phases.add(new Phase("preview poll", Kind.SELF_BOUNDED, RENAME_PREVIEW_WAIT_SECONDS * 1000L, //$NON-NLS-1$
                    RENAME_PREVIEW_WAIT_SECONDS * 1000L));
                break;
            case EXTENSIONS_READ, EXTENSIONS_CONFIRM:
                phases.add(new Phase("preflight lookups", Kind.ENVELOPE, PREFLIGHT_TIMEOUT_MS, //$NON-NLS-1$
                    ApplicationSupport.LOOKUP_TIMEOUT_MS));
                if (this == EXTENSIONS_CONFIRM && windowed) phases.add(consent());
                phases.add(operation(timeoutMs));
                break;
            case DEBUG:
                phases.add(new Phase("debug envelope", Kind.ENVELOPE, //$NON-NLS-1$
                    timeoutMs + ToolWaitBudget.DEBUG_AUXILIARY_MS, timeoutMs));
                break;
            case CONSENT_STANDALONE:
                // T is the prompt preference; application + shared-database lookups precede it.
                phases.add(new Phase("application lookups", Kind.SELF_BOUNDED, 3 * ApplicationSupport.LOOKUP_TIMEOUT_MS, //$NON-NLS-1$
                    3 * ApplicationSupport.LOOKUP_TIMEOUT_MS));
                phases.add(new Phase("consent", Kind.ENVELOPE, //$NON-NLS-1$
                    DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS + timeoutMs + ToolWaitBudget.PHASE_SLACK_MS,
                    DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS + timeoutMs));
                break;
            default:
                throw new IllegalStateException(name());
            }
            return phases;
        }

        /** Everything this path holds the HTTP call for, transport reserves included. */
        public long totalMs(long timeoutMs, HostKind host)
        {
            long total = RESERVES_MS;
            for (Phase phase : phases(timeoutMs, host)) total += phase.envelopeMs();
            return total;
        }

        /** Largest T, in whole seconds, that fits on both hosts; derived, never written by hand. */
        public int maxSeconds()
        {
            long fixed = Math.max(totalMs(0L, HostKind.WINDOWED), totalMs(0L, HostKind.HEADLESS));
            return (int)((McpServer.DEFERRED_RESPONSE_DEADLINE_MS - fixed) / 1000L);
        }

        private static Phase preflight()
        {
            return new Phase("preflight", Kind.ENVELOPE, PREFLIGHT_TIMEOUT_MS, SETTLE_WAIT_MS); //$NON-NLS-1$
        }

        private static Phase consent()
        {
            return new Phase("consent", Kind.ENVELOPE, ConsentOperationBudget.CONSENT_WAIT_MS, //$NON-NLS-1$
                DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS + ConsentOperationBudget.MAX_PROMPT_WAIT_SECONDS * 1000L);
        }

        private static Phase operation(long timeoutMs)
        {
            return new Phase("operation", Kind.OPERATION, timeoutMs, timeoutMs); //$NON-NLS-1$
        }
    }

    /** Admission, cancellation graces and delivery around every path's phases. */
    public static final long RESERVES_MS = McpServer.TOOL_QUEUE_WAIT_MS + McpServer.TOOL_CANCELLATION_RESERVE_MS
        + McpServer.TOOL_DELIVERY_RESERVE_MS;

    /** The post-delete export waits: one windowed, the export and its headless retry headless. */
    public static long deletePostWaitMs(HostKind host)
    {
        return host == HostKind.HEADLESS ? DELETE_EXPORT_TIMEOUT_MS : WriteExportBarrier.DEADLINE_MS;
    }

    /** All post-delete work shares this envelope; its inner waits are clamped to it. */
    public static long deletePostMs(HostKind host)
    {
        return deletePostWaitMs(host) + ToolWaitBudget.PHASE_SLACK_MS;
    }

    /** Reserve index preflight, consent and the report around the bounded rename. */
    public static final int MAX_TIMEOUT_SECONDS = Path.RENAME_CONFIRM.maxSeconds();

    public static final int DEFAULT_RENAME_TIMEOUT_SECONDS = Math.min(420, MAX_TIMEOUT_SECONDS);

    public static final int MAX_EXTENSION_TIMEOUT_SECONDS = Path.EXTENSIONS_CONFIRM.maxSeconds();

    /** Windowed delete reserves consent and one export; headless both export waits. The larger wins. */
    public static final int MAX_DELETE_TIMEOUT_SECONDS = Path.DELETE_CONFIRM.maxSeconds();

    /** Preserve the old 420s default only when it fits the complete delete wait budget. */
    public static final int DEFAULT_DELETE_TIMEOUT_SECONDS = Math.min(420, MAX_DELETE_TIMEOUT_SECONDS);

    /**
     * Largest {@code waitForReadySeconds} of a delete (#582). A positive wait runs as a background job, off the HTTP
     * call, so it is no longer derived from the call budget: above a medium rebuild, and bounded so a waiting job does
     * not hold a shared worker for hours. Larger values are refused, not clamped.
     */
    public static final int MAX_READY_WAIT_SECONDS = 900;

    /**
     * The total budget of a delete job (#582): the readiness deadline plus every phase a synchronous confirm may take
     * today with this delete bound (settle, consent, the bound itself, export), on the larger host. Its expiry before
     * the hand-off fails the job with nothing run; after the hand-off the delete's own bound and outcome govern.
     *
     * @param readySeconds the requested {@code waitForReadySeconds}
     * @param deleteTimeoutSeconds the accepted delete bound
     * @return the budget in milliseconds
     */
    public static long jobBudgetMs(int readySeconds, int deleteTimeoutSeconds)
    {
        long phasesMs = Math.max(Path.DELETE_CONFIRM.totalMs(deleteTimeoutSeconds * 1000L, HostKind.WINDOWED),
            Path.DELETE_CONFIRM.totalMs(deleteTimeoutSeconds * 1000L, HostKind.HEADLESS));
        return Math.max(0, readySeconds) * 1000L + phasesMs;
    }

    private MetadataCascadeBudget()
    {
    }
}
