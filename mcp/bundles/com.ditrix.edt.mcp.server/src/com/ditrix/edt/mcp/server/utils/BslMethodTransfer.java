/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_SPACE;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure line operations behind copying named methods out of one BSL module and deleting named methods from a
 * module (#978): no I/O, no EDT model. Methods are found by the same whole-line scanner and the same span
 * boundaries the method-targeted modes of {@code write_module_source} use
 * ({@link BslModuleUtils#findMethodSpansViaText}: the preamble of {@code //} comments, {@code &} annotations
 * and an async modifier belongs to the method), and names are compared the way those modes compare them,
 * {@link String#equalsIgnoreCase}. Every check runs before any result is built, so a refusal leaves nothing
 * half done.
 */
public final class BslMethodTransfer
{
    private static final String NOTHING_WRITTEN = ". Nothing was written."; //$NON-NLS-1$
    private static final String METHOD = "Method '"; //$NON-NLS-1$

    /** Upper bound of {@code methodNames}; a longer list is refused, never truncated. */
    public static final int MAX_METHOD_NAMES = 100;

    /** How many method names a not-found refusal lists before it stops. */
    private static final int AVAILABLE_NAMES_SHOWN = 50;

    /**
     * An annotation that binds a method to a method of ANOTHER module - the interception annotations of a
     * configuration extension, in both spellings: {@code &Before}/{@code &Перед}, {@code &After}/{@code &После},
     * {@code &Around}/{@code &Вместо}, {@code &ChangeAndValidate}/{@code &ИзменениеИКонтроль}. Found ANYWHERE on a
     * masked preamble line: several pragmas may share one line ({@code &AtServer &Before("Base")}).
     */
    static final Pattern INTERCEPTION_ANNOTATION = Pattern.compile(
        "&" + BSL_SPACE + "*(?:(?<Before>Before|\u041F\u0435\u0440\u0435\u0434)|(?<After>After|\u041F\u043E\u0441\u043B\u0435)" //$NON-NLS-1$ //$NON-NLS-2$
            + "|(?<Around>Around|\u0412\u043C\u0435\u0441\u0442\u043E)" //$NON-NLS-1$
            + "|(?<ChangeAndValidate>ChangeAndValidate" //$NON-NLS-1$
            + "|\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C))" //$NON-NLS-1$
            + "(?![\\p{L}\\p{N}_])", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** The interception kinds, named as the groups of {@link #INTERCEPTION_ANNOTATION}. */
    private static final String AROUND = "Around"; //$NON-NLS-1$
    private static final String CHANGE_AND_VALIDATE = "ChangeAndValidate"; //$NON-NLS-1$
    private static final List<String> INTERCEPTION_KINDS = List.of("Before", "After", AROUND, CHANGE_AND_VALIDATE); //$NON-NLS-1$ //$NON-NLS-2$

    /** The string argument right after an interception keyword: the intercepted method of the extended module. */
    private static final Pattern INTERCEPTED_METHOD = Pattern.compile(
        "\\G" + BSL_SPACE + "*\\(" + BSL_SPACE + "*\"([^\"]*)\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private BslMethodTransfer()
    {
        // utility class
    }

    /**
     * The outcome of {@link #extract} or {@link #remove}: an error message (plain text, for
     * {@code ToolResult.error}) or the lines, never both.
     */
    public static final class Result
    {
        /** The refusal, or {@code null}. */
        public final String error;

        /** The copied method lines ({@link #extract}) or the module lines after the deletion ({@link #remove}). */
        public final List<String> lines;

        /** The methods, as DECLARED in the module, in request order. */
        public final List<String> methods;

        /** {@link #remove} only: the deleted names still called in the rest of the module, with the first line. */
        public final List<String> stillCalled;

        private Result(String error, List<String> lines, List<String> methods, List<String> stillCalled)
        {
            this.error = error;
            this.lines = lines;
            this.methods = methods;
            this.stillCalled = stillCalled;
        }

        static Result refused(String error)
        {
            return new Result(error, null, List.of(), List.of());
        }

        /** @return whether the operation was refused */
        public boolean failed()
        {
            return error != null;
        }
    }

    /**
     * Refuses a {@code methodNames} list that is empty, too long, holds a blank entry or names one method
     * twice (equal ignoring case - the lookup's own rule).
     *
     * @param names the names as sent (may be {@code null})
     * @return the refusal, or {@code null} when the list is usable
     */
    public static String validateNames(List<String> names)
    {
        if (names == null || names.isEmpty())
        {
            return "methodNames is required with fromFqn and with mode=deleteMethods: " //$NON-NLS-1$
                + "pass the names of the methods as an array."; //$NON-NLS-1$
        }
        if (names.size() > MAX_METHOD_NAMES)
        {
            return "methodNames accepts at most " + MAX_METHOD_NAMES + " names, got " + names.size() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Split the move into several calls."; //$NON-NLS-1$
        }
        for (int i = 0; i < names.size(); i++)
        {
            String name = names.get(i);
            if (name == null || name.isBlank())
            {
                return "methodNames holds an empty name at position " + (i + 1) + NOTHING_WRITTEN; //$NON-NLS-1$
            }
            for (int j = 0; j < i; j++)
            {
                if (names.get(j).equalsIgnoreCase(name))
                {
                    return "methodNames names '" + name + "' twice. Pass each method once."; //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        return null;
    }

    /**
     * The text of the named methods of {@code sourceLines}, in request order, each with its preamble, separated
     * by one blank line. The lines are taken as they are - no character is normalised - so the copy is the
     * source's text line for line (the line delimiter is the target's, chosen when it is written).
     * <p>
     * Refused, naming the method: a module this scanner cannot address; a name declared nowhere, more than
     * once (preprocessor branches) or without its terminator; a method inside or crossing an
     * {@code #If}/{@code #Если} block (the copy would drop the condition); a method carrying an interception
     * annotation, unless {@code interceptionVeto} is {@code null} (it binds the method to a method of the extended
     * module).
     *
     * @param sourceLines the source module's lines
     * @param names the validated names (see {@link #validateNames})
     * @param sourceLabel the source module, for the messages
     * @param interceptionVeto why this copy may not carry an interception method, or {@code null} when it may: the
     *     same module of another extension of the same configuration (#1400)
     * @return the copied lines and the declared names, or the refusal
     */
    public static Result extract(List<String> sourceLines, List<String> names, String sourceLabel,
        String interceptionVeto)
    {
        String unaddressable = unaddressableModule(sourceLines, "copy source '" + sourceLabel + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        if (unaddressable != null)
        {
            return Result.refused(unaddressable);
        }
        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(sourceLines);
        Lookup lookup = lookup(spans, names, "copy source '" + sourceLabel + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        if (lookup.error != null)
        {
            return Result.refused(lookup.error);
        }
        return extractConditionalSections(sourceLines, sourceLabel, lookup, interceptionVeto, false);
    }

    /** {@link #extract(List, List, String, String)} of a copy within one project. */
    public static Result extract(List<String> sourceLines, List<String> names, String sourceLabel)
    {
        return extract(sourceLines, names, sourceLabel, "the copy stays in one project"); //$NON-NLS-1$
    }

    /** A cascade names the method and line without quoting annotation arguments or file contents. */
    public static Result extractForMove(List<String> lines, List<String> names, String sourceLabel)
    {
        if (BslModuleUtils.unaddressable(lines) != null || BslModuleUtils.secondDeclarationOnLine(lines) >= 0)
        {
            return Result.refused("Cannot isolate whole method lines in " + sourceLabel
                + ". Put each declaration and terminator on its own line.");
        }
        Lookup lookup = lookup(BslModuleUtils.findMethodSpansViaText(lines), names, sourceLabel, false);
        if (lookup.error != null)
        {
            return Result.refused(lookup.error);
        }
        return extractConditionalSections(lines, sourceLabel, lookup, "the owner changes", true);
    }

    private static Result extractConditionalSections(List<String> sourceLines, String sourceLabel, Lookup lookup,
        String interceptionVeto, boolean move)
    {
        int[] conditionals = BslSyntaxChecker.openConditionalLines(sourceLines);
        // Read on the MASKED lines: a keyword inside a pragma's string argument or a trailing comment is no pragma.
        List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(sourceLines);
        for (BslModuleUtils.MethodSpan span : lookup.found)
        {
            int opened = conditionals[span.startLine] != 0 ? conditionals[span.startLine] : conditionals[span.endLine];
            if (opened != 0)
            {
                return Result.refused(METHOD + span.name + "' in '" + sourceLabel //$NON-NLS-1$
                    + "' is inside or crosses a #If block (opened at line " + opened //$NON-NLS-1$
                    + "): copying it would drop the condition. Nothing was written. Copy it with " //$NON-NLS-1$
                    + "read_method_source and source, keeping the #If lines."); //$NON-NLS-1$
            }
            for (int line = span.startLine; line < span.declarationLine && interceptionVeto != null; line++)
            {
                if (INTERCEPTION_ANNOTATION.matcher(masked.get(line)).find())
                {
                    if (move)
                    {
                        return Result.refused(METHOD + span.name + "' carries an interception annotation at line "
                            + (line + 1) + " in " + sourceLabel + ". Keep it with its extended module.");
                    }
                    return Result.refused(METHOD + span.name + "' in '" + sourceLabel //$NON-NLS-1$
                        + "' carries an interception annotation (" + sourceLines.get(line).trim() //$NON-NLS-1$
                        + ") that binds it to a method of the extended module, so it is copied only into the same " //$NON-NLS-1$
                        + "module of another extension of the same configuration (projectName = that extension, " //$NON-NLS-1$
                        + "fqn and moduleType = this module, fromProjectName = this project), and here " + interceptionVeto //$NON-NLS-1$
                        + NOTHING_WRITTEN);
                }
            }
        }
        List<String> copied = new ArrayList<>();
        List<String> declared = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : lookup.found)
        {
            if (!copied.isEmpty())
            {
                copied.add(""); //$NON-NLS-1$
            }
            copied.addAll(sourceLines.subList(span.startLine, span.endLine + 1));
            declared.add(span.name);
        }
        return new Result(null, copied, declared, List.of());
    }

    /**
     * Refuses a copy into {@code targetLines} when the target already declares one of {@code methods}, or when
     * the target holds a shape this scanner cannot address (the duplicate check could not see a name hidden in
     * it).
     *
     * @param targetLines the target module's lines (empty for a module that does not exist yet)
     * @param methods the declared names of the copied methods
     * @return the refusal, or {@code null}
     */
    public static String targetConflict(List<String> targetLines, List<String> methods)
    {
        String unaddressable = unaddressableModule(targetLines, "the target module"); //$NON-NLS-1$
        if (unaddressable != null)
        {
            return unaddressable;
        }
        List<String> taken = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(targetLines))
        {
            for (String method : methods)
            {
                if (span.name.equalsIgnoreCase(method) && !taken.contains(method))
                {
                    taken.add(method);
                }
            }
        }
        if (taken.isEmpty())
        {
            return null;
        }
        return "cannot copy " + quotedList(taken) + ": the target module already declares " //$NON-NLS-1$ //$NON-NLS-2$
            + (taken.size() == 1 ? "it" : "them") + ". Nothing was written. A repeated copy is refused this way; " //$NON-NLS-1$ //$NON-NLS-2$
            + "to finish a move, delete the methods from the source with mode=deleteMethods."; //$NON-NLS-1$
    }

    /**
     * Refuses a copy whose method intercepts a base method the target already intercepts in a way EDT's extension
     * check reports as an error: the same kind twice, or {@code &Around} together with {@code &After} or
     * {@code &Before}. Kinds compare across spellings, the intercepted names ignoring case.
     *
     * @param targetLines the target module's lines (empty for a module that does not exist yet)
     * @param copiedLines the copied methods' lines
     * @return the refusal, or {@code null}
     */
    public static String interceptionConflict(List<String> targetLines, List<String> copiedLines)
    {
        List<Interception> existing = interceptions(targetLines);
        List<Interception> incoming = interceptions(copiedLines);
        for (int i = 0; i < incoming.size(); i++)
        {
            Interception copied = incoming.get(i);
            String conflict = conflict(copied, existing, "the target module already intercepts '"); //$NON-NLS-1$
            if (conflict == null)
            {
                // Two copied methods clash with each other just as with the target's own.
                conflict = conflict(copied, incoming.subList(0, i), "this copy also intercepts '"); //$NON-NLS-1$
            }
            if (conflict != null)
            {
                return conflict;
            }
        }
        return null;
    }

    private static String conflict(Interception copied, List<Interception> others, String where)
    {
        for (Interception other : others)
        {
            String clash = other.intercepted.equalsIgnoreCase(copied.intercepted) ? clash(copied.kind, other.kind) : null;
            if (clash != null)
            {
                return "cannot copy '" + copied.method + "' (&" + copied.kind + "): " + where + copied.intercepted //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "' with &" + other.kind + " in method '" + other.method + "', and " + clash //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " is a platform error. Nothing was written."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /** Why two interceptions of one base method cannot share a module, or {@code null} when they can. */
    private static String clash(String kind, String otherKind)
    {
        if (kind.equals(otherKind))
        {
            return "a second interceptor of the same kind"; //$NON-NLS-1$
        }
        boolean withAround = AROUND.equals(kind) || AROUND.equals(otherKind);
        boolean withAfterOrBefore = !CHANGE_AND_VALIDATE.equals(kind) && !CHANGE_AND_VALIDATE.equals(otherKind);
        return withAround && withAfterOrBefore ? "&Around together with &After or &Before" : null; //$NON-NLS-1$
    }

    /** One interception annotation: its English kind, the intercepted method and the intercepting one. */
    private static final class Interception
    {
        final String kind;
        final String intercepted;
        final String method;

        Interception(String kind, String intercepted, String method)
        {
            this.kind = kind;
            this.intercepted = intercepted;
            this.method = method;
        }
    }

    /** The interception annotations in the method preambles of {@code lines}, read outside comments and strings. */
    private static List<Interception> interceptions(List<String> lines)
    {
        List<Interception> found = new ArrayList<>();
        List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(lines);
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(lines))
        {
            for (int line = span.startLine; line < span.declarationLine; line++)
            {
                Matcher annotation = INTERCEPTION_ANNOTATION.matcher(masked.get(line));
                while (annotation.find())
                {
                    Matcher argument = INTERCEPTED_METHOD.matcher(lines.get(line));
                    if (argument.find(annotation.end()))
                    {
                        found.add(new Interception(kindOf(annotation), argument.group(1).trim(), span.name));
                    }
                }
            }
        }
        return found;
    }

    private static String kindOf(Matcher annotation)
    {
        for (String kind : INTERCEPTION_KINDS)
        {
            if (annotation.group(kind) != null)
            {
                return kind;
            }
        }
        throw new IllegalStateException(annotation.group());
    }

    /**
     * {@code moduleLines} without the named methods: each one goes with its preamble, and the blank lines at
     * each seam collapse to one (none at a module edge). Regions and other code stay as they are. The deleted
     * names still called in the rest of the module - an unqualified {@code Name(} outside comments and strings,
     * a text check - are reported, not refused.
     *
     * @param moduleLines the module's lines
     * @param names the validated names (see {@link #validateNames})
     * @return the new lines, the declared names and the remaining calls, or the refusal
     */
    public static Result remove(List<String> moduleLines, List<String> names)
    {
        String unaddressable = unaddressableModule(moduleLines, "the module"); //$NON-NLS-1$
        if (unaddressable != null)
        {
            return Result.refused(unaddressable);
        }
        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(moduleLines);
        Lookup lookup = lookup(spans, names, "the module"); //$NON-NLS-1$
        if (lookup.error != null)
        {
            return Result.refused(lookup.error);
        }
        List<String> declared = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : lookup.found)
        {
            declared.add(span.name);
        }
        List<String> result = removeSpans(moduleLines, lookup.found);
        return new Result(null, result, declared, remainingCalls(result, declared));
    }

    /**
     * {@code moduleLines} without the given method spans, each with its preamble; the blank lines at each seam
     * collapse to one (none at a module edge).
     *
     * @param moduleLines the module's lines
     * @param spans spans of {@code moduleLines}
     * @return the new lines
     */
    public static List<String> removeSpans(List<String> moduleLines, List<BslModuleUtils.MethodSpan> spans)
    {
        boolean[] deleted = new boolean[moduleLines.size()];
        for (BslModuleUtils.MethodSpan span : spans)
        {
            for (int line = span.startLine; line <= span.endLine; line++)
            {
                deleted[line] = true;
            }
        }
        return withoutDeleted(moduleLines, deleted);
    }

    /** {@code moduleLines} without the {@code deleted} lines, the blank lines at each seam collapsed to one. */
    private static List<String> withoutDeleted(List<String> moduleLines, boolean[] deleted)
    {
        List<String> result = new ArrayList<>();
        int i = 0;
        while (i < moduleLines.size())
        {
            if (!deleted[i])
            {
                result.add(moduleLines.get(i));
                i++;
                continue;
            }
            // A seam: drop the deleted run and the blank lines on both sides of it, then put one blank line
            // back when there is code on both sides.
            while (!result.isEmpty() && result.get(result.size() - 1).isBlank())
            {
                result.remove(result.size() - 1);
            }
            while (i < moduleLines.size() && (deleted[i] || moduleLines.get(i).isBlank()))
            {
                i++;
            }
            if (!result.isEmpty() && i < moduleLines.size())
            {
                result.add(""); //$NON-NLS-1$
            }
        }
        return result;
    }

    /**
     * The names of {@code methods} still called in {@code lines}: an identifier followed by {@code (} whose
     * previous code token is not a member dot, read outside comments and string literals - a text check, not a
     * resolution. The previous token is looked up across whitespace, line breaks and comments, so
     * {@code Other. Name(} and a dot that ends the line above both make the call qualified.
     *
     * @param lines the module lines
     * @param methods the method names
     * @return {@code "Name (line N)"} for each name still called, at its first call
     */
    static List<String> remainingCalls(List<String> lines, List<String> methods)
    {
        List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(lines);
        List<String> calls = new ArrayList<>();
        for (String method : methods)
        {
            Pattern call = Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(method) //$NON-NLS-1$
                + "(?![\\p{L}\\p{N}_])" + BSL_SPACE + "*\\(", //$NON-NLS-1$ //$NON-NLS-2$
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            int found = firstUnqualifiedCall(masked, call);
            if (found >= 0)
            {
                calls.add(method + " (line " + (found + 1) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return calls;
    }

    /** The 0-based line of the first match of {@code call} whose previous code token is not a dot, or -1. */
    private static int firstUnqualifiedCall(List<String> masked, Pattern call)
    {
        for (int line = 0; line < masked.size(); line++)
        {
            Matcher matcher = call.matcher(masked.get(line));
            while (matcher.find())
            {
                if (previousCodeCharacter(masked, line, matcher.start()) != '.')
                {
                    return line;
                }
            }
        }
        return -1;
    }

    /**
     * The last non-whitespace character before column {@code column} of line {@code line}, looking back across
     * earlier lines; comments and literals are already blanked. {@code 0} at the start of the module.
     */
    private static char previousCodeCharacter(List<String> masked, int line, int column)
    {
        String text = masked.get(line);
        for (int index = Math.min(column, text.length()) - 1; index >= 0; index--)
        {
            if (!BslDeclarationShape.isBslSpace(text.charAt(index)))
            {
                return text.charAt(index);
            }
        }
        for (int previous = line - 1; previous >= 0; previous--)
        {
            String earlier = masked.get(previous);
            for (int index = earlier.length() - 1; index >= 0; index--)
            {
                if (!BslDeclarationShape.isBslSpace(earlier.charAt(index)))
                {
                    return earlier.charAt(index);
                }
            }
        }
        return 0;
    }

    /** The spans of the requested names, in request order, or the refusal. */
    private static final class Lookup
    {
        final String error;
        final List<BslModuleUtils.MethodSpan> found;

        Lookup(String error, List<BslModuleUtils.MethodSpan> found)
        {
            this.error = error;
            this.found = found;
        }
    }

    private static Lookup lookup(List<BslModuleUtils.MethodSpan> spans, List<String> names, String where)
    {
        return lookup(spans, names, where, true);
    }

    private static Lookup lookup(List<BslModuleUtils.MethodSpan> spans, List<String> names, String where,
        boolean listAlternatives)
    {
        List<String> missing = new ArrayList<>();
        List<BslModuleUtils.MethodSpan> found = new ArrayList<>();
        for (String name : names)
        {
            List<BslModuleUtils.MethodSpan> matches = new ArrayList<>();
            for (BslModuleUtils.MethodSpan span : spans)
            {
                if (span.name.equalsIgnoreCase(name))
                {
                    matches.add(span);
                }
            }
            if (matches.isEmpty())
            {
                missing.add(name);
                continue;
            }
            if (matches.size() > 1)
            {
                return new Lookup(METHOD + name + "' is declared " + matches.size() + " times in " + where //$NON-NLS-1$ //$NON-NLS-2$
                    + " (preprocessor branches?): it is ambiguous, so nothing was written.", null); //$NON-NLS-1$
            }
            if (!matches.get(0).complete)
            {
                return new Lookup(METHOD + name + "' in " + where //$NON-NLS-1$
                    + " has no matching terminator: its span is incomplete, so nothing was written.", null); //$NON-NLS-1$
            }
            found.add(matches.get(0));
        }
        if (!missing.isEmpty() && !listAlternatives)
        {
            return new Lookup("Missing " + quotedList(missing) + " in " + where
                + ". Check the method names with get_module_structure.", null);
        }
        return completeLookup(spans, where, missing, found);
    }

    private static Lookup completeLookup(List<BslModuleUtils.MethodSpan> spans, String where,
        List<String> missing, List<BslModuleUtils.MethodSpan> found)
    {
        if (!missing.isEmpty())
        {
            return new Lookup((missing.size() == 1 ? "Method " : "Methods ") + quotedList(missing) //$NON-NLS-1$ //$NON-NLS-2$
                + " not found in " + where + ". Nothing was written. Available methods: " //$NON-NLS-1$ //$NON-NLS-2$
                + availableNames(spans) + ".", null); //$NON-NLS-1$
        }
        return new Lookup(null, found);
    }

    private static String unaddressableModule(List<String> lines, String where)
    {
        BslModuleUtils.Unaddressable hidden = BslModuleUtils.unaddressable(lines);
        if (hidden != null)
        {
            return where + " has " + hidden.what + " at line " + (hidden.line + 1) + " ('" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + lines.get(hidden.line).trim() + "'), which methodNames cannot address: " + hidden.fix //$NON-NLS-1$
                + NOTHING_WRITTEN;
        }
        int crowded = BslModuleUtils.secondDeclarationOnLine(lines);
        if (crowded >= 0)
        {
            return where + " declares two methods on line " + (crowded + 1) + " ('" + lines.get(crowded).trim() //$NON-NLS-1$ //$NON-NLS-2$
                + "'), which methodNames cannot address: put one declaration per line. Nothing was written."; //$NON-NLS-1$
        }
        return null;
    }

    private static String availableNames(List<BslModuleUtils.MethodSpan> spans)
    {
        if (spans.isEmpty())
        {
            return "none"; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(spans.size(), AVAILABLE_NAMES_SHOWN);
        for (int i = 0; i < shown; i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(spans.get(i).name);
        }
        if (spans.size() > shown)
        {
            sb.append(", ... (").append(spans.size() - shown).append(" more)"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }

    private static String quotedList(List<String> names)
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append('\'').append(names.get(i)).append('\'');
        }
        return sb.toString();
    }
}
