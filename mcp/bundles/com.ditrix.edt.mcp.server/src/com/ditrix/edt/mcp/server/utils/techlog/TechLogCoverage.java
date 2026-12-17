// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.captureSettings;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

final class TechLogCoverage
{
    private TechLogCoverage() { }

    static String header(Index index)
    {
        TreeSet<String> processes = new TreeSet<>();
        LocalDateTime first = null, last = null;
        for (Event e : index.events)
        {
            processes.add(e.process());
            if (first == null || e.start().isBefore(first)) first = e.start();
            if (last == null || e.end().isAfter(last)) last = e.end();
        }
        String text = "Files: " + index.files + "; events read: " + index.readEvents + "; events indexed: " + index.events.size() + "; rejected: " + index.rejected
            + "; incomplete-tail: " + index.incompleteTail + ". Read " + mb(index.bytesRead) + " of " + mb(index.totalBytes)
            + " MB (expanded JSON bytes, including zip members)"
            + (index.skippedFiles > 0 ? "; " + index.skippedFiles + " file(s) of hours ended before from skipped unread" : "")
            + ".\n\nTime span: " + first + " → " + last
            + ". Event times are local to the machine that wrote them.\n\nProcesses: " + MarkdownUtils.escapeMarkdown(processes.toString())
            + infobases(index) + ".\n";
        if (index.limited) text += "\nINCOMPLETE: " + index.limitReason + ".\n";
        if (index.rejected > 0) text += "\nRejected lines (showing " + index.errors.size() + " of " + index.rejected
            + "): " + MarkdownUtils.escapeMarkdown(String.join("; ", index.errors)) + "\n";
        return text;
    }

    private static String infobases(Index index)
    {
        if (!index.infobases.isEmpty())
        {
            return "; infobases: " + MarkdownUtils.escapeMarkdown(index.infobases.toString()); //$NON-NLS-1$
        }
        return index.processNames.isEmpty()
            ? "; infobase: not recorded (file infobases do not write IB)" //$NON-NLS-1$
            : "; IB not recorded; p:processName: " + MarkdownUtils.escapeMarkdown(index.processNames.toString()) //$NON-NLS-1$
                + " (infobase names for server processes)"; //$NON-NLS-1$
    }

    static String coverage(Index index)
    {
        Set<String> enabled = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TechLogReader.Capture capture = index.capture;
        boolean known = capture.manifest() != null;
        String profile = known ? TechLogKnowledge.key("profiles", capture.manifest().options().profile()) : "unknown";
        if (known) enabled.addAll(capture.manifest().options().events());
        StringBuilder out = new StringBuilder("## Coverage\n\n" + capture.note()
            + "\n\nAbsent ≠ no problem. Duration/infobase filters, unfinished operations, generating elements, version and missing nodes can hide evidence.\n\n");
        if (known) out.append("Capture settings: ").append(MarkdownUtils.escapeMarkdown(captureSettings(capture.manifest(), false))).append("\n\n");
        appendKinds(out, index, enabled, known, profile);
        return out.toString();
    }

    private static void appendKinds(StringBuilder out, Index index, Set<String> enabled, boolean known, String profile)
    {
        Set<String> names = new TreeSet<>(TechLogKnowledge.entries("events").keySet()); names.addAll(index.kinds.keySet());
        List<String> present = new ArrayList<>(), silent = new ArrayList<>(), off = new ArrayList<>();
        for (String kind : names)
        {
            int count = index.kinds.getOrDefault(kind, 0);
            if (count > 0) present.add(kind + " " + count);
            else if (known && !enabled.contains(kind)) off.add(kind);
            else silent.add(kind);
        }
        out.append("- Present: ").append(present.isEmpty() ? "none" : String.join(", ", present)).append("\n");
        out.append("- ").append(absentLabel(index, known))
            .append(silent.isEmpty() ? "none" : String.join(", ", silent)).append("\n");
        if (known) out.append("- Not enabled by profile ").append(profile).append(": ")
            .append(off.isEmpty() ? "none" : String.join(", ", off)).append("\n");
    }

    private static String absentLabel(Index index, boolean known)
    {
        List<String> incomplete = new ArrayList<>();
        if (index.limited) incomplete.add("before the scan stopped");
        if (index.incompleteTail > 0) incomplete.add("unfinished tail");
        if (index.rejected > 0) incomplete.add("rejected records");
        if (!known)
        {
            return "Absent, capture enablement unknown: "; //$NON-NLS-1$
        }
        return !incomplete.isEmpty()
            ? "Enabled, none seen in incomplete input (" + String.join("; ", incomplete) + "): " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : "Enabled, none occurred in the collected data: "; //$NON-NLS-1$
    }

    private static String mb(long bytes) { return String.format(Locale.ROOT, "%.3f", bytes / 1048576.0); }

    static String localCaptureTime(java.time.Instant instant)
    {
        return instant.atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT));
    }
}
