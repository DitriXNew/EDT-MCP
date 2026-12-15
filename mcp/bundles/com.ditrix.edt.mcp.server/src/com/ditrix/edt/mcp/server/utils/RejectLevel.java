/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;

/**
 * How severe a marker the write added must be for {@code write_module_source} to undo the write
 * ({@code rejectOnNewMarkers}, issue #1067). The wire values are exact and lower-case; the declaration order is
 * the index stored in the Preferences ({@link #preferenceIndex()}), so it must never be reordered.
 */
public enum RejectLevel
{
    /** Never undo the write. */
    NONE("none"), //$NON-NLS-1$
    /** Undo on a new marker of ERRORS, BLOCKER or CRITICAL severity: the same class the metadata writes report as errors. */
    ERRORS("errors"), //$NON-NLS-1$
    /** Undo on a new marker of the {@link #ERRORS} class or MAJOR. */
    MAJOR("major"), //$NON-NLS-1$
    /** Undo on any new marker, whatever its severity (including none). */
    ALL("all"); //$NON-NLS-1$

    private final String wire;

    RejectLevel(String wire)
    {
        this.wire = wire;
    }

    /** @return the value of the {@code rejectOnNewMarkers} parameter */
    public String wire()
    {
        return wire;
    }

    /** @return the position in the declaration order, which is what the Preferences store */
    public int preferenceIndex()
    {
        return ordinal();
    }

    /**
     * @param severity the severity of a new marker, may be {@code null}
     * @return whether a new marker of that severity makes the write be undone at this level; a {@code null}
     *         severity is covered only by {@link #ALL}
     */
    public boolean covers(MarkerSeverity severity)
    {
        switch (this)
        {
        case ALL:
            return true;
        case MAJOR:
            return severity != null && (WrittenObjectMarkers.ERROR_CLASS.contains(severity) || severity == MarkerSeverity.MAJOR);
        case ERRORS:
            return severity != null && WrittenObjectMarkers.ERROR_CLASS.contains(severity);
        case NONE:
        default:
            return false;
        }
    }

    /**
     * @param wire the parameter value, matched exactly (case-sensitive)
     * @return the level, or {@code null} when it is not one of {@link #wires()}
     */
    public static RejectLevel fromWire(String wire)
    {
        for (RejectLevel level : values())
        {
            if (level.wire.equals(wire))
            {
                return level;
            }
        }
        return null;
    }

    /**
     * @param index a Preferences index; out of range is clamped to the nearest level
     * @return the level
     */
    public static RejectLevel fromPreferenceIndex(int index)
    {
        // The last level at or below the index, or the first level when the index is below them all.
        RejectLevel nearest = null;
        for (RejectLevel level : values())
        {
            if (nearest == null || level.preferenceIndex() <= index)
            {
                nearest = level;
            }
        }
        return nearest;
    }

    /** @return the wire values in declaration order */
    public static List<String> wires()
    {
        List<String> wires = new ArrayList<>();
        for (RejectLevel level : values())
        {
            wires.add(level.wire);
        }
        return Collections.unmodifiableList(wires);
    }
}
