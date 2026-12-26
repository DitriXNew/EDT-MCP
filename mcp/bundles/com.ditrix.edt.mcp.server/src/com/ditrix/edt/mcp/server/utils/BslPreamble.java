/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.ASYNC_MODIFIER_LINE_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.METHOD_DECLARATION_LINE_PATTERN;

import java.util.ArrayList;
import java.util.List;

public final class BslPreamble
{
    private BslPreamble()
    {
    }

    /**
     * Finds the start line of the contiguous documentation-comment block that
     * immediately precedes a method/declaration line.
     *
     * <p>Uses the ADJACENCY policy required by the 1C/EDT convention: a doc-comment
     * must be contiguous and immediately precede the declaration. Scanning stops at
     * the first blank line or first non-comment line (only consecutive lines whose
     * trimmed content starts with "//" are part of the block).
     *
     * @param sourceLines all file lines (0-indexed list)
     * @param declarationLine1Based 1-based line number of the declaration (method keyword)
     * @return 1-based line number where the doc-comment block starts, or
     *         {@code declarationLine1Based} if there is no adjacent comment
     */
    public static int findDocCommentStartLine(List<String> sourceLines, int declarationLine1Based)
    {
        if (sourceLines == null || declarationLine1Based <= 1)
        {
            return declarationLine1Based;
        }

        int idx = declarationLine1Based - 2; // 0-indexed, line before the declaration
        while (idx >= 0 && BslLiteralScanner.trim(sourceLines.get(idx)).startsWith("//")) //$NON-NLS-1$
        {
            idx--;
        }

        int docStart = idx + 2; // convert back to 1-based
        return docStart < declarationLine1Based ? docStart : declarationLine1Based;
    }

    /**
     * Finds the beginning of the contiguous preamble owned by a BSL method:
     * documentation-comment lines and ampersand annotations/directives immediately
     * above the Procedure/Function declaration. Code ends the preamble, so a
     * branch/region directive is never absorbed into the method.
     *
     * <p>Blank lines are crossed only to reach a comment/annotation group that CONTAINS an
     * annotation, wherever in the group it sits. Whitespace and comments are hidden terminals
     * in the BSL grammar and {@code Procedure} carries its {@code pragmas} directly, so
     * {@code &AtClient}, an explaining comment, a blank line and the declaration are one unit -
     * inserting between them would rebind the directive to the inserted method. A group of
     * comments alone stays detached, keeping the documentation adjacency policy.
     *
     * @param sourceLines all file lines (0-indexed list)
     * @param declarationLine1Based 1-based declaration line
     * @return 1-based first owned line, or the declaration line itself
     */
    public static int findMethodPreambleStartLine(List<String> sourceLines,
        int declarationLine1Based)
    {
        return findMethodPreambleStartLine(sourceLines,
            sourceLines == null ? null : BslSyntaxChecker.maskLiteralsAndComments(sourceLines),
            declarationLine1Based);
    }

    /**
     * The same walk, told what the lines look like with their literals and comments blanked.
     * <p>
     * Two views on purpose: the COMMENT policy above needs the raw text - a comment above a
     * declaration is documentation and must stay recognisable - while everything that is really
     * a lexical question (a pragma's parentheses, a bare async modifier carrying a trailing
     * comment) has to be asked of the masked text, or punctuation inside a comment or a literal
     * decides it.
     * </p>
     *
     * @param sourceLines all file lines (0-indexed list)
     * @param masked those lines with literals and comments blanked
     * @param declarationLine1Based 1-based declaration line
     * @return 1-based first owned line, or the declaration line itself
     */
    static int findMethodPreambleStartLine(List<String> sourceLines, List<String> masked,
        int declarationLine1Based)
    {
        if (sourceLines == null || declarationLine1Based <= 1)
        {
            return declarationLine1Based;
        }

        int idx = declarationLine1Based - 2;
        int owned = declarationLine1Based;
        while (idx >= 0 && isTrivia(BslLiteralScanner.trim(sourceLines.get(idx)), BslLiteralScanner.trim(masked.get(idx))))
        {
            owned = idx + 1;
            idx--;
        }
        // Code ends the preamble. A pragma with arguments split across lines would end
        // it here too - its tail looks like code - but such a module never reaches this
        // point: unaddressableDeclarationLine refuses it, because a whole-line scanner
        // cannot say where that pragma ends and both wrong answers destroy something.
        if (idx >= 0 && BslLiteralScanner.trim(sourceLines.get(idx)).isEmpty())
        {
            // A blank run: cross it only to an ANNOTATION above it - "&AtClient", an explaining
            // comment, a blank line and the declaration are one unit. Ownership then starts at
            // that annotation and stops: a comment ABOVE it, on the far side of a blank line, is
            // as likely to be the previous method's footer, and claiming it would let
            // replaceMethod delete a note that belongs to somebody else. A group of comments
            // alone is not crossed at all, which is the documentation adjacency policy.
            int annotation = topAnnotationAboveBlankRun(sourceLines, masked, idx);
            if (annotation >= 0)
            {
                owned = annotation + 1;
            }
        }
        return owned;
    }

