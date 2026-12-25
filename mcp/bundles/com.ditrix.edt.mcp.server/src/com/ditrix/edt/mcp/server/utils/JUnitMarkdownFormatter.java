/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders {@link JUnitTestResults} as a Markdown report.
 *
 * The output contains a summary table, an overall pass/fail verdict, and
 * per-section details for failed, errored and skipped test cases.
 */
public final class JUnitMarkdownFormatter
{
    /** The owner type of every frame that maps to a module address. */
    private static final String COMMON_MODULE = "CommonModule"; //$NON-NLS-1$

    /**
     * Identifiers of YAXUnit-internal modules whose stack frames carry no
     * diagnostic value — the assertion engine, the executor and the server-call
     * plumbing. They are always identical framework frames, so collapsing them
     * keeps the actionable user frames while drastically shrinking the report
     * (see issue #112).
     *
     * <p>The tokens are 1C metadata object <em>names</em> (not synonyms), so
     * they stay Cyrillic regardless of the platform UI language. The
     * surrounding metadata-kind words ({@code ОбщийМодуль}/{@code CommonModule},
     * {@code Модуль}/{@code Module}) <em>are</em> localized, so we deliberately
     * key only on the dot-delimited module name to stay language-independent.
     */
    private static final String[] INTERNAL_FRAME_MODULE_TOKENS = {
        ".ЮТУтверждения.", //$NON-NLS-1$
        ".ЮТМетодыСлужебный.", //$NON-NLS-1$
        ".ЮТИсполнительСлужебныйКлиентСервер.", //$NON-NLS-1$
        ".ЮТИсполнительСлужебныйВызовСервера.", //$NON-NLS-1$
        ".ЮТРегистрацияОшибокСлужебный.", //$NON-NLS-1$
        ".ЮТСобытияСлужебный.", //$NON-NLS-1$
        ".ЮТТестовыеДанные.", //$NON-NLS-1$
        ".ЮТТестовыеДанныеСлужебный.", //$NON-NLS-1$
        ".ЮТТестовыеДанныеСлужебныйСервер.", //$NON-NLS-1$
    };

    /**
     * Matches a {@code [tag] <content>} wrapper (e.g. {@code [Failed] <...>})
     * so the inner content can be compared with the failure message. The tag
     * word is captured loosely to stay language-independent.
     */
    private static final Pattern BRACKET_WRAPPER = Pattern.compile("^\\[[^\\]]*\\]\\s*<(.*)>$"); //$NON-NLS-1$

    /**
     * Extracts a source location from a 1C stack-frame line. A frame reads
     * {@code {[<ext> ]<Kind>.<ModuleName>.<Part>(<line>)}:<statement>}, e.g.
     * {@code {tests CommonModule.tests_SampleTests.Module(51)}:ЮТест...}.
     *
     * <p>Group 1 = optional extension name ({@code tests}); group 2 = the
     * programmatic module name (the language-independent middle segment); group
     * 3 = the localized module-part token ({@code Module}/{@code Модуль}); group
     * 4 = the 1-based line. We key only on the name and line — the surrounding
     * kind/part words are localized, so they are matched but not interpreted.
     */
    private static final Pattern FRAME_LOCATION = Pattern.compile(
        "\\{\\s*+(?:([^.{}()\\s]++)\\s++)?[^.{}()]++\\.([^.{}()]++)\\.([^.{}()]++)\\((\\d++)\\)"); //$NON-NLS-1$

    /** Minimum length before a head/message overlap is treated as a real duplicate. */
    private static final int MIN_DUPLICATE_LENGTH = 16;

    private JUnitMarkdownFormatter()
    {
        // utility class
    }

    /**
     * Formats parsed results as a Markdown document, with the PASSED/FAILED verdict only: the form of a
     * partial report, which cannot tell an empty run from one cut short.
     */
    public static String format(JUnitTestResults results)
    {
        return format(results, null);
    }

