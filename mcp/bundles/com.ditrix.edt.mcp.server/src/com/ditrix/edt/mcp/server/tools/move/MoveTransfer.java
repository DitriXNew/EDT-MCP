/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;
import com.ditrix.edt.mcp.server.utils.BslMethodTransfer;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils.MethodSpan;
import com.ditrix.edt.mcp.server.utils.BslSyntaxChecker;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Rewrite resolved offsets before transferring complete method lines, including preambles. */
final class MoveTransfer
{
    private MoveTransfer() { }

    record Pair(String source, String target) { }

    static String rewrite(String original, List<Edit> edits, int first, Set<Integer> disabled)
    {
        if (edits.isEmpty()) return original;
        StringBuilder text = new StringBuilder(original.length());
        int cursor = 0;
        for (int i = 0; i < edits.size(); i++)
        {
            Edit edit = edits.get(i);
            if (edit.offset() < cursor || edit.end() < edit.offset() || edit.end() > original.length())
            {
                throw Refusals.state("Overlapping or stale call offsets. Refresh and preview again.");
            }
            if (!disabled.contains(first + i))
            {
                text.append(original, cursor, edit.offset()).append(edit.replacement());
                cursor = edit.end();
            }
            else if (edit.mandatory())
            {
                throw Refusals.argument("disableIndices cannot omit required dependency " + (first + i) + ".");
            }
        }
        return text.append(original, cursor, original.length()).toString();
    }

    static Pair transfer(String source, String target, List<String> names, boolean callersOnly)
    {
        List<String> left = source.lines().toList();
        List<String> right = target.lines().toList();
        var copy = BslMethodTransfer.extractForMove(callersOnly ? right : left, names,
            callersOnly ? "the target module" : "the source module");
        if (copy.failed())
        {
            throw Refusals.state(copy.error);
        }
        List<String> other = callersOnly ? left : right;
        if (BslModuleUtils.unaddressable(other) != null || BslModuleUtils.secondDeclarationOnLine(other) >= 0)
        {
            throw Refusals.state("Cannot check for conflicts. Use separate lines for declarations and terminators.");
        }
        if (BslMethodTransfer.targetConflict(other, names) != null)
        {
            List<String> conflicts = spans(other, names).stream().map(span -> span.name).toList();
            throw Refusals.state((callersOnly ? "Source still declares " : "Target already declares ")
                + String.join(", ", conflicts) + ". Resolve the name conflict before moving.");
        }
        if (callersOnly)
        {
            return new Pair(source, target);
        }

        // Preserve actual delimiters and whitespace outside the removed spans, even with mixed EOLs.
        int[] starts = lineStarts(source, left);
        StringBuilder kept = new StringBuilder();
        int cursor = 0;
        for (MethodSpan span : spans(left, names))
        {
            kept.append(source, cursor, starts[span.startLine]);
            cursor = starts[span.endLine + 1];
        }
        kept.append(source, cursor, source.length());
        String inserted = insert(target, right, copy.lines, source);
        if (!balanced(kept.toString()) || !balanced(inserted))
        {
            throw Refusals.state("The transfer would leave unbalanced BSL blocks or directives. "
                + "Check method boundaries and conditional sections.");
        }
        return new Pair(kept.toString(), inserted);
    }

    private static List<MethodSpan> spans(List<String> lines, List<String> names)
    {
        return BslModuleUtils.findMethodSpansViaText(lines).stream()
            .filter(span -> names.stream().anyMatch(span.name::equalsIgnoreCase)).toList();
    }

    private static boolean balanced(String text)
    {
        List<String> lines = text.lines().toList();
        return BslSyntaxChecker.check(lines).isValid() && BslSyntaxChecker.directiveOverlap(lines) == null;
    }

    private static String insert(String target, List<String> lines, List<String> copied, String source)
    {
        String eol = BslModuleText.detectDominantDelimiter(target);
        if (eol == null) eol = BslModuleText.detectDominantDelimiter(source);
        if (eol == null) eol = System.lineSeparator();

        // Insert before the first declaration and its documentation, outside any enclosing #If.
        // Any module initialization following the last declaration remains last.
        List<MethodSpan> methods = BslModuleUtils.findMethodSpansViaText(lines);
        int line = methods.isEmpty() ? lines.size() : methods.get(0).startLine;
        if (!methods.isEmpty())
        {
            int[] open = BslSyntaxChecker.openConditionalLines(lines);
            while (open[line] != 0)
            {
                line = open[line] - 1;
            }
        }
        else if (BslSyntaxChecker.maskLiteralsAndComments(lines).stream().map(String::strip)
            .anyMatch(code -> !code.isEmpty() && !code.startsWith("#")))
        {
            throw Refusals.state("The target has module-level code and no method insertion point. "
                + "Create a method first or move the declarations manually.");
        }
        int at = lineStarts(target, lines)[line];
        String prefix = target.substring(0, at);
        String gap = "";
        if (!prefix.isEmpty() && !lines.get(line - 1).isBlank())
        {
            gap = prefix.endsWith("\n") || prefix.endsWith("\r") ? eol : eol + eol;
        }
        return prefix + gap + String.join(eol, copied) + eol + (at == target.length() ? "" : eol + target.substring(at));
    }

    private static int[] lineStarts(String text, List<String> lines)
    {
        int[] offsets = new int[lines.size() + 1];
        for (int i = 0; i < lines.size(); i++)
        {
            int end = offsets[i] + lines.get(i).length();
            if (end < text.length() && text.charAt(end) == '\r') end++;
            if (end < text.length() && text.charAt(end) == '\n') end++;
            offsets[i + 1] = end;
        }
        return offsets;
    }
}
