// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogAnalysis.Chain;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Event;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Index;

final class TechLogCorrelation
{
    private TechLogCorrelation() { }

    static Chain chain(Index index, String occurrenceId)
    {
        Event selected = index.events.stream().filter(e -> e.id().equals(occurrenceId)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown occurrenceId '" + occurrenceId + "'. Use details or events first."));
        List<Event> parents = index.events.stream().filter(e -> covers(e, selected))
            .sorted(Comparator.comparingLong(Event::durationUs).reversed()).toList();
        Event root = parents.isEmpty() ? selected : parents.get(0);
        List<Event> result = new ArrayList<>();
        result.add(selected);
        for (Event e : index.events)
            if (!e.equals(selected) && sameLane(e, root) && overlaps(e, root)) result.add(e);
        StringBuilder note = completeness(index, selected, parents.isEmpty());
        result = TechLogHolders.link(index, root, result, note);
        result.sort(Comparator.comparing(Event::start).thenComparing(Comparator.comparingLong(Event::durationUs).reversed()));
        return new Chain(List.copyOf(result), note.toString());
    }

    private static boolean covers(Event e, Event selected)
    {
        return e.name().equals("CALL") && (e.equals(selected) || sameLane(e, selected))
            && !e.start().isAfter(selected.start()) && !e.end().isBefore(selected.end());
    }

    static boolean overlaps(Event e, Event root)
    {
        return !e.end().isBefore(root.start()) && !e.start().isAfter(root.end());
    }

    private static StringBuilder completeness(Index index, Event selected, boolean missingParent)
    {
        StringBuilder note = new StringBuilder("Correlation is an interval/identity candidate, not a proven distributed trace. ");
        note.append("Node scope is inferred from source directories; keep nodes separate when copying logs. ");
        if (missingParent) note.append("INCOMPLETE: missing parent CALL. ");
        if (selected.pid().equals(selected.pointer().source().file().getFileName().toString()))
            note.append("INCOMPLETE: explicit process identity unavailable; file-scoped correlation cannot bridge rotation. ");
        if (selected.thread().isBlank()) note.append("INCOMPLETE: thread missing; session/connection candidates may include concurrent work. ");
        if (index.limited || index.rejected > 0 || index.incompleteTail > 0) note.append("INCOMPLETE: partial or rejected input. ");
        note.append("INCOMPLETE: other node not collected/coverage unproven; duration filtering may remove parents and lock holders. ");
        return note;
    }

    private static boolean conflicts(String a, String b)
    {
        return !a.isBlank() && !b.isBlank() && !a.equals(b);
    }

    private static boolean sameLane(Event a, Event b)
    {
        if (!a.scope().equals(b.scope())) return false;
        if (conflicts(a.connection(), b.connection()) || conflicts(a.session(), b.session())) return false;
        if (!a.thread().isBlank() && !b.thread().isBlank()) return a.thread().equals(b.thread());
        return !a.connection().isBlank() && a.connection().equals(b.connection())
            || !a.session().isBlank() && a.session().equals(b.session());
    }
}
