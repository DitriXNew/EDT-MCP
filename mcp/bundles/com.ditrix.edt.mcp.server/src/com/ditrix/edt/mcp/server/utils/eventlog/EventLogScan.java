/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The mutable scan accumulator: the window buffer plus the matched/scanned/truncated totals. */
final class EventLogScan
{
    /** The window buffer (ascending: the page itself; descending: the newest window matches). */
    final List<EventRecord> buffer = new ArrayList<>();

    /** The number of records that matched the filter so far. */
    long matched;

    /** The number of records tokenised so far. */
    long scanned;

    /** Whether the scan cap stopped the walk early. */
    boolean truncated;

    /** Complete records dropped at decoding, across the partitions read. */
    long skipped;

    /** Newest decoded record date across the partitions read ({@code 0} = none). */
    long newestDateRaw;

    /** Whether the directory's newest partition was read through to its end. */
    boolean newestPartitionRead;

    /**
     * Whether the newest partition's last record was not decoded (cut off at its end, or a
     * complete record that failed to decode): the date of its last decoded event is then not
     * proof of where the log ends. A skipped record in the middle does not set this.
     */
    boolean newestPartitionUndecoded;

    /** Whether the newest partition's last complete record was skipped (not the torn tail). */
    boolean newestTrailingSkipped;

    /** The partitions that ended inside a record, in the order read. */
    final List<Path> incompleteParts = new ArrayList<>();

    void collect(Path part, Path newestPartition, LgpParser.Stats here)
    {
        this.scanned += here.tokenized;
        this.skipped += here.skipped;
        if (here.incompleteTail)
        {
            this.incompleteParts.add(part);
        }
        this.newestPartitionRead |= part.equals(newestPartition);
        if (part.equals(newestPartition) && (here.trailingUndecodable || here.incompleteTail))
        {
            this.newestPartitionUndecoded = true;
            this.newestTrailingSkipped = here.trailingUndecodable;
        }
        this.newestDateRaw = Math.max(this.newestDateRaw, here.newestDateRaw);
    }

    /**
     * Builds the warnings that keep a stale, cut-short or partly undecodable log from reading as
     * "no events". Silent when the requested window lies inside the log.
     *
     * @param q the query
     * @param newestIso the newest decoded record date, or {@code null}
     * @param modifiedIso the last-modified time of the newest partition, or {@code null}
     * @param newestPartition the newest partition of the directory, or {@code null}
     * @param anyPartitionRead whether the window selected at least one partition
     * @return the warnings (possibly empty)
     */
    List<String> buildWarnings(EventLogQuery q, String newestIso,
        String modifiedIso, Path newestPartition, boolean anyPartitionRead)
    {
        List<String> warnings = new ArrayList<>();
        appendCoverage(warnings, q, newestIso, modifiedIso, anyPartitionRead);
        for (Path part : this.incompleteParts)
        {
            String name = String.valueOf(part.getFileName());
            warnings.add(part.equals(newestPartition)
                ? "Log file " + name + " ends in the middle of a record (the file may still be written to);"
                    + " the last event may be missing or incomplete, so where the log ends is not established."
                : "Log file " + name + " ends in the middle of a record (a truncated copy);"
                    + " events after that point are missing.");
        }
        if (this.skipped > 0)
        {
            warnings.add(this.skipped + " record(s) could not be decoded and were skipped"
                + (this.newestTrailingSkipped ? "; where the log ends is not established." : "."));
        }
        return warnings;
    }

    private void appendCoverage(List<String> warnings, EventLogQuery q, String newestIso, String modifiedIso,
        boolean anyPartitionRead)
    {
        if (newestIso == null)
        {
            // Nothing selected (e.g. the window precedes the first partition) is an ordinary empty result.
            if (anyPartitionRead)
            {
                warnings.add("No decodable events were found in the log files read.");
            }
        }
        else if (this.newestPartitionRead && !this.newestPartitionUndecoded && q.dateFromRaw > 0
            && q.dateFromRaw > this.newestDateRaw)
        {
            // The log ends before the requested window: either nothing happened or the files
            // lack the recent tail (not flushed by 1C yet, or an outdated copy). The log dates
            // carry no time zone; the file time is in the host's zone, hence the note.
            // Not said when the newest partition's last record is undecoded (skipped or cut off):
            // the newest DECODED date is then not where the log ends, and the warnings below say so.
            warnings.add("The log ends at " + newestIso
                + (modifiedIso == null ? "" : " (file modified " + modifiedIso + ", host time zone)")
                + "; there are no events after it in the files read. 1C may not have flushed"
                + " newer events to disk yet, or logDir holds an outdated copy.");
        }
    }
}