    /**
     * Formats the results of a finished run. {@code filters} maps each filter family of the run
     * ({@code modules}, {@code tests}, {@code extensions}, {@code tags}) to its values; a family with no
     * values does not filter. A run that executed no test is never PASSED: it is NO TESTS MATCHED when a
     * family filtered and NO TESTS RAN otherwise; reported failures or errors still make it FAILED.
     */
    public static String formatFinished(JUnitTestResults results, Map<String, List<String>> filters)
    {
        return format(results, filters == null ? Map.of() : filters);
    }

    private static String format(JUnitTestResults results, Map<String, List<String>> filters)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("# YAXUnit Test Results\n\n"); //$NON-NLS-1$

        Map<String, List<String>> active = activeFilters(filters);
        boolean empty = filters != null && results.getTotal() == 0;
        boolean noMatch = empty && !active.isEmpty();
        boolean noneRan = empty && active.isEmpty();
        if (noMatch)
        {
            sb.append("**WARNING: The filter matched no tests (Total=0).**\n\n" //$NON-NLS-1$
                + "No tests were executed. Check the " + String.join("/", active.keySet()) //$NON-NLS-1$ //$NON-NLS-2$
                + " filter values.\n\n"); //$NON-NLS-1$
            sb.append(MarkdownUtils.tableHeader("Filter", "Values")); //$NON-NLS-1$ //$NON-NLS-2$
            active.forEach((family, values) -> sb.append(MarkdownUtils.tableRow(family,
                MarkdownUtils.inlineCode(String.join(", ", values))))); //$NON-NLS-1$
            sb.append('\n');
        }
        else if (noneRan)
        {
            sb.append("**WARNING: No tests ran (Total=0).**\n\n" //$NON-NLS-1$
                + "The run finished without executing a test: the infobase has no YAXUnit tests, " //$NON-NLS-1$
                + "or the test extension is not loaded or not applied.\n\n"); //$NON-NLS-1$
        }

