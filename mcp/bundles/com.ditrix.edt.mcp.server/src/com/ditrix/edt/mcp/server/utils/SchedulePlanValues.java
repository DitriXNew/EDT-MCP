/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_DATE;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

final class SchedulePlanValues
{
    private SchedulePlanValues() { }

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}"); //$NON-NLS-1$
    private static final Pattern TIME = Pattern.compile("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?"); //$NON-NLS-1$

    static String date(String key, JsonElement el)
    {
        String text = el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString().trim() : null;
        if (text != null && DATE.matcher(text).matches())
        {
            try
            {
                LocalDate parsed = LocalDate.parse(text);
                if (parsed.getYear() >= 1 && parsed.getYear() <= 3999)
                {
                    return text;
                }
            }
            catch (DateTimeParseException e)
            {
                // reported below
            }
        }
        throw new IllegalArgumentException("'" + key + "' " + describe(el) //$NON-NLS-1$ //$NON-NLS-2$
            + " is not a valid date YYYY-MM-DD in 0001-01-01..3999-12-31 ('" + DEFAULT_DATE //$NON-NLS-1$
            + "' = empty). Pass e.g. '2026-07-01'."); //$NON-NLS-1$
    }

    static String time(String key, JsonElement el, String fallback)
    {
        if (el == null)
        {
            return fallback;
        }
        String text = el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString().trim() : null;
        return parseTime(key, el, text);
    }

    private static String parseTime(String key, JsonElement el, String text)
    {
        if (text != null)
        {
            Matcher m = TIME.matcher(text);
            if (m.matches())
            {
                int hour = Integer.parseInt(m.group(1));
                int minute = Integer.parseInt(m.group(2));
                int second = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
                if (hour <= 23 && minute <= 59 && second <= 59)
                {
                    return String.format(Locale.ROOT, "%02d:%02d:%02d", hour, minute, second); //$NON-NLS-1$
                }
            }
        }
        throw new IllegalArgumentException("'" + key + "' " + describe(el) //$NON-NLS-1$ //$NON-NLS-2$
            + " is not a time HH:MM[:SS] in 00:00:00..23:59:59. Pass e.g. '08:00:00'."); //$NON-NLS-1$
    }

    static int integer(String key, JsonElement el, int fallback, int min, int max)
    {
        if (el == null)
        {
            return fallback;
        }
        Integer parsed = null;
        if (el.isJsonPrimitive())
        {
            JsonPrimitive primitive = el.getAsJsonPrimitive();
            if (primitive.isNumber())
            {
                parsed = exactInt(primitive.getAsBigDecimal());
            }
            else if (primitive.isString())
            {
                parsed = stringInt(primitive.getAsString());
            }
        }
        return requireIntegerRange(key, el, min, max, parsed);
    }

    private static int requireIntegerRange(String key, JsonElement el, int min, int max, Integer parsed)
    {
        if (parsed == null)
        {
            throw new IllegalArgumentException("'" + key + "' " + describe(el) //$NON-NLS-1$ //$NON-NLS-2$
                + " is not an integer. Pass a whole number, e.g. 1."); //$NON-NLS-1$
        }
        if (parsed < min || parsed > max)
        {
            throw new IllegalArgumentException("'" + key + "' = " + parsed //$NON-NLS-1$ //$NON-NLS-2$
                + (max == Integer.MAX_VALUE ? " must be >= " + min : " is out of range " + min + ".." + max) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + ". Pass a value in range."); //$NON-NLS-1$
        }
        return parsed;
    }

    static Integer exactInt(BigDecimal number)
    {
        try
        {
            return number.intValueExact();
        }
        catch (ArithmeticException e)
        {
            return null;
        }
    }

    static Integer stringInt(String text)
    {
        String trimmed = text.trim();
        if (!trimmed.matches("[+-]?\\d{1,10}")) //$NON-NLS-1$
        {
            return null;
        }
        return exactInt(new BigDecimal(trimmed));
    }

    static String describe(JsonElement el)
    {
        return el == null || el.isJsonNull() ? "null" : el.toString(); //$NON-NLS-1$
    }
}
