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
    private static final String BEGIN_DATE = "beginDate"; //$NON-NLS-1$
    private static final String END_DATE = "endDate"; //$NON-NLS-1$
    private static final String BEGIN_TIME = "beginTime"; //$NON-NLS-1$
    private static final String END_TIME = "endTime"; //$NON-NLS-1$
    private static final String COMPLETION_TIME = "completionTime"; //$NON-NLS-1$
    private static final String COMPLETION_INTERVAL = "completionInterval"; //$NON-NLS-1$
    private static final String REPEAT_PERIOD_IN_DAY = "repeatPeriodInDay"; //$NON-NLS-1$
    private static final String REPEAT_PAUSE = "repeatPause"; //$NON-NLS-1$
    private static final String DAYS_REPEAT_PERIOD = "daysRepeatPeriod"; //$NON-NLS-1$
    private static final String WEEKS_PERIOD = "weeksPeriod"; //$NON-NLS-1$
    private static final String DAY_IN_MONTH = "dayInMonth"; //$NON-NLS-1$
    private static final String WEEK_DAY_IN_MONTH = "weekDayInMonth"; //$NON-NLS-1$
    private static final String DAILY_SCHEDULES = "dailySchedules"; //$NON-NLS-1$

    private SchedulePlanParser() { }

    private static final List<String> KEYS = List.of(BEGIN_DATE, END_DATE, BEGIN_TIME, END_TIME,
        COMPLETION_TIME, COMPLETION_INTERVAL, REPEAT_PERIOD_IN_DAY, REPEAT_PAUSE, DAYS_REPEAT_PERIOD,
        WEEKS_PERIOD, "weekDays", "months", DAY_IN_MONTH, WEEK_DAY_IN_MONTH, DAILY_SCHEDULES); //$NON-NLS-1$ //$NON-NLS-2$
    private static final List<String> DAILY_KEYS = List.of(BEGIN_TIME, END_TIME, COMPLETION_TIME,
        COMPLETION_INTERVAL, REPEAT_PERIOD_IN_DAY, REPEAT_PAUSE);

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
        String beginDate = given.containsKey(BEGIN_DATE) ? date(BEGIN_DATE, given.get(BEGIN_DATE)) : d.beginDate();
        String endDate = given.containsKey(END_DATE) ? date(END_DATE, given.get(END_DATE)) : d.endDate();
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
        if (given.containsKey(DAILY_SCHEDULES))
        {
            JsonElement el = given.get(DAILY_SCHEDULES);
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
            time(BEGIN_TIME, given.get(BEGIN_TIME), d.beginTime()),
            time(END_TIME, given.get(END_TIME), d.endTime()),
            time(COMPLETION_TIME, given.get(COMPLETION_TIME), d.completionTime()),
            integer(COMPLETION_INTERVAL, given.get(COMPLETION_INTERVAL), 0, 0, Integer.MAX_VALUE),
            integer(REPEAT_PERIOD_IN_DAY, given.get(REPEAT_PERIOD_IN_DAY), 0, 0, Integer.MAX_VALUE),
            integer(REPEAT_PAUSE, given.get(REPEAT_PAUSE), 0, 0, Integer.MAX_VALUE),
            integer(DAYS_REPEAT_PERIOD, given.get(DAYS_REPEAT_PERIOD), 0, 0, Integer.MAX_VALUE),
            integer(WEEKS_PERIOD, given.get(WEEKS_PERIOD), 1, 0, Integer.MAX_VALUE),
            weekDays(given.get("weekDays")), //$NON-NLS-1$
            months(given.get("months")), //$NON-NLS-1$
            integer(DAY_IN_MONTH, given.get(DAY_IN_MONTH), 0, -31, 31),
            integer(WEEK_DAY_IN_MONTH, given.get(WEEK_DAY_IN_MONTH), 0, -7, 7),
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
        return new Daily(time(p + BEGIN_TIME, given.get(BEGIN_TIME), DEFAULT_TIME),
            time(p + END_TIME, given.get(END_TIME), DEFAULT_TIME),
            time(p + COMPLETION_TIME, given.get(COMPLETION_TIME), DEFAULT_TIME),
            integer(p + COMPLETION_INTERVAL, given.get(COMPLETION_INTERVAL), 0, 0, Integer.MAX_VALUE),
            integer(p + REPEAT_PERIOD_IN_DAY, given.get(REPEAT_PERIOD_IN_DAY), 0, 0, Integer.MAX_VALUE),
            integer(p + REPEAT_PAUSE, given.get(REPEAT_PAUSE), 0, 0, Integer.MAX_VALUE));
    }

    private static String canonicalKey(String key, List<String> valid, String prefix, boolean top)
    {
        String lower = key.toLowerCase(Locale.ROOT);
        if (top && "detaileddailyschedules".equals(lower)) //$NON-NLS-1$
        {
            return DAILY_SCHEDULES;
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
