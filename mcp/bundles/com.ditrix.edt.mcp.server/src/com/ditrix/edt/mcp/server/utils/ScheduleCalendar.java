/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.describe;
import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.exactInt;
import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.stringInt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

final class ScheduleCalendar
{
    private ScheduleCalendar() { }

    /** Names per stored weekday value (0=Sunday), lower case; the first is the EDT literal. */
    private static final String[][] WEEK_NAMES = {
        {"sun", "sunday", "вс", "воскресенье"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"mon", "monday", "пн", "понедельник"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"tue", "tuesday", "вт", "вторник"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"wed", "wednesday", "ср", "среда"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"thu", "thursday", "чт", "четверг"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"fri", "friday", "пт", "пятница"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"sat", "saturday", "сб", "суббота"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    /** Names per stored month value (0=January), lower case. */
    private static final String[][] MONTH_NAMES = {
        {"jan", "january", "янв", "январь"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"feb", "february", "фев", "февраль"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"mar", "march", "мар", "март"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"apr", "april", "апр", "апрель"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"may", "may", "май", "май"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"jun", "june", "июн", "июнь"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"jul", "july", "июл", "июль"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"aug", "august", "авг", "август"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"sep", "september", "сен", "сентябрь"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"oct", "october", "окт", "октябрь"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"nov", "november", "ноя", "ноябрь"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {"dec", "december", "дек", "декабрь"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    static List<Integer> allWeekDays()
    {
        List<Integer> all = new ArrayList<>();
        for (int day = 0; day < 7; day++)
        {
            all.add(day);
        }
        return Collections.unmodifiableList(all);
    }

    static List<Integer> allMonths()
    {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < 12; i++)
        {
            all.add(i);
        }
        return Collections.unmodifiableList(all);
    }

    static List<Integer> weekDays(JsonElement el)
    {
        if (el == null)
        {
            return allWeekDays();
        }
        return Collections.unmodifiableList(new ArrayList<>(new TreeSet<>(
            enumList("weekDays", el, 7, WEEK_NAMES, 1)))); //$NON-NLS-1$
    }

    static List<Integer> months(JsonElement el)
    {
        if (el == null)
        {
            return allMonths();
        }
        Set<Integer> months = enumList("months", el, 12, MONTH_NAMES, 0); //$NON-NLS-1$
        return Collections.unmodifiableList(new ArrayList<>(new TreeSet<>(months)));
    }

    /**
     * Reads a weekday / month list. Numbers run 1..{@code count}; {@code numberOffset} maps the platform
     * number to the stored value (weekdays: 7 = Sunday = 0, so stored = number % 7; months: stored =
     * number - 1).
     */
    private static Set<Integer> enumList(String key, JsonElement el, int count, String[][] names, int weekdays)
    {
        if (!el.isJsonArray())
        {
            throw new IllegalArgumentException("'" + key + "' takes an array, e.g. " //$NON-NLS-1$ //$NON-NLS-2$
                + (count == 7 ? "[1,2,3,4,5] or ['Mon','Fri']" : "[1,7,12] or ['Jan','Jul']") //$NON-NLS-1$ //$NON-NLS-2$
                + "; [] keeps the list empty, which EDT reads as all."); //$NON-NLS-1$
        }
        return collectEnumValues(key, el, count, names, weekdays);
    }

    private static Set<Integer> collectEnumValues(String key, JsonElement el, int count,
        String[][] names, int weekdays)
    {
        Set<Integer> result = new LinkedHashSet<>();
        int index = 0;
        for (JsonElement item : el.getAsJsonArray())
        {
            String path = key + "[" + index++ + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            Integer stored = enumItem(item, count, names, weekdays == 1);
            if (stored == null)
            {
                throw new IllegalArgumentException("'" + path + "' = " + describe(item) + " is out of range 1.." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + count + " (or " + (count == 7 ? "Mon..Sun, Пн..Вс" : "Jan..Dec, Янв..Дек") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + "). Use the number or the name."); //$NON-NLS-1$
            }
            if (!result.add(stored))
            {
                throw new IllegalArgumentException("'" + path + "' = " + describe(item) + " is a duplicate in '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + key + "'. List each value once."); //$NON-NLS-1$
            }
        }
        return result;
    }

    private static Integer enumItem(JsonElement item, int count, String[][] names, boolean weekdays)
    {
        if (item == null || !item.isJsonPrimitive())
        {
            return null;
        }
        JsonPrimitive primitive = item.getAsJsonPrimitive();
        if (primitive.isString())
        {
            String text = primitive.getAsString().trim();
            Integer number = stringInt(text);
            return number == null ? namedValue(text, names) : storedValue(number, count, weekdays);
        }
        return primitive.isNumber() ? storedValue(exactInt(primitive.getAsBigDecimal()), count, weekdays) : null;
    }

    private static Integer namedValue(String text, String[][] names)
    {
        String lower = text.toLowerCase(Locale.ROOT);
        for (int stored = 0; stored < names.length; stored++)
        {
            if (Arrays.asList(names[stored]).contains(lower))
            {
                return stored;
            }
        }
        return null;
    }

    private static Integer storedValue(Integer number, int count, boolean weekdays)
    {
        if (number == null || number < 1 || number > count)
        {
            return null;
        }
        return weekdays ? number % 7 : number - 1;
    }
}
