// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

/** Aggregate, coverage and conservative interval/identity correlation; never presents a heuristic as a cause. */
public final class TechLogAnalysis
{
    public static final Set<String> PROBLEMS = Set.of("exceptions", "query-errors", "process-crashes", "lock-timeouts",
        "managed-deadlocks", "lock-waits", "dbms-locks", "slow-db", "slow-calls", "memory-peaks");

    private TechLogAnalysis() { }

    public static String normalizeSql(String sql)
    {
        return TechLogSql.normalizeSql(sql);
    }

    public static String hash(String key)
    {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(key.getBytes(StandardCharsets.UTF_8))).substring(0, 24); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static final class Group
    {
        public final String id, problem, key;
        public final int severity;
        public final List<Event> occurrences = new ArrayList<>();
        public double totalUs;
        public long maxUs, memoryPeak;
        Group(String problem, String key, int severity)
        { this.problem = problem; this.key = key; this.severity = severity; id = hash(problem + ":" + key); }
    }

    public static List<Group> ranked(Index index)
    {
        return index.groups.values().stream().sorted(Comparator.comparingInt((Group g) -> g.severity).reversed()
            .thenComparing(Comparator.comparingDouble((Group g) -> g.problem.equals("memory-peaks")
                ? g.memoryPeak : g.totalUs).reversed()).thenComparing(g -> g.id)).toList();
    }

    public static String summary(Index index, int limit, int offset)
    {
        StringBuilder out = new StringBuilder("# Technological log summary\n\n");
        out.append(header(index));
        List<Group> ranked = ranked(index);
        List<Group> all = ranked.stream().filter(g -> g.maxUs >= 1000
            || !List.of("slow-calls", "slow-db").contains(g.problem)).toList();
        int omitted = ranked.size() - all.size();
        int start = Math.min(offset, all.size()), end = Math.min(all.size(), start + limit);
        out.append("\n## Problems\n\nRanked by incident severity, then cumulative elapsed time (memory by peak). "
            + "Slow groups are candidates, not proven faults; nested DB/SDBL/CALL times overlap.\n\n")
            .append("Groups: ").append(all.size()).append(Pagination.pageNotice(start, end - start, all.size())).append("\n\n")
            .append(MarkdownUtils.tableHeader("groupId", "problemId (describe)", "Pattern / context", "Count", "Total ms", "Avg ms", "Max ms", "Peak bytes"));
        for (Group g : all.subList(start, end))
            out.append(MarkdownUtils.tableRow(g.id, g.problem, TechLogEventTable.clip(g.key, MAX_PATTERN_CHARS), "" + g.occurrences.size(), ms(g.totalUs),
                ms(g.totalUs / g.occurrences.size()), ms(g.maxUs), "" + g.memoryPeak));
        out.append("\n");
        if (omitted > 0) out.append(omitted).append(" slow groups under 1 ms omitted; manage_tech_log mode=export exportKind=groups lists every group.\n\n");
        out.append(coverage(index));
        return out.toString();
    }

    public static String header(Index index)
    {
        return TechLogCoverage.header(index);
    }

    public static String coverage(Index index)
    {
        return TechLogCoverage.coverage(index);
    }

    /**
     * The capture settings of a manifest {@link TechLogCapture.Manifest#parse} accepted.
     *
     * @param m the manifest, or {@code null} when it was not recognised
     * @param infobaseName whether to show the infobase filter by name (the plugin's own capture state) or only as set
     * @return the settings line
     */
    public static String captureSettings(TechLogCapture.Manifest m, boolean infobaseName)
    {
        if (m == null) return "unrecognised capture state";
        var o = m.options();
        StringBuilder out = new StringBuilder("profile=" + TechLogKnowledge.key("profiles", o.profile()) + "; startTime="
            + TechLogCoverage.localCaptureTime(m.startTime()) + "; ");
        if (m.stopTime() != null) out.append("stopTime=").append(TechLogCoverage.localCaptureTime(m.stopTime())).append("; ");
        out.append("status=").append(m.status()).append("; thresholdMs=").append(o.thresholdMs()).append("; ");
        if (!o.infobase().isEmpty()) out.append("infobase=").append(infobaseName ? o.infobase() : "(set)").append("; ");
        out.append("plans=").append(o.plans()).append("; dbmsLocks=").append(o.dbmsLocks()).append("; historyHours=")
            .append(o.historyHours()).append("; rotationMb=").append(o.rotationMb()).append("; extraEvents=")
            .append(o.extraEvents().stream().map(n -> TechLogKnowledge.key("events", n)).toList());
        return out.toString();
    }

    public static List<Event> details(Index index, String groupId)
    {
        Group group = index.groups.get(groupId);
        if (group == null) throw new IllegalArgumentException("Unknown groupId '" + groupId + "'. Repeat summary for this path and filters.");
        return group.occurrences;
    }

    public record Chain(List<Event> events, String completeness) { }

    public static Chain chain(Index index, String occurrenceId)
    {
        return TechLogCorrelation.chain(index, occurrenceId);
    }

    /** Real queries run to tens of KB; cells keep a prefix and the length, the CSV export keeps the full text. */
    public static final int MAX_PATTERN_CHARS = 400, MAX_TEXT_CHARS = 4000, MAX_PROPERTY_CHARS = 300, MAX_OUTPUT_CHARS = 80_000;

    public static String ms(double microseconds) { return String.format(Locale.ROOT, "%.3f", microseconds / 1000); }
}
