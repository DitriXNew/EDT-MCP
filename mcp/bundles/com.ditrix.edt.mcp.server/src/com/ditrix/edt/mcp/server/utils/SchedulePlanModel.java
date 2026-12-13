/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_DATE;
import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.DEFAULT_TIME;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.schedule.model.DailySchedule;
import com._1c.g5.v8.dt.schedule.model.Months;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com._1c.g5.v8.dt.schedule.model.ScheduleFactory;
import com._1c.g5.v8.dt.schedule.model.WeekDays;
import com._1c.g5.v8.dt.schedule.model.util.ScheduleDateTimeUtil;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Daily;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Plan;

final class SchedulePlanModel
{
    private SchedulePlanModel() { }

    static Plan fromModel(Schedule schedule)
    {
        List<Integer> days = new ArrayList<>();
        for (int day = 0; day < 7; day++)
        {
            if (schedule.getWeekDays().contains(WeekDays.get(day)))
            {
                days.add(day);
            }
        }
        List<Integer> months = new ArrayList<>();
        for (int i = 0; i < 12; i++)
        {
            if (schedule.getMonths().contains(Months.get(i)))
            {
                months.add(i);
            }
        }
        List<Daily> daily = new ArrayList<>();
        for (DailySchedule item : schedule.getDailySchedules())
        {
            daily.add(new Daily(timeText(item.getBeginTime()), timeText(item.getEndTime()),
                timeText(item.getCompletionTime()), item.getCompletionInterval(), item.getRepeatPeriodInDay(),
                item.getRepeatPause()));
        }
        return new Plan(dateText(schedule.getBeginDate()), dateText(schedule.getEndDate()),
            timeText(schedule.getBeginTime()), timeText(schedule.getEndTime()),
            timeText(schedule.getCompletionTime()), schedule.getCompletionInterval(),
            schedule.getRepeatPeriodInDay(), schedule.getRepeatPause(), schedule.getDaysRepeatPeriod(),
            schedule.getWeeksPeriod(), Collections.unmodifiableList(days), Collections.unmodifiableList(months),
            schedule.getDayInMonth(), schedule.getWeekDayInMonth(), Collections.unmodifiableList(daily));
    }

    private static String dateText(java.util.Date date)
    {
        return date == null ? DEFAULT_DATE : ScheduleDateTimeUtil.dateToString(date);
    }

    private static String timeText(java.util.Date time)
    {
        return time == null ? DEFAULT_TIME : ScheduleDateTimeUtil.timeToString(time);
    }

    static void copyInto(Plan plan, Schedule target)
    {
        Plan current = fromModel(target);
        try
        {
            setDatesAndTimes(plan, current, target);
            setDailySchedules(plan, current, target);
        }
        catch (ParseException e)
        {
            throw new IllegalStateException("A validated schedule time or date was not parsed by EDT: " //$NON-NLS-1$
                + e.getMessage(), e);
        }
        target.setCompletionInterval(plan.completionInterval());
        target.setRepeatPeriodInDay(plan.repeatPeriodInDay());
        target.setRepeatPause(plan.repeatPause());
        target.setDaysRepeatPeriod(plan.daysRepeatPeriod());
        target.setWeeksPeriod(plan.weeksPeriod());
        if (!plan.weekDays().equals(current.weekDays()))
        {
            target.getWeekDays().clear();
            plan.weekDays().forEach(day -> target.getWeekDays().add(WeekDays.get(day)));
        }
        if (!plan.months().equals(current.months()))
        {
            target.getMonths().clear();
            plan.months().forEach(month -> target.getMonths().add(Months.get(month)));
        }
        target.setDayInMonth(plan.dayInMonth());
        target.setWeekDayInMonth(plan.weekDayInMonth());
    }

    private static void setDatesAndTimes(Plan plan, Plan current, Schedule target) throws ParseException
    {
        if (!plan.beginDate().equals(current.beginDate()))
        {
            target.setBeginDate(ScheduleDateTimeUtil.dateFromString(plan.beginDate()));
        }
        if (!plan.endDate().equals(current.endDate()))
        {
            target.setEndDate(ScheduleDateTimeUtil.dateFromString(plan.endDate()));
        }
        if (!plan.beginTime().equals(current.beginTime()))
        {
            target.setBeginTime(ScheduleDateTimeUtil.timeFromString(plan.beginTime()));
        }
        if (!plan.endTime().equals(current.endTime()))
        {
            target.setEndTime(ScheduleDateTimeUtil.timeFromString(plan.endTime()));
        }
        if (!plan.completionTime().equals(current.completionTime()))
        {
            target.setCompletionTime(ScheduleDateTimeUtil.timeFromString(plan.completionTime()));
        }
    }

    private static void setDailySchedules(Plan plan, Plan current, Schedule target) throws ParseException
    {
        if (!plan.dailySchedules().equals(current.dailySchedules()))
        {
            target.getDailySchedules().clear();
            for (Daily daily : plan.dailySchedules())
            {
                DailySchedule item = ScheduleFactory.eINSTANCE.createDailySchedule();
                item.setBeginTime(ScheduleDateTimeUtil.timeFromString(daily.beginTime()));
                item.setEndTime(ScheduleDateTimeUtil.timeFromString(daily.endTime()));
                item.setCompletionTime(ScheduleDateTimeUtil.timeFromString(daily.completionTime()));
                item.setCompletionInterval(daily.completionInterval());
                item.setRepeatPeriodInDay(daily.repeatPeriodInDay());
                item.setRepeatPause(daily.repeatPause());
                target.getDailySchedules().add(item);
            }
        }
    }
}
