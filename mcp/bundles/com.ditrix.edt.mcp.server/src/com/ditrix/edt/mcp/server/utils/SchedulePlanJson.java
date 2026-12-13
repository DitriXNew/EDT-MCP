/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_TIME;

import java.util.LinkedHashMap;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Daily;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Plan;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class SchedulePlanJson
{
    private SchedulePlanJson() { }

    /** The stored weekday values (0=Sunday) in the order the platform lists them, Monday first (rendering only). */
    private static final int[] WEEK_ORDER = {1, 2, 3, 4, 5, 6, 0};
    private static final String[] WEEK_LITERALS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
    private static final String[] MONTH_LITERALS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "Sep", "Oct", "Nov", "Dec"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    static JsonObject toJson(Plan p, boolean all)
    {
        Plan d = Plan.defaults();
        JsonObject json = new JsonObject();
        putString(json, "beginDate", p.beginDate(), d.beginDate(), all); //$NON-NLS-1$
        putString(json, "endDate", p.endDate(), d.endDate(), all); //$NON-NLS-1$
        putString(json, "beginTime", p.beginTime(), d.beginTime(), all); //$NON-NLS-1$
        putString(json, "endTime", p.endTime(), d.endTime(), all); //$NON-NLS-1$
        putString(json, "completionTime", p.completionTime(), d.completionTime(), all); //$NON-NLS-1$
        putInt(json, "completionInterval", p.completionInterval(), d.completionInterval(), all); //$NON-NLS-1$
        putInt(json, "repeatPeriodInDay", p.repeatPeriodInDay(), d.repeatPeriodInDay(), all); //$NON-NLS-1$
        putInt(json, "repeatPause", p.repeatPause(), d.repeatPause(), all); //$NON-NLS-1$
        putInt(json, "daysRepeatPeriod", p.daysRepeatPeriod(), d.daysRepeatPeriod(), all); //$NON-NLS-1$
        putInt(json, "weeksPeriod", p.weeksPeriod(), d.weeksPeriod(), all); //$NON-NLS-1$
        putCalendar(json, p, d, all);
        putInt(json, "dayInMonth", p.dayInMonth(), d.dayInMonth(), all); //$NON-NLS-1$
        putInt(json, "weekDayInMonth", p.weekDayInMonth(), d.weekDayInMonth(), all); //$NON-NLS-1$
        if (all || !p.dailySchedules().isEmpty())
        {
            JsonArray array = new JsonArray();
            for (Daily daily : p.dailySchedules())
            {
                JsonObject item = new JsonObject();
                putString(item, "beginTime", daily.beginTime(), DEFAULT_TIME, all); //$NON-NLS-1$
                putString(item, "endTime", daily.endTime(), DEFAULT_TIME, all); //$NON-NLS-1$
                putString(item, "completionTime", daily.completionTime(), DEFAULT_TIME, all); //$NON-NLS-1$
                putInt(item, "completionInterval", daily.completionInterval(), 0, all); //$NON-NLS-1$
                putInt(item, "repeatPeriodInDay", daily.repeatPeriodInDay(), 0, all); //$NON-NLS-1$
                putInt(item, "repeatPause", daily.repeatPause(), 0, all); //$NON-NLS-1$
                array.add(item);
            }
            json.add("dailySchedules", array); //$NON-NLS-1$
        }
        return json;
    }

    private static void putCalendar(JsonObject json, Plan p, Plan d, boolean all)
    {
        if (all || !p.weekDays().equals(d.weekDays()))
        {
            JsonArray array = new JsonArray();
            for (int day : WEEK_ORDER)
            {
                if (p.weekDays().contains(day))
                {
                    array.add(WEEK_LITERALS[day]);
                }
            }
            json.add("weekDays", array); //$NON-NLS-1$
        }
        if (all || !p.months().equals(d.months()))
        {
            JsonArray array = new JsonArray();
            p.months().forEach(month -> array.add(MONTH_LITERALS[month]));
            json.add("months", array); //$NON-NLS-1$
        }
    }

    private static void putString(JsonObject json, String key, String value, String fallback, boolean all)
    {
        if (all || !value.equals(fallback))
        {
            json.addProperty(key, value);
        }
    }

    private static void putInt(JsonObject json, String key, int value, int fallback, boolean all)
    {
        if (all || value != fallback)
        {
            json.addProperty(key, value);
        }
    }

    static Map<String, String> flatten(Plan plan)
    {
        Map<String, String> flat = new LinkedHashMap<>();
        JsonObject json = toJson(plan, true);
        for (Map.Entry<String, JsonElement> entry : json.entrySet())
        {
            if (!"dailySchedules".equals(entry.getKey())) //$NON-NLS-1$
            {
                flat.put(entry.getKey(), entry.getValue().toString());
            }
        }
        int index = 0;
        for (Daily daily : plan.dailySchedules())
        {
            flat.put("dailySchedules[" + index++ + "]", daily.toString()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        flat.put("dailySchedules.size", Integer.toString(plan.dailySchedules().size())); //$NON-NLS-1$
        return flat;
    }
}
