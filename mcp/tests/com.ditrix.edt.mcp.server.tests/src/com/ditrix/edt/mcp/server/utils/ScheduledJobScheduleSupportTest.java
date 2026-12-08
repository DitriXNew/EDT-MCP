/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.schedule.model.Months;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com._1c.g5.v8.dt.schedule.model.ScheduleFactory;
import com._1c.g5.v8.dt.schedule.model.WeekDays;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Plan;
import com.google.gson.JsonParser;

/** Unit tests for {@link ScheduledJobScheduleSupport} and the schedule property's introspection (#1145). */
public class ScheduledJobScheduleSupportTest
{
    private static Plan parse(String json)
    {
        return ScheduledJobScheduleSupport.parse(JsonParser.parseString(json));
    }

    private static String refusal(String json)
    {
        try
        {
            ScheduledJobScheduleSupport.parse(JsonParser.parseString(json));
        }
        catch (IllegalArgumentException e)
        {
            return e.getMessage();
        }
        fail("Expected a refusal for " + json);
        return null;
    }

    private static void assertRefused(String json, String... fragments)
    {
        String message = refusal(json);
        for (String fragment : fragments)
        {
            assertTrue("'" + message + "' should contain '" + fragment + "'", message.contains(fragment));
        }
    }

    @Test
    public void testEmptyObjectIsEdtDefault()
    {
        Plan plan = parse("{}");
        assertEquals(Plan.defaults(), plan);
        assertEquals(1, plan.weeksPeriod());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 0), plan.weekDays());
        assertEquals(12, plan.months().size());
        assertEquals("{}", ScheduledJobScheduleSupport.render(plan));
    }

    @Test
    public void testParseEveryKeyAndNormalizesTime()
    {
        Plan plan = parse("{\"beginDate\":\"2026-07-01\",\"endDate\":\"2027-01-31\",\"beginTime\":\"08:00\","
            + "\"endTime\":\"18:30:15\",\"completionTime\":\"23:59:59\",\"completionInterval\":5,"
            + "\"repeatPeriodInDay\":\"3600\",\"repeatPause\":7,\"daysRepeatPeriod\":2,\"weeksPeriod\":3,"
            + "\"dayInMonth\":-1,\"weekDayInMonth\":2}");
        assertEquals("2026-07-01", plan.beginDate());
        assertEquals("2027-01-31", plan.endDate());
        assertEquals("08:00:00", plan.beginTime());
        assertEquals("18:30:15", plan.endTime());
        assertEquals("23:59:59", plan.completionTime());
        assertEquals(5, plan.completionInterval());
        assertEquals(3600, plan.repeatPeriodInDay());
        assertEquals(7, plan.repeatPause());
        assertEquals(2, plan.daysRepeatPeriod());
        assertEquals(3, plan.weeksPeriod());
        assertEquals(-1, plan.dayInMonth());
        assertEquals(2, plan.weekDayInMonth());
    }

    @Test
    public void testKeysAreCaseInsensitiveAndPlatformAliasWorks()
    {
        Plan plan = parse("{\"BeginTime\":\"09:00\",\"WEEKSPERIOD\":2,"
            + "\"DetailedDailySchedules\":[{\"BeginTime\":\"10:00\"}]}");
        assertEquals("09:00:00", plan.beginTime());
        assertEquals(2, plan.weeksPeriod());
        assertEquals(1, plan.dailySchedules().size());
        assertEquals("10:00:00", plan.dailySchedules().get(0).beginTime());
    }

    @Test
    public void testWeekDaysNumbersMapToZeroBasedStorage()
    {
        // platform 1=Mon..7=Sun; stored 0=Sun, 1=Mon..6=Sat, listed Monday first
        assertEquals(List.of(1, 2, 3, 4, 5), parse("{\"weekDays\":[1,2,3,4,5]}").weekDays());
        assertEquals(List.of(6, 0), parse("{\"weekDays\":[7,6]}").weekDays());
        assertEquals(List.of(0), parse("{\"weekDays\":[7]}").weekDays());
    }

    @Test
    public void testWeekDaysNamesEnglishAndRussian()
    {
        assertEquals(List.of(1, 5), parse("{\"weekDays\":[\"Fri\",\"Monday\"]}").weekDays());
        assertEquals(List.of(1, 3, 0), parse("{\"weekDays\":[\"Пн\",\"Среда\",\"воскресенье\"]}").weekDays());
        assertEquals(List.of(2), parse("{\"weekDays\":[\"2\"]}").weekDays());
    }

    @Test
    public void testMonthsNumbersAndNames()
    {
        assertEquals(List.of(0, 6, 11), parse("{\"months\":[12,1,7]}").months());
        assertEquals(List.of(0, 2, 11), parse("{\"months\":[\"Dec\",\"Март\",\"Январь\"]}").months());
    }

    @Test
    public void testEmptyListsMeanAll()
    {
        Plan plan = parse("{\"weekDays\":[],\"months\":[]}");
        assertEquals(Plan.defaults().weekDays(), plan.weekDays());
        assertEquals(Plan.defaults().months(), plan.months());
    }

    @Test
    public void testReplaceWholeOmittedKeysReturnToDefaults()
    {
        Plan plan = parse("{\"repeatPeriodInDay\":3600}");
        assertEquals(3600, plan.repeatPeriodInDay());
        assertEquals(0, plan.daysRepeatPeriod());
        assertEquals("00:00:00", plan.beginTime());
        assertEquals(7, plan.weekDays().size());
    }

    @Test
    public void testRefusals()
    {
        assertRefused("[]", "takes an object", "{} resets");
        assertRefused("\"x\"", "takes an object");
        assertRefused("{\"periodicity\":\"daily\"}", "'periodicity'", "daysRepeatPeriod", "Valid keys");
        assertRefused("{\"daysOfWeek\":[1]}", "'daysOfWeek'", "weekDays");
        assertRefused("{\"months\":[1,13]}", "'months[1]'", "13", "1..12");
        assertRefused("{\"months\":[0]}", "'months[0]'");
        assertRefused("{\"weekDays\":[0]}", "'weekDays[0]'", "1..7");
        assertRefused("{\"weekDays\":[8]}", "'weekDays[0]'");
        assertRefused("{\"weekDays\":[1,\"Mon\"]}", "duplicate", "'weekDays[1]'");
        assertRefused("{\"weekDays\":\"Mon\"}", "'weekDays' takes an array");
        assertRefused("{\"beginTime\":\"25:00\"}", "'beginTime'", "HH:MM");
        assertRefused("{\"beginTime\":\"8\"}", "'beginTime'");
        assertRefused("{\"endTime\":\"08:60\"}", "'endTime'");
        assertRefused("{\"beginDate\":\"2026-02-30\"}", "'beginDate'", "YYYY-MM-DD");
        assertRefused("{\"beginDate\":\"4000-01-01\"}", "'beginDate'");
        assertRefused("{\"beginDate\":\"2026-05-01\",\"endDate\":\"2026-04-01\"}", "'endDate'", "precedes");
        assertRefused("{\"weeksPeriod\":0}", "'weeksPeriod'", ">= 1");
        assertRefused("{\"dayInMonth\":32}", "'dayInMonth'", "-31..31");
        assertRefused("{\"dayInMonth\":-32}", "'dayInMonth'");
        assertRefused("{\"weekDayInMonth\":8}", "'weekDayInMonth'", "-7..7");
        assertRefused("{\"repeatPause\":-1}", "'repeatPause'", ">= 0");
        assertRefused("{\"daysRepeatPeriod\":1.5}", "'daysRepeatPeriod'", "integer");
        assertRefused("{\"daysRepeatPeriod\":true}", "'daysRepeatPeriod'");
        assertRefused("{\"weeksPeriod\":\"x\"}", "'weeksPeriod'");
        assertRefused("{\"beginTime\":\"08:00\",\"BEGINTIME\":\"09:00\"}", "given twice");
    }

    @Test
    public void testDailyScheduleRefusalsCarryIndexPath()
    {
        assertRefused("{\"dailySchedules\":[{},{\"beginTime\":\"99:00\"}]}", "'dailySchedules[1].beginTime'");
        assertRefused("{\"dailySchedules\":[{\"x\":1}]}", "dailySchedules[0].x");
        assertRefused("{\"dailySchedules\":[{\"repeatPause\":-3}]}", "'dailySchedules[0].repeatPause'");
        assertRefused("{\"dailySchedules\":[1]}", "'dailySchedules[0]' must be an object");
        assertRefused("{\"dailySchedules\":{}}", "'dailySchedules' takes an array");
    }

    @Test
    public void testRenderCompactOrderAndOmission()
    {
        Plan plan = parse("{\"weekDays\":[5,1],\"beginTime\":\"03:00\",\"daysRepeatPeriod\":1,"
            + "\"months\":[\"Jan\"]}");
        assertEquals("{\"beginTime\":\"03:00:00\",\"daysRepeatPeriod\":1,\"weekDays\":[\"Mon\",\"Fri\"],"
            + "\"months\":[\"Jan\"]}", ScheduledJobScheduleSupport.render(plan));
        String identity = ScheduledJobScheduleSupport.identity(plan);
        assertTrue(identity.contains("\"beginDate\":\"0001-01-01\""));
        assertTrue(identity.contains("\"dailySchedules\":[]"));
        assertFalse(ScheduledJobScheduleSupport.identity(Plan.defaults()).equals(identity));
    }

    @Test
    public void testRoundTripRenderParseThroughModel()
    {
        String[] inputs = {"{}", "{\"daysRepeatPeriod\":1,\"beginTime\":\"03:00\"}",
            "{\"beginDate\":\"2026-07-01\",\"endDate\":\"2027-01-31\",\"weeksPeriod\":2,"
                + "\"weekDays\":[\"Пн\",7],\"months\":[3,4,5],\"dayInMonth\":-1,\"weekDayInMonth\":-2,"
                + "\"dailySchedules\":[{\"beginTime\":\"09:00\",\"repeatPause\":30},{}]}"};
        for (String input : inputs)
        {
            Plan plan = parse(input);
            Schedule schedule = ScheduleFactory.eINSTANCE.createSchedule();
            ScheduledJobScheduleSupport.copyInto(plan, schedule);
            assertNull(input, ScheduledJobScheduleSupport.firstDifference(plan, schedule));
            Plan read = ScheduledJobScheduleSupport.fromModel(schedule);
            assertEquals(input, plan, read);
            String rendered = ScheduledJobScheduleSupport.render(read);
            assertEquals(input, plan, parse(rendered));
            assertEquals(rendered, ScheduledJobScheduleSupport.render(parse(rendered)));
        }
    }

    @Test
    public void testCopyIntoWritesStoredEnumValues()
    {
        Schedule schedule = ScheduleFactory.eINSTANCE.createSchedule();
        ScheduledJobScheduleSupport.copyInto(parse("{\"weekDays\":[7,1],\"months\":[12]}"), schedule);
        assertEquals(List.of(WeekDays.MONDAY, WeekDays.SUNDAY), schedule.getWeekDays());
        assertEquals(List.of(Months.DECEMBER), schedule.getMonths());
        assertEquals("Mon", WeekDays.MONDAY.getLiteral());
        assertEquals("Sun", WeekDays.SUNDAY.getLiteral());
        assertEquals("Dec", Months.DECEMBER.getLiteral());
    }

    @Test
    public void testFirstDifferenceDetectsTamperedFeature()
    {
        Plan plan = parse("{\"daysRepeatPeriod\":1,\"dailySchedules\":[{\"beginTime\":\"09:00\"}]}");
        Schedule schedule = ScheduleFactory.eINSTANCE.createSchedule();
        ScheduledJobScheduleSupport.copyInto(plan, schedule);
        schedule.setDaysRepeatPeriod(2);
        assertEquals("daysRepeatPeriod", ScheduledJobScheduleSupport.firstDifference(plan, schedule));
        schedule.setDaysRepeatPeriod(1);
        schedule.getDailySchedules().clear();
        assertNotNull(ScheduledJobScheduleSupport.firstDifference(plan, schedule));
    }

    @Test
    public void testIntrospectorListsScheduleOnScheduledJobOnly()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setName("Job");
        PropertyInfo found = null;
        for (PropertyInfo info : MetadataPropertyIntrospector.introspect(job))
        {
            if ("schedule".equals(info.name))
            {
                found = info;
            }
        }
        assertNotNull(found);
        assertEquals(ValueKind.SCHEDULE, found.valueKind);
        assertEquals(List.of(ScheduledJobScheduleSupport.SHAPE), found.allowedValues);
        assertNotNull(MetadataPropertyIntrospector.findFeature(job, "Schedule"));
        assertFalse(MetadataPropertyIntrospector.assignableNames(MdClassFactory.eINSTANCE.createCatalog())
            .contains("schedule"));
    }

    @Test
    public void testScheduleOfJobWithoutScheduleReadsBlank()
    {
        assertNull(MetadataPropertyIntrospector.findFeature(MdClassFactory.eINSTANCE.createCatalog(), "schedule"));
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        for (PropertyInfo info : MetadataPropertyIntrospector.introspect(job))
        {
            if ("schedule".equals(info.name))
            {
                assertNull(info.currentValue);
                assertFalse(info.readFailed);
            }
        }
    }

    @Test
    public void testPrepareScheduleBuildsAPlanAndRefusesBadValues()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        PropertyInfo info = MetadataPropertyIntrospector.findFeature(job, "schedule");
        java.util.List<MetadataPropertyApplier.PreparedChange> out = new java.util.ArrayList<>();
        com.google.gson.JsonObject prop = JsonParser.parseString(
            "{\"name\":\"schedule\",\"value\":{\"daysRepeatPeriod\":1}}").getAsJsonObject();
        assertNull(MetadataPropertyApplier.prepareSchedule(job, prop, info, out));
        assertEquals(1, out.size());
        assertNull(out.get(0).exportFqn());
        com.google.gson.JsonObject bad = JsonParser.parseString(
            "{\"name\":\"schedule\",\"value\":{\"periodicity\":\"daily\"}}").getAsJsonObject();
        String error = MetadataPropertyApplier.prepareSchedule(job, bad, info, out);
        assertNotNull(error);
        assertTrue(error.contains("periodicity"));
        assertEquals(1, out.size());
    }
}
