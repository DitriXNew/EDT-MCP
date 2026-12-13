// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

final class TechLogHolders
{
    private final Map<List<String>, List<Event>> sources = new LinkedHashMap<>();
    private final Set<List<String>> seen = new java.util.HashSet<>();
    private final Set<String> ids = new TreeSet<>();
    private int missing;

    private void add(List<String> key, Event event)
    {
        sources.computeIfAbsent(key, k -> new ArrayList<>()).add(event);
    }

    private void resolve(List<String> key, Set<Event> linked)
    {
        if (!seen.add(key)) return;
        List<Event> events = sources.getOrDefault(key, List.of());
        if (events.isEmpty()) missing++;
        for (Event e : events) { linked.add(e); ids.add(e.id()); }
    }

    static List<Event> link(Index index, Event root, List<Event> result, StringBuilder note)
    {
        TechLogHolders db = new TechLogHolders(), managed = new TechLogHolders();
        for (Event e : index.events)
            if (TechLogCorrelation.overlaps(e, root)) indexSources(e, db, managed);
        Set<Event> linked = new java.util.LinkedHashSet<>(result);
        for (Event victim : result)
        {
            if (!victim.lkpid().isBlank() && !victim.lksrc().isBlank())
                db.resolve(List.of(victim.node(), victim.infobase(), victim.lksrc(), victim.lkpid()), linked);
            for (String connection : tokens(victim.waits()))
                if (!connection.isBlank()) managed.resolve(List.of(victim.scope(), connection, victim.regions()), linked);
        }
        appendNotes(note, db, managed);
        return new ArrayList<>(linked);
    }

    private static void indexSources(Event e, TechLogHolders db, TechLogHolders managed)
    {
        if (!e.infobase().isBlank() && !e.dbpid().isBlank())
            for (String poll : tokens(e.lkaid()))
                if (!poll.isBlank()) db.add(List.of(e.node(), e.infobase(), e.dbpid(), poll), e);
        if (!e.connection().isBlank() && !e.regions().isBlank())
            managed.add(List.of(e.scope(), e.connection(), e.regions()), e);
    }

    private static void appendNotes(StringBuilder note, TechLogHolders db, TechLogHolders managed)
    {
        if (!db.ids.isEmpty()) note.append("Observed DBMS sources ").append(idList(db.ids))
            .append(" via lkpid/lkaid and lksrc/dbpid; carrier need not be acquiring SQL. ");
        if (!managed.ids.isEmpty()) note.append("Managed holder candidates ").append(idList(managed.ids))
            .append("; resource values, modes and transaction lifetime still require verification. ");
        if (db.missing > 0 || managed.missing > 0) note.append("INCOMPLETE: unresolved holder links: DBMS=")
            .append(db.missing).append(", managed=").append(managed.missing).append(". ");
    }

    private static Set<String> tokens(String value)
    { return new java.util.HashSet<>(List.of(value.split("[,;\\s]+"))); }

    private static String idList(Set<String> ids)
    {
        List<String> all = new ArrayList<>(ids);
        int shown = Math.min(20, all.size());
        return String.join(", ", all.subList(0, shown)) + Pagination.truncationNotice(shown, all.size());
    }
}
