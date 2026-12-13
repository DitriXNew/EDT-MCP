/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;

import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Applies primitive qualifiers using the platform defaults. */
final class MetadataTypeQualifiers
{
    private MetadataTypeQualifiers()
    {
    }

    static void applyQualifiers(TypeDescription td, JsonObject item, String primitive)
    {
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            Integer length = asInt(item.get("length")); //$NON-NLS-1$
            if (length != null)
            {
                StringQualifiers q = McoreFactory.eINSTANCE.createStringQualifiers();
                q.setLength(length.intValue());
                q.setFixed(asBool(item.get("fixed"), false)); //$NON-NLS-1$
                td.setStringQualifiers(q);
            }
        }
        else if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            Integer precision = asInt(item.get("precision")); //$NON-NLS-1$
            if (precision != null)
            {
                Integer scale = asInt(item.get("scale")); //$NON-NLS-1$
                NumberQualifiers q = McoreFactory.eINSTANCE.createNumberQualifiers();
                q.setPrecision(precision.intValue());
                q.setScale(scale != null ? scale.intValue() : 0);
                q.setNonNegative(asBool(item.get("nonNegative"), false)); //$NON-NLS-1$
                td.setNumberQualifiers(q);
            }
        }
        else if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            DateQualifiers q = McoreFactory.eINSTANCE.createDateQualifiers();
            q.setDateFractions(parseFractions(asString(item.get("fractions")))); //$NON-NLS-1$
            td.setDateQualifiers(q);
        }
    }

    /** Parses the date-fractions name; defaults to date+time. */
    static DateFractions parseFractions(String fractions)
    {
        if (fractions == null)
        {
            return DateFractions.DATE_TIME;
        }
        switch (fractions.trim().toLowerCase(Locale.ROOT))
        {
            case "date": //$NON-NLS-1$
                return DateFractions.DATE;
            case "time": //$NON-NLS-1$
                return DateFractions.TIME;
            case "datetime": //$NON-NLS-1$
            default:
                return DateFractions.DATE_TIME;
        }
    }

    static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static Integer asInt(JsonElement el)
    {
        try
        {
            return (el != null && el.isJsonPrimitive()) ? Integer.valueOf(el.getAsInt()) : null;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static boolean asBool(JsonElement el, boolean dflt)
    {
        if (el == null || !el.isJsonPrimitive())
        {
            return dflt;
        }
        try
        {
            return el.getAsBoolean();
        }
        catch (Exception e)
        {
            return dflt;
        }
    }
}
