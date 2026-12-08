/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.schedule.model.DailySchedule;
import com._1c.g5.v8.dt.schedule.model.Months;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com._1c.g5.v8.dt.schedule.model.ScheduleFactory;
import com._1c.g5.v8.dt.schedule.model.WeekDays;
import com._1c.g5.v8.dt.schedule.model.util.ScheduleDateTimeUtil;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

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

    private static final List<String> KEYS = List.of("beginDate", "endDate", "beginTime", "endTime", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "completionTime", "completionInterval", "repeatPeriodInDay", "repeatPause", "daysRepeatPeriod", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "weeksPeriod", "weekDays", "months", "dayInMonth", "weekDayInMonth", "dailySchedules"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    private static final List<String> DAILY_KEYS = List.of("beginTime", "endTime", "completionTime", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "completionInterval", "repeatPeriodInDay", "repeatPause"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The stored weekday values (0=Sunday) in the order the platform lists them, Monday first (rendering only). */
    private static final int[] WEEK_ORDER = {1, 2, 3, 4, 5, 6, 0};
    private static final String[] WEEK_LITERALS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
    private static final String[] MONTH_LITERALS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "Sep", "Oct", "Nov", "Dec"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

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

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}"); //$NON-NLS-1$
    private static final Pattern TIME = Pattern.compile("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?"); //$NON-NLS-1$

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
                allWeekDays(), allMonths(), 0, 0, List.of());
        }
    }

    private static List<Integer> allWeekDays()
    {
        List<Integer> all = new ArrayList<>();
        for (int day = 0; day < 7; day++)
        {
            all.add(day);
        }
        return Collections.unmodifiableList(all);
    }

    private static List<Integer> allMonths()
    {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < 12; i++)
        {
            all.add(i);
        }
        return Collections.unmodifiableList(all);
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
        if (value == null || !value.isJsonObject())
        {
            throw new IllegalArgumentException("'schedule' takes an object, e.g. {daysRepeatPeriod:1, " //$NON-NLS-1$
                + "beginTime:'08:00:00', weekDays:[1,2,3,4,5]}; {} resets to EDT's default schedule."); //$NON-NLS-1$
        }
        JsonObject object = value.getAsJsonObject();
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
        Plan d = Plan.defaults();
        String beginDate = given.containsKey("beginDate") ? date("beginDate", given.get("beginDate")) : d.beginDate(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String endDate = given.containsKey("endDate") ? date("endDate", given.get("endDate")) : d.endDate(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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

    private static String date(String key, JsonElement el)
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

    private static String time(String key, JsonElement el, String fallback)
    {
        if (el == null)
        {
            return fallback;
        }
        String text = el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString().trim() : null;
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

    private static int integer(String key, JsonElement el, int fallback, int min, int max)
    {
        if (el == null)
        {
            return fallback;
        }
        Integer parsed = null;
        if (el.isJsonPrimitive())
        {
            JsonPrimitive primitive = el.getAsJsonPrimitive();
            parsed = primitive.isNumber() ? exactInt(primitive.getAsBigDecimal())
                : primitive.isString() ? stringInt(primitive.getAsString()) : null;
        }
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

    private static Integer exactInt(BigDecimal number)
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

    private static Integer stringInt(String text)
    {
        String trimmed = text.trim();
        if (!trimmed.matches("[+-]?\\d{1,10}")) //$NON-NLS-1$
        {
            return null;
        }
        return exactInt(new BigDecimal(trimmed));
    }

    private static List<Integer> weekDays(JsonElement el)
    {
        if (el == null)
        {
            return allWeekDays();
        }
        return Collections.unmodifiableList(new ArrayList<>(new TreeSet<>(
            enumList("weekDays", el, 7, WEEK_NAMES, 1)))); //$NON-NLS-1$
    }

    private static List<Integer> months(JsonElement el)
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
        Integer number = null;
        if (primitive.isNumber())
        {
            number = exactInt(primitive.getAsBigDecimal());
            if (number == null)
            {
                return null;
            }
        }
        else if (primitive.isString())
        {
            String text = primitive.getAsString().trim();
            number = stringInt(text);
            if (number == null)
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
        }
        else
        {
            return null;
        }
        if (number < 1 || number > count)
        {
            return null;
        }
        return weekdays ? number % 7 : number - 1;
    }

    private static String describe(JsonElement el)
    {
        return el == null || el.isJsonNull() ? "null" : el.toString(); //$NON-NLS-1$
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

    /** The compact JSON in the input grammar: only non-default keys, in the fixed key order. */
    public static String render(Plan plan)
    {
        return toJson(plan, false).toString();
    }

    /** The complete JSON (every key), the identity a comparison trusts. */
    public static String identity(Plan plan)
    {
        return toJson(plan, true).toString();
    }

    private static JsonObject toJson(Plan p, boolean all)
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

    // ---------------------------------------------------------------- write

    /**
     * Sets every feature of {@code target} from {@code plan}. A feature whose stored value already reads as
     * the plan's value is left untouched (so a null date/time stays null, and the stored weekday/month order
     * and daily-schedule objects survive when the set is unchanged); only differing parts are rewritten.
     */
    public static void copyInto(Plan plan, Schedule target)
    {
        Plan current = fromModel(target);
        try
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

    /**
     * Compares {@code schedule} with {@code plan} after a write.
     *
     * @return the first differing key path, or {@code null} when the model holds exactly the plan
     */
    public static String firstDifference(Plan plan, Schedule schedule)
    {
        Map<String, String> expected = flatten(plan);
        Map<String, String> actual = flatten(fromModel(schedule));
        for (Map.Entry<String, String> entry : expected.entrySet())
        {
            if (!entry.getValue().equals(actual.get(entry.getKey())))
            {
                return entry.getKey();
            }
        }
        return expected.equals(actual) ? null : "dailySchedules"; //$NON-NLS-1$
    }

    private static Map<String, String> flatten(Plan plan)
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
        if (tx == null || job == null || generator == null)
        {
            throw new IllegalStateException("The schedule owner or the external-property FQN generator is " //$NON-NLS-1$
                + "unavailable in the write transaction. The write was rolled back; re-open EDT and retry."); //$NON-NLS-1$
        }
        String fqn;
        try
        {
            fqn = generator.generateExternalPropertyFqn(job, MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE);
        }
        catch (RuntimeException e)
        {
            fqn = null;
        }
        if (fqn == null || fqn.isEmpty())
        {
            throw new IllegalStateException("Could not generate the schedule's external property FQN for '" //$NON-NLS-1$
                + job.getName() + "'. The write was rolled back; save the project and retry."); //$NON-NLS-1$
        }
        Object raw = job.eGet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, false);
        if (raw instanceof InternalEObject proxy && proxy.eIsProxy())
        {
            String proxied = BmUriUtil.extractTopObjectFqn(EcoreUtil.getURI(proxy));
            if (proxied != null && !proxied.equals(fqn))
            {
                throw new IllegalStateException("The job's schedule reference points at '" + proxied //$NON-NLS-1$
                    + "', not the expected '" + fqn + "'. The write was rolled back."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        IBmObject registered = tx.getTopObjectByFqn(fqn);
        if (registered == null)
        {
            Schedule fresh = ScheduleFactory.eINSTANCE.createSchedule();
            if (!(fresh instanceof IBmObject))
            {
                throw new IllegalStateException("A fresh schedule is not an attachable BM object. The write was " //$NON-NLS-1$
                    + "rolled back; re-open EDT and retry."); //$NON-NLS-1$
            }
            tx.attachTopObject((IBmObject)fresh, fqn);
            registered = tx.getTopObjectByFqn(fqn);
        }
        if (!(registered instanceof Schedule))
        {
            throw new IllegalStateException("The schedule was attached under '" + fqn + "', but BM re-fetch " //$NON-NLS-1$ //$NON-NLS-2$
                + "returned " + (registered == null ? "none" : registered.eClass().getName()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " instead of a Schedule. The write was rolled back."); //$NON-NLS-1$
        }
        Schedule schedule = (Schedule)registered;
        if (raw == null)
        {
            job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, schedule);
        }
        if (firstDifference(plan, schedule) == null)
        {
            // Already exactly the plan (e.g. a designer-made schedule written back): leave the file as is.
            return fqn;
        }
        copyInto(plan, schedule);
        String difference = firstDifference(plan, schedule);
        if (difference != null)
        {
            throw new IllegalStateException("The schedule does not match the validated plan after the write. " //$NON-NLS-1$
                + "First differing key: " + difference + ". The write was rolled back."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return fqn;
    }
}
