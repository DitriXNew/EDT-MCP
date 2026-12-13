/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Distinguishes omitted integer and boolean options from invalid or explicit values. */
final class SpreadsheetOptionalMembers
{
    private SpreadsheetOptionalMembers()
    {
    }

    /**
     * Reads an optional integer member bounded to {@code [0, max]}. Absent (or an explicit {@code null})
     * yields a {@code null} value - the feature stays UNSET - while {@code 0} is a real value.
     *
     * @param unitHint an extra clause naming the platform's unit, appended to the range error; may be
     *            {@code null}
     */
    static IntResult boundedInt(JsonObject entry, String where, String key, int max, String unitHint)
    {
        if (!SpreadsheetJson.has(entry, key))
        {
            return IntResult.ok(null);
        }
        Integer value = SpreadsheetJson.intMember(entry, key);
        if (value == null || value.intValue() < 0 || value.intValue() > max)
        {
            String range = max == Integer.MAX_VALUE ? "a non-negative integer" //$NON-NLS-1$
                : "an integer in 0.." + max; //$NON-NLS-1$
            return IntResult.failed("A '" + where + "' entry's '" + key + "' must be " + range //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (unitHint == null ? "" : " (" + unitHint + ")") + ", got " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + entry.get(key) + "."); //$NON-NLS-1$
        }
        return IntResult.ok(value);
    }

    /**
     * Reads an optional boolean member. Absent (or an explicit {@code null}) yields {@code null} - the
     * feature stays UNSET - while an explicit {@code false} is a real value that overrides inheritance.
     */
    static BoolResult optionalBool(JsonObject entry, String where, String key)
    {
        if (!SpreadsheetJson.has(entry, key))
        {
            return BoolResult.ok(null);
        }
        Boolean value = boolMember(entry, key);
        if (value == null)
        {
            return BoolResult.failed("A '" + where + "' entry's '" + key + "' must be a boolean, got " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + entry.get(key) + "."); //$NON-NLS-1$
        }
        return BoolResult.ok(value);
    }

    /** An optional integer member's resolved value ({@code null} = absent) or a ready error. */
    static final class IntResult
    {
        final Integer value;
        final String error;

        private IntResult(Integer value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static IntResult ok(Integer value)
        {
            return new IntResult(value, null);
        }

        static IntResult failed(String error)
        {
            return new IntResult(null, error);
        }
    }

    /** An optional boolean member's resolved value ({@code null} = absent) or a ready error. */
    static final class BoolResult
    {
        final Boolean value;
        final String error;

        private BoolResult(Boolean value, String error)
        {
            this.value = value;
            this.error = error;
        }

        static BoolResult ok(Boolean value)
        {
            return new BoolResult(value, null);
        }

        static BoolResult failed(String error)
        {
            return new BoolResult(null, error);
        }
    }
    static Boolean boolMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null; // NOSONAR intentional tri-state Boolean; null (absent) is distinct from false
        }
        JsonElement element = obj.get(name);
        if (element == null || !element.isJsonPrimitive())
        {
            return null; // NOSONAR intentional tri-state Boolean; null (absent) is distinct from false
        }
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        if (primitive.isBoolean())
        {
            return Boolean.valueOf(primitive.getAsBoolean());
        }
        return booleanToken(primitive.getAsString());
    }

    private static Boolean booleanToken(String token)
    {
        String s = token.trim().toLowerCase(Locale.ROOT);
        return switch (s)
        {
            case "true", "1", "yes" -> Boolean.TRUE; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "false", "0", "no" -> Boolean.FALSE; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> null; // An unrecognized token is treated as absent.
        };
    }
}
