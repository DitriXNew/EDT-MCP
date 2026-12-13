/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Suggests nearby parameter names without changing the arguments supplied by the caller. */
final class ArgumentSuggestions
{
    /** A suggestion is offered when the key is this many edits (or fewer) from a declared parameter. */
    private static final int MAX_EDITS = 2;

    private ArgumentSuggestions() { }

    /** Unknown key to the closest declared parameter within {@link #MAX_EDITS}, case-insensitively. */
    static Map<String, String> closest(List<String> unknown, Set<String> declared)
    {
        Map<String, String> hints = new LinkedHashMap<>();
        for (String key : unknown)
        {
            String best = null;
            int bestDistance = MAX_EDITS + 1;
            for (String candidate : declared)
            {
                int distance = distance(key.toLowerCase(Locale.ROOT), candidate.toLowerCase(Locale.ROOT));
                if (distance < bestDistance)
                {
                    best = candidate;
                    bestDistance = distance;
                }
            }
            if (best != null)
            {
                hints.put(key, best);
            }
        }
        return hints;
    }

    private static int distance(String a, String b)
    {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
        {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++)
            {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }
}
