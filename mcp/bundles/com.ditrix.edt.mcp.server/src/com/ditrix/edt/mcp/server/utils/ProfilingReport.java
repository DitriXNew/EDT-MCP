/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com._1c.g5.v8.dt.debug.model.base.data.DebugTargetType;
import com._1c.g5.v8.dt.debug.model.base.data.BSLModuleIdInternal;
import org.eclipse.core.resources.IProject;
import com._1c.g5.v8.dt.profiling.core.ILineProfilingResult;
import com._1c.g5.v8.dt.profiling.core.IProfilingResult;
import com._1c.g5.v8.dt.profiling.core.ServerCallSignal;
import com._1c.g5.v8.dt.profiling.core.compare.CompareSide;
import com._1c.g5.v8.dt.profiling.core.compare.ICompareResult;
import com._1c.g5.v8.dt.profiling.core.compare.IElementCompareResult;
import com._1c.g5.v8.dt.profiling.core.compare.ILineCompareResult;
import com._1c.g5.v8.dt.profiling.core.compare.IMethodCompareResult;
import com._1c.g5.v8.dt.profiling.core.compare.IUnmatchedCompareResult;

/** Pure aggregation and Markdown rendering. EDT durability getters hold ticks, not durations. */
public final class ProfilingReport
{
    private static final String TARGET = "Target";
    private static final String CALLS = "Calls";
    private static final String PURE_MS = "Pure ms";
    private static final String SOURCE_SHORTENED = "Source (shortened)";
    private static final String PROJECT = "Project";
    private static final String NA = "n/a";
    private static final String METHOD = "Method";
    private static final String ALL_TARGETS = "All targets";
    private static final String CLIENT = "Client";
    private static final String SERVER = "Server";
    private static final String OTHER = "Other";
    private static final String CHANGE = "Change";
    private static final String BASE_PURE_MS = "Base pure ms";
    private static final String COMPARED_PURE_MS = "Compared pure ms";

    private static final String NA_NOTICE = "n/a identifies methods/source unavailable in this workspace "
        + "(platform modules or other projects); their records can aggregate under n/a. A module whose moduleType "
        + "is n/a has no fqn address and is named by EDT's label or id. "
        + "This is not a defect of the measurement.\n\n";
    private ProfilingReport() { }

    /**
     * One line record. {@code module} is the module's fqn with its {@code moduleType}; a module without that
     * address keeps EDT's label (or ids) in {@code module} and n/a in {@code moduleType}.
     */
    public record Row(String moduleKey, String project, String module, String moduleType, String method, int line,
        long calls, double time, double pure, double percent, double purePercent, ServerCallSignal signal,
        String target, Map<String, Double> times, Map<String, Double> pureTimes, String source, boolean unresolved)
    {
        /** @return the text {@code moduleFilter} matches: {@code fqn moduleType}, or EDT's label */
        public String moduleLabel() { return label(module, moduleType); }
        String[] moduleCells() { return new String[] { project, module, moduleType }; }
    }

    /** {@code invocations} is the call count of the method's first recorded line; -1 when unknown. */
    public record Rollup(String project, String module, String moduleType, String method, double time, double pure,
        long lineCalls, long invocations) { }

    private static String label(String module, String moduleType)
    {
        return NA.equals(moduleType) ? module : module + ' ' + moduleType;
    }

    /** The module columns, then {@code after}. */
    private static String header(String... after)
    {
        String[] columns = new String[after.length + 3];
        columns[0] = PROJECT;
        columns[1] = com.ditrix.edt.mcp.server.protocol.McpKeys.FQN;
        columns[2] = com.ditrix.edt.mcp.server.protocol.McpKeys.MODULE_TYPE;
        System.arraycopy(after, 0, columns, 3, after.length);
        return MarkdownUtils.tableHeader(columns);
    }

    private static String row(String[] module, String... after)
    {
        String[] cells = Arrays.copyOf(module, module.length + after.length);
        System.arraycopy(after, 0, cells, module.length, after.length);
        return MarkdownUtils.tableRow(cells);
    }

