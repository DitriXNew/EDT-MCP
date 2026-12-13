/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com.google.gson.JsonElement;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * A ScheduledJob's {@code schedule} (issue #1145): the job's {@code @ExternalProperty} {@code schedule} is a
 * separate BM top object (saved as {@code src/ScheduledJobs/<Name>/Schedule.schedule}), not part of the
 * {@code .mdo}. This class parses and validates the wire value ({@link #parse}) into an immutable
 * {@link Plan} without touching EMF, renders a model schedule back into the same grammar ({@link #render},
 * {@link #identity}), and writes a plan the way EDT's designer does - attach an absent external top object,
 * then fill it ({@link #commit}).
 *
 * <p>Semantics are replace-whole: the stored schedule becomes EDT's default schedule with the given keys
 * applied, so a key not given returns to its default and {@code {}} resets. The model stores weekdays and
 * months 0-based ({@code Sunday=0}, {@code January=0}); the wire takes the platform numbering
 * ({@code 1=Monday..7=Sunday}, {@code 1..12}) or names.</p>
 */
public final class ScheduledJobScheduleSupport
{
    /** The wire property name. */
    public static final String PROPERTY = "schedule"; //$NON-NLS-1$

    /** The one-line value shape published in the assignable listing. */
    public static final String SHAPE = "`{beginDate?,endDate?,beginTime?,endTime?,completionTime?," //$NON-NLS-1$
        + "completionInterval?,repeatPeriodInDay?,repeatPause?,daysRepeatPeriod?,weeksPeriod?," //$NON-NLS-1$
        + "weekDays?:[1..7|Mon..],months?:[1..12|Jan..],dayInMonth?,weekDayInMonth?," //$NON-NLS-1$
        + "dailySchedules?:[{beginTime?,endTime?,completionTime?,completionInterval?,repeatPeriodInDay?," //$NON-NLS-1$
        + "repeatPause?}]}`; replaces the whole schedule, {} = EDT default"; //$NON-NLS-1$

    static final String DEFAULT_DATE = "0001-01-01"; //$NON-NLS-1$
    static final String DEFAULT_TIME = "00:00:00"; //$NON-NLS-1$

    private ScheduledJobScheduleSupport()
    {
        // Utility class
    }

    /** @return whether {@code feature} is the ScheduledJob's {@code schedule} external property */
    public static boolean isFeature(EStructuralFeature feature)
    {
        return feature == MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE;
    }

    /** One detailed daily schedule; every time is {@code HH:mm:ss}. */
    public record Daily(String beginTime, String endTime, String completionTime, int completionInterval,
        int repeatPeriodInDay, int repeatPause)
    {
        static final Daily DEFAULT = new Daily(DEFAULT_TIME, DEFAULT_TIME, DEFAULT_TIME, 0, 0, 0);
    }

    /**
     * An immutable, fully validated schedule. Weekdays are stored values (0=Sunday) ascending, as EDT's
     * factory stores them, months stored values (0=January) ascending; an empty list is kept as empty (EDT
     * reads it as "all"); dates are {@code yyyy-MM-dd}, times {@code HH:mm:ss}.
     */
    public record Plan(String beginDate, String endDate, String beginTime, String endTime,
        String completionTime, int completionInterval, int repeatPeriodInDay, int repeatPause,
        int daysRepeatPeriod, int weeksPeriod, List<Integer> weekDays, List<Integer> months, int dayInMonth,
        int weekDayInMonth, List<Daily> dailySchedules)
    {
        /** EDT's default schedule ({@code ScheduleObjectFactory.newSchedule()} values). */
        public static Plan defaults()
        {
            return new Plan(DEFAULT_DATE, DEFAULT_DATE, DEFAULT_TIME, DEFAULT_TIME, DEFAULT_TIME, 0, 0, 0, 0, 1,
                ScheduleCalendar.allWeekDays(), ScheduleCalendar.allMonths(), 0, 0, List.of());
        }
    }

    // ---------------------------------------------------------------- parse

    /**
     * Parses and validates the wire value into a plan.
     *
     * @param value the {@code value} of the property
     * @return the plan, defaults filled for every key not given
     * @throws IllegalArgumentException with an actionable message naming the key and the fix
     */
    public static Plan parse(JsonElement value)
    {
        return SchedulePlanParser.parse(value);
    }

    // --------------------------------------------------------------- render

    /** @return whether {@code job} has a resolved, non-proxy schedule object (the way the designer reads it) */
    public static boolean hasSchedule(EObject job)
    {
        EStructuralFeature feature = MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE;
        return job != null && job.eClass().getEAllStructuralFeatures().contains(feature)
            && job.eGet(feature, true) instanceof Schedule schedule && !schedule.eIsProxy();
    }

    /** Reads a model schedule into a plan (every feature, as stored; an empty list stays empty). */
    public static Plan fromModel(Schedule schedule)
    {
        return SchedulePlanModel.fromModel(schedule);
    }

    /** The compact JSON in the input grammar: only non-default keys, in the fixed key order. */
    public static String render(Plan plan)
    {
        return SchedulePlanJson.toJson(plan, false).toString();
    }

    /** The complete JSON (every key), the identity a comparison trusts. */
    public static String identity(Plan plan)
    {
        return SchedulePlanJson.toJson(plan, true).toString();
    }

    // ---------------------------------------------------------------- write

    /**
     * Sets every feature of {@code target} from {@code plan}. A feature whose stored value already reads as
     * the plan's value is left untouched (so a null date/time stays null, and the stored weekday/month order
     * and daily-schedule objects survive when the set is unchanged); only differing parts are rewritten.
     */
    public static void copyInto(Plan plan, Schedule target)
    {
        SchedulePlanModel.copyInto(plan, target);
    }

    /**
     * Compares {@code schedule} with {@code plan} after a write.
     *
     * @return the first differing key path, or {@code null} when the model holds exactly the plan
     */
    public static String firstDifference(Plan plan, Schedule schedule)
    {
        Map<String, String> expected = SchedulePlanJson.flatten(plan);
        Map<String, String> actual = SchedulePlanJson.flatten(fromModel(schedule));
        for (Map.Entry<String, String> entry : expected.entrySet())
        {
            if (!entry.getValue().equals(actual.get(entry.getKey())))
            {
                return entry.getKey();
            }
        }
        return expected.equals(actual) ? null : "dailySchedules"; //$NON-NLS-1$
    }

    /**
     * Writes {@code plan} as the job's schedule inside {@code tx}, the way EDT's designer does: when the
     * external top object is absent a fresh {@link Schedule} is attached under the generated external
     * property FQN and re-fetched, then filled and verified. Any failure throws, so the caller's
     * transaction rolls back the whole batch.
     *
     * @return the schedule's BM FQN, which must be force-exported together with the job
     */
    public static String commit(IBmTransaction tx, ScheduledJob job, Plan plan, ITopObjectFqnGenerator generator)
    {
        return ScheduleAttachment.commit(tx, job, plan, generator);
    }
}
