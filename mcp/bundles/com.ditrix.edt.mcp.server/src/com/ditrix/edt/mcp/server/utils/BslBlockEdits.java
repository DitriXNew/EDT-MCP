/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Block edits of a BSL module (#1430). A call's edits name ranges of the module AS READ; each is applied as an
 * ordinary single edit, in module order, to the text the earlier ones produced. Here: the ranges an edit claims
 * and when two of them conflict, and the method-boundary rule - a text or line edit stays inside one method or
 * outside all of them and keeps every declaration and terminator where it is. Pure: no I/O. Method structure
 * comes from the line scanner of {@link BslModuleUtils#findMethodSpansViaText}, which masks string literals and
 * comments first.
 */
public final class BslBlockEdits
{
    /** The longest {@code oldSource} of a searchReplace, in characters after CRLF becomes LF. */
    public static final int MAX_OLD_SOURCE_LENGTH = 500;

    /** The most edits one call may carry. */
    public static final int MAX_EDITS = 50;

    private BslBlockEdits()
    {
    }

    /** One edit's effect on a module: lines {@code [start, end)} become {@link #lines}. */
    public static final class Splice
    {
        /** First replaced line, 0-based. */
        public final int start;
        /** Line after the last replaced one, 0-based; equal to {@link #start} for an insertion. */
        public final int end;
        /** The lines put in their place. */
        public final List<String> lines;

        public Splice(int start, int end, List<String> lines)
        {
            this.start = start;
            this.end = end;
            this.lines = List.copyOf(lines);
        }

        /**
         * The splice that turns {@code before} into {@code after} for an edit that named lines {@code [from, to)}:
         * that range, widened only where {@code after} differs outside it, so repeated lines never move the edit.
         */
        public static Splice covering(List<String> before, List<String> after, int from, int to)
        {
            int limit = Math.min(before.size(), after.size());
            int prefix = 0;
            while (prefix < from && prefix < limit && before.get(prefix).equals(after.get(prefix)))
            {
                prefix++;
            }
            int suffix = 0;
            while (suffix < before.size() - to && suffix < limit - prefix
                && before.get(before.size() - 1 - suffix).equals(after.get(after.size() - 1 - suffix)))
            {
                suffix++;
            }
            return new Splice(prefix, before.size() - suffix, after.subList(prefix, after.size() - suffix));
        }

        boolean isInsertion()
        {
            return start == end;
        }
    }

    /** A place of the module as read, for a message: 1-based lines. */
    static String where(int start, int end)
    {
        if (start == end)
        {
            return "an insertion after line " + start; //$NON-NLS-1$
        }
        return start + 1 == end ? "line " + end : "lines " + (start + 1) + '-' + end; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The lines {@code [from, to)} of the module as read one change of an edit may rewrite; {@code from == to} for
     * an insertion between lines. A method insertion or deletion ({@link #seam}) claims the blank lines around its
     * place too, which it collapses to one.
     */
    public static final class Claim
    {
        /** The edit's position in the call ({@code edits[index]}). */
        public final int index;
        public final int from;
        public final int to;
        public final boolean seam;

        public Claim(int index, int from, int to, boolean seam)
        {
            this.index = index;
            this.from = from;
            this.to = to;
            this.seam = seam;
        }

        /** Whether this claim and another edit's cannot both be applied at the places they name. */
        boolean conflicts(Claim other)
        {
            if (index == other.index || seam && other.seam)
            {
                // Method insertions and deletions only share blank lines, which each collapses again.
                return false;
            }
            if (from == to || other.from == other.to)
            {
                Claim point = from == to ? this : other;
                Claim range = point == this ? other : this;
                return range.from < point.from && point.from < range.to;
            }
            return from < other.to && other.from < to;
        }
    }

    /**
     * The refusal of two edits whose claims conflict, or {@code null}: every edit is applied at the place it named
     * in the module as read, so two of them may not rewrite one line.
     */
    public static String conflict(List<Claim> claims)
    {
        for (int i = 0; i < claims.size(); i++)
        {
            for (int j = i + 1; j < claims.size(); j++)
            {
                Claim a = claims.get(i);
                Claim b = claims.get(j);
                if (a.conflicts(b))
                {
                    Claim first = a.index <= b.index ? a : b;
                    Claim second = first == a ? b : a;
                    return "edits[" + first.index + "] (" + where(first.from, first.to) + ") and edits[" //$NON-NLS-1$ //$NON-NLS-2$
                        + second.index + "] (" + where(second.from, second.to) + ") overlap in the module as read. " //$NON-NLS-1$ //$NON-NLS-2$
                        + "Nothing was written. Every position refers to the module as read: merge the two into one " //$NON-NLS-1$
                        + "edit (deleteMethods takes several names), or make them touch different lines."; //$NON-NLS-1$
                }
            }
        }
        return null;
    }

    /**
     * Why the boundary rule cannot judge this module, or {@code null} when it can: a declaration the line scanner
     * cannot address, two declarations on one line, or a method without its terminator.
     */
    public static String unjudgeable(List<String> lines)
    {
        BslModuleUtils.Unaddressable hidden = BslModuleUtils.unaddressable(lines);
        if (hidden != null)
        {
            return "the module has " + hidden.what + " at line " + (hidden.line + 1); //$NON-NLS-1$ //$NON-NLS-2$
        }
        int crowded = BslModuleUtils.secondDeclarationOnLine(lines);
        if (crowded >= 0)
        {
            return "the module declares two methods on line " + (crowded + 1); //$NON-NLS-1$
        }
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(lines))
        {
            if (!span.complete)
            {
                return "method '" + span.name + "' (line " + (span.declarationLine + 1) //$NON-NLS-1$ //$NON-NLS-2$
                    + ") has no terminator"; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The refusal of a write that turns a module the method scan reads into one it cannot, or {@code null}. A blank
     * module has no method a later edit could damage, and one the scan already cannot read has nothing to keep.
     *
     * @param before the module as read
     * @param after the module after the write
     * @param label how a message names the write
     */
    public static String judgeabilityLost(List<String> before, List<String> after, String label)
    {
        if (before.stream().allMatch(String::isBlank) || unjudgeable(before) != null)
        {
            return null;
        }
        String why = unjudgeable(after);
        return why == null ? null
            : label + " leaves a module the method scan cannot read: " + why + ". Nothing was written. Put every " //$NON-NLS-1$ //$NON-NLS-2$
                + "method declaration and every EndProcedure/EndFunction on a line of its own."; //$NON-NLS-1$
    }

    /**
     * The boundary rule of a text or line edit: the lines it replaces lie inside one method (its documentation
     * and annotations included) or outside every method, every method keeps its declaration and terminator where
     * they were, and no code leaves a method for the module level.
     *
     * @param before the module the edit applies to; judgeable
     * @param splice the edit's splice of it
     * @param after the module after the edit; judgeable
     * @param label how a message names the edit, e.g. {@code "edits[2] (searchReplace)"}
     * @param shift how far {@code before} moved from the module as read at the splice, for the message
     * @return the refusal, or {@code null}
     */
    public static String boundaryViolation(List<String> before, Splice splice, List<String> after, String label,
        int shift)
    {
        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(before);
        if (!splice.isInsertion())
        {
            String crossing = crossingViolation(spans, splice, label, shift);
            if (crossing != null)
            {
                return crossing;
            }
        }
        List<BslModuleUtils.MethodSpan> afterSpans = BslModuleUtils.findMethodSpansViaText(after);
        String moved = positionViolation(spans, splice, afterSpans);
        if (moved != null)
        {
            List<String> was = signature(spans);
            List<String> now = signature(afterSpans);
            if (!was.equals(now))
            {
                return label + " changes the module's method declarations (" + difference(was, now) //$NON-NLS-1$
                    + ")" + duplicates(spans, afterSpans) //$NON-NLS-1$
                    + ". Nothing was written. A text or line edit keeps every method as declared: " + METHOD_ROUTES; //$NON-NLS-1$
            }
            return label + " moves the declaration or the end of a method (" + moved + "). Nothing was written. " //$NON-NLS-1$ //$NON-NLS-2$
                + "A text or line edit keeps every declaration and terminator where it is: " + METHOD_ROUTES; //$NON-NLS-1$
        }
        String outside = moduleCodeGrows(before, spans, splice, after, afterSpans);
        if (outside != null)
        {
            return label + " puts code outside method " + outside + ". Nothing was written. A text or line edit " //$NON-NLS-1$ //$NON-NLS-2$
                + "inside a method keeps its code inside it: " + METHOD_ROUTES; //$NON-NLS-1$
        }
        return null;
    }

    /** The refusal of a replacing splice whose lines cross a method boundary, or {@code null}. */
    private static String crossingViolation(List<BslModuleUtils.MethodSpan> spans, Splice splice, String label,
        int shift)
    {
        int first = splice.start;
        int last = splice.end - 1;
        List<String> touched = new ArrayList<>();
        boolean inside = false;
        for (BslModuleUtils.MethodSpan span : spans)
        {
            if (span.startLine <= last && first <= span.endLine)
            {
                touched.add(span.name);
                inside = span.startLine <= first && last <= span.endLine;
            }
        }
        if (touched.size() > 1 || touched.size() == 1 && !inside)
        {
            return label + " changes " + where(splice.start - shift, splice.end - shift) //$NON-NLS-1$
                + " of the module as read, which crosses the boundary of method " + String.join(", ", touched) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was written. A text or line edit stays inside one method or outside all of " //$NON-NLS-1$
                + "them: " + METHOD_ROUTES; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The positional invariant of one splice: every method keeps its kind and name, its declaration stays at its
     * offset from the splice's start and its terminator at its offset from the splice's end, and nothing else is
     * declared.
     *
     * @return the first difference, or {@code null}
     */
    static String positionViolation(List<BslModuleUtils.MethodSpan> spans, Splice splice,
        List<BslModuleUtils.MethodSpan> afterSpans)
    {
        int delta = splice.lines.size() - (splice.end - splice.start);
        List<String> wanted = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : spans)
        {
            int declaration = span.declarationLine < splice.end ? span.declarationLine : span.declarationLine + delta;
            int end = span.endLine < splice.start ? span.endLine : span.endLine + delta;
            wanted.add(anchor(span, declaration, end));
        }
        List<String> found = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : afterSpans)
        {
            found.add(anchor(span, span.declarationLine, span.endLine));
        }
        return firstDifference(wanted, found);
    }

    /** The first position where the wanted and the found anchors differ, described, or {@code null}. */
    private static String firstDifference(List<String> wanted, List<String> found)
    {
        for (int i = 0; i < Math.max(wanted.size(), found.size()); i++)
        {
            String w = i < wanted.size() ? wanted.get(i) : null;
            String f = i < found.size() ? found.get(i) : null;
            if (w == null || !w.equals(f))
            {
                return anchorChange(w, f);
            }
        }
        return null;
    }

    /** How the anchor {@code w} differs from {@code f}, either of which may be missing (not both). */
    private static String anchorChange(String w, String f)
    {
        if (w == null)
        {
            return f + " appears"; //$NON-NLS-1$
        }
        return f == null ? w + " is gone" : w + " becomes " + f; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String anchor(BslModuleUtils.MethodSpan span, int declaration, int end)
    {
        return (span.isFunction ? "Function " : "Procedure ") + span.name.toLowerCase(Locale.ROOT) //$NON-NLS-1$ //$NON-NLS-2$
            + " at lines " + (declaration + 1) + "-" + (end + 1) + (span.complete ? "" : " (no terminator)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * An edit inside a method may not leave more code outside every method than the module had: the method it is
     * in, when it does, or {@code null}.
     */
    private static String moduleCodeGrows(List<String> before, List<BslModuleUtils.MethodSpan> spans, Splice splice,
        List<String> after, List<BslModuleUtils.MethodSpan> afterSpans)
    {
        String inside = null;
        for (BslModuleUtils.MethodSpan span : spans)
        {
            boolean within = splice.isInsertion() ? span.startLine < splice.start && splice.start <= span.endLine
                : span.startLine <= splice.start && splice.end - 1 <= span.endLine;
            if (within)
            {
                inside = span.name;
            }
        }
        if (inside == null || moduleCode(after, afterSpans) <= moduleCode(before, spans))
        {
            return null;
        }
        return inside;
    }

    /** Lines holding code (comments and literals masked) outside every method. */
    private static int moduleCode(List<String> lines, List<BslModuleUtils.MethodSpan> spans)
    {
        boolean[] inMethod = new boolean[lines.size()];
        for (BslModuleUtils.MethodSpan span : spans)
        {
            for (int i = span.startLine; i <= span.endLine && i < inMethod.length; i++)
            {
                inMethod[i] = true;
            }
        }
        List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(lines);
        int count = 0;
        for (int i = 0; i < masked.size(); i++)
        {
            if (!inMethod[i] && !masked.get(i).isBlank())
            {
                count++;
            }
        }
        return count;
    }

    /** Names the result declares more often than the module did, with the line each was declared at. */
    private static String duplicates(List<BslModuleUtils.MethodSpan> before, List<BslModuleUtils.MethodSpan> after)
    {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, BslModuleUtils.MethodSpan> declared = new LinkedHashMap<>();
        for (BslModuleUtils.MethodSpan span : before)
        {
            counts.merge(span.name.toLowerCase(Locale.ROOT), 1, Integer::sum);
            declared.putIfAbsent(span.name.toLowerCase(Locale.ROOT), span);
        }
        List<String> named = new ArrayList<>();
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (BslModuleUtils.MethodSpan span : after)
        {
            String key = span.name.toLowerCase(Locale.ROOT);
            int times = seen.merge(key, 1, Integer::sum);
            if (declared.containsKey(key) && times == counts.get(key) + 1)
            {
                named.add("'" + declared.get(key).name + "' is already declared at line " //$NON-NLS-1$ //$NON-NLS-2$
                    + (declared.get(key).declarationLine + 1) + " of the module as read"); //$NON-NLS-1$
            }
        }
        return named.isEmpty() ? "" : "; " + String.join("; ", named) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ", so change it with replaceMethod instead"; //$NON-NLS-1$
    }

    /** Where a method-level change goes instead of a text or line edit. */
    private static final String METHOD_ROUTES = "add a method with insertBefore, insertAfter or append, remove one " //$NON-NLS-1$
        + "with deleteMethods, replace a whole method with replaceMethod."; //$NON-NLS-1$

    private static List<String> signature(List<BslModuleUtils.MethodSpan> spans)
    {
        List<String> signature = new ArrayList<>(spans.size());
        for (BslModuleUtils.MethodSpan span : spans)
        {
            signature.add((span.isFunction ? "Function " : "Procedure ") //$NON-NLS-1$ //$NON-NLS-2$
                + span.name.toLowerCase(Locale.ROOT) + (span.complete ? "" : " (no terminator)")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return signature;
    }

    private static String difference(List<String> before, List<String> after)
    {
        List<String> removed = new ArrayList<>(before);
        List<String> added = new ArrayList<>();
        for (String entry : after)
        {
            if (!removed.remove(entry))
            {
                added.add(entry);
            }
        }
        if (removed.isEmpty() && added.isEmpty())
        {
            return "their order changes"; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        if (!removed.isEmpty())
        {
            sb.append("removes ").append(String.join(", ", removed)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!added.isEmpty())
        {
            sb.append(sb.length() == 0 ? "" : "; ").append("adds ").append(String.join(", ", added)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        return sb.toString();
    }

    /**
     * Checks a 1-based inclusive line range of a module of {@code lineCount} lines.
     *
     * @return the refusal, or {@code null}
     */
    public static String lineRangeError(String label, Integer startLine, Integer endLine, int lineCount)
    {
        if (startLine == null || endLine == null)
        {
            return label + " needs startLine and endLine (1-based, inclusive) of the module as read."; //$NON-NLS-1$
        }
        if (startLine < 1 || endLine < startLine || endLine > lineCount)
        {
            return label + " has lines " + startLine + "-" + endLine + ", but the module as read has " + lineCount //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " lines: use 1 <= startLine <= endLine <= " + lineCount //$NON-NLS-1$
                + ". Read the module again with read_module_source."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Checks the {@code afterLine} of an insertion into a module of {@code lineCount} lines (0 = the top).
     *
     * @return the refusal, or {@code null}
     */
    public static String afterLineError(String label, Integer afterLine, int lineCount)
    {
        if (afterLine == null)
        {
            return label + " needs afterLine: the 1-based line the text goes after, 0 for the top of the module."; //$NON-NLS-1$
        }
        if (afterLine < 0 || afterLine > lineCount)
        {
            return label + " has afterLine " + afterLine + ", but the module as read has " + lineCount //$NON-NLS-1$ //$NON-NLS-2$
                + " lines: use 0 to " + lineCount + ". Read the module again with read_module_source."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * The calls left behind by deleted methods, judged on the module after all edits: a name the module still
     * declares (a method a batch moved) is not deleted.
     *
     * @param result the module after all edits
     * @param deleted the deleted methods as declared
     * @return the names still called, each with its first line
     */
    public static List<String> stillCalled(List<String> result, List<String> deleted)
    {
        Set<String> declared = new HashSet<>();
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(result))
        {
            declared.add(span.name.toLowerCase(Locale.ROOT));
        }
        List<String> gone = new ArrayList<>();
        for (String name : deleted)
        {
            if (!declared.contains(name.toLowerCase(Locale.ROOT)))
            {
                gone.add(name);
            }
        }
        return BslMethodTransfer.remainingCalls(result, gone);
    }
}
