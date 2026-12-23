/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

/** UTF-16 boundaries for cutting text: a cut never splits a surrogate pair. Has no EDT dependency. */
public final class Utf16Boundaries
{
    private Utf16Boundaries()
    {
        // Utility class - no instantiation
    }

    /**
     * Returns an end boundary at or before {@code end}, and at or after {@code start}, that does not split a
     * surrogate pair.
     *
     * @param value the text
     * @param start the lowest boundary allowed
     * @param end the wanted end boundary
     * @return the end boundary to cut at
     */
    public static int safeEndAtOrBefore(String value, int start, int end)
    {
        int bounded = Math.max(start, Math.min(end, value.length()));
        if (bounded > start && bounded < value.length()
            && Character.isHighSurrogate(value.charAt(bounded - 1))
            && Character.isLowSurrogate(value.charAt(bounded)))
        {
            return bounded - 1;
        }
        return bounded;
    }
}