    /**
     * The text opens with a method: its first line of code, after the preamble, holds the declaration keyword.
     * Directives and Async may stand above the keyword or on its line.
     *
     * @param lines the lines of a source fragment
     * @return {@code false} for code of the module body, a region or comments alone
     */
    public static boolean opensWithMethod(List<String> lines)
    {
        for (String masked : BslSyntaxChecker.maskLiteralsAndComments(lines))
        {
            String code = BslLiteralScanner.trim(masked);
            if (METHOD_DECLARATION_LINE_PATTERN.matcher(code).find())
            {
                return true;
            }
            if (!code.isEmpty() && !isAnnotation(code, code))
            {
                return false;
            }
        }
        return false;
    }

    /**
     * A line that binds to the declaration below it: a comment, an ampersand annotation, or a
     * bare async modifier (which is part of the declaration itself, not decoration around it).
     */
    private static boolean isTrivia(String trimmedLine, String trimmedMasked)
    {
        // The async modifier is asked of the MASKED line: "Async // explanation" is still one
        // async declaration, and an end-anchored pattern on the raw text fails on the comment -
        // which would let an insertBefore land between the modifier and its method, binding the
        // modifier to the inserted one and making the target synchronous.
        return trimmedLine.startsWith("//") || trimmedLine.startsWith("&") //$NON-NLS-1$ //$NON-NLS-2$
            || ASYNC_MODIFIER_LINE_PATTERN.matcher(trimmedMasked).matches();
    }

    /**
     * Given the index of a blank line, finds the TOPMOST annotation in the contiguous
     * comment/annotation group directly above the blank run.
     * <p>
     * The annotation is what may be crossed to, because a directive keeps binding to its
     * declaration across hidden trivia; the comments above it are not, because on the far side of
     * a blank line they read as the previous method's trailing note just as easily.
     * </p>
     *
     * @return the 0-based index of that annotation, or {@code -1} when the group has none and the
     *         blank run must not be crossed
     */
    private static int topAnnotationAboveBlankRun(List<String> sourceLines, List<String> masked,
        int blankIndex)
    {
        int probe = blankIndex;
        int topAnnotation = -1;
        // Group by group, not once: "&AtServer", blank, "&Around(...)", blank, declaration is ONE
        // unit - every one of those directives binds to the declaration, because the whitespace
        // between them is hidden. Stopping at the first blank run above the nearer annotation
        // started the span below the further one, so replaceMethod kept a stale directive and
        // insertBefore rebound it to the method being inserted. A group that holds no annotation
        // is still not crossed: that is the documentation adjacency policy, unchanged.
        while (probe >= 0)
        {
            probe = skipBlankLines(sourceLines, probe);
            boolean annotationInThisGroup = false;
            while (probe >= 0)
            {
                String trimmed = BslLiteralScanner.trim(sourceLines.get(probe));
                String trimmedMasked = BslLiteralScanner.trim(masked.get(probe));
                if (trimmed.isEmpty())
                {
                    break;
                }
                if (!isTrivia(trimmed, trimmedMasked))
                {
                    return topAnnotation;
                }
                if (isAnnotation(trimmed, trimmedMasked))
                {
                    topAnnotation = probe;
                    annotationInThisGroup = true;
                }
                probe--;
            }
            if (!annotationInThisGroup)
            {
                return topAnnotation;
            }
        }
        return topAnnotation;
    }

    /**
     * Extracts the documentation-comment text that immediately precedes a
     * method/declaration line, using the ADJACENCY policy
     * (see {@link #findDocCommentStartLine(List, int)}).
     *
     * <p>Each comment line is stripped of its leading "//" and one optional space,
     * then the lines are joined with a single space. Returns {@code null} when there
     * is no adjacent comment block.
     *
     * @param sourceLines all file lines (0-indexed list)
     * @param declarationLine1Based 1-based line number of the declaration
     * @return joined comment text, or {@code null} if there is no adjacent comment
     */
    public static String extractDocCommentText(List<String> sourceLines, int declarationLine1Based)
    {
        int docStart = findDocCommentStartLine(sourceLines, declarationLine1Based);
        if (docStart >= declarationLine1Based)
        {
            return null;
        }

        List<String> commentLines = new ArrayList<>();
        // docStart..declarationLine1Based-1 are the contiguous comment lines (1-based)
        for (int line = docStart; line < declarationLine1Based; line++)
        {
            String text = BslLiteralScanner.trim(sourceLines.get(line - 1));
            // Strip leading // and one optional space
            String commentText = text.substring(2);
            if (commentText.startsWith(" ")) //$NON-NLS-1$
            {
                commentText = commentText.substring(1);
            }
            commentLines.add(commentText);
        }

        if (commentLines.isEmpty())
        {
            return null;
        }

        return String.join(" ", commentLines); //$NON-NLS-1$
    }

    private static int skipBlankLines(List<String> sourceLines, int probe)
    {
        while (probe >= 0 && BslLiteralScanner.trim(sourceLines.get(probe)).isEmpty())
        {
            probe--;
        }
        return probe;
    }

    private static boolean isAnnotation(String trimmed, String trimmedMasked)
    {
        return trimmed.startsWith("&") //$NON-NLS-1$
            || ASYNC_MODIFIER_LINE_PATTERN.matcher(trimmedMasked).matches();
    }
}
