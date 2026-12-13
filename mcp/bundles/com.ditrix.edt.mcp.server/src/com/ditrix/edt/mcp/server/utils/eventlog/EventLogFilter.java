/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.eventlog;

import java.util.Locale;
import java.util.function.Predicate;

record EventLogFilter(EventLogQuery query) implements Predicate<EventRecord>
{
    /**
     * Parses an ISO date/datetime into a packed {@code YYYYMMDDhhmmss} bound, or
     * {@code null} for a {@code null}/blank input (the caller then leaves its default).
     * A bare date ({@code YYYY-MM-DD}, length 10) snaps to the start of the day for a lower
     * bound (midnight, via {@link LgpParser#fromIso(String)}) and to the end of the day for
     * an upper bound ({@code 23:59:59}), making a bare upper bound inclusive of that day.
     *
     * @param iso the ISO date/datetime (may be {@code null}/blank)
     * @param upper {@code true} to snap a bare date to end-of-day (inclusive upper bound)
     * @return the packed bound, or {@code null} when {@code iso} is null/blank
     */
    static Long parseBound(String iso, boolean upper)
    {
        if (iso == null)
        {
            return null;
        }
        String s = iso.trim();
        if (s.isEmpty())
        {
            return null;
        }
        if (upper && s.length() == 10)
        {
            s = s + "T23:59:59";
        }
        return Long.valueOf(LgpParser.fromIso(s));
    }

    @Override
    public boolean test(EventRecord ev)
    {
        return matchesPeriod(ev) && matchesExactSets(ev) && matchesSubstrings(ev) && matchesSession(ev);
    }

    /**
     * @return whether the record's date falls inside the configured {@code [from, to]} window.
     */
    private boolean matchesPeriod(EventRecord ev)
    {
        return ev.dateRaw >= query.dateFromRaw && ev.dateRaw <= query.dateToRaw;
    }

    /**
     * @return whether the record passes the exact-value set filters (severity, user,
     *         application, event); an empty set is pass-through.
     */
    private boolean matchesExactSets(EventRecord ev)
    {
        if (!query.severities.isEmpty() && !query.severities.contains(ev.severityCode))
        {
            return false;
        }
        if (!query.users.isEmpty() && (ev.user == null || !query.users.contains(ev.user)))
        {
            return false;
        }
        if (!query.applications.isEmpty()
            && (ev.application == null || !query.applications.contains(ev.application)))
        {
            return false;
        }
        return query.events.isEmpty() || (ev.event != null && query.events.contains(ev.event));
    }

    /**
     * @return whether the record passes the case-insensitive substring filters (event name,
     *         comment, metadata full name); an unset needle is pass-through.
     */
    private boolean matchesSubstrings(EventRecord ev)
    {
        if (!containsIgnoreCase(ev.event, query.eventContains))
        {
            return false;
        }
        if (!containsIgnoreCase(ev.comment, query.commentContains))
        {
            return false;
        }
        return containsIgnoreCase(ev.metadata, query.metadataContains);
    }

    /**
     * @return whether the record passes the session filter; an empty set is pass-through.
     */
    private boolean matchesSession(EventRecord ev)
    {
        return query.sessions.isEmpty() || query.sessions.contains(Long.valueOf(ev.session));
    }

    /**
     * @return {@code true} when {@code needle} is null/empty (no constraint) or
     *         {@code haystack} contains it case-insensitively; {@code false} when a
     *         non-empty needle is set but {@code haystack} is null or lacks it.
     */
    private static boolean containsIgnoreCase(String haystack, String needle)
    {
        if (needle == null || needle.isEmpty())
        {
            return true;
        }
        if (haystack == null)
        {
            return false;
        }
        return haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }
}
