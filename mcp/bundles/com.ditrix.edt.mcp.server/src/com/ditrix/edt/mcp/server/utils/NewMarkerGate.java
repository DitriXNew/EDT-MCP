/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Report;

/**
 * The decision of {@code rejectOnNewMarkers} (issue #1067): given the module's marker report of a write, is the
 * write undone? Pure logic, no platform.
 * <p>
 * The write is undone only on a decided answer: a complete report, a known baseline and a new marker at or above
 * the level. Anything that leaves the answer open - an incomplete report, an unknown baseline, no way back - keeps
 * the write and says so ({@link Kind#UNDECIDED}): undoing on a guess would throw away work that merely validated
 * slowly.
 */
public final class NewMarkerGate
{
    /** The kind of a {@link Decision}. */
    public enum Kind
    {
        /** The level is {@code none}: nothing is checked. */
        OFF,
        /** The caller asked not to read the markers ({@code awaitMarkers=false}): the check did not run. */
        SKIPPED,
        /** The answer is not known; the write is kept. */
        UNDECIDED,
        /** No new marker at or above the level; the write is kept. */
        PASSED,
        /** A new marker at or above the level; the write is undone. */
        REJECT
    }

    /** Why the answer is open. */
    public enum Reason
    {
        /** The report is not confirmed complete. */
        MARKERS_INCOMPLETE("markersIncomplete"), //$NON-NLS-1$
        /** The markers before the write are not known, so the new ones are not either. */
        BASELINE_UNKNOWN("baselineUnknown"), //$NON-NLS-1$
        /** The bytes before the write were not captured, so the write cannot be undone safely. */
        ROLLBACK_UNAVAILABLE("rollbackUnavailable"); //$NON-NLS-1$

        private final String wire;

        Reason(String wire)
        {
            this.wire = wire;
        }

        /** @return the value published in {@code newMarkerCheckReason} */
        public String wire()
        {
            return wire;
        }
    }

    /** What the gate decided. */
    public static final class Decision
    {
        private static final Decision OFF = new Decision(Kind.OFF, null, Collections.<Entry> emptyList());
        private static final Decision SKIPPED = new Decision(Kind.SKIPPED, null, Collections.<Entry> emptyList());
        private static final Decision PASSED = new Decision(Kind.PASSED, null, Collections.<Entry> emptyList());

        private final Kind kind;
        private final Reason reason;
        private final List<Entry> rejecting;

        private Decision(Kind kind, Reason reason, List<Entry> rejecting)
        {
            this.kind = kind;
            this.reason = reason;
            this.rejecting = rejecting;
        }

        /** @return the kind */
        public Kind kind()
        {
            return kind;
        }

        /** @return why the answer is open; {@code null} unless {@link Kind#UNDECIDED} */
        public Reason reason()
        {
            return reason;
        }

        /** @return the new markers at or above the level, most severe first; empty unless {@link Kind#REJECT} */
        public List<Entry> rejecting()
        {
            return rejecting;
        }
    }

    private NewMarkerGate()
    {
        // Utility class
    }

    /**
     * Decides, by the first row that applies: level {@code none} is {@link Kind#OFF}; a skipped report is
     * {@link Kind#SKIPPED}; an incomplete report, an unknown baseline and no way to undo are
     * {@link Kind#UNDECIDED}; no new marker at or above the level is {@link Kind#PASSED}; otherwise
     * {@link Kind#REJECT}.
     *
     * @param level the effective level
     * @param report the module's marker report of the write
     * @param rollbackAvailable whether the bytes before the write were captured
     * @return the decision
     */
    public static Decision decide(RejectLevel level, Report report, boolean rollbackAvailable)
    {
        if (level == RejectLevel.NONE)
        {
            return Decision.OFF;
        }
        if (report.isSkipped())
        {
            return Decision.SKIPPED;
        }
        if (report.incomplete())
        {
            return new Decision(Kind.UNDECIDED, Reason.MARKERS_INCOMPLETE, Collections.<Entry> emptyList());
        }
        if (report.newMarkers == null)
        {
            return new Decision(Kind.UNDECIDED, Reason.BASELINE_UNKNOWN, Collections.<Entry> emptyList());
        }
        if (!rollbackAvailable)
        {
            return new Decision(Kind.UNDECIDED, Reason.ROLLBACK_UNAVAILABLE, Collections.<Entry> emptyList());
        }
        List<Entry> rejecting = new ArrayList<>();
        for (Entry entry : report.newMarkers)
        {
            if (level.covers(entry.severity))
            {
                rejecting.add(entry);
            }
        }
        if (rejecting.isEmpty())
        {
            return Decision.PASSED;
        }
        return new Decision(Kind.REJECT, null, Collections.unmodifiableList(rejecting));
    }

    /**
     * The rows of the {@code newMarkers} array of a rejected write: the report's new markers, most severe first,
     * at most {@link ModuleMarkers#MAX_ROWS}.
     *
     * @param report the report
     * @return {@code severity}, {@code checkId}, {@code line} (absent when unknown) and {@code message} per row;
     *         empty when the new markers are unknown
     */
    public static List<Map<String, Object>> rows(Report report)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (report.newMarkers == null)
        {
            return rows;
        }
        for (Entry entry : report.newMarkers)
        {
            if (rows.size() == ModuleMarkers.MAX_ROWS)
            {
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("severity", entry.severity == null ? "NONE" : entry.severity.name()); //$NON-NLS-1$ //$NON-NLS-2$
            row.put("checkId", entry.checkId); //$NON-NLS-1$
            if (entry.line != null)
            {
                row.put("line", entry.line); //$NON-NLS-1$
            }
            row.put("message", entry.message); //$NON-NLS-1$
            rows.add(row);
        }
        return rows;
    }

    /**
     * A short description of the first few rejecting markers for the error sentence.
     *
     * @param decision a {@link Kind#REJECT} decision
     * @param max the most markers to name
     * @return {@code checkId line L: message; ...}
     */
    public static String describe(Decision decision, int max)
    {
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (Entry entry : decision.rejecting)
        {
            if (shown == max)
            {
                break;
            }
            if (shown++ > 0)
            {
                text.append("; "); //$NON-NLS-1$
            }
            text.append(entry.checkId);
            if (entry.line != null)
            {
                text.append(" line ").append(entry.line); //$NON-NLS-1$
            }
            text.append(": ").append(entry.message); //$NON-NLS-1$
        }
        if (decision.rejecting.size() > max)
        {
            text.append("; ..."); //$NON-NLS-1$
        }
        return text.toString();
    }
}
