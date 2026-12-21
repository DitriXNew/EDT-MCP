/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Block edits of a BSL module (#1430): every edit is a splice of the module AS READ - its lines
 * {@code [start, end)} become new lines - so several edits of one call compose without seeing each other.
 * Also the method-boundary rule: a text or line edit stays inside one method or outside all of them and leaves
 * the module's method declarations as they were. Pure: no I/O. Method structure comes from the line scanner of
 * {@link BslModuleUtils#findMethodSpansViaText}, which masks string literals and comments first.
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

    /** One edit's effect on the module as read: lines {@code [start, end)} become {@link #lines}. */
    public static final class Splice
    {
        /** The edit's position in the call ({@code edits[index]}); 0 for a single edit. */
        public final int index;
        /** First replaced line, 0-based. */
        public final int start;
        /** Line after the last replaced one, 0-based; equal to {@link #start} for an insertion. */
        public final int end;
        /** The lines put in their place. */
        public final List<String> lines;

        public Splice(int index, int start, int end, List<String> lines)
        {
            this.index = index;
            this.start = start;
            this.end = end;
            this.lines = List.copyOf(lines);
        }

        /**
         * The splice of an edit that asked for lines {@code [from, to)} of {@code original}: that range, widened
         * only where {@code result} differs outside it, so repeated lines never move the edit. A negative
         * {@code from} means no range is known: the smallest splice.
         */
        public static Splice covering(int index, List<String> original, List<String> result, int from, int to)
        {
            if (from < 0)
            {
                return between(index, original, result);
            }
            int limit = Math.min(original.size(), result.size());
            int prefix = 0;
            while (prefix < from && prefix < limit && original.get(prefix).equals(result.get(prefix)))
            {
                prefix++;
            }
            int suffix = 0;
            while (suffix < original.size() - to && suffix < limit - prefix
                && original.get(original.size() - 1 - suffix).equals(result.get(result.size() - 1 - suffix)))
            {
                suffix++;
            }
            return new Splice(index, prefix, original.size() - suffix,
                result.subList(prefix, result.size() - suffix));
        }

        /** The smallest splice that turns {@code original} into {@code result}. */
        public static Splice between(int index, List<String> original, List<String> result)
        {
            int limit = Math.min(original.size(), result.size());
            int prefix = 0;
            while (prefix < limit && original.get(prefix).equals(result.get(prefix)))
            {
                prefix++;
            }
            int suffix = 0;
            while (suffix < limit - prefix
                && original.get(original.size() - 1 - suffix).equals(result.get(result.size() - 1 - suffix)))
            {
                suffix++;
            }
            return new Splice(index, prefix, original.size() - suffix,
                result.subList(prefix, result.size() - suffix));
        }

        boolean isInsertion()
        {
            return start == end;
        }

        /** The splice's place in the module as read, for a message: 1-based lines. */
        String where()
        {
            return isInsertion() ? "an insertion after line " + start //$NON-NLS-1$
                : start + 1 == end ? "line " + end //$NON-NLS-1$
                : "lines " + (start + 1) + '-' + end; //$NON-NLS-1$
        }
    }

    /** The module after all splices, or why they cannot be applied together. */
    public static final class Composition
    {
        /** The refusal, or {@code null}. */
        public final String error;
        /** The module's lines after every splice. */
        public final List<String> lines;
        /** Per edit index: how far the edit's own lines moved in the result (final line minus line as read). */
        public final Map<Integer, Integer> shifts;
        /** Per edit index: the 1-based lines it occupies in the result, e.g. {@code 12-15}, or "none". */
        public final Map<Integer, String> placed;
        /** Per splice, in the order given: the 0-based result line its first emitted line landed on. */
        final int[] at;
        /** Per splice: how many of its leading lines were dropped (a blank between two insertions at one point). */
        final int[] trimmed;
        /** Per line of the module as read: its 0-based line in the result, or -1 when a splice replaced it. */
        final int[] map;

        private Composition(String error, List<String> lines, Map<Integer, Integer> shifts, Map<Integer, String> placed,
            int[] at, int[] trimmed, int[] map)
        {
            this.error = error;
            this.lines = lines;
            this.shifts = shifts;
            this.placed = placed;
            this.at = at;
            this.trimmed = trimmed;
            this.map = map;
        }

        /** The 0-based result line a 0-based line of splice {@code k}'s own lines landed on. */
        public int placedLine(int k, int lineOfSplice)
        {
            return at[k] + lineOfSplice - trimmed[k];
        }

        /** How many leading lines of splice {@code k} were dropped. */
        public int trimmedOf(int k)
        {
            return trimmed[k];
        }
    }

    /**
     * Applies splices of one module as read, in module order whatever their order in the call. Two splices that
     * replace a common line, or an insertion strictly inside a replaced range, are refused by both indexes;
     * insertions at one point go in call order.
     */
    public static Composition compose(List<String> original, List<Splice> splices)
    {
        for (int i = 0; i < splices.size(); i++)
        {
            for (int j = i + 1; j < splices.size(); j++)
            {
                if (overlap(splices.get(i), splices.get(j)))
                {
                    Splice a = splices.get(i);
                    Splice b = splices.get(j);
                    return new Composition("edits[" + a.index + "] (" + a.where() + ") and edits[" + b.index //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "] (" + b.where() + ") overlap in the module as read. Nothing was written. Every position " //$NON-NLS-1$ //$NON-NLS-2$
                        + "refers to the module as read: merge the two into one edit (deleteMethods takes several " //$NON-NLS-1$
                        + "names), or make them touch different lines.", null, null, null, null, null, null); //$NON-NLS-1$
                }
            }
        }
        List<Integer> ordered = new ArrayList<>();
        for (int k = 0; k < splices.size(); k++)
        {
            ordered.add(k);
        }
        ordered.sort(Comparator.<Integer> comparingInt(k -> splices.get(k).start)
            .thenComparingInt(k -> splices.get(k).isInsertion() ? 0 : 1).thenComparingInt(k -> splices.get(k).index)
            .thenComparingInt(k -> k));
        List<String> out = new ArrayList<>();
        Map<Integer, Integer> shifts = new LinkedHashMap<>();
        Map<Integer, String> placed = new LinkedHashMap<>();
        int[] at = new int[splices.size()];
        int[] trimmed = new int[splices.size()];
        int[] map = new int[original.size()];
        java.util.Arrays.fill(map, -1);
        int cursor = 0;
        Splice previous = null;
        for (int k : ordered)
        {
            Splice splice = splices.get(k);
            for (int i = cursor; i < splice.start; i++)
            {
                map[i] = out.size();
                out.add(original.get(i));
            }
            List<String> lines = splice.lines;
            // Two insertions at one point: one blank line between them, not two.
            if (previous != null && previous.isInsertion() && splice.isInsertion() && previous.start == splice.start
                && !lines.isEmpty() && lines.get(0).isBlank() && !out.isEmpty() && out.get(out.size() - 1).isBlank())
            {
                lines = lines.subList(1, lines.size());
                trimmed[k] = 1;
            }
            at[k] = out.size();
            shifts.put(splice.index, out.size() - splice.start + (lines.size() - splice.lines.size()));
            placed.merge(splice.index, lines.isEmpty() ? "none" //$NON-NLS-1$
                : (out.size() + 1) + "-" + (out.size() + lines.size()), //$NON-NLS-1$
                (a, b) -> "none".equals(a) ? b : "none".equals(b) ? a : a + ", " + b); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            out.addAll(lines);
            cursor = Math.max(cursor, splice.end);
            previous = splice;
        }
        for (int i = Math.min(cursor, original.size()); i < original.size(); i++)
        {
            map[i] = out.size();
            out.add(original.get(i));
        }
        return new Composition(null, out, shifts, placed, at, trimmed, map);
    }

    /**
     * The splices of a deletion: one per contiguous run of the module as read that the result no longer holds,
     * so a deletion of A and C leaves B to other edits. {@code null} when the result is not the module with lines
     * removed.
     *
     * @param removed lines the deletion removes for certain (the deleted methods), as {@code [first, last]} pairs
     */
    public static List<Splice> deletions(int index, List<String> original, List<String> result, List<int[]> removed)
    {
        boolean[] gone = new boolean[original.size()];
        for (int[] range : removed)
        {
            for (int i = range[0]; i <= range[1] && i < gone.length; i++)
            {
                gone[i] = true;
            }
        }
        int j = 0;
        for (int i = 0; i < original.size(); i++)
        {
            if (!gone[i] && j < result.size() && original.get(i).equals(result.get(j)))
            {
                j++;
            }
            else
            {
                gone[i] = true;
            }
        }
        if (j != result.size())
        {
            return null;
        }
        List<Splice> splices = new ArrayList<>();
        for (int i = 0; i < gone.length; i++)
        {
            if (gone[i])
            {
                int start = i;
                while (i < gone.length && gone[i])
                {
                    i++;
                }
                splices.add(new Splice(index, start, i, List.of()));
            }
        }
        return splices;
    }

    private static boolean overlap(Splice a, Splice b)
    {
        if (a.isInsertion() && b.isInsertion())
        {
            return false;
        }
        if (a.isInsertion())
        {
            return b.start < a.start && a.start < b.end;
        }
        if (b.isInsertion())
        {
            return a.start < b.start && b.start < a.end;
        }
        return a.start < b.end && b.start < a.end;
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
     * The boundary rule of a text or line edit: the lines it replaces lie inside one method (its documentation
     * and annotations included) or outside every method, and the module declares the same methods after it.
     *
     * @param original the module as read; {@link #unjudgeable} must have passed on it
     * @param splice the edit's splice of it
     * @param result the module after this edit alone
     * @param label how a message names the edit, e.g. {@code "edits[2] (searchReplace)"}
     * @return the refusal, or {@code null}
     */
    public static String boundaryViolation(List<String> original, Splice splice, List<String> result, String label)
    {
        List<BslModuleUtils.MethodSpan> spans = BslModuleUtils.findMethodSpansViaText(original);
        if (!splice.isInsertion())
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
                return label + " changes " + splice.where() + " of the module as read, which crosses the " //$NON-NLS-1$ //$NON-NLS-2$
                    + "boundary of method " + String.join(", ", touched) //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Nothing was written. A text or line edit stays inside one method or outside all of " //$NON-NLS-1$
                    + "them: " + METHOD_ROUTES; //$NON-NLS-1$
            }
        }
        String after = unjudgeable(result);
        if (after != null)
        {
            return label + " leaves a module the method scan cannot read: " + after //$NON-NLS-1$
                + ". Nothing was written. " + METHOD_ROUTES; //$NON-NLS-1$
        }
        List<BslModuleUtils.MethodSpan> resultSpans = BslModuleUtils.findMethodSpansViaText(result);
        Composition alone = compose(original, List.of(splice));
        String moved = positionViolation(original, List.of(splice), java.util.Collections.singletonList(null),
            new boolean[] { true }, alone, result);
        if (moved != null)
        {
            List<String> before = signature(spans);
            List<String> now = signature(resultSpans);
            if (!before.equals(now))
            {
                return label + " changes the module's method declarations (" + difference(before, now) //$NON-NLS-1$
                    + ")" + duplicates(spans, resultSpans) //$NON-NLS-1$
                    + ". Nothing was written. A text or line edit keeps every method as declared: " + METHOD_ROUTES; //$NON-NLS-1$
            }
            return label + " moves the declaration or the end of a method (" + moved + "). Nothing was written. " //$NON-NLS-1$ //$NON-NLS-2$
                + "A text or line edit keeps every declaration and terminator where it is: " + METHOD_ROUTES; //$NON-NLS-1$
        }
        String outside = moduleCodeGrows(original, spans, splice, result, resultSpans);
        if (outside != null)
        {
            return label + " puts code outside method " + outside + ". Nothing was written. A text or line edit " //$NON-NLS-1$ //$NON-NLS-2$
                + "inside a method keeps its code inside it: " + METHOD_ROUTES; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The positional invariant (#1430): every method of the module as read that no method edit replaced keeps its
     * kind, name, declaration and terminator at the lines the splices move them to - an anchor a text edit
     * replaces stays at its offset from that edit's start (a declaration) or end (a terminator) - and the methods
     * a method edit wrote land where its splice did. Nothing else declares a method.
     *
     * @param results per splice, the module after its edit alone (method edits; {@code null} for a text edit)
     * @param textEdit per splice, whether it is a text or line edit
     * @param composition the splices composed
     * @param actual the module as it would be written
     * @return the first difference, or {@code null}
     */
    public static String positionViolation(List<String> original, List<Splice> splices, List<List<String>> results,
        boolean[] textEdit, Composition composition, List<String> actual)
    {
        List<String> expected = new ArrayList<>();
        List<Integer> order = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(original))
        {
            int declaration = place(span.declarationLine, true, splices, textEdit, composition);
            int end = place(span.endLine, false, splices, textEdit, composition);
            if (declaration != DROPPED && end != DROPPED)
            {
                expected.add(anchor(span, declaration, end));
                order.add(declaration);
            }
        }
        for (int k = 0; k < splices.size(); k++)
        {
            Splice splice = splices.get(k);
            if (textEdit[k] || results.get(k) == null)
            {
                continue;
            }
            for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(results.get(k)))
            {
                int line = span.declarationLine - splice.start;
                if (line >= composition.trimmed[k] && line < splice.lines.size())
                {
                    int declaration = composition.placedLine(k, line);
                    expected.add(anchor(span, declaration, composition.placedLine(k, span.endLine - splice.start)));
                    order.add(declaration);
                }
            }
        }
        List<Integer> sorted = new ArrayList<>();
        for (int i = 0; i < expected.size(); i++)
        {
            sorted.add(i);
        }
        sorted.sort(Comparator.comparingInt(order::get));
        List<String> wanted = new ArrayList<>();
        for (int i : sorted)
        {
            wanted.add(expected.get(i));
        }
        List<String> found = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : BslModuleUtils.findMethodSpansViaText(actual))
        {
            found.add(anchor(span, span.declarationLine, span.endLine));
        }
        for (int i = 0; i < Math.max(wanted.size(), found.size()); i++)
        {
            String w = i < wanted.size() ? wanted.get(i) : null;
            String f = i < found.size() ? found.get(i) : null;
            if (w == null || !w.equals(f))
            {
                return w == null ? f + " appears" //$NON-NLS-1$
                    : f == null ? w + " is gone" : w + " becomes " + f; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    private static final int DROPPED = Integer.MIN_VALUE;

    /** Where a declaration or terminator line of the module as read lands, or {@link #DROPPED}. */
    private static int place(int line, boolean declaration, List<Splice> splices, boolean[] textEdit,
        Composition composition)
    {
        if (composition.map[line] >= 0)
        {
            return composition.map[line];
        }
        for (int k = 0; k < splices.size(); k++)
        {
            Splice splice = splices.get(k);
            if (splice.start <= line && line < splice.end)
            {
                if (!textEdit[k])
                {
                    return DROPPED;
                }
                return declaration ? composition.placedLine(k, line - splice.start)
                    : composition.placedLine(k, splice.lines.size() - (splice.end - line));
            }
        }
        return DROPPED;
    }

    private static String anchor(BslModuleUtils.MethodSpan span, int declaration, int end)
    {
        return (span.isFunction ? "Function " : "Procedure ") + span.name.toLowerCase(Locale.ROOT) //$NON-NLS-1$ //$NON-NLS-2$
            + " at lines " + (declaration + 1) + "-" + (end + 1) + (span.complete ? "" : " (no terminator)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * An edit inside a method may not leave more code outside every method than the module as read had: the
     * method it is in, when it does, or {@code null}.
     */
    private static String moduleCodeGrows(List<String> original, List<BslModuleUtils.MethodSpan> spans, Splice splice,
        List<String> result, List<BslModuleUtils.MethodSpan> resultSpans)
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
        if (inside == null || moduleCode(result, resultSpans) <= moduleCode(original, spans))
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

    /** Names the result declares more often than the module as read did, with the line each is declared at now. */
    private static String duplicates(List<BslModuleUtils.MethodSpan> before, List<BslModuleUtils.MethodSpan> after)
    {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BslModuleUtils.MethodSpan span : before)
        {
            counts.merge(span.name.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        Map<String, BslModuleUtils.MethodSpan> declared = new LinkedHashMap<>();
        for (BslModuleUtils.MethodSpan span : before)
        {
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

    /**
     * The batch's own check: the module as written holds every method at the line the splices put it on (see
     * {@link #positionViolation}), judged on the written text after normalization.
     *
     * @return the refusal, or {@code null}
     */
    public static String compositionViolation(List<String> original, List<Splice> splices, List<List<String>> results,
        boolean[] textEdit, Composition composition, List<String> written)
    {
        String after = unjudgeable(written);
        String moved = after != null ? after
            : positionViolation(original, splices, results, textEdit, composition, written);
        if (moved == null)
        {
            return null;
        }
        return "the edits together leave the methods elsewhere than each of them alone (" + moved //$NON-NLS-1$
            + "). Nothing was written. Split the edits so a method is opened and closed by one edit."; //$NON-NLS-1$
    }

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
     * The calls left behind by methods a batch deleted, judged on the module after all edits.
     *
     * @param composed the module after all edits
     * @param deleted the deleted methods as declared
     * @return the names still called, each with its first line
     */
    public static List<String> stillCalled(List<String> composed, List<String> deleted)
    {
        return BslMethodTransfer.remainingCalls(composed, deleted);
    }
}