        sb.append("## Summary\n\n"); //$NON-NLS-1$
        sb.append("| Metric | Count |\n"); //$NON-NLS-1$
        sb.append("|--------|-------|\n"); //$NON-NLS-1$
        sb.append("| Total  | ").append(results.getTotal()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("| Passed | ").append(results.getPassed()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("| Failed | ").append(results.getFailures()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("| Errors | ").append(results.getErrors()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("| Skipped | ").append(results.getSkipped()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!results.getSuiteErrorDetails().isEmpty())
        {
            sb.append("| Suite errors | ").append(results.getSuiteErrorDetails().size()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append('\n');

        sb.append(resultLine(noMatch, noneRan, results.isPassed()));

        appendSection(sb, "Suite errors", results.getSuiteErrorDetails(), true); //$NON-NLS-1$
        appendSection(sb, "Failures", results.getFailureDetails(), true); //$NON-NLS-1$
        appendSection(sb, "Errors", results.getErrorDetails(), true); //$NON-NLS-1$
        appendSkippedSection(sb, results.getSkippedDetails());

        return sb.toString();
    }

    /** The filter families that have values, in the run's order; empty when there are no filters. */
    private static Map<String, List<String>> activeFilters(Map<String, List<String>> filters)
    {
        Map<String, List<String>> active = new LinkedHashMap<>();
        if (filters != null)
        {
            filters.forEach((family, values) -> {
                if (values != null && !values.isEmpty())
                {
                    active.put(family, values);
                }
            });
        }
        return active;
    }

    /** The verdict line of the summary. */
    private static String resultLine(boolean noMatch, boolean noneRan, boolean passed)
    {
        if (noMatch && passed)
        {
            return "**Result: NO TESTS MATCHED**\n"; //$NON-NLS-1$
        }
        if (noneRan && passed)
        {
            return "**Result: NO TESTS RAN**\n"; //$NON-NLS-1$
        }
        return passed ? "**Result: PASSED**\n" : "**Result: FAILED**\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void appendSection(StringBuilder sb, String title,
            List<JUnitTestResults.TestCase> cases, boolean withTrace)
    {
        if (cases.isEmpty())
        {
            return;
        }
        sb.append("\n## ").append(title).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (JUnitTestResults.TestCase tc : cases)
        {
            appendCase(sb, tc, withTrace);
        }
    }

    /**
     * Renders a single test case (heading, optional message, optional location and compacted trace)
     * into {@code sb}. Extracted verbatim from
     * {@link #appendSection(StringBuilder, String, List, boolean)} to keep that method's complexity in
     * check; this only appends to {@code sb} and changes no control flow.
     *
     * @param sb the target builder (appended to)
     * @param tc the test case to render
     * @param withTrace {@code true} to additionally render the source location and compacted trace
     */
    private static void appendCase(StringBuilder sb, JUnitTestResults.TestCase tc, boolean withTrace)
    {
        sb.append("\n### ").append(tc.name).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (tc.message != null && !tc.message.isEmpty())
        {
            sb.append("**Message:** ").append(tc.message).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (withTrace && tc.trace != null)
        {
            appendLocation(sb, tc.trace);
        }
        if (withTrace)
        {
            appendTrace(sb, tc);
        }
        for (JUnitTestResults.TestCase more : tc.more)
        {
            sb.append("**Also:** ").append(more.message == null || more.message.isEmpty() //$NON-NLS-1$
                ? "(no message)" : more.message).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (withTrace)
            {
                appendTrace(sb, more);
            }
        }
    }

    /**
     * Surfaces the failing source location of {@code trace}, when it names one, so the caller can chain
     * straight into set_breakpoint / read_module_source.
     */
    private static void appendLocation(StringBuilder sb, String trace)
    {
        FrameLocation loc = firstUserFrameLocation(trace);
        if (loc == null)
        {
            return;
        }
        sb.append("**Location:** fqn `").append(loc.address.fqn()) //$NON-NLS-1$
            .append("`, moduleType `").append(loc.address.kind().token()) //$NON-NLS-1$
            .append("`, line ").append(loc.line); //$NON-NLS-1$
        if (loc.extension != null && !loc.extension.isEmpty())
        {
            sb.append(" (extension: ").append(loc.extension).append(')'); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Appends one diagnostic's compacted trace, compacted on its own so no other trace is cut with it. */
    private static void appendTrace(StringBuilder sb, JUnitTestResults.TestCase tc)
    {
        if (tc.trace != null && !tc.trace.trim().isEmpty())
        {
            String trace = compactTrace(tc.trace, tc.message);
            if (!trace.isEmpty())
            {
                sb.append("```\n").append(trace).append("\n```\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /**
     * Compacts a YAXUnit stack trace for the report: drops the trailing engine
     * value-dump that duplicates the failure message, then collapses contiguous
     * runs of YAXUnit-internal frames into a single marker line. The raw trace
     * is preserved untouched in the on-disk {@code junit.xml}.
     *
     * <p>The trimming keys on language-independent signals (YAXUnit module
     * names and stack-frame structure), so it works on any platform UI language.
     *
     * @param trace the raw stack trace
     * @param message the failure message, used to drop a head that merely
     *            restates it (may be {@code null})
     */
    static String compactTrace(String trace, String message)
    {
        String trimmed = dropTrailingEngineDump(trace);
        trimmed = dropDuplicateHead(trimmed, message);
        return collapseInternalFrames(trimmed).trim();
    }

    /**
     * Drops the head — the lines before the first stack frame — when it merely
     * restates the failure message (the {@code [Failed] <...>} block or a bare
     * message copy). The head is removed only when it clearly duplicates the
     * message, so unique diagnostic text is preserved.
     */
    private static String dropDuplicateHead(String trace, String message)
    {
        if (message == null || message.isEmpty())
        {
            return trace;
        }
        String[] lines = trace.split("\n", -1); //$NON-NLS-1$
        int firstFrame = -1;
        for (int i = 0; i < lines.length; i++)
        {
            if (isStackFrame(lines[i]))
            {
                firstFrame = i;
                break;
            }
        }
        if (firstFrame <= 0)
        {
            // No head (the first line is already a frame) or no frames at all.
            return trace;
        }

        StringBuilder headSb = new StringBuilder();
        for (int i = 0; i < firstFrame; i++)
        {
            if (i > 0)
            {
                headSb.append('\n');
            }
            headSb.append(lines[i]);
        }
        if (!headDuplicatesMessage(headSb.toString(), message))
        {
            return trace;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = firstFrame; i < lines.length; i++)
        {
            if (i > firstFrame)
            {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /**
     * Returns {@code true} when the trace head is just a restatement of the
     * failure message — equal to it, a suffix of it (message carries an extra
     * prefix such as {@code "Исполнения: "}) or its {@code [tag] <...>} wrapper.
     */
    private static boolean headDuplicatesMessage(String head, String message)
    {
        String normalizedMessage = normalizeWhitespace(message);
        if (normalizedMessage.length() < MIN_DUPLICATE_LENGTH)
        {
            return false;
        }
        String normalizedHead = normalizeWhitespace(head);
        return isRestatement(normalizedMessage, normalizedHead)
                || isRestatement(normalizedMessage, stripBracketWrapper(normalizedHead));
    }

    private static boolean isRestatement(String message, String head)
    {
        if (head.length() < MIN_DUPLICATE_LENGTH)
        {
            return false;
        }
        return message.equals(head) || message.endsWith(head) || head.endsWith(message);
    }

    private static String stripBracketWrapper(String text)
    {
        Matcher matcher = BRACKET_WRAPPER.matcher(text);
        return matcher.matches() ? matcher.group(1).trim() : text;
    }

    private static String normalizeWhitespace(String text)
    {
        return text.replaceAll("\\s+", " ").trim(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Drops everything after the last stack-frame line. The engine value-dump
     * that duplicates the failure message (the localized {@code [..]} error
     * category and its {@code "#value"} payload) always trails the frames, so
     * cutting after the last frame removes it without depending on the
     * platform language.
     */
    private static String dropTrailingEngineDump(String trace)
    {
        String[] lines = trace.split("\n", -1); //$NON-NLS-1$
        int lastFrame = -1;
        for (int i = 0; i < lines.length; i++)
        {
            if (isStackFrame(lines[i]))
            {
                lastFrame = i;
            }
        }
        if (lastFrame < 0)
        {
            // No recognizable frames — leave the trace untouched.
            return trace;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= lastFrame; i++)
        {
            sb.append(lines[i]);
            if (i < lastFrame)
            {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * Collapses each contiguous run of YAXUnit-internal frames into one marker
     * line, keeping all other (actionable) frames intact.
     */
    private static String collapseInternalFrames(String trace)
    {
        StringBuilder sb = new StringBuilder();
        int hidden = 0;
        for (String line : trace.split("\n", -1)) //$NON-NLS-1$
        {
            if (isInternalFrame(line))
            {
                hidden++;
                continue;
            }
            if (hidden > 0)
            {
                sb.append(hiddenMarker(hidden)).append('\n');
                hidden = 0;
            }
            sb.append(line).append('\n');
        }
        if (hidden > 0)
        {
            sb.append(hiddenMarker(hidden)).append('\n');
        }
        return sb.toString();
    }

    /** A 1C stack-frame line looks like {@code {...}:statement}. */
    private static boolean isStackFrame(String line)
    {
        String trimmed = line.trim();
        return trimmed.startsWith("{") && trimmed.contains("}:"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean isInternalFrame(String line)
    {
        String trimmed = line.trim();
        if (!trimmed.startsWith("{")) //$NON-NLS-1$
        {
            return false;
        }
        for (String token : INTERNAL_FRAME_MODULE_TOKENS)
        {
            if (trimmed.contains(token))
            {
                return true;
            }
        }
        return false;
    }

    private static String hiddenMarker(int count)
    {
        return "{… " + count + " internal YAXUnit frames hidden …}"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Finds the first actionable (non-internal) user stack frame in a raw
     * YAXUnit trace and returns its source location, or {@code null} when none
     * parses.
     *
     * <p>1C traces list the innermost frame first and the YAXUnit assertion
     * engine frames are skipped as {@link #isInternalFrame internal}, so the
     * first match is the failure site. A YAXUnit test (or a helper it calls) is
     * always a common module, so the address is {@code CommonModule.<name>} +
     * {@code Module}, built from the frame's text alone; the module name is the
     * language-independent middle segment of the frame reference.
     */
    static FrameLocation firstUserFrameLocation(String trace)
    {
        if (trace == null)
        {
            return null;
        }
        for (String line : trace.split("\n", -1)) //$NON-NLS-1$
        {
            FrameLocation location = userFrameLocation(line);
            if (location != null)
            {
                return location;
            }
        }
        return null;
    }

    /** The source location of one trace line when it is a parseable user common-module frame, else {@code null}. */
    private static FrameLocation userFrameLocation(String line)
    {
        if (!isStackFrame(line) || isInternalFrame(line))
        {
            return null;
        }
        Matcher m = FRAME_LOCATION.matcher(line);
        if (!m.find())
        {
            return null;
        }
        // Only a common-module frame maps cleanly to CommonModule.<name> + Module.
        // Skip other module kinds (object/manager/command modules, common on
        // the error path) rather than fabricate a wrong address: for an
        // assertion failure the test frame — itself a common
        // module — is the first match; for an error thrown deeper we fall
        // through to the nearest common-module caller (a valid call site).
        if (!isCommonModulePart(m.group(3)))
        {
            return null;
        }
        int lineNo;
        try
        {
            lineNo = Integer.parseInt(m.group(4));
        }
        catch (NumberFormatException e)
        {
            return null;
        }
        BslModuleAddress address;
        try
        {
            address = BslModuleAddress.parse(COMMON_MODULE + '.' + m.group(2),
                BslModuleAddress.Kind.MODULE.token());
        }
        catch (IllegalArgumentException e)
        {
            // A name no metadata object can carry: not a source location.
            return null;
        }
        return new FrameLocation(address, lineNo, m.group(1));
    }

    /**
     * Whether a frame's module-part token denotes a common module's main module
     * — {@code Module} (en) or {@code Модуль} (ru). String compare, not a regex,
     * so the Cyrillic literal mirrors the existing internal-frame tokens.
     */
    private static boolean isCommonModulePart(String part)
    {
        return BslModuleAddress.Kind.MODULE.token().equals(part)
            || BslModuleAddress.Kind.MODULE.russianToken().equals(part);
    }

    /** A parsed source location for a failing test: the module's address + 1-based line. */
    static final class FrameLocation
    {
        final BslModuleAddress address;
        final int line;
        final String extension;

        FrameLocation(BslModuleAddress address, int line, String extension)
        {
            this.address = address;
            this.line = line;
            this.extension = extension;
        }
    }

    private static void appendSkippedSection(StringBuilder sb, List<JUnitTestResults.TestCase> cases)
    {
        if (cases.isEmpty())
        {
            return;
        }
        sb.append("\n## Skipped\n\n"); //$NON-NLS-1$
        for (JUnitTestResults.TestCase tc : cases)
        {
            sb.append("- **").append(tc.name).append("**"); //$NON-NLS-1$ //$NON-NLS-2$
            if (tc.message != null && !tc.message.isEmpty())
            {
                sb.append(" — ").append(tc.message); //$NON-NLS-1$
            }
            sb.append("\n"); //$NON-NLS-1$
        }
    }
}
