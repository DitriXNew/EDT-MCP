// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogEventTable;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogKnowledge;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader;

/** Read-only technological-log reference, aggregate and occurrence navigation. */
public class GetTechLogTool implements IMcpTool
{
    private static final String SUMMARY = "summary";
    private static final String DETAILS = "details";
    private static final String CHAIN = "chain";
    private static final String EVENTS = "events";
    private static final String EVENT = "event";
    private static final String PROPERTY = "property";
    private static final String MIN_DURATION_MS = "minDurationMs";
    private static final String CONTAINS = "contains";
    private static final String SESSION = "session";

    public static final String NAME = "get_tech_log";
    @Override public String getName() { return NAME; }
    @Override public String getDescription()
    {
        return "Analyze 1C JSON technological logs: problems first, then details and correlated chains; describe explains events and capture profiles. "
            + "Absent events do not prove absence of a problem. Full parameters and examples: call get_tool_guide('get_tech_log').";
    }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .enumProperty("mode", "Default summary; describe needs no path.", "describe", SUMMARY, DETAILS, CHAIN, EVENTS)
            .stringProperty("path", AllowedRoots.describe("JSON .log/.log.zip file or directory; required except describe."))
            .stringProperty(EVENT, "Event reference in describe, exact event filter in events.")
            .stringProperty(PROPERTY, "Property reference in describe; property name for contains in events.")
            .stringProperty("profile", "Capture profile reference in describe.")
            .stringProperty("problem", "Problem reference in describe; ids come from summary.")
            .stringProperty("groupId", "Group id from summary; required in details.")
            .stringProperty("occurrenceId", "Occurrence id from details/events; required in chain.")
            .integerProperty(MIN_DURATION_MS, "Minimum event duration in milliseconds; default 0.")
            .stringProperty(CONTAINS, "Case-insensitive substring in property; events only.")
            .stringProperty(SESSION, "Exact SessionID filter; events only.")
            .stringProperty("from", "ISO completion/interval lower bound; no timezone means platform local time.")
            .stringProperty("to", "ISO interval upper bound; same clock as log timestamps.")
            .integerProperty(McpKeys.LIMIT, "Page size, default 100, maximum 1000.")
            .integerProperty("offset", "Zero-based page offset, default 0.")
            .integerProperty("readBudgetMb", "Expanded-byte budget, default 64 MB, range 1..512.")
            .integerProperty("readBudgetSeconds", "Read time budget, default 10 seconds, range 1..30.").build();
    }
    @Override public ResponseType getResponseType() { return ResponseType.MARKDOWN; }
    @Override public boolean returnsInfobaseData() { return true; }

    @Override public String execute(Map<String, String> params)
    {
        // Answers name a location by its Allowed root; the 1C and temp folders stay unnamed.
        return TechLogCapture.user().hidden(read(params));
    }

    private static String read(Map<String, String> params)
    {
        String warning = TechLogCapture.user().warning();
        try
        {
            String mode = value(JsonUtils.extractStringArgument(params, "mode"), SUMMARY);
            String path = JsonUtils.extractStringArgument(params, "path");
            String event = JsonUtils.extractStringArgument(params, EVENT);
            String property = JsonUtils.extractStringArgument(params, PROPERTY);
            String profile = JsonUtils.extractStringArgument(params, "profile");
            String problem = JsonUtils.extractStringArgument(params, "problem");
            String groupId = JsonUtils.extractStringArgument(params, "groupId");
            String occurrenceId = JsonUtils.extractStringArgument(params, "occurrenceId");
            int minDuration = JsonNumbers.extractStrictInt(params, MIN_DURATION_MS, 0, 0, Integer.MAX_VALUE);
            String contains = JsonUtils.extractStringArgument(params, CONTAINS);
            String session = JsonUtils.extractStringArgument(params, SESSION);
            String from = JsonUtils.extractStringArgument(params, "from");
            String to = JsonUtils.extractStringArgument(params, "to");
            int limit = Pagination.clampLimit(JsonNumbers.extractStrictInt(params, McpKeys.LIMIT, 100, 1, Integer.MAX_VALUE), Pagination.MAX_LIMIT);
            int offset = JsonNumbers.extractStrictInt(params, "offset", 0, 0, Integer.MAX_VALUE);
            int mb = JsonNumbers.extractStrictInt(params, "readBudgetMb", 64, 1, TechLogReader.MAX_BUDGET_MB);
            int seconds = JsonNumbers.extractStrictInt(params, "readBudgetSeconds", 10, 1, TechLogReader.MAX_BUDGET_SECONDS);
            if (mode.equals("describe"))
            {
                return warning + describe(event, property, profile, problem);
            }
            if (!List.of(SUMMARY, DETAILS, CHAIN, EVENTS).contains(mode))
                throw new IllegalArgumentException("Unknown mode '" + mode + "'; use describe, summary, details, chain or events.");
            if (!present(path)) throw new IllegalArgumentException("path is required for " + mode + "; pass the '<root>/<path>' of a JSON log file/directory or use mode=describe. " + AllowedRoots.advice());
            String eventsOnly = eventsOnlyFilters(mode, event, minDuration, session, property, contains);
            if (eventsOnly != null) throw new IllegalArgumentException(eventsOnly);
            var index = TechLogReader.read(AllowedRoots.resolve(path, "path").path(), mb, seconds, from, to);
            if (mode.equals(SUMMARY)) return warning + TechLogAnalysis.summary(index, limit, offset);
            String header = warning + TechLogAnalysis.header(index) + "\n";
            try (var reads = new TechLogReader.ReadSession(mb, seconds))
            {
                if (mode.equals(DETAILS))
                {
                    return header + detailsPage(index, groupId, limit, offset, reads);
                }
                if (mode.equals(CHAIN))
                {
                    return header + chainPage(index, occurrenceId, limit, offset, reads);
                }
                if (present(contains) && !present(property))
                    throw new IllegalArgumentException("contains requires property in events; for example property=Context, contains=Module.");
                List<TechLogReader.Event> matches = new ArrayList<>();
                LocalDateTime lower = windowStart(from);
                LocalDateTime upper = windowEnd(to);
                for (var e : index.events)
                {
                    if (!filteredOut(e, event, minDuration, session, lower, upper) && containsMatch(reads, e, property, contains))
                    {
                        matches.add(e);
                    }
                }
                return header + TechLogEventTable.renderEvents(matches, limit, offset, reads);
            }
        }
        catch (Exception e) { return ToolResult.error(warning + "get_tech_log: " + e.getMessage()
            + ". Use mode=describe or get_tool_guide('get_tech_log') for supported inputs.").toJson(); }
    }

    /** The describe answer for the one given reference; empty category and id when none is given. */
    private static String describe(String event, String property, String profile, String problem)
    {
        List<String> categories = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        if (present(event)) { categories.add(EVENTS); ids.add(event); }
        if (present(property)) { categories.add("properties"); ids.add(property); }
        if (present(profile)) { categories.add("profiles"); ids.add(profile); }
        if (present(problem)) { categories.add("problems"); ids.add(problem); }
        if (ids.size() > 1) throw new IllegalArgumentException("describe accepts one of event, property, profile, problem; call it separately for each entry.");
        return TechLogKnowledge.describe(ids.isEmpty() ? "" : categories.get(0), ids.isEmpty() ? "" : ids.get(0));
    }

    /** The details page of one summary group. */
    private static String detailsPage(TechLogReader.Index index, String groupId, int limit, int offset,
        TechLogReader.ReadSession reads) throws IOException
    {
        if (!present(groupId)) throw new IllegalArgumentException("groupId is required in details; get it from summary for the same path and filters.");
        return TechLogEventTable.renderEvents(TechLogAnalysis.details(index, groupId), limit, offset, reads);
    }

    /** The correlated chain around one occurrence, anchored at that occurrence's start. */
    private static String chainPage(TechLogReader.Index index, String occurrenceId, int limit, int offset,
        TechLogReader.ReadSession reads) throws IOException
    {
        if (!present(occurrenceId)) throw new IllegalArgumentException("occurrenceId is required in chain; get it from details or events.");
        var chain = TechLogAnalysis.chain(index, occurrenceId);
        var anchor = chain.events().stream().filter(e -> e.id().equals(occurrenceId)).findFirst().orElseThrow();
        return chain.completeness() + "\n\n" + TechLogEventTable.renderEvents(chain.events(), limit, offset, reads, anchor.start());
    }

    /**
     * The refusal for event filters given outside events mode, or {@code null}. summary, details and chain
     * read every event in the from/to window, so a filter there would be dropped without a word.
     */
    static String eventsOnlyFilters(String mode, String event, int minDuration, String session, String property,
        String contains)
    {
        if (mode.equals(EVENTS)) return null;
        List<String> given = new ArrayList<>();
        if (present(event)) given.add(EVENT);
        if (minDuration > 0) given.add(MIN_DURATION_MS);
        if (present(session)) given.add(SESSION);
        if (present(property)) given.add(PROPERTY);
        if (present(contains)) given.add(CONTAINS);
        if (given.isEmpty()) return null;
        return String.join(", ", given) + (given.size() == 1 ? " applies" : " apply") + " in mode=events only; "
            + mode + " reads every event in the from/to window. Narrow it with from/to, or call mode=events with "
            + (given.size() == 1 ? "this filter." : "these filters.");
    }

    /** The start of the events window; open when {@code from} is not given. */
    private static LocalDateTime windowStart(String from)
    {
        return present(from) ? TechLogReader.lowerBound(from) : LocalDateTime.MIN;
    }

    /** The end of the events window; open when {@code to} is not given. */
    private static LocalDateTime windowEnd(String to)
    {
        return present(to) ? TechLogReader.upperBound(to) : LocalDateTime.MAX;
    }

    /** Whether an event fails the events-mode name, duration, session or time-window filter. */
    private static boolean filteredOut(TechLogReader.Event e, String event, int minDuration, String session,
        LocalDateTime lower, LocalDateTime upper)
    {
        return present(event) && !e.name().equalsIgnoreCase(event) || e.durationUs() < minDuration * 1000L
            || present(session) && !e.session().equals(session) || e.end().isBefore(lower) || e.end().isAfter(upper);
    }

    /** Whether the event's property contains the substring, case-insensitively; true when no substring is given. */
    private static boolean containsMatch(TechLogReader.ReadSession reads, TechLogReader.Event e, String property,
        String contains) throws IOException
    {
        return !present(contains) || TechLogReader.get(reads.read(e.pointer()), property)
            .toLowerCase(java.util.Locale.ROOT).contains(contains.toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }
    private static String value(String value, String fallback)
    { return present(value) ? value : fallback; }
}
