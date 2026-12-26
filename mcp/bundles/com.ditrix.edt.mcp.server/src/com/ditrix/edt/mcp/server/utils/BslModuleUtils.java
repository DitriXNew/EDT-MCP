/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslDeclarationChecks.declarationIssue;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationChecks.layoutIssue;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.declarationShapeAt;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.mentionsMethodKeyword;
import static com.ditrix.edt.mcp.server.utils.BslPreamble.findMethodPreambleStartLine;
import static com.ditrix.edt.mcp.server.utils.BslTerminators.findTerminatorLine;
import static com.ditrix.edt.mcp.server.utils.BslTerminators.previousMeaningfulLineEndsWithMemberDot;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.common.util.URI;

/**
 * Scans BSL method spans and detects declarations that cannot be safely edited by line.
 * Shared between get_module_structure, read_method_source, and get_method_call_hierarchy tools.
 */
public final class BslModuleUtils
{
    private BslModuleUtils()
    {
        // Utility class
    }

    /** Dummy BSL URI for IResourceServiceProvider lookup */
    public static final URI BSL_LOOKUP_URI = URI.createURI("/nopr/module.bsl"); //$NON-NLS-1$

    /** BSL whitespace: a no-break space counts too. */
    public static final String BSL_SPACE = "[\\s\\u00A0]"; //$NON-NLS-1$

    /** A BSL identifier: the name of a method. */
    private static final String IDENTIFIER = "[\\p{L}_][\\p{L}\\p{N}_]*"; //$NON-NLS-1$

    /** The optional Async before a declaration keyword, with the whitespace after it, in both dialects. */
    private static final String ASYNC_PREFIX =
        "(?:\u0410\u0441\u0438\u043D\u0445" + BSL_SPACE + "+|Async" + BSL_SPACE + "+)?"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The optional Async and the Procedure / Function keyword as a whole word, in both dialects. */
    public static final String METHOD_KEYWORD = ASYNC_PREFIX
        + "(?:\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430|\u0424\u0443\u043D\u043A\u0446\u0438\u044F|Procedure|Function)(?![\\p{L}\\p{N}_])"; //$NON-NLS-1$

