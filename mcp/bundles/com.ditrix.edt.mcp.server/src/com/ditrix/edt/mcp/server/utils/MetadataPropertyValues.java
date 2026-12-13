// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.google.gson.JsonElement;

/** Reads and normalizes property values consistently for batch checks and writes. */
public final class MetadataPropertyValues
{
    private MetadataPropertyValues()
    {
    }

    public static boolean isMissingOrEmptyString(JsonElement raw)
    {
        return raw == null || raw.isJsonNull() || raw.isJsonPrimitive()
            && raw.getAsJsonPrimitive().isString() && raw.getAsString().isEmpty();
    }

    public static String strictString(JsonElement raw)
    {
        return raw != null && !raw.isJsonNull() && raw.isJsonPrimitive()
            && raw.getAsJsonPrimitive().isString() ? raw.getAsString() : null;
    }

    public static boolean isBlank(String value)
    {
        return value == null || value.trim().isEmpty();
    }

    public static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    public static Boolean parseBoolean(String value)
    {
        if (value == null)
        {
            return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return Boolean.TRUE;
        }
        if ("false".equals(v) || "0".equals(v) || "no".equals(v)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return Boolean.FALSE;
        }
        return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
    }

    public static Integer parseInteger(String value)
    {
        try
        {
            return JsonNumbers.extractStrictInt(java.util.Collections.singletonMap("value", value), //$NON-NLS-1$
                "value", 0, Integer.MIN_VALUE, Integer.MAX_VALUE); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    public static Long parseLong(String value)
    {
        return JsonNumbers.parseExactDecimalLong(value);
    }

    /** Normalizes yo only in comments. Other plain strings can be identifiers such as XDTO namespaces. */
    public static String normalizeStringPropertyValue(String name, String value,
        MdNameNormalizer.Report normReport)
    {
        return "comment".equalsIgnoreCase(name) ? normReport.apply(name, value) : value; //$NON-NLS-1$
    }
}