    public static String ms(double value) { return number(value) + " ms"; }
    public static String number(double value) { return String.format(Locale.ROOT, "%.3f", value); }
    public static String percentage(double value) { return String.format(Locale.ROOT, "%.2f", value); }
    private static String text(Object value) { return value == null ? "" : value.toString(); }
    private static double millis(Duration duration)
    {
        return duration == null ? 0 : duration.getSeconds() * 1000.0 + duration.getNano() / 1_000_000.0;
    }

    /** Rows that keep EDT's module labels, as the exported files hold them. */
    public static List<Row> rows(IProfilingResult result)
    {
        return rows(result, ProfilingModules.NONE);
    }

    /** Rows whose modules {@code modules} names by fqn and moduleType where it can. */
    public static List<Row> rows(IProfilingResult result, ProfilingModules.Resolver modules)
    {
        List<Row> rows = new ArrayList<>();
        for (ILineProfilingResult line : result.getProfilingResults())
        {
            Map<String, Double> times = new LinkedHashMap<>();
            Map<String, Double> pureTimes = new LinkedHashMap<>();
            for (DebugTargetType type : result.getDebugTargets())
            {
                times.put(type.getName(), millis(line.getTimeForDebugTarget(type)));
                pureTimes.put(type.getName(), millis(line.getPureTimeForDebugTarget(type)));
            }
            boolean unresolved = missingLabel(line.getModuleName());
            String[] module = moduleCells(line.getModuleName(), line.getModuleID(), line.getProject(), modules);
            String project = module[0];
            String identity = line.getModuleID() == null ? module[1]
                : text(line.getModuleID().getObjectID()) + ":" + text(line.getModuleID().getPropertyID());
            rows.add(new Row(project + ":" + identity, project, module[1], module[2],
                unresolved ? NA : resolvedText(line.getMethodSignature()),
                line.getLineNo(), line.getFrequency(), times.values().stream().mapToDouble(Double::doubleValue).sum(),
                pureTimes.values().stream().mapToDouble(Double::doubleValue).sum(), line.getPercentage(),
                line.getPurePercentage(), line.getServerCallSignal(), text(line.getDebugTargetType()),
                times, pureTimes, unresolved ? NA : resolvedText(line.getLine()), unresolved));
        }
        return rows;
    }

    /** EDT's unresolved labels are angle-bracket placeholders in both supported locales. */
    private static boolean missingLabel(String value)
    {
        return value == null || value.isBlank() || (value.startsWith("<") && value.endsWith(">"));
    }

    private static String resolvedText(String value) { return missingLabel(value) ? NA : value; }

    private static String moduleName(String name, BSLModuleIdInternal id, IProject project)
    {
        if (!missingLabel(name)) { return name; }
        return "project=" + (project == null ? NA : project.getName()) + "; objectId="
            + (id == null ? NA : text(id.getObjectID())) + "; propertyId="
            + (id == null ? NA : text(id.getPropertyID()));
    }

    /** Project, then fqn and moduleType; a module without an address keeps EDT's label and n/a. */
    private static String[] moduleCells(String label, BSLModuleIdInternal id, IProject project,
        ProfilingModules.Resolver modules)
    {
        String projectName = project == null ? "" : project.getName();
        ModuleAddressAnswer address = missingLabel(label) ? null : modules.resolve(project, id);
        return address == null ? new String[] { projectName, moduleName(label, id, project), NA }
            : new String[] { projectName, address.fqn(), address.moduleType() };
    }

    private static String[] compareModule(IElementCompareResult element, IProject project,
        ProfilingModules.Resolver modules)
    {
        return moduleCells(element.getModuleName(), element.getModuleId(), project, modules);
    }

    private static String compareLabel(IElementCompareResult element, IProject project,
        ProfilingModules.Resolver modules)
    {
        String[] cells = compareModule(element, project, modules);
        return label(cells[1], cells[2]);
    }

    public static String unresolvedNotice(List<Row> rows)
    {
        long missing = rows.stream().filter(Row::unresolved).count();
        return missing == 0 ? "" : missing + " of " + rows.size()
            + " line records belong to modules not found in the workspace (for example, extensions installed only in the infobase); they are identified by module id.\n\n";
    }

