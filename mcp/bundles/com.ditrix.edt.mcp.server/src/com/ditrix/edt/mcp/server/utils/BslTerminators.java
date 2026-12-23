/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.isBslSpace;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.isIdentifierCharacter;
import static com.ditrix.edt.mcp.server.utils.BslDeclarationShape.mentionsMethodKeyword;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.INLINE_TERMINATOR_PATTERN;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.isMethodTerminatorLine;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class BslTerminators
{
    private BslTerminators()
    {
    }

    static int findTerminatorLine(List<String> lines, int from, int to, Pattern terminator,
        Pattern wrongKind)
    {
        for (int i = from; i <= to; i++)
        {
            // Only a line with a method keyword can end the method. And a reserved word is a legal
            // MEMBER name (grammar rule ExtName), and the newline after the dot is hidden, so
            // "Object." on one line and "EndProcedure" on the next is
            // one expression rather than a method end. Skipping it here fails SAFE, unlike the
            // same exemption on the declaration side: a terminator missed by mistake ends the
            // span later or leaves it incomplete, and an incomplete span is a refusal.
            if (!mentionsMethodKeyword(lines.get(i)) || previousMeaningfulLineEndsWithMemberDot(lines, i))
            {
                continue;
            }
            if (isMethodTerminatorLine(lines.get(i), terminator))
            {
                return i;
            }
            if (i > from && isMethodTerminatorLine(lines.get(i), wrongKind))
            {
                // The WRONG closer, reached before the right one: the declaration is malformed,
                // and reading past it would hand this span a terminator belonging to nothing -
                // with whatever stands between them, module-level statements included, deleted
                // by a replaceMethod. An incomplete span is a refusal, which is the safe end.
                return -1;
            }
        }
        return -1;
    }

    /**
     * Whether the line ends a method ON that line, as opposed to merely naming a terminator.
     * <p>
     * A reserved word is a legal MEMBER name and whitespace around the dot is hidden trivia, so
     * {@code Procedure Target() X = Object. EndProcedure;} names one and ends nothing. Judged
     * lexically - the nearest non-space character before the word - rather than by a
     * fixed-width lookbehind, which sees the space and not the dot.
     * </p>
     *
     * @param line the line, with literals and comments already masked
     * @return whether a real inline terminator stands on it
     */
    static boolean hasInlineTerminator(String line)
    {
        Matcher terminator = INLINE_TERMINATOR_PATTERN.matcher(line);
        while (terminator.find())
        {
            if (!precededByMemberDot(line, terminator.start()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the nearest non-space character before {@code index} is a member-access dot.
     *
     * @param line the line
     * @param index where the word begins
     * @return whether the word is a member name
     */
    static boolean precededByMemberDot(String line, int index)
    {
        int i = index - 1;
        while (i >= 0 && Character.isWhitespace(line.charAt(i)))
        {
            i--;
        }
        return i >= 0 && line.charAt(i) == '.' && isMemberAccessDot(line, i);
    }

    /**
     * Whether the dot at {@code dot} takes a member from something, as opposed to ending a
     * numeric literal.
     * <p>
     * One rule for both directions of this question - the dangling dot at the end of a line and
     * the dot in front of a word on it - because they are the same question. "Value = 1." ends
     * in a dot and takes a member from nothing, and reading it as an access suppressed a real
     * terminator.
     * </p>
     *
     * @param line the line
     * @param dot the index of the dot
     * @return whether it is a member access
     */
    private static boolean isMemberAccessDot(String line, int dot)
    {
        int base = dot - 1;
        while (base >= 0 && Character.isWhitespace(line.charAt(base)))
        {
            base--;
        }
        if (base < 0)
        {
            return false;
        }
        char before = line.charAt(base);
        if (before == ')' || before == ']')
        {
            return true;
        }
        // An identifier may END in a digit (Object1.), so walk the token back and judge it by
        // its FIRST character: a run that starts with a digit is a numeric literal. Walked by
        // CODE POINT and through the same class as the identifier patterns - judged char-wise
        // with isLetterOrDigit, a base ending in a non-Nd number stopped the walk, the dot was
        // read as ending a literal, and the member below it was accepted as a real terminator.
        int end = base + 1;
        while (end > 0)
        {
            int codePoint = line.codePointBefore(end);
            if (!isIdentifierCharacter(codePoint))
            {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        if (end == base + 1)
        {
            return false;
        }
        int first = line.codePointAt(end);
        return Character.isLetter(first) || first == '_';
    }

    /**
     * Whether the last line that carries anything before {@code index} ends in a member-access
     * dot.
     * <p>
     * Blank and comment-only lines are crossed, because whitespace and comments are hidden
     * terminals: {@code Value = Object.}, a comment line, then {@code EndFunction;} is the one
     * expression {@code Object.EndFunction} and not a method end. Looking only at the line
     * immediately above would read the blank and conclude the dot was gone.
     * </p>
     *
     * @param lines the lines being scanned, with literals and comments already masked
     * @param index the line under examination
     * @return whether the preceding code line left a dangling member dot
     */
    static boolean previousMeaningfulLineEndsWithMemberDot(List<String> lines, int index)
    {
        for (int i = index - 1; i >= 0; i--)
        {
            String line = lines.get(i);
            if (line != null && !line.trim().isEmpty())
            {
                return endsWithMemberDot(line);
            }
        }
        return false;
    }

    /**
     * Whether the line's last meaningful character is a member-access dot. An end-of-line
     * comment is dropped first; everything else is judged as written.
     */
    private static boolean endsWithMemberDot(String line)
    {
        if (line == null)
        {
            return false;
        }
        int comment = line.indexOf("//"); //$NON-NLS-1$
        String code = comment >= 0 ? line.substring(0, comment) : line;
        // Trimmed with the BSL class, not String.stripTrailing(): that one strips by
        // Character.isWhitespace, which accepts the C0 separators (U+001C..U+001F) the lexer does
        // not. A line ending "Object." plus a FILE SEPARATOR was read as a dangling dot, the real
        // terminator below it was taken for a member name, and the span borrowed a later closer -
        // deleting whatever stood between them.
        int end = code.length();
        while (end > 0 && isBslSpace(code.charAt(end - 1)))
        {
            end--;
        }
        String trimmed = code.substring(0, end);
        return trimmed.endsWith(".") //$NON-NLS-1$
            && isMemberAccessDot(trimmed, trimmed.length() - 1);
    }
}
