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

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;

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
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6), plan.weekDays());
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
        // platform 1=Mon..7=Sun; stored 0=Sun, 1=Mon..6=Sat, kept ascending like EDT's factory
        assertEquals(List.of(1, 2, 3, 4, 5), parse("{\"weekDays\":[1,2,3,4,5]}").weekDays());
        assertEquals(List.of(0, 6), parse("{\"weekDays\":[7,6]}").weekDays());
        assertEquals(List.of(0), parse("{\"weekDays\":[7]}").weekDays());
    }

    @Test
    public void testWeekDaysNamesEnglishAndRussian()
    {
        assertEquals(List.of(1, 5), parse("{\"weekDays\":[\"Fri\",\"Monday\"]}").weekDays());
        assertEquals(List.of(0, 1, 3), parse("{\"weekDays\":[\"Пн\",\"Среда\",\"воскресенье\"]}").weekDays());
        assertEquals(List.of(2), parse("{\"weekDays\":[\"2\"]}").weekDays());
    }

    @Test
    public void testMonthsNumbersAndNames()
    {
        assertEquals(List.of(0, 6, 11), parse("{\"months\":[12,1,7]}").months());
        assertEquals(List.of(0, 2, 11), parse("{\"months\":[\"Dec\",\"Март\",\"Январь\"]}").months());
    }

    @Test
    public void testExplicitEmptyListsStayEmptyAndOmittedMeanAll()
    {
        Plan plan = parse("{\"weekDays\":[],\"months\":[]}");
        assertTrue(plan.weekDays().isEmpty());
        assertTrue(plan.months().isEmpty());
        assertEquals(Plan.defaults().weekDays(), parse("{}").weekDays());
        assertEquals(Plan.defaults().months(), parse("{}").months());
    }

    @Test
    public void testWeeksPeriodZeroAndSingleDigitHourAreAccepted()
    {
        assertEquals(0, parse("{\"weeksPeriod\":0}").weeksPeriod());
        assertEquals(1, parse("{}").weeksPeriod());
        assertEquals("08:00:00", parse("{\"beginTime\":\"8:00\"}").beginTime());
        assertEquals("09:05:00", parse("{\"endTime\":\"9:05\"}").endTime());
    }

    @Test
    public void testDesignerBareScheduleRoundTripsUnchanged()
    {
        Schedule bare = ScheduleFactory.eINSTANCE.createSchedule();
        Plan read = ScheduledJobScheduleSupport.fromModel(bare);
        assertEquals(0, read.weeksPeriod());
        assertTrue(read.weekDays().isEmpty());
        assertTrue(read.months().isEmpty());
        String rendered = ScheduledJobScheduleSupport.render(read);
        assertEquals("{\"weeksPeriod\":0,\"weekDays\":[],\"months\":[]}", rendered);
        Plan parsed = parse(rendered);
        assertEquals(read, parsed);
        Schedule written = ScheduleFactory.eINSTANCE.createSchedule();
        ScheduledJobScheduleSupport.copyInto(parsed, written);
        assertNull(ScheduledJobScheduleSupport.firstDifference(parsed, written));
        assertEquals(ScheduledJobScheduleSupport.identity(read),
            ScheduledJobScheduleSupport.identity(ScheduledJobScheduleSupport.fromModel(written)));
        assertEquals(bare.getWeeksPeriod(), written.getWeeksPeriod());
        assertEquals(bare.getWeekDays(), written.getWeekDays());
        assertEquals(bare.getMonths(), written.getMonths());
        assertNull("a default date stays null, not 0001-01-01", written.getBeginDate());
        assertNull(written.getEndDate());
        assertNull(written.getBeginTime());
        assertNull(written.getEndTime());
        assertNull(written.getCompletionTime());
    }

    @Test
    public void testStoredWeekdayOrderSurvivesAWriteBackUnchanged()
    {
        Schedule stored = ScheduleFactory.eINSTANCE.createSchedule();
        List<WeekDays> monToSun = List.of(WeekDays.MONDAY, WeekDays.TUESDAY, WeekDays.WEDNESDAY, WeekDays.THURSDAY,
            WeekDays.FRIDAY, WeekDays.SATURDAY, WeekDays.SUNDAY);
        stored.getWeekDays().clear();
        stored.getWeekDays().addAll(monToSun);
        Plan plan = parse(ScheduledJobScheduleSupport.render(ScheduledJobScheduleSupport.fromModel(stored)));
        ScheduledJobScheduleSupport.copyInto(plan, stored);
        assertEquals("same set: the stored order is kept", monToSun, stored.getWeekDays());
        assertNull(stored.getBeginDate());
        // commit() leaves an already matching schedule alone, too
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, stored);
        Map<String, IBmObject> top = new HashMap<>();
        top.put(FQN, (IBmObject)stored);
        ScheduledJobScheduleSupport.commit(fakeTx(top, new ArrayList<>()), job, plan, fakeGenerator(FQN));
        assertEquals(monToSun, stored.getWeekDays());
        assertNull(stored.getEndTime());
        // a changed set is rewritten
        ScheduledJobScheduleSupport.copyInto(parse("{\"weekDays\":[1,2]}"), stored);
        assertEquals(List.of(WeekDays.MONDAY, WeekDays.TUESDAY), stored.getWeekDays());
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
        assertRefused("{\"beginTime\":\"123:00\"}", "'beginTime'");
        assertRefused("{\"endTime\":\"08:60\"}", "'endTime'");
        assertRefused("{\"beginDate\":\"2026-02-30\"}", "'beginDate'", "YYYY-MM-DD");
        assertRefused("{\"beginDate\":\"4000-01-01\"}", "'beginDate'");
        assertRefused("{\"beginDate\":\"2026-05-01\",\"endDate\":\"2026-04-01\"}", "'endDate'", "precedes");
        assertRefused("{\"weeksPeriod\":-1}", "'weeksPeriod'", ">= 0");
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
        assertEquals("stored Sunday first, like EDT's factory", List.of(WeekDays.SUNDAY, WeekDays.MONDAY),
            schedule.getWeekDays());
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
        assertNull(MetadataContainedPreparation.prepareSchedule(job, prop, info, out));
        assertEquals(1, out.size());
        assertNull(out.get(0).exportFqn());
        com.google.gson.JsonObject bad = JsonParser.parseString(
            "{\"name\":\"schedule\",\"value\":{\"periodicity\":\"daily\"}}").getAsJsonObject();
        String error = MetadataContainedPreparation.prepareSchedule(job, bad, info, out);
        assertNotNull(error);
        assertTrue(error.contains("periodicity"));
        assertEquals(1, out.size());
    }

    // ------------------------------------------------------------ commit (fake transaction)

    private static final String FQN = "ScheduledJob.Job.Schedule";

    private static IBmTransaction fakeTx(Map<String, IBmObject> top, List<String> attached)
    {
        return (IBmTransaction)Proxy.newProxyInstance(IBmTransaction.class.getClassLoader(),
            new Class<?>[] {IBmTransaction.class}, (proxy, method, args) -> {
                switch (method.getName())
                {
                    case "getTopObjectByFqn":
                        return top.get(args[0]);
                    case "attachTopObject":
                        top.put((String)args[1], (IBmObject)args[0]);
                        attached.add((String)args[1]);
                        return null;
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    private static ITopObjectFqnGenerator fakeGenerator(String fqn)
    {
        return (ITopObjectFqnGenerator)Proxy.newProxyInstance(ITopObjectFqnGenerator.class.getClassLoader(),
            new Class<?>[] {ITopObjectFqnGenerator.class}, (proxy, method, args) -> {
                if ("generateExternalPropertyFqn".equals(method.getName()))
                {
                    return fqn;
                }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    private static String commitRefusal(IBmTransaction tx, ScheduledJob job, ITopObjectFqnGenerator generator)
    {
        try
        {
            ScheduledJobScheduleSupport.commit(tx, job, parse("{\"daysRepeatPeriod\":1}"), generator);
        }
        catch (IllegalStateException e)
        {
            return e.getMessage();
        }
        fail("Expected the commit to be refused");
        return null;
    }

    @Test
    public void testCommitAttachesAFreshScheduleWhenAbsent()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        Map<String, IBmObject> top = new HashMap<>();
        List<String> attached = new ArrayList<>();
        Plan plan = parse("{\"daysRepeatPeriod\":1,\"beginTime\":\"08:00\"}");
        String fqn = ScheduledJobScheduleSupport.commit(fakeTx(top, attached), job, plan, fakeGenerator(FQN));
        assertEquals(FQN, fqn);
        assertEquals(List.of(FQN), attached);
        Schedule written = (Schedule)top.get(FQN);
        assertNotNull(written);
        assertEquals("the job now references the attached schedule", written,
            job.eGet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, false));
        assertNull(ScheduledJobScheduleSupport.firstDifference(plan, written));
        assertEquals(1, written.getDaysRepeatPeriod());
    }

    @Test
    public void testCommitReusesAnExistingScheduleObject()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        Schedule existing = ScheduleFactory.eINSTANCE.createSchedule();
        job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, existing);
        Map<String, IBmObject> top = new HashMap<>();
        top.put(FQN, (IBmObject)existing);
        List<String> attached = new ArrayList<>();
        Plan plan = parse("{\"weeksPeriod\":2}");
        ScheduledJobScheduleSupport.commit(fakeTx(top, attached), job, plan, fakeGenerator(FQN));
        assertTrue("nothing is attached again", attached.isEmpty());
        assertEquals(existing, job.eGet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, false));
        assertEquals(2, existing.getWeeksPeriod());
    }

    @Test
    public void testCommitRefusesAProxyPointingAtAnotherFqn()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        Schedule proxy = ScheduleFactory.eINSTANCE.createSchedule();
        ((InternalEObject)proxy).eSetProxyURI(BmUriUtil.createTopBmObjectUri("P", "ScheduledJob.Other.Schedule"));
        job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, proxy);
        Map<String, IBmObject> top = new HashMap<>();
        List<String> attached = new ArrayList<>();
        String message = commitRefusal(fakeTx(top, attached), job, fakeGenerator(FQN));
        assertTrue(message, message.contains("ScheduledJob.Other.Schedule") && message.contains(FQN));
        assertTrue(attached.isEmpty());
    }

    @Test
    public void testCommitRefusesWithoutGeneratorOrFqn()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        Map<String, IBmObject> top = new HashMap<>();
        List<String> attached = new ArrayList<>();
        String noGenerator = commitRefusal(fakeTx(top, attached), job, null);
        assertTrue(noGenerator, noGenerator.contains("unavailable") && noGenerator.contains("rolled back"));
        String noFqn = commitRefusal(fakeTx(top, attached), job, fakeGenerator(null));
        assertTrue(noFqn, noFqn.contains("external property FQN") && noFqn.contains("rolled back"));
        assertTrue(attached.isEmpty());
    }

    @Test
    public void testHasScheduleDependsOnAResolvedScheduleNotOnEIsSet()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        assertFalse(ScheduledJobScheduleSupport.hasSchedule(job));
        job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, ScheduleFactory.eINSTANCE.createSchedule());
        assertTrue(ScheduledJobScheduleSupport.hasSchedule(job));
        assertFalse(ScheduledJobScheduleSupport.hasSchedule(MdClassFactory.eINSTANCE.createCatalog()));
        ScheduledJob proxied = MdClassFactory.eINSTANCE.createScheduledJob();
        Schedule proxy = ScheduleFactory.eINSTANCE.createSchedule();
        ((InternalEObject)proxy).eSetProxyURI(BmUriUtil.createTopBmObjectUri("P", "ScheduledJob.Missing.Schedule"));
        proxied.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, proxy);
        assertTrue("eIsSet is true for a proxy", proxied.eIsSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE));
        assertFalse("a proxy of a missing file is not a schedule", ScheduledJobScheduleSupport.hasSchedule(proxied));
    }

    @Test
    public void testPrepareScheduleRefusesAnAdoptedJob()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setObjectBelonging(ObjectBelonging.ADOPTED);
        PropertyInfo info = MetadataPropertyIntrospector.findFeature(job, "schedule");
        List<MetadataPropertyApplier.PreparedChange> out = new ArrayList<>();
        com.google.gson.JsonObject prop = JsonParser.parseString(
            "{\"name\":\"schedule\",\"value\":{}}").getAsJsonObject();
        String error = MetadataContainedPreparation.prepareSchedule(job, prop, info, out);
        assertNotNull(error);
        assertTrue(error, error.contains("adopted") && error.contains("base configuration"));
        assertTrue(out.isEmpty());
    }
}
