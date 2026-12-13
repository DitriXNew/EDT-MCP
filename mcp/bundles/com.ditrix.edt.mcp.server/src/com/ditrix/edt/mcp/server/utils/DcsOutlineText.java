/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.Enumerator;

/** Text formatting shared by the DCS structure outlines. */
final class DcsOutlineText
{
    private DcsOutlineText() { }

    /** Reads an EMF enum literal via the common {@link Enumerator} interface, never {@code null}. */
    static String enumLiteral(Enumerator value)
    {
        return value != null ? value.getName() : ""; //$NON-NLS-1$
    }

    /** Settings outlines use the generated enum constant token ({@code GREATER}, {@code ASC}). */
    static String settingsEnumLiteral(Enumerator value)
    {
        return value instanceof Enum<?> ? ((Enum<?>)value).name() : enumLiteral(value);
    }

    static String nameOrUnnamed(String name)
    {
        return nonEmpty(name) ? name : "(unnamed)"; //$NON-NLS-1$
    }

    static String emptyIfNull(String value)
    {
        return nonEmpty(value) ? value : ""; //$NON-NLS-1$
    }

    static boolean nonEmpty(String value)
    {
        return value != null && !value.isEmpty();
    }

    static void indent(StringBuilder sb, int depth)
    {
        for (int i = 0; i < depth; i++)
        {
            sb.append("  "); //$NON-NLS-1$
        }
    }

    /** Strips line breaks from a value embedded in a bullet-outline line, so it cannot break the outline. */
    static String escapeOutline(String text)
    {
        if (text == null)
        {
            return ""; //$NON-NLS-1$
        }
        return text.replace("\r", "").replace("\n", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
