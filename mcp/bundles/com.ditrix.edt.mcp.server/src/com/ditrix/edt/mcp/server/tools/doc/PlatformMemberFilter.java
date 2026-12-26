/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * One lookup's filter. Only the requested sections feed it. Keep the aliases seen during the
 * normal scan and pay the cost of ranking them only on a miss, without reloading enum values.
 */
final class PlatformMemberFilter
{
    private final String typeName;
    private final String query;
    private final String folded;
    private final List<String> candidates = new ArrayList<>();
    boolean valuesUnavailable;

    PlatformMemberFilter(String typeName, String query)
    {
        this.typeName = typeName;
        this.query = query;
        folded = query == null ? "" : query.strip().toLowerCase(Locale.ROOT); //$NON-NLS-1$
    }

    boolean active()
    {
        return !folded.isEmpty();
    }

    boolean matches(String en, String ru)
    {
        if (!active() || contains(en) || contains(ru))
        {
            return true;
        }
        candidates.add(en);
        candidates.add(ru);
        return false;
    }

    /** Whether the query is this member's whole name rather than a part of it. */
    boolean names(String en, String ru)
    {
        return active() && (folded.equals(fold(en)) || folded.equals(fold(ru)));
    }

    private static String fold(String name)
    {
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    private boolean contains(String name)
    {
        return name != null && name.toLowerCase(Locale.ROOT).contains(folded);
    }

    String miss(String kind)
    {
        String type = PlatformNameIndex.oneLine(typeName);
        if (valuesUnavailable)
        {
            return ToolResult.error("Cannot check memberName on " + type
                + " because its enumeration values could not be read. Retry after the platform model loads.").toJson();
        }
        String label = kind == null || kind.isBlank() || PlatformMemberSections.MEMBER_ALL.equalsIgnoreCase(kind)
            ? "member" : kind.toLowerCase(Locale.ROOT); //$NON-NLS-1$
        String subject = "Member not found on " + type
            + ("member".equals(label) ? ": " : " (" + label + "): ");
        String hint = "Omit memberName to list members or change memberType.";
        PlatformNameIndex names = new PlatformNameIndex(query.strip());
        candidates.forEach(names::accept);
        if (names.total() == 0)
        {
            return ToolResult.error(subject + PlatformNameIndex.oneLine(query) + ". " + hint).toJson();
        }
        return names.buildNotFoundBanner(subject, query, label + " names", hint);
    }
}
