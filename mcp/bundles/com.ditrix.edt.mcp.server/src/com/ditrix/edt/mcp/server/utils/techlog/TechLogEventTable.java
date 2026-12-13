// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.MAX_OUTPUT_CHARS;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.MAX_PROPERTY_CHARS;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.MAX_TEXT_CHARS;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.ms;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.get;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;

public final class TechLogEventTable
{
    private TechLogEventTable() { }

    public static String renderEvents(List<Event> events, int limit, int offset) throws IOException
    {
        try (var session = new TechLogReader.ReadSession(64, 10)) { return renderEvents(events, limit, offset, session); }
    }

    public static String renderEvents(List<Event> events, int limit, int offset, TechLogReader.ReadSession session) throws IOException
    {
        return renderEvents(events, limit, offset, session, null);
    }

    public static String renderEvents(List<Event> events, int limit, int offset, TechLogReader.ReadSession session,
        LocalDateTime anchorStart) throws IOException
    {
        int start = Math.min(offset, events.size()), end = Math.min(events.size(), start + limit);
        StringBuilder out = new StringBuilder("Occurrences: " + events.size()
            + Pagination.pageNotice(start, end - start, events.size()) + "\n\n");
        List<String> columns = new ArrayList<>(List.of("occurrenceId", "End time", "Duration ms", "Event", "Process", "Session", "User", "Connection", "Context", "SQL / query", "Plan", "All properties / provenance"));
        if (anchorStart != null) columns.add(1, "Offset from anchor start ms");
        out.append(MarkdownUtils.tableHeader(columns.toArray(String[]::new)));
        int rendered = 0;
        for (Event e : events.subList(start, end))
        {
            if (rendered > 0 && out.length() > MAX_OUTPUT_CHARS)
            {
                out.append("\nOutput budget reached after ").append(rendered).append(" rows; continue with offset=")
                    .append(start + rendered).append(".\n");
                break;
            }
            Map<String, String> p = session.read(e.pointer());
            Map<String, String> clipped = new java.util.LinkedHashMap<>();
            p.forEach((key, value) -> clipped.put(key, clip(value, MAX_PROPERTY_CHARS)));
            List<String> cells = new ArrayList<>(List.of(e.id(), e.end().toString(), ms(e.durationUs()), e.name(), e.process(),
                e.session(), get(p, "Usr"), e.connection(), clip(get(p, "Context"), MAX_TEXT_CHARS),
                clip(get(p, "Sql") + get(p, "Sdbl") + get(p, "Query"), MAX_TEXT_CHARS),
                clip(get(p, "planSQLText"), MAX_TEXT_CHARS), clipped + " @ " + e.pointer().source().file().getFileName()
                + (e.pointer().source().member().isEmpty() ? "" : "!" + e.pointer().source().member()) + "#" + e.pointer().offset()));
            if (anchorStart != null)
            {
                java.time.Duration delta = java.time.Duration.between(anchorStart, e.start());
                double microseconds = delta.getSeconds() * 1_000_000.0 + delta.getNano() / 1000.0;
                cells.add(1, (delta.isNegative() ? "" : "+") + ms(microseconds) + " ms");
            }
            out.append(MarkdownUtils.tableRow(cells.toArray(String[]::new)));
            rendered++;
        }
        return out.toString();
    }

    static String clip(String text, int max)
    {
        if (text == null || text.length() <= max) return text;
        return text.substring(0, max) + "… [" + text.length() + " chars; full text: manage_tech_log mode=export]";
    }
}