    /** Regex for BSL method start (Процедура/Функция / Procedure/Function, with an optional leading
     * Асинх/Async modifier - platform async methods). Group 1 = method name, group 2 = params text after '(' */
    public static final Pattern METHOD_START_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*" + METHOD_KEYWORD + BSL_SPACE + "+(" + IDENTIFIER + ")" + BSL_SPACE + "*\\((.*)$", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for a BSL procedure end. The right boundary prevents an identifier such as
     * {@code EndProcedureResult} from being mistaken for the terminator. */
    public static final Pattern PROCEDURE_END_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B|EndProcedure)(?![\\p{L}\\p{N}_])", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for a BSL function end, with the same identifier boundary as procedures. */
    public static final Pattern FUNCTION_END_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438|EndFunction)(?![\\p{L}\\p{N}_])", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for either BSL method terminator, kept for existing fallback consumers. */
    public static final Pattern METHOD_END_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B|\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438|EndProcedure|EndFunction)(?![\\p{L}\\p{N}_])", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for function keyword check (Функция / Function, optional leading Асинх/Async) */
    public static final Pattern FUNC_KEYWORD_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*" + ASYNC_PREFIX + "(?:\u0424\u0443\u043D\u043A\u0446\u0438\u044F|Function)" + BSL_SPACE, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * The BSL export modifier in both dialects, as a regex alternation to embed in a
     * case-insensitive pattern: one spelling for every rule that reads the modifier.
     */
    public static final String EXPORT_KEYWORD_ALTERNATION =
        "\u042D\u043A\u0441\u043F\u043E\u0440\u0442|Export"; //$NON-NLS-1$

    /**
     * A method declaration this line-based scanner cannot ADDRESS: the keyword and a name with
     * the opening parenthesis on a later line.
     * <p>
     * BSL hides the newline, so such a declaration is real - and everything here is measured in
     * whole lines, so it can be neither located nor bounded. A module holding one is therefore
     * REFUSED for method-targeted edits rather than guessed at: guessing produced a span that
     * ran through the hidden method and a duplicate-name check that did not see it.
     * </p>
     */
    public static final Pattern UNADDRESSABLE_DECLARATION_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*" + METHOD_KEYWORD + BSL_SPACE + "+" + IDENTIFIER + BSL_SPACE + "*$", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * A bare {@code Async}/{@code Асинх} modifier on its own line, directly above the
     * declaration it applies to. It is part of the method - replacing the method without it
     * would leave the modifier behind, binding to whatever is written in its place.
     */
    static final Pattern ASYNC_MODIFIER_LINE_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:\u0410\u0441\u0438\u043D\u0445|Async)" + BSL_SPACE + "*$", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * A declaration line that also carries a method TERMINATOR: a whole method written on one
     * physical line, and anything hiding behind it on that line.
     * <p>
     * Legal under the hidden-whitespace grammar and equally unaddressable by a whole-line
     * scanner: the closer cannot be seen by a matcher that reads a terminator only at the start
     * of a line, so the method silently borrows a later one. Named and refused instead.
     * </p>
     */
    static final Pattern INLINE_TERMINATOR_PATTERN = Pattern.compile(
        "(?<![.\\p{L}\\p{N}_])(?:\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B|\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438|EndProcedure|EndFunction)(?![\\p{L}\\p{N}_])", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * One directive before a method keyword, with optional arguments, and the whitespace after it, as in
     * {@code &Before("Base") }. A pattern decides itself whether the directives are required or optional.
     */
    public static final String DIRECTIVE_PREFIX = "&[\\p{L}\\p{N}_]+(?:\\([^)]*\\))?" + BSL_SPACE + "+"; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * A declaration sharing its line with the pragma(s) that annotate it
     * ({@code &AtClient Procedure Added()}).
     * <p>
     * Legal, and equally unaddressable by a scan anchored on the keyword at line start: the
     * method is invisible to the span search AND to the duplicate-name check, so an insert could
     * add a second declaration of the same name. Refused by name instead of guessed at.
     * </p>
     */
    // A declaration cannot start with ampersand, so a complete pragma never needs to be given back.
    static final Pattern PRAGMA_ON_DECLARATION_LINE_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:" + DIRECTIVE_PREFIX + ")++" + METHOD_KEYWORD, // NOSONAR one anchored match of pragmas + keyword; BslModuleUtilsSonarFindingsTest pins it //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * A line that starts with the Procedure / Function keyword, with an optional Async before it, in both dialects.
     * Directives may stand on the keyword's own line before it, as in {@code &Before("Base") Procedure Hook()}.
     */
    public static final Pattern METHOD_DECLARATION_LINE_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*(?:" + DIRECTIVE_PREFIX + ")*+" + METHOD_KEYWORD, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for region start (#Область / #Region) */
    public static final Pattern REGION_START_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*#(?:\u041e\u0431\u043b\u0430\u0441\u0442\u044c|Region)" + BSL_SPACE + "+([^\\s\\u00A0]+)", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * The region start marker alone, for counting levels: the name may stand on the next line. No boundary after the
     * keyword, as in EDT's lexer: {@code #RegionX} opens region X.
     */
    public static final Pattern REGION_START_MARKER_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*#(?:\u041e\u0431\u043b\u0430\u0441\u0442\u044c|Region)", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Regex for region end (#КонецОбласти / #EndRegion) */
    public static final Pattern REGION_END_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*#(?:\u041a\u043e\u043d\u0435\u0446\u041e\u0431\u043b\u0430\u0441\u0442\u0438|EndRegion)", //$NON-NLS-1$ //$NON-NLS-2$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * The EDT source-folder name. EDT lays a configuration out under
     * {@code <project>/src/...} and uses the same name internally (its own
     * {@code SRC_FOLDER_NAME} constant). Kept here as the single source of truth for
     * the assumption that the module tools previously inlined as the literal
     * {@code "src"}.
     */
    public static final String SOURCE_FOLDER = "src"; //$NON-NLS-1$

    /**
     * Full line span of one BSL method. Line numbers are 0-based and inclusive.
     * {@link #startLine} includes the contiguous documentation comments and
     * ampersand annotations/directives owned by the declaration;
     * {@link #declarationLine} points at Procedure/Function itself.
     */
    public static final class MethodSpan
    {
        public final int startLine;
        public final int declarationLine;
        public final int endLine;
        public final String name;
        public final boolean isFunction;
        public final boolean complete;

        MethodSpan(int startLine, int declarationLine, int endLine, String name,
            boolean isFunction, boolean complete)
        {
            this.startLine = startLine;
            this.declarationLine = declarationLine;
            this.endLine = endLine;
            this.name = name;
            this.isFunction = isFunction;
            this.complete = complete;
        }
    }

    /**
     * Finds every method declaration in source order using the shared bilingual
     * fallback patterns. Each declaration is paired only with its matching kind of
     * terminator. An unterminated declaration is returned with {@code complete=false}
     * and an end line clamped to the final source line.
     *
     * @param lines BSL module or fragment lines, never {@code null} - no caller has a null module
     *        to scan, and a null branch here only made every caller's list look nullable
     * @return all discovered method spans
     */
    public static List<MethodSpan> findMethodSpansViaText(List<String> lines)
    {
        return findMethodSpansViaText(lines, BslSyntaxChecker.maskLiteralsAndComments(lines));
    }

    static List<MethodSpan> findMethodSpansViaText(List<String> lines, List<String> scan)
    {
        // Every rule below reads text whose string literals and comments are blanked out: a
        // keyword inside a default value or behind a trailing comment is not code, and the
        // splice still uses the ORIGINAL lines.
        List<MethodSpan> spans = new ArrayList<>();
        for (int declarationLine = 0; declarationLine < scan.size(); declarationLine++)
        {
            Matcher startMatcher = METHOD_START_PATTERN.matcher(scan.get(declarationLine));
            // Not a declaration at all when the line above left a dangling member dot: newlines
            // are hidden, so "X = Object." and "Function And (Condition);" is the single
            // expression Object.Function - and reading it as a declaration bounds the enclosing
            // method before its real terminator, which refuses every edit of a valid module.
            if (!mentionsMethodKeyword(scan.get(declarationLine)) || !startMatcher.find()
                || previousMeaningfulLineEndsWithMemberDot(scan, declarationLine))
            {
                continue;
            }

            boolean isFunction = FUNC_KEYWORD_PATTERN.matcher(scan.get(declarationLine)).find();
            Pattern terminator = isFunction ? FUNCTION_END_PATTERN : PROCEDURE_END_PATTERN;
            Pattern wrongKind = isFunction ? PROCEDURE_END_PATTERN : FUNCTION_END_PATTERN;
            // The search stops at the NEXT declaration: unbounded, an unterminated method
            // borrows its neighbour's terminator, reports itself complete, and a
            // replaceMethod on it would delete that neighbour and its documentation.
            int searchLimit = nextDeclarationLine(scan, declarationLine + 1) - 1;
            int endLine =
                findTerminatorLine(scan, declarationLine, searchLimit, terminator, wrongKind);
            boolean complete = endLine >= 0;
            if (!complete)
            {
                endLine = searchLimit;
            }
            int startLine = findMethodPreambleStartLine(lines, scan, declarationLine + 1) - 1;
            spans.add(new MethodSpan(startLine, declarationLine, endLine,
                startMatcher.group(1), isFunction, complete));
        }
        return spans;
    }

    /**
     * The tail a terminator line may carry and still be owned entirely by the method:
     * whitespace, at most one statement separator, and an end-of-line comment. BSL puts
     * module-level statements AFTER the methods (Bsl.xtext {@code Module} rule), so
     * {@code EndProcedure; ModuleValue = Call();} is valid code whose terminator does NOT
     * end the line - and every span here is measured in whole lines, so without this the
     * statement would ride along inside the method span.
     * <p>
     * The blank runs are possessive and the second one belongs to the separator: two adjacent
     * optional runs split one run of blanks every possible way, which took seconds on a long
     * blank tail ending in a stray character.
     * </p>
     */
    private static final Pattern METHOD_END_TAIL_PATTERN = Pattern.compile(
        "^" + BSL_SPACE + "*+(?:;" + BSL_SPACE + "*+)?(?://.*)?$"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * The first line that declares a SECOND method after the one it opens with, or -1.
     * <p>
     * Every rule here is anchored at the start of a line, so a declaration written after the
     * opener - {@code Procedure A() Function B()} - is invisible to all of them: the scan reports
     * one method, the balance check sees matching pairs, and a method nested inside another
     * method gets written as if it were valid. Such a line is refused instead.
     * </p>
     *
     * @param lines BSL module or fragment lines, never {@code null}
     * @return the 0-based line index, or -1 when every declaration line opens exactly one
     */
    public static int secondDeclarationOnLine(List<String> lines)
    {
        List<String> scan = BslSyntaxChecker.maskLiteralsAndComments(lines);
        for (int i = 0; i < scan.size(); i++)
        {
            Matcher opener = METHOD_START_PATTERN.matcher(scan.get(i));
            // Only a DECLARATION line is examined, and only past its own opener: a statement
            // line may legitimately carry the keyword twice, since a reserved word is a legal
            // member name after a dot (grammar rule ExtName).
            if (!opener.find())
            {
                continue;
            }
            if (declarationShapeAt(scan.get(i), opener.end(1)) >= 0)
            {
                return i;
            }
        }
        return -1;
    }

    /**
     * Reports whether the line is a method terminator that owns its whole line.
     *
     * @param line source line to test (may be {@code null})
     * @param terminator {@link #PROCEDURE_END_PATTERN} or {@link #FUNCTION_END_PATTERN}
     * @return {@code true} when the line holds only that terminator (plus an optional
     *         separator/comment tail)
     */
    public static boolean isMethodTerminatorLine(String line, Pattern terminator)
    {
        if (line == null)
        {
            return false;
        }
        Matcher matcher = terminator.matcher(line);
        if (!matcher.find())
        {
            return false;
        }
        return METHOD_END_TAIL_PATTERN.matcher(line.substring(matcher.end())).matches();
    }

    /**
     * Index of the first method declaration at or after {@code from}, or the line count
     * when there is none. A method cannot contain another declaration, so this is the
     * hard upper bound of a method's terminator search.
     * <p>
     * A keyword that opens a line right after one ending in a member-access dot is NOT a
     * declaration: the grammar's {@code ExtName} rule lists the reserved words legal as member
     * names - {@code Процедура} and {@code Функция} among them - and whitespace after the dot
     * includes a line break, so {@code Объект.} followed by {@code Функция()} is one expression.
     * Bounding there would end the enclosing method before its terminator and refuse a legal
     * write. Same reasoning, and the same helper shape, as {@code BslSyntaxChecker.isMemberName}.
     * </p>
     */
    private static int nextDeclarationLine(List<String> lines, int from)
    {
        for (int i = Math.max(0, from); i < lines.size(); i++)
        {
            // The same exemption the span scan makes: a reserved member reached across a line
            // break is not a declaration, and taking it for one shortens the search window and
            // leaves the real method looking unterminated.
            if (mentionsMethodKeyword(lines.get(i)) && METHOD_START_PATTERN.matcher(lines.get(i)).find()
                && !previousMeaningfulLineEndsWithMemberDot(lines, i))
            {
                return i;
            }
        }
        return lines.size();
    }

    /**
     * The first line holding a declaration this scanner cannot address, or {@code -1}: one whose
     * opening parenthesis is on a later line, or one sharing its line with a terminator.
     *
     * @param lines module or fragment lines
     * @return the 0-based line index, or {@code -1} when there is none
     */
    public static int unaddressableDeclarationLine(List<String> lines)
    {
        Unaddressable found = unaddressable(lines);
        return found == null ? -1 : found.line;
    }

    /** A line a whole-line scanner cannot address, and the reason it cannot. */
    public static final class Unaddressable
    {
        /** The 0-based line. */
        public final int line;

        /** What is wrong with it, as a phrase that completes "the module has ...". */
        public final String what;

        /** What the caller has to change, as an imperative sentence. */
        public final String fix;

        Unaddressable(int line, String what, String fix)
        {
            this.line = line;
            this.what = what;
            this.fix = fix;
        }
    }

    /**
     * The first line this scanner cannot address, with the reason - or {@code null}.
     * <p>
     * Eight shapes, one rule: a whole-line scanner may only edit what it can DELIMIT. Each of
     * these hides a declaration or a terminator from every anchored rule in this class, and a
     * span that guesses past one either rebinds an annotation or deletes code that belongs to
     * somebody else. The reason travels with the line because the eight need eight different
     * fixes.
     * </p>
     * <p>
     * The bar for ADDING one: a shape must be absent from real code, measured, not assumed. A
     * rule written from reasoning alone refused a wrapped parameter list - 2 140 of 1C:ERP
     * 2.5.16.41's 22 786 modules.
     * </p>
     *
     * @param lines BSL module or fragment lines, never {@code null}
     * @return the finding, or {@code null} when every line can be addressed
     */
    public static Unaddressable unaddressable(List<String> lines)
    {
        return unaddressableMasked(BslSyntaxChecker.maskLiteralsAndComments(lines));
    }

    /** {@link #unaddressable} of lines whose literals and comments are already masked. */
    static Unaddressable unaddressableMasked(List<String> scan)
    {
        for (int i = 0; i < scan.size(); i++)
        {
            String line = scan.get(i);
            // Every rule below needs a method keyword or a pragma on the line. And NONE of them
            // apply when the line above left a dangling member dot: the newline is hidden, so
            // this line continues an expression - "Value = Object." then "EndFunction(Arg);" is
            // one member call, and "Function And" is one member name. Each rule judged that line
            // on its own and refused a valid module.
            if ((line.indexOf('&') < 0 && !mentionsMethodKeyword(line))
                || previousMeaningfulLineEndsWithMemberDot(scan, i))
            {
                continue;
            }
            Unaddressable issue = declarationIssue(scan, i, line);
            if (issue == null)
            {
                issue = layoutIssue(scan, i, line);
            }
            if (issue != null)
            {
                return issue;
            }
        }
        return null;
    }

    /**
     * Location of a method found by text/regex scan (the fallback used when the
     * EMF model is unavailable). Line numbers are 0-indexed; {@link #startLine}
     * already includes any adjacent doc-comment block.
     */
    public static final class TextMethod
    {
        public final boolean found;
        public final int startLine;
        public final int endLine;
        public final String matchedName;
        public final boolean isFunction;
        public final List<String> allMethodNames;

        TextMethod(boolean found, int startLine, int endLine, String matchedName,
            boolean isFunction, List<String> allMethodNames)
        {
            this.found = found;
            this.startLine = startLine;
            this.endLine = endLine;
            this.matchedName = matchedName;
            this.isFunction = isFunction;
            this.allMethodNames = allMethodNames;
        }
    }

    /**
     * Locates a method by name via a text/regex scan (case-insensitive), the
     * shared fallback for read_method_source and go_to_definition when the EMF
     * model is unavailable. The returned {@code startLine} includes any adjacent
     * doc-comment block (via {@link BslPreamble#findDocCommentStartLine}); {@code endLine} is
     * the EndProcedure/EndFunction line (or the last line if unterminated).
     * {@code allMethodNames} lists every method found, for a not-found response.
     *
     * @param allLines   the module source lines (0-indexed)
     * @param methodName the method name to find (case-insensitive)
     * @return a {@link TextMethod}; {@code found} is false when the method is absent
     */
    public static TextMethod findMethodViaText(List<String> allLines, String methodName)
    {
        MethodSpan found = null;
        List<String> allMethodNames = new ArrayList<>();

        for (MethodSpan span : findMethodSpansViaText(allLines))
        {
            allMethodNames.add(span.name);
            if (found == null && span.name.equalsIgnoreCase(methodName))
            {
                found = span;
            }
        }

        if (found == null)
        {
            return new TextMethod(false, -1, -1, null, false, allMethodNames);
        }
        return new TextMethod(true, found.startLine, found.endLine, found.name,
            found.isFunction, allMethodNames);
    }
}
