// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.hash;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.normalizeSql;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.get;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.number;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.Group;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

final class TechLogGroups
{
    private static final String DESCR = "Descr";

    private TechLogGroups() { }

    private static final java.util.regex.Pattern CRASH = java.util.regex.Pattern.compile(
        "crash|abnormal|fatal|unexpected|exception|\\u0430\\u0432\\u0430\\u0440|\\u043d\\u0435\\u0448\\u0442\\u0430\\u0442");
    private static final Set<String> DB = Set.of("DBMSSQL", "DBPOSTGRS", "DBV8DBENG", "SDBL");

    static void aggregate(Index index, Event event, Map<String, String> p)
    {
        String name = event.name();
        switch (name)
        {
            case "EXCP" -> add(index, event, "exceptions", normalizeSql(get(p, DESCR)), 90, 0);
            case "QERR" -> add(index, event, "query-errors", normalizeSql(get(p, DESCR)), 85, 0);
            case "PROC" -> process(index, event, p);
            case "TTIMEOUT" -> add(index, event, "lock-timeouts", event.regions(), 95, 0);
            case "TDEADLOCK" -> add(index, event, "managed-deadlocks", get(p, "DeadlockConnectionIntersections"), 98, 0);
            case "TLOCK" -> {
                if (!event.waits().isBlank()) add(index, event, "lock-waits", event.regions(), 75, 0);
            }
            case "CALL" -> call(index, event, p);
            default -> { /* Every other event feeds only the shared DB and lock checks below. */ }
        }
        database(index, event, p);
    }

    private static void process(Index index, Event event, Map<String, String> p)
    {
        String state = get(p, "Func") + " " + get(p, DESCR) + " " + get(p, "Txt") + " " + get(p, "Event");
        if (CRASH.matcher(state.toLowerCase(Locale.ROOT)).find())
            add(index, event, "process-crashes", normalizeSql(state), 100, 0);
    }

    private static void call(Index index, Event event, Map<String, String> p)
    {
        add(index, event, "slow-calls", get(p, "Context"), 50, 0);
        long memory = number(p, "MemoryPeak");
        if (memory > 0) add(index, event, "memory-peaks", get(p, "Context"), 40, memory);
    }

    private static void database(Index index, Event event, Map<String, String> p)
    {
        String name = event.name();
        String statement = name.equals("SDBL") && !get(p, "Sdbl").isBlank() ? get(p, "Sdbl") : get(p, "Sql");
        if (DB.contains(name) && !statement.isBlank())
            add(index, event, "slow-db", name + ": " + normalizeSql(statement), 60, 0);
        if (get(p, "lka").equals("1") || get(p, "lkp").equals("1"))
            add(index, event, "dbms-locks", "source=" + get(p, "lka") + "; victim=" + get(p, "lkp")
                + "; source connection=" + get(p, "lksrc"), 80, 0);
    }

    private static void add(Index index, Event e, String problem, String key, int severity, long memory)
    {
        String id = hash(problem + ":" + key);
        Group g = index.groups.computeIfAbsent(id, k -> new Group(problem, key, severity));
        g.occurrences.add(e); g.totalUs += e.durationUs(); g.maxUs = Math.max(g.maxUs, e.durationUs());
        g.memoryPeak = Math.max(g.memoryPeak, memory);
        index.weight += 16;
        if (g.occurrences.size() == 1) index.weight += key.length() * 2L + 256;
    }
}
