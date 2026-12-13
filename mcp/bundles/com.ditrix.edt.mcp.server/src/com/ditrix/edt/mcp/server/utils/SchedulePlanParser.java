/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ScheduleCalendar.months;
import static com.ditrix.edt.mcp.server.utils.ScheduleCalendar.weekDays;
import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.date;
import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.integer;
import static com.ditrix.edt.mcp.server.utils.SchedulePlanValues.time;
import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_DATE;
import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_TIME;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Daily;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Plan;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class SchedulePlanParser
{
    private SchedulePlanParser() { }

    private static final List<String> KEYS = List.of("beginDate", "endDate", "beginTime", "endTime", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "completionTime", "completionInterval", "repeatPeriodInDay", "repeatPause", "daysRepeatPeriod", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "weeksPeriod", "weekDays", "months", "dayInMonth", "weekDayInMonth", "dailySchedules"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    private static final List<String> DAILY_KEYS = List.of("beginTime", "endTime", "completionTime", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "completionInterval", "repeatPeriodInDay", "repeatPause"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    static Plan parse(JsonElement value)
    {
        if (value == null || !value.isJsonObject())
        {
            throw new IllegalArgumentException("'schedule' takes an object, e.g. {daysRepeatPeriod:1, " //$NON-NLS-1$
                + "beginTime:'08:00:00', weekDays:[1,2,3,4,5]}; {} resets to EDT's default schedule."); //$NON-NLS-1$
        }
        JsonObject object = value.getAsJsonObject();
        Map<String, JsonElement> given = properties(object);
        Plan d = Plan.defaults();
        String beginDate = given.containsKey("beginDate") ? date("beginDate", given.get("beginDate")) : d.beginDate(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String endDate = given.containsKey("endDate") ? date("endDate", given.get("endDate")) : d.endDate(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return validateDateRange(given, d, beginDate, endDate);
    }

    private static Map<String, JsonElement> properties(JsonObject object)
    {
        Map<String, JsonElement> given = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet())
        {
            String key = canonicalKey(entry.getKey(), KEYS, "", true); //$NON-NLS-1$
            if (given.put(key, entry.getValue()) != null)
            {
                throw new IllegalArgumentException("'" + key + "' is given twice (keys are case-insensitive). " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Give each key once."); //$NON-NLS-1$
            }
        }
        return given;
    }

    private static Plan validateDateRange(Map<String, JsonElement> given, Plan d, String beginDate, String endDate)
    {
        if (!DEFAULT_DATE.equals(beginDate) && !DEFAULT_DATE.equals(endDate) && endDate.compareTo(beginDate) < 0)
        {
            throw new IllegalArgumentException("'endDate' " + endDate + " precedes 'beginDate' " + beginDate //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ". Give an endDate on or after the beginDate, or '" + DEFAULT_DATE + "' for none."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<Daily> daily = new ArrayList<>();
        if (given.containsKey("dailySchedules")) //$NON-NLS-1$
        {
            JsonElement el = given.get("dailySchedules"); //$NON-NLS-1$
            if (!el.isJsonArray())
            {
                throw new IllegalArgumentException("'dailySchedules' takes an array of objects, e.g. " //$NON-NLS-1$
                    + "[{beginTime:'09:00:00'}]."); //$NON-NLS-1$
            }
            int index = 0;
            for (JsonElement item : el.getAsJsonArray())
            {
                daily.add(parseDaily(item, "dailySchedules[" + index++ + "]")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return new Plan(beginDate, endDate,
            time("beginTime", given.get("beginTime"), d.beginTime()), //$NON-NLS-1$ //$NON-NLS-2$
            time("endTime", given.get("endTime"), d.endTime()), //$NON-NLS-1$ //$NON-NLS-2$
            time("completionTime", given.get("completionTime"), d.completionTime()), //$NON-NLS-1$ //$NON-NLS-2$
            integer("completionInterval", given.get("completionInterval"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer("repeatPeriodInDay", given.get("repeatPeriodInDay"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer("repeatPause", given.get("repeatPause"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer("daysRepeatPeriod", given.get("daysRepeatPeriod"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer("weeksPeriod", given.get("weeksPeriod"), 1, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            weekDays(given.get("weekDays")), //$NON-NLS-1$
            months(given.get("months")), //$NON-NLS-1$
            integer("dayInMonth", given.get("dayInMonth"), 0, -31, 31), //$NON-NLS-1$ //$NON-NLS-2$
            integer("weekDayInMonth", given.get("weekDayInMonth"), 0, -7, 7), //$NON-NLS-1$ //$NON-NLS-2$
            Collections.unmodifiableList(daily));
    }

    private static Daily parseDaily(JsonElement item, String path)
    {
        if (item == null || !item.isJsonObject())
        {
            throw new IllegalArgumentException("'" + path + "' must be an object with " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", DAILY_KEYS) + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Map<String, JsonElement> given = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : item.getAsJsonObject().entrySet())
        {
            String key = canonicalKey(entry.getKey(), DAILY_KEYS, path + ".", false); //$NON-NLS-1$
            if (given.put(key, entry.getValue()) != null)
            {
                throw new IllegalArgumentException("'" + path + "." + key + "' is given twice. Give each key once."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        String p = path + "."; //$NON-NLS-1$
        return new Daily(time(p + "beginTime", given.get("beginTime"), DEFAULT_TIME), //$NON-NLS-1$ //$NON-NLS-2$
            time(p + "endTime", given.get("endTime"), DEFAULT_TIME), //$NON-NLS-1$ //$NON-NLS-2$
            time(p + "completionTime", given.get("completionTime"), DEFAULT_TIME), //$NON-NLS-1$ //$NON-NLS-2$
            integer(p + "completionInterval", given.get("completionInterval"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer(p + "repeatPeriodInDay", given.get("repeatPeriodInDay"), 0, 0, Integer.MAX_VALUE), //$NON-NLS-1$ //$NON-NLS-2$
            integer(p + "repeatPause", given.get("repeatPause"), 0, 0, Integer.MAX_VALUE)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String canonicalKey(String key, List<String> valid, String prefix, boolean top)
    {
        String lower = key.toLowerCase(Locale.ROOT);
        if (top && "detaileddailyschedules".equals(lower)) //$NON-NLS-1$
        {
            return "dailySchedules"; //$NON-NLS-1$
        }
        for (String candidate : valid)
        {
            if (candidate.toLowerCase(Locale.ROOT).equals(lower))
            {
                return candidate;
            }
        }
        StringBuilder message = new StringBuilder("Unknown schedule key '").append(prefix).append(key) //$NON-NLS-1$
            .append("'. Valid keys: ").append(String.join(", ", valid)).append('.'); //$NON-NLS-1$
        if ("periodicity".equals(lower)) //$NON-NLS-1$
        {
            message.append(" There is no periodicity key: daily = daysRepeatPeriod:1, weekly = weeksPeriod + " //$NON-NLS-1$
                + "weekDays, monthly = months + dayInMonth/weekDayInMonth, within a day = repeatPeriodInDay."); //$NON-NLS-1$
        }
        else if ("daysofweek".equals(lower)) //$NON-NLS-1$
        {
            message.append(" Did you mean weekDays?"); //$NON-NLS-1$
        }
        throw new IllegalArgumentException(message.toString());
    }
}