    public static boolean matches(String value, String filter)
    {
        return filter == null || value.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT));
    }

    public static List<Row> filter(List<Row> rows, String module, String method, int frequency)
    {
        return rows.stream().filter(r -> matches(r.moduleLabel(), module) && matches(r.method(), method)
            && r.calls() >= frequency).toList();
    }

    public static List<Row> byPure(List<Row> rows)
    {
        return rows.stream().sorted(Comparator.comparingDouble(Row::pure).reversed()
            .thenComparing(Row::moduleKey).thenComparing(Row::method).thenComparingInt(Row::line)
            .thenComparing(Row::target)).toList();
    }

    public static List<Rollup> rollups(List<Row> rows, boolean methods)
    {
        return rollups(rows, rows, methods);
    }

    /**
     * Rollups of {@code rows}; the invocation estimates come from {@code all}, the whole measurement, so a
     * filter that drops a method's entry line cannot turn a hotter later line into its invocation count.
     */
    public static List<Rollup> rollups(List<Row> rows, List<Row> all, boolean methods)
    {
        Map<List<String>, Rollup> sums = new LinkedHashMap<>();
        for (Row row : rows)
        {
            List<String> key = rollupKey(row, methods);
            Rollup old = sums.getOrDefault(key, new Rollup(row.project(), row.module(), row.moduleType(),
                methods ? row.method() : "", 0, 0, 0, 0));
            sums.put(key, new Rollup(old.project(), old.module(), old.moduleType(), old.method(), old.time() + row.time(),
                old.pure() + row.pure(), old.lineCalls() + row.calls(), 0));
        }
        Map<List<String>, Long> entries = invocations(all, methods);
        List<Rollup> result = new ArrayList<>();
        for (Map.Entry<List<String>, Rollup> sum : sums.entrySet())
        {
            Rollup r = sum.getValue();
            boolean known = methods && !r.method().equals(NA);
            result.add(new Rollup(r.project(), r.module(), r.moduleType(), r.method(), r.time(), r.pure(), r.lineCalls(),
                known ? entries.getOrDefault(sum.getKey(), 0L) : -1));
        }
        return result.stream().sorted(Comparator.comparingDouble(Rollup::pure).reversed()
            .thenComparing(Rollup::project).thenComparing(Rollup::module).thenComparing(Rollup::moduleType)
            .thenComparing(Rollup::method)).toList();
    }

    /**
     * The invocation estimate of each rollup key in {@code all}: a method's first statement runs once per invocation,
     * so its line's calls count the invocations.
     */
    private static Map<List<String>, Long> invocations(List<Row> all, boolean methods)
    {
        Map<List<String>, Integer> firstLines = new LinkedHashMap<>();
        for (Row row : all)
        {
            firstLines.merge(rollupKey(row, methods), row.line(), Math::min);
        }
        Map<List<String>, Long> entries = new LinkedHashMap<>();
        for (Row row : all)
        {
            List<String> key = rollupKey(row, methods);
            if (row.line() == firstLines.get(key))
            {
                entries.merge(key, row.calls(), Long::sum);
            }
        }
        return entries;
    }

    /** The module, and the method when rolling up by method. */
    private static List<String> rollupKey(Row row, boolean methods)
    {
        return List.of(row.moduleKey(), methods ? row.method() : ""); //$NON-NLS-1$
    }

    /** The name a method signature declares, e.g. {@code Post} for {@code Post(Cancel) Export}. */
    private static String methodName(String signature)
    {
        int paren = signature.indexOf('(');
        return (paren < 0 ? signature : signature.substring(0, paren)).trim();
    }

    /**
     * The executable text of one source line: string literals and the trailing comment become spaces. A line
     * starting with {@code |} continues a multi-line string literal.
     */
    static String code(String source)
    {
        char[] text = source.toCharArray();
        int start = 0;
        while (start < text.length && Character.isWhitespace(text[start]))
        {
            start++;
        }
        boolean inString = start < text.length && text[start] == '|';
        for (int i = start; i < text.length; i++)
        {
            char c = text[i];
            if (c == '"')
            {
                inString = !inString;
                text[i] = ' ';
            }
            else if (inString)
            {
                text[i] = ' ';
            }
            else if (c == '/' && i + 1 < text.length && text[i + 1] == '/')
            {
                Arrays.fill(text, i, text.length, ' ');
                break;
            }
        }
        return new String(text);
    }

    /**
     * Whether the line calls the method. Inside a same-named method only a qualified call ({@code Module.Name(})
     * counts: an unqualified one is recursion, a qualified one usually calls another module's method.
     */
    private static boolean callsOut(Pattern call, String source, boolean sameName)
    {
        Matcher matcher = call.matcher(source);
        while (matcher.find())
        {
            if (!sameName || matcher.start() > 0 && source.charAt(matcher.start() - 1) == '.')
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The source lines that call {@code method}, by inclusive time: each line's time includes the callee's.
     * Matched on the line text (the name followed by an opening parenthesis), so a same-named method of
     * another module matches too; {@code module} narrows the CALLERS' module.
     */
    public static String callers(IProfilingResult result, List<Row> all, String module, String method, int frequency,
        int offset, int limit)
    {
        String name = methodName(method);
        Pattern call = Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(name)
            + "\\s*\\(", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        List<Row> sites = all.stream()
            .filter(r -> !r.unresolved() && matches(r.moduleLabel(), module) && r.calls() >= frequency
                && callsOut(call, code(r.source()), methodName(r.method()).equalsIgnoreCase(name)))
            .sorted(Comparator.comparingDouble(Row::time).reversed().thenComparing(Row::moduleKey)
                .thenComparingInt(Row::line).thenComparing(Row::target))
            .toList();
        List<Row> shown = page(sites, offset, limit);
        StringBuilder out = new StringBuilder(identity(result)).append(unresolvedNotice(all))
            .append("Callers of ").append(MarkdownUtils.inlineCode(name))
            .append(": source lines that call it, by inclusive time. A call line's time includes the callee's and ")
            .append("everything it calls. Matched by name on the line's code (strings and comments ignored), so a ")
            .append("same-named method of another module also matches; an unqualified call inside a same-named method (recursion) is left out. ")
            .append("Total over ")
            .append(sites.size()).append(" call line(s): ").append(ms(sites.stream().mapToDouble(Row::time).sum()))
            .append(" inclusive, ").append(sites.stream().mapToLong(Row::calls).sum()).append(" calls.\n\n")
            .append(pageCount(offset, shown.size(), sites.size()))
            .append(header("Caller method", "Line", TARGET, CALLS, "Inclusive ms", PURE_MS, SOURCE_SHORTENED));
        for (Row row : shown)
        {
            out.append(row(row.moduleCells(), row.method(), text(row.line()), row.target(),
                text(row.calls()), number(row.time()), number(row.pure()), source(row.source())));
        }
        return out.append('\n').toString();
    }

    private static final java.util.regex.Pattern FILE_INFOBASE =
        java.util.regex.Pattern.compile("(?i)(File\\s*=\\s*\"?)([^\";]*)"); //$NON-NLS-1$

    /** A connection string with a file infobase's folder named by its Allowed root, or hidden. */
    static String infobase(String connectionString)
    {
        if (connectionString == null)
        {
            return null;
        }
        java.util.regex.Matcher m = FILE_INFOBASE.matcher(connectionString);
        StringBuilder out = new StringBuilder();
        while (m.find())
        {
            String shown;
            try
            {
                shown = AllowedRoots.displayOr(java.nio.file.Path.of(m.group(2).strip()), "<folder outside Allowed roots>"); //$NON-NLS-1$
            }
            catch (RuntimeException invalid)
            {
                shown = "<folder outside Allowed roots>"; //$NON-NLS-1$
            }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(m.group(1) + shown));
        }
        return m.appendTail(out).toString();
    }

    public static String identity(IProfilingResult result)
    {
        return "Measurement: " + MarkdownUtils.inlineCode(result.getName()) + "; date: "
            + result.getDateOfSession() + "; id: " + result.getUuid() + ". Time unit: ms.\n\n";
    }

    public static String count(int shown, int total, String more)
    {
        String shared = Pagination.truncationNotice(shown, total);
        return (shared.isEmpty() ? " (showing " + shown + " of " + total + ")" : shared)
            + (shown < total ? ". " + more : "") + "\n\n";
    }

    public static <T> List<T> page(List<T> values, int offset, int limit)
    {
        int from = Math.min(offset, values.size());
        return values.subList(from, from + Math.min(limit, values.size() - from));
    }

    public static String pageCount(int offset, int shown, int total)
    {
        if (shown == 0) { return "Showing 0 of " + total + ".\n\n"; }
        String notice = Pagination.pageNotice(offset, shown, total);
        if (notice.isEmpty()) { return "Showing 1-" + shown + " of " + total + ".\n\n"; }
        // Turn the shared inline notice into a standalone sentence, without orphan parentheses.
        String sentence = notice.trim();
        sentence = sentence.substring(1, sentence.length() - 1);
        return Character.toUpperCase(sentence.charAt(0)) + sentence.substring(1) + ".\n\n";
    }

    private static String source(String source)
    {
        return source.length() <= 100 ? source : source.substring(0, 100) + "... [source shortened; export for full text]";
    }

    public static String lineTable(List<Row> rows, boolean detailed)
    {
        StringBuilder out = new StringBuilder(detailed
            ? header(METHOD, "Line", TARGET, CALLS, "Time ms", PURE_MS,
                "Avg pure/call ms", "%", "Pure %", "Server call", SOURCE_SHORTENED)
            : header("Line", TARGET, CALLS, "Time ms", PURE_MS, "Avg pure/call ms", "Server call"));
        for (Row row : rows)
        {
            String average = row.calls() == 0 ? NA : number(row.pure() / row.calls());
            out.append(detailed
                ? row(row.moduleCells(), row.method(), text(row.line()), row.target(), text(row.calls()),
                    number(row.time()), number(row.pure()), average, percentage(row.percent()), percentage(row.purePercent()),
                    text(row.signal()), source(row.source()))
                : row(row.moduleCells(), text(row.line()), row.target(), text(row.calls()),
                    number(row.time()), number(row.pure()), average, text(row.signal())));
        }
        out.append('\n');
        if (rows.stream().anyMatch(r -> r.unresolved() || r.method().equals(NA) || r.moduleType().equals(NA))) out.append(NA_NOTICE);
        return out.toString();
    }

    public static String summary(IProfilingResult result, List<Row> all, List<Row> selected, int top)
    {
        StringBuilder out = new StringBuilder(identity(result)).append(unresolvedNotice(all)).append(totals(all));
        out.append("Infobase: ").append(MarkdownUtils.inlineCode(infobase(result.getConnectionString())))
            .append(". Debug targets: ").append(MarkdownUtils.inlineCode(result.getDebugTargets().toString()))
            .append(".\n\nModules: ").append(rollups(all, false).size()).append("; methods: ")
            .append(rollups(all, true).size()).append("; line records: ").append(all.size())
            .append("; selected line records: ").append(selected.size()).append(".\n\n")
            .append("Total time is the sum of inclusive line times; it can double-count calls and recursion. "
                + "Pure time is exact own time. Each line record belongs to one debug target.\n\n");
        topLines(out, "Top lines by pure time", byPure(selected), top);
        topLines(out, "Top lines by call count", selected.stream().sorted(Comparator.comparingLong(Row::calls)
            .reversed().thenComparing(Row::moduleKey).thenComparingInt(Row::line)).toList(), top);
        topLines(out, "Top lines with server calls", byPure(selected.stream().filter(r -> r.signal() != null
            && r.signal() != ServerCallSignal.NO_SERVER_CALL).toList()), top);
        topRollups(out, "Top methods by own (pure) time", rollups(selected, all, true), top, true);
        topRollups(out, "Top modules by own (pure) time", rollups(selected, false), top, false);
        return out.append('\n').toString();
    }

    public static String totals(List<Row> rows)
    {
        StringBuilder out = new StringBuilder(MarkdownUtils.tableHeader("Scope", "Total time ms (line sum)", "Pure time ms"));
        out.append(MarkdownUtils.tableRow(ALL_TARGETS, number(rows.stream().mapToDouble(Row::time).sum()),
            number(rows.stream().mapToDouble(Row::pure).sum())));
        for (String side : List.of(CLIENT, SERVER, OTHER))
        {
            out.append(MarkdownUtils.tableRow(side, number(sideTime(rows, side, false)), number(sideTime(rows, side, true))));
        }
        return out.append('\n').toString();
    }

    private static String side(String target)
    {
        return switch (target)
        {
            case CLIENT, "ManagedClient", "WEBClient", "COMConnector", "MobileClient", "MobileManagedClient" -> CLIENT;
            case SERVER, "ServerEmulation", "WEBService", "HTTPService", "OData", "WebSocket",
                "WebSocketFileMode", "JOB", "JobFileMode", "MobileServer", "MobileJobFileMode", "MobileManagedServer" -> SERVER;
            default -> OTHER;
        };
    }

    private static double sideTime(List<Row> rows, String side, boolean pure)
    {
        return rows.stream().flatMap(r -> (pure ? r.pureTimes() : r.times()).entrySet().stream())
            .filter(e -> side(e.getKey()).equals(side)).mapToDouble(Map.Entry::getValue).sum();
    }

    private static void topLines(StringBuilder out, String title, List<Row> rows, int top)
    {
        List<Row> shown = page(rows, 0, top);
        out.append("## ").append(title).append(count(shown.size(), rows.size(),
            "Increase top (maximum 20), narrow moduleFilter/methodFilter, or use mode=lines with limit/offset."))
            .append(lineTable(shown, true));
    }

    private static void topRollups(StringBuilder out, String title, List<Rollup> rows, int top, boolean byMethod)
    {
        out.append("## ").append(title).append(count(Math.min(top, rows.size()), rows.size(),
            "Increase top (maximum 20), narrow moduleFilter/methodFilter, or export with manage_profiling_results."))
            .append(byMethod
                ? header(METHOD, PURE_MS, "Inclusive line sum ms (may double-count)",
                    "Invocations (est.)", "Line calls (sum, not method invocations)")
                : header(PURE_MS, "Inclusive line sum ms (may double-count)", "Line calls (sum, not method invocations)"));
        for (Rollup row : page(rows, 0, top))
        {
            String[] module = { row.project(), row.module(), row.moduleType() };
            if (byMethod)
            {
                out.append(row(module, row.method(), number(row.pure()), number(row.time()),
                    row.invocations() < 0 ? NA : text(row.invocations()), text(row.lineCalls())));
            }
            else
            {
                out.append(row(module, number(row.pure()), number(row.time()), text(row.lineCalls())));
            }
        }
        out.append('\n');
        if (byMethod)
        {
            out.append("Invocations (est.) are the calls of the method's first recorded line: exact unless that line "
                + "is a loop header, which counts every iteration. For who calls a method, use mode=callers.\n\n");
        }
        if (page(rows, 0, top).stream().anyMatch(r -> (byMethod && r.method().equals(NA)) || r.moduleType().equals(NA)))
            out.append(NA_NOTICE);
    }

    public static String measurements(List<IProfilingResult> results, int offset, int limit)
    {
        List<IProfilingResult> shown = page(results, offset, limit);
        StringBuilder out = new StringBuilder("Measurements (newest first). Time unit: ms.\n\n")
            .append(pageCount(offset, shown.size(), results.size()))
            .append(MarkdownUtils.tableHeader("Id", "Name", "Date", "Infobase", "Total time ms (line sum)", "Debug targets", "Line records"));
        for (IProfilingResult result : shown)
        {
            out.append(MarkdownUtils.tableRow(text(result.getUuid()), result.getName(), text(result.getDateOfSession()),
                infobase(result.getConnectionString()), number(rows(result).stream().mapToDouble(Row::time).sum()), text(result.getDebugTargets()),
                text(result.getProfilingResults().size())));
        }
        return out.append('\n').toString();
    }

    public static String change(double base, double compared)
    {
        String delta = number(compared - base);
        String relative;
        if (base != 0)
        {
            relative = percentage((compared - base) * 100 / base) + "%"; //$NON-NLS-1$
        }
        else if (compared == 0)
        {
            relative = "0.00%"; //$NON-NLS-1$
        }
        else
        {
            relative = "n/a; base is zero"; //$NON-NLS-1$
        }
        return delta + " ms (" + relative + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The line filter of a comparison: the module and method filters, the minimum call count of a line and the
     * resolver that turns module ids into module addresses.
     */
    public record LineFilter(String module, String method, int frequency, ProfilingModules.Resolver modules)
    {
        /** A filter that resolves no module addresses. */
        public LineFilter(String module, String method, int frequency)
        {
            this(module, method, frequency, ProfilingModules.NONE);
        }
    }

    public static String compare(IProfilingResult base, IProfilingResult compared, ICompareResult comparison,
        LineFilter filter, int top, int offset, int limit)
    {
        String module = filter.module();
        String method = filter.method();
        ProfilingModules.Resolver modules = filter.modules();
        List<Row> baseRows = rows(base);
        List<Row> comparedRows = rows(compared);
        StringBuilder out = new StringBuilder("Base → compared\n\n").append(identity(base)).append(unresolvedNotice(baseRows))
            .append(identity(compared)).append(unresolvedNotice(comparedRows))
            .append("Total time sums inclusive line times; pure time is own time.\n\n")
            .append(MarkdownUtils.tableHeader("Scope", "Base total ms", "Compared total ms", CHANGE, BASE_PURE_MS, COMPARED_PURE_MS, "Pure change"));
        appendScopeTotals(out, baseRows, comparedRows);
        out.append('\n');
        List<IMethodCompareResult> methods = comparison.getMethodsCompareResults();
        List<IMethodCompareResult> matched = methods.stream().filter(m -> !(m instanceof IUnmatchedCompareResult))
            .filter(m -> matches(compareLabel(m, m.getProject(), modules), module) && matches(resolvedText(m.getMethodName()), method)).toList();
        ToDoubleFunction<IMethodCompareResult> delta = m -> (m.getPureTime(CompareSide.COMPARED) - (double)m.getPureTime(CompareSide.BASE)) / 1_000_000;
        for (boolean slowed : List.of(true, false))
        {
            appendTopMethods(out, matched, delta, slowed, top, modules);
        }
        List<ILineCompareResult> allLines = methods.stream().flatMap(m -> m.getLinesCompareResults().stream()).toList();
        out.append("\nUnmatched elements: modules=").append(comparison.getModulesCompareResults().stream().filter(IUnmatchedCompareResult.class::isInstance).count())
            .append(", methods=").append(methods.stream().filter(IUnmatchedCompareResult.class::isInstance).count())
            .append(", lines=").append(allLines.stream().filter(IUnmatchedCompareResult.class::isInstance).count())
            .append(". Unmatched elements are excluded from rankings.\n\nMethods match by name; lines match by number and trimmed text, so edits can shift lines and leave them unmatched.\n\n");
        if (module != null || method != null)
        {
            appendComparedLines(out, allLines, filter, offset, limit);
        }
        return out.append('\n').toString();
    }

    /** Appends one row per scope (all targets, client, server, other): total and pure time, base and compared. */
    private static void appendScopeTotals(StringBuilder out, List<Row> baseRows, List<Row> comparedRows)
    {
        for (String scope : List.of(ALL_TARGETS, CLIENT, SERVER, OTHER))
        {
            double bt = scopeTime(baseRows, scope, false);
            double ct = scopeTime(comparedRows, scope, false);
            double bp = scopeTime(baseRows, scope, true);
            double cp = scopeTime(comparedRows, scope, true);
            out.append(MarkdownUtils.tableRow(scope, number(bt), number(ct), change(bt, ct), number(bp), number(cp),
                change(bp, cp)));
        }
    }

    /** The total ({@code pure} false) or own time of the rows of one scope; all targets sum every row. */
    private static double scopeTime(List<Row> rows, String scope, boolean pure)
    {
        if (!scope.equals(ALL_TARGETS))
        {
            return sideTime(rows, scope, pure);
        }
        return pure ? rows.stream().mapToDouble(Row::pure).sum() : rows.stream().mapToDouble(Row::time).sum();
    }

    /** Appends the top slowed-down ({@code slowed} true) or sped-up matched methods by own-time change. */
    private static void appendTopMethods(StringBuilder out, List<IMethodCompareResult> matched,
        ToDoubleFunction<IMethodCompareResult> delta, boolean slowed, int top, ProfilingModules.Resolver modules)
    {
        List<IMethodCompareResult> ranked = matched.stream()
            .filter(m -> slowed ? delta.applyAsDouble(m) > 0 : delta.applyAsDouble(m) < 0)
            .sorted(slowed ? Comparator.comparingDouble(delta).reversed() : Comparator.comparingDouble(delta)).toList();
        out.append("\n## Top ").append(slowed ? "slowed-down" : "sped-up")
            .append(" methods by absolute own-time change")
            .append(count(Math.min(top, ranked.size()), ranked.size(),
                "Increase top, narrow filters, or compare exported measurements."))
            .append(header(METHOD, BASE_PURE_MS, COMPARED_PURE_MS, CHANGE));
        for (IMethodCompareResult item : page(ranked, 0, top))
        {
            double b = item.getPureTime(CompareSide.BASE) / 1_000_000.0;
            double c = item.getPureTime(CompareSide.COMPARED) / 1_000_000.0;
            out.append(row(compareModule(item, item.getProject(), modules),
                missingLabel(item.getModuleName()) ? NA : resolvedText(item.getMethodName()), number(b), number(c),
                change(b, c)));
        }
        out.append('\n');
        if (page(ranked, 0, top).stream()
            .anyMatch(m -> missingLabel(m.getModuleName()) || missingLabel(m.getMethodName())))
        {
            out.append(NA_NOTICE);
        }
    }

    /** Appends the page of compared lines that pass the module, method and call-count filters. */
    private static void appendComparedLines(StringBuilder out, List<ILineCompareResult> allLines, LineFilter filter,
        int offset, int limit)
    {
        String module = filter.module();
        String method = filter.method();
        int frequency = filter.frequency();
        ProfilingModules.Resolver modules = filter.modules();
        List<ILineCompareResult> selected = allLines.stream()
            .filter(l -> matches(compareLabel(l, l.getProject(), modules), module)
                && matches(resolvedText(l.getMethodName()), method))
            .filter(l -> l instanceof IUnmatchedCompareResult
                || Math.max(l.getFrequency(CompareSide.BASE), l.getFrequency(CompareSide.COMPARED)) >= frequency)
            .sorted(Comparator.comparingInt(ILineCompareResult::getLineNo)
                .thenComparing(l -> text(l.getModuleName())))
            .toList();
        List<ILineCompareResult> shown = page(selected, offset, limit);
        out.append("## Compared lines\n\n").append(pageCount(offset, shown.size(), selected.size()))
            .append(header(METHOD, "Line", "Base calls", "Compared calls", BASE_PURE_MS, COMPARED_PURE_MS, CHANGE,
                SOURCE_SHORTENED));
        for (ILineCompareResult line : shown)
        {
            String[] moduleName = compareModule(line, line.getProject(), modules);
            String methodName = missingLabel(line.getModuleName()) ? NA : resolvedText(line.getMethodName());
            String code = missingLabel(line.getModuleName()) ? NA : source(resolvedText(line.getLine()));
            if (line instanceof IUnmatchedCompareResult)
            {
                out.append(row(moduleName, methodName, text(line.getLineNo()),
                    "unmatched", "unmatched", NA, NA, NA, code));
                continue;
            }
            double b = line.getPureTime(CompareSide.BASE) / 1_000_000.0;
            double c = line.getPureTime(CompareSide.COMPARED) / 1_000_000.0;
            out.append(row(moduleName, methodName, text(line.getLineNo()),
                text(line.getFrequency(CompareSide.BASE)), text(line.getFrequency(CompareSide.COMPARED)), number(b),
                number(c), change(b, c), code));
        }
        out.append('\n');
        if (shown.stream()
            .anyMatch(l -> missingLabel(l.getModuleName()) || missingLabel(l.getMethodName())
                || missingLabel(l.getLine())))
        {
            out.append(NA_NOTICE);
        }
    }
}
